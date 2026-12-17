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
    private final SelectionService selection;
    private final ObjectMapper mapper;
    private final JobRepository jobs;
    Governance(JdbcTemplate db, SelectionService selection, ObjectMapper mapper, JobRepository jobs) {
        this.db=db; this.selection=selection; this.mapper=mapper; this.jobs=jobs;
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
    public ObjectNode policy(Long project) {return effective(selection.resolve(project));}

    Map<String,Object> settings(long project) {
        return Map.of("global",defaults().setAll(rules(0)),"local",rules(project),
            "globalVersion",revision(0),"localVersion",revision(project),
            "bindings",db.queryForList("select session_key as session, job_id as job, revision from panel_bindings where project_id=? order by session_key",project));
    }
    private void conflict(boolean stale) {
        if(stale) throw new ResponseStatusException(HttpStatus.CONFLICT,"Refresh governance");
    }
    private void validateSession(String session) {
        if(session==null || !session.matches("(codex|claude|opencode)-[a-f0-9]{16}"))
            throw new IllegalArgumentException("Use the session code from the harness");
    }
    // Captured at proposal time under selection.lock(). Never infer an agent
    // from the last client, active project, request actor or arrival order.
    void describeLink(long project, String key, ObjectNode proposal) {
        validateSession(key);
        var rows=db.queryForList("select project_id,job_id,revision from panel_bindings where session_key=?",key);
        proposal.put("session",key).put("linkRevision",0L);
        if(!rows.isEmpty()) {
            var row=rows.getFirst();
            if((Long)row.get("project_id")!=project) throw new IllegalArgumentException("Session belongs to another project");
            proposal.put("linkRevision",(Long)row.get("revision"));
            if(row.get("job_id")!=null) proposal.put("previousJob",(Long)row.get("job_id"));
        }
    }

    void bind(long project,String key,Long job,long version) {
        int changed=db.update("""
            insert into panel_bindings(session_key,project_id,job_id) values (?,?,?)
            on conflict(session_key) do update set job_id=excluded.job_id, revision=panel_bindings.revision+1
            where panel_bindings.project_id=excluded.project_id and panel_bindings.revision=?
            """,key,project,job,version);
        conflict(changed!=1);
    }

    @Transactional
    public void save(JsonNode body) {
        selection.lock();
        long project=PanelService.number(body,"projectId");
        conflict(project!=selection.active());
        if(!body.path("version").isIntegralNumber() || !body.path("version").canConvertToLong())
            throw new IllegalArgumentException();
        long version=body.path("version").asLong();
        if(body.has("session")) {
            String key=body.path("session").asText();
            validateSession(key);
            Long job=body.hasNonNull("job")?PanelService.number(body,"job"):null;
            if(job!=null) conflict(!active(project,job));
            bind(project,key,job,version);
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
        }
        selection.bump();
    }
    private boolean active(long project,long job) {
        return jobs.findById(job).filter(j->j.getProjectId()==project && !j.isArchived()
            && j.getStatus()==Job.Status.running).isPresent();
    }
    void revoke(long job) {
        db.update("update panel_bindings set job_id=null,revision=revision+1 where job_id=?",job);
    }
    // Check on each call. No authorization cached by the server or issued by MCP.
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> check(String key,String action) {
        validateSession(key);
        if(!Set.of("read","edit","command","delegate","other","context").contains(action))
            throw new IllegalArgumentException("Unknown action");
        var rows=db.queryForList("select project_id,job_id from panel_bindings where session_key=?",key);
        long current=selection.active();
        boolean linked=!rows.isEmpty();
        long project=linked?(Long)rows.getFirst().get("project_id"):current;
        Long job=linked?(Long)rows.getFirst().get("job_id"):null;
        var policy=effective(project);
        boolean managed=linked || policy.path("strict").asBoolean();
        boolean needsGrant=switch(action) {
            case "context" -> false;
            case "read" -> !policy.path("read").asBoolean();
            default -> policy.path(action).asBoolean(true);
        };
        boolean allowed=!managed || (!linked ? !needsGrant :
            job!=null && current==project && active(project,job));
        var answer=new LinkedHashMap<String,Object>();
        answer.put("projectId",project);
        answer.put("jobId",job);
        answer.put("managed",managed);
        answer.put("allowed",allowed);
        answer.put("reason",allowed?"OK":linked && job!=null?
            "Job suspended or project inactive. Resume the job in its project. No new link required.":linked?"Session stopped. Review its project and link an active job.":"Link this session to an inprogress job in AI Governance.");
        if(project==current)answer.put("rules",policy);
        return answer;
    }
}
