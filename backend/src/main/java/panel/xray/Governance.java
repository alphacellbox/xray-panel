package panel.xray;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@Service
public class Governance {
    private final JdbcTemplate db;
    private final BoardState boardState;
    private final ObjectMapper mapper;
    private final JobRepository jobs;
    @org.springframework.beans.factory.annotation.Autowired private JobActivity activity;
    Governance(JdbcTemplate db, BoardState boardState, ObjectMapper mapper, JobRepository jobs) {
        this.db=db; this.boardState=boardState; this.mapper=mapper; this.jobs=jobs;
    }
    private ObjectNode defaults() {
        return mapper.createObjectNode().put("strict",false).put("read",true)
            .put("edit",true).put("command",true).put("delegate",true)
            .put("verify",true).put("discoveries",true).put("instructions","");
    }
    private ObjectNode rules(long scope) {
        var result=db.queryForList("select rules from panel_governance where scope=?",String.class,scope);
        if(result.isEmpty()) return mapper.createObjectNode();
        try {return (ObjectNode)mapper.readTree(result.getFirst());}
        catch(Exception e){throw new IllegalStateException("Invalid saved governance",e);}
    }
    private long revision(long scope) {
        return db.queryForObject("select coalesce(max(revision),0) from panel_governance where scope=?",Long.class,scope);
    }
    ObjectNode effective(long project) {
        ObjectNode global=defaults().setAll(rules(0));
        ObjectNode local=rules(project);
        String instructions=(global.path("instructions").asText()+"\n"+local.path("instructions").asText()).strip();
        global.setAll(local);
        return global.put("instructions",instructions);
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public ObjectNode policy(Long project) {return effective(boardState.resolve(project));}

    Map<String,Object> settings(long project) {
        return Map.of("global",defaults().setAll(rules(0)),"local",rules(project),
            "globalVersion",revision(0),"localVersion",revision(project));
    }
    private void conflict(boolean stale) {
        if(stale) throw new ResponseStatusException(HttpStatus.CONFLICT,"Refresh governance");
    }

    @Transactional
    public void save(JsonNode body) {
        boardState.lock();
        long project=PanelService.number(body,"projectId");
        boardState.requireOpen(project);
        if(!body.path("version").isIntegralNumber() || !body.path("version").canConvertToLong())
            throw new IllegalArgumentException();
        long version=body.path("version").asLong();
        if(body.has("revokeJob")) {
            conflict(version!=boardState.revision());
            long id=PanelService.number(body,"revokeJob");
            conflict(!active(project,id));
            revoke(id);
            activity.state(project,id,"Panel",null,"revoke","Execution approval revoked","Wait for a new approval");
            boardState.alert(project,id,null,"revoke",null);
            db.update("update panel_requests set state='rejected',resolved_at=now() where job_id=? and state='pending' and operation='update_job_status' and args::jsonb->>'status'='inprogress'",id);
        } else {
            long scope=switch(body.path("scope").asText()) {
                case "global" -> 0L;
                case "local" -> project;
                default -> throw new IllegalArgumentException();
            };
            conflict(revision(scope)!=version);
            if(!(body.get("rules") instanceof ObjectNode values))throw new IllegalArgumentException();
            values.fields().forEachRemaining(e->{
                if(!defaults().has(e.getKey()) || (e.getKey().equals("instructions") ?
                        !e.getValue().isTextual() : !e.getValue().isBoolean()))
                    throw new IllegalArgumentException("Invalid governance setting");
            });
            db.update("""
                insert into panel_governance(scope,rules,revision) values(?,?,1)
                on conflict(scope) do update set rules=excluded.rules, revision=panel_governance.revision+1
                """,scope,values.toString());
            boardState.alert(project,null,null,scope==0?"global_policy":"policy",null);
        }
        boardState.bump();
    }
    boolean active(long project,long job) {
        return db.queryForObject("""
            select exists(select 1 from panel_execution e join panel_projects p on p.id=e.project_id
                          where e.job_id=? and e.project_id=? and p.deleted_at is null)
            """,
            Boolean.class,job,project) && jobs.findById(job).filter(j->j.getProjectId()==project && !j.isArchived()
            && j.getStatus()==Job.Status.running).isPresent();
    }
    void revoke(long job) {
        db.update("delete from panel_execution where job_id=?",job);
    }
    void approve(long project,long job) {
        db.update("insert into panel_execution(project_id,job_id) values(?,?) on conflict do nothing",project,job);
    }
    // Check on each call. No authorization cached by the server or issued by MCP.
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> check(long project,long job,String action) {
        if(!Set.of("read","edit","command","delegate","other","context").contains(action))
            throw new IllegalArgumentException("Unknown action");
        var policy=effective(project);
        boolean allowed=active(project,job);
        var answer=new LinkedHashMap<String,Object>();
        answer.put("projectId",project);
        answer.put("jobId",job);
        answer.put("managed",true);
        answer.put("allowed",allowed);
        String reason=allowed?"OK":"This job is not approved and Inprogress in this project.";
        if(!allowed && !db.queryForObject("""
            select exists(select 1 from jobs j join panel_projects p on j.project_id=p.id
                          where j.id=? and p.id=? and p.deleted_at is null)
            """,Boolean.class,job,project))reason="Invalid project or job. Check the project and job IDs together.";
        answer.put("reason",reason);
        if(allowed){
            var summary=activity.summaries(project,job).get(job);
            // Only version and timing information crosses into the host hook. No project text.
            var hint=mapper.createObjectNode().put("revision",summary.path("revision").asLong())
                .put("planRevision",summary.path("planRevision").asLong()).put("kind",summary.path("kind").asText(""))
                .put("updatedAt",summary.path("updatedAt").asText(""))
                .put("automatic",db.queryForObject("select ai_actions::jsonb @> '[\"report_job_activity\"]'::jsonb from panel_projects where id=?",Boolean.class,project));
            answer.put("activity",hint);
        }
        answer.put("rules",policy);
        return answer;
    }
}
