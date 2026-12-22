package panel.xray;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Service;

/** Public reports have their own ordering and never write to jobs or panel_execution.
 * All mutations share the panel_state lock held by the enclosing operation. */
@Service
class JobActivity {
    static final String REPORT="report_job_activity";
    static final String RULE="Read get_job_activity on start, reconnect, conflict or context reset. Check the current plan and check_execution separately. Report the current step, next action, milestones with evidence and failures via report_job_activity. Use only brief public facts. Never send secrets, prompts, raw tool data or private reasoning. Use edit_job with planRevision for user corrections. Activity never authorizes work.";
    private static final String PLAN_OPS="('create_job','edit_job','move_job','undo')";
    private static final Pattern PRIVATE=Pattern.compile(
        "(?i)(?:authorization\\s*:|bearer\\s+\\S+|(?:password|passwd|cookie|api[_ -]?key|access[_ -]?token|secret|token)\\s*[:=]"+
        "|-----BEGIN .*PRIVATE KEY|\\b(?:sk-|gh[pousr]_|github_pat_|xox[baprs]-)[a-z0-9_-]{8,}|[a-z]+://[^/\\s]+:[^/\\s]+@"+
        "|\\beyJ[\\w-]+\\.[\\w-]+\\.[\\w-]+|<\\/?(?:think|analysis|reasoning)>|(?:private reasoning|chain[ -]of[ -]thought|system prompt)\\s*:)");
    private final JdbcTemplate db;
    private final ObjectMapper json;
    JobActivity(JdbcTemplate db,ObjectMapper json){this.db=db;this.json=json;}

    private static void require(boolean valid,String error){if(!valid)throw new IllegalArgumentException(error);}
    private ObjectNode parse(String raw){
        try{return (ObjectNode)json.readTree(raw);}
        catch(Exception e){throw new IllegalStateException("Invalid activity data",e);}
    }
    static long version(JsonNode args,String key){
        var v=args.path(key);
        require(v.isIntegralNumber() && v.canConvertToLong() && v.longValue()>=0,"Expected a nonnegative "+key);
        return v.longValue();
    }
    long planRevision(long project,long job){
        return db.queryForObject("select coalesce(max(id),0) from panel_history where project_id=? and job_id=? and operation in "+PLAN_OPS,
            Long.class,project,job);
    }
    long revision(long project,long job){
        return db.queryForObject("select coalesce(max(id),0) from panel_job_activity where project_id=? and job_id=?",Long.class,project,job);
    }
    // A connection label, never a raw MCP session token, client-supplied name or chat ID.
    static String source(String actor){
        if(actor.equals("Panel"))return "Owner";
        int i=actor.lastIndexOf(" · ");
        if(i>=0 && actor.substring(i+3).matches("[a-f0-9]{8,16}"))return "MCP · "+actor.substring(i+3);
        return "Session unavailable";
    }
    static String brief(String text,int length){
        if(PRIVATE.matcher(text).find())return "[Sensitive detail withheld]";
        String value=text.replaceAll("[\\p{Cc}\\p{Cf}\\s]+"," ").strip();
        return value.codePointCount(0,value.length())<=length?value:value.substring(0,value.offsetByCodePoints(0,length-1))+"…";
    }
    static String field(JsonNode input,String name,int limit){
        var node=input.path(name);
        String value=node.asText("").strip();
        require(node.isTextual() && !value.isBlank() && value.length()<=limit && !PRIVATE.matcher(value).find()
            && value.chars().noneMatch(c->Character.isISOControl(c)||Character.getType(c)==Character.FORMAT),
            "Use a short, single-line public "+name+" without sensitive data (max "+limit+")");
        return value;
    }
    ObjectNode validate(JsonNode args,String actor){
        require(!source(actor).equals("Session unavailable"),"Initialize an MCP connection before reporting activity");
        var keys=Set.of("id","projectId","revision","eventId","kind","step","next","completed","evidence","reportedAt","action");
        args.fieldNames().forEachRemaining(k->require(keys.contains(k),"Unexpected activity field"));
        String kind=args.path("kind").asText(),key=args.path("eventId").asText();
        require(key.matches("[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}"),"Supply a new lowercase UUID eventId for each report");
        require(Set.of("step","milestone","failure","tool","toolFailure").contains(kind),"Unknown activity kind");
        var a=json.createObjectNode().put("kind",kind).put("eventId",key).put("revision",version(args,"revision"));
        if(kind.startsWith("tool")){
            String action=args.path("action").asText();
            require(Set.of("read","command","edit","delegate","other").contains(action),"Invalid action for "+kind);
            for(String k:List.of("step","next","completed","evidence"))require(!args.has(k),"Field '"+k+"' is not allowed for "+kind+". Use 'action' for tool check-ins.");
            a.put("action",action);
        }else{
            require(!args.has("action"),"Field 'action' is not allowed for "+kind+". Only tool and toolFailure accept 'action'.");
            a.put("step",field(args,"step",180)).put("next",field(args,"next",180));
            if(kind.equals("milestone"))a.put("completed",field(args,"completed",180));
            else require(!args.has("completed"),"Only a milestone records a completed step");
            if(kind.equals("milestone") || args.has("evidence"))a.put("evidence",field(args,"evidence",300));
        }
        if(args.has("reportedAt")){
            try {
                Instant time=Instant.parse(args.get("reportedAt").asText());
                require(!time.isBefore(Instant.EPOCH)&&time.isBefore(Instant.now().plusSeconds(60)),"Check the report time");
                a.put("reportedAt",time.toString());
            } catch(DateTimeException e){throw new IllegalArgumentException("Supply an ISO timestamp for reportedAt");}
        }
        return a;
    }
    Long receipt(long project,long job,ObjectNode report){
        var saved=db.queryForList("select id,args from panel_requests where project_id=? and job_id=? and activity_key=?::uuid",
            project,job,report.path("eventId").asText());
        if(saved.isEmpty())return null;
        var old=parse(saved.getFirst().get("args").toString());
        old.remove(List.of("id","currentTitle"));
        // Jackson can deserialize small long revisions as integers. Compare their numeric values.
        old.put("revision",old.path("revision").longValue());
        require(old.equals(report),"Activity eventId already used for another report");
        return (Long)saved.getFirst().get("id");
    }
    private void append(long project,long job,String actor,Long request,String kind,ObjectNode summary,Instant reported){
        db.update("""
            insert into panel_job_activity(project_id,job_id,source,request_id,kind,summary,reported_at)
            values(?,?,?,?,?,?,?)
            """,project,job,source(actor),request,kind,summary.toString(),reported==null?null:Timestamp.from(reported));
    }
    void record(long project,long job,String actor,long request,JsonNode args,Instant submitted){
        String kind=args.path("kind").asText();
        ObjectNode data=json.createObjectNode();
        if(kind.startsWith("tool")){
            boolean failed=kind.equals("toolFailure");
            String label=switch(args.path("action").asText()){
                case "read" -> "File inspection";case "edit" -> "File edit";case "command" -> "Command";
                case "delegate" -> "Delegated task";default -> "Tool call";
            };
            data.put("step",label+(failed?" failed":" requested")).put("next",failed?"Review the failure":"Awaiting a step report");
        }else for(String k:List.of("step","next","completed","evidence"))if(args.has(k))data.set(k,args.get(k));
        // A report waiting for owner review can already be stale when approved.
        Instant time=args.has("reportedAt")?Instant.parse(args.get("reportedAt").asText()):submitted;
        append(project,job,actor,request,kind,data,time.isAfter(submitted)?submitted:time);
    }
    void state(long project,long job,String actor,Long request,String kind,String step,String next){
        append(project,job,actor,request,kind,json.createObjectNode().put("step",step).put("next",next),null);
    }
    void progress(long project,long job,String actor,long request,JsonNode args){
        append(project,job,actor,request,"progress",json.createObjectNode().put("step",brief(args.path("reason").asText(),180))
            .put("evidence",brief(args.path("counted").asText(),300)).put("next","Awaiting the next step report"),null);
    }
    void changed(long project,long job,String actor,Long request,String op,JsonNode before,JsonNode after){
        if(after==null || after.isNull())return;
        String status=after.path("status").asText();
        boolean scope=op.equals("edit_job") || op.equals("undo") && before!=null && before.has("plan") &&
            (!before.path("plan").equals(after.path("plan")) || !before.path("title").equals(after.path("title")));
        if(op.equals("move_job")){
            if(after.path("projectId").asLong()==project)state(project,job,actor,request,"move","Moved to this project","Review the plan before starting");
        }else if(op.equals("archive_job"))state(project,job,actor,request,"archive","Archived","Restore to review");
        else if(op.equals("restore_job"))state(project,job,actor,request,"restore","Restored","Review the plan before starting");
        else if(scope)state(project,job,actor,request,"plan","Plan or title changed","Check the updated plan and execution approval");
        else if(op.equals("undo") && (before==null || before.isNull()))state(project,job,actor,request,"restore","Restored after deletion","Review the restored card");
        else if(op.equals("create_job") || op.equals("update_job_status") || before==null || !before.path("status").equals(after.path("status"))){
            switch(status){
                case "inprogress","running" -> {
                    boolean start=op.equals("create_job") || op.equals("update_job_status");
                    boolean resume=start && before!=null && !Set.of("backlog","planned").contains(before.path("status").asText());
                    if(!start)state(project,job,actor,request,"review","Returned to Inprogress","Execution approval required");
                    else state(project,job,actor,request,resume?"resume":"start",resume?"Resumed":"Started","Awaiting the first step report");
                }
                case "blocked" -> state(project,job,actor,request,"blocked","Blocked","Resolve the open blockers");
                case "paused" -> state(project,job,actor,request,"pause","On pause","Wait for approval to resume");
                case "done" -> {
                    var data=json.createObjectNode().put("step","Completed").put("next","No further work scheduled");
                    for(var note:after.path("notes"))if("completion".equals(note.path("kind").asText()) &&
                        String.valueOf(request).equals(note.path("id").asText()))data.put("evidence",brief(note.path("text").asText(),300));
                    append(project,job,actor,request,"done",data,null);
                }
                case "backlog" -> state(project,job,actor,request,"backlog","In backlog","Return to Planned to start");
                case "planned" -> state(project,job,actor,request,"planned","Planned","Awaiting a start request");
            }
        }else if(op.equals("undo"))state(project,job,actor,request,"undo","Last change undone","Review the restored card");
        else if(op.equals("resolve_blocker"))state(project,job,actor,request,"resolved","Blocker resolved","Review remaining blockers");
        else if(Set.of("add_workaround","add_blocker","add_job_note").contains(op)){
            for(var n:after.path("notes"))if(String.valueOf(request).equals(n.path("id").asText())){
                if(n.path("kind").asText().equals("blocker"))state(project,job,actor,request,"blocker","Blocker opened","Review blocker #"+request);
                if(n.path("kind").asText().equals("workaround") && n.path("outcome").asText().equals("failed"))
                    state(project,job,actor,request,"failure","Workaround failed","Review blocker #"+n.path("blockerId").asText());
            }
        }
    }

    private ObjectNode event(ResultSet rs)throws SQLException{
        var data=parse(rs.getString("summary"));
        Instant time=rs.getTimestamp("recorded_at").toInstant();
        data.put("revision",rs.getLong("id")).put("updatedAt",time.toString()).put("source",rs.getString("source")).put("kind",rs.getString("kind"));
        if(rs.getObject("request_id")!=null)data.put("requestId",rs.getLong("request_id"));
        Timestamp reported=rs.getTimestamp("reported_at");
        if(reported!=null)data.put("reportedAt",reported.toInstant().toString()).put("delayed",reported.toInstant().plusSeconds(120).isBefore(time));
        return data;
    }
    Map<Long,ObjectNode> summaries(long project,Long job){
        return job==null ? summaries("j.project_id=?",project) : summaries("j.project_id=? and j.id=?",project,job);
    }
    // Job IDs are global. Each history, report and grant still joins on the current project.
    Map<Long,ObjectNode> summariesForJobs(Set<Long> ids){
        return summaries("j.id=any(?)",new SqlArrayValue("bigint",ids.toArray()));
    }
    private Map<Long,ObjectNode> summaries(String where,Object... args){
        var result=new LinkedHashMap<Long,ObjectNode>();
        String query="""
            select j.id as card, a.*, coalesce(h.id,0) as plan_revision, e.job_id is not null and j.status='running' and not j.archived as authorized
            from jobs j
            left join lateral (select * from panel_job_activity where project_id=j.project_id and job_id=j.id order by id desc limit 1) a on true
            left join lateral (select id from panel_history where project_id=j.project_id and job_id=j.id and operation in %s order by id desc limit 1) h on true
            left join panel_execution e on e.project_id=j.project_id and e.job_id=j.id
            where %s
            """.formatted(PLAN_OPS,where);
        db.query(query,rs->{
            ObjectNode s=rs.getObject("id")==null?json.createObjectNode().put("revision",0):event(rs);
            result.put(rs.getLong("card"),s.put("planRevision",rs.getLong("plan_revision")).put("authorized",rs.getBoolean("authorized")));
        },args);
        return result;
    }
    // Use the owner's immutable audit snapshots for plan versions, including pre-upgrade edits.
    // Never pull a source project's private history into a moved job's new project.
    ArrayNode plans(long project,Job job){
        var out=json.createArrayNode();
        db.query("""
            select id,created_at,operation,actor,request_id,before_data::jsonb->>'plan' as previous,
                   before_data::jsonb->>'title' as previous_title,after_data::jsonb->>'plan' as plan,after_data::jsonb->>'title' as title
            from panel_history where project_id=? and job_id=? and (operation in ('create_job','edit_job','undo','move_job')
              or id=(select min(id) from panel_history where project_id=? and job_id=?)) order by id
            """,rs->{
            if(out.isEmpty() && rs.getString("previous")!=null)out.addObject().put("kind","earliest")
                .put("title",rs.getString("previous_title")).put("plan",rs.getString("previous"));
            String plan=rs.getString("plan"),title=rs.getString("title");
            if(plan==null || !out.isEmpty() && plan.equals(out.get(out.size()-1).path("plan").asText()) &&
                title.equals(out.get(out.size()-1).path("title").asText()))return;
            String kind=rs.getString("operation").equals("create_job")?"original":out.isEmpty()?"earliest":rs.getString("operation");
            var item=out.addObject().put("kind",kind).put("plan",plan).put("title",title).put("revision",rs.getLong("id"))
                .put("source",source(rs.getString("actor"))).put("updatedAt",rs.getTimestamp("created_at").toInstant().toString());
            if(rs.getObject("request_id")!=null)item.put("requestId",rs.getLong("request_id"));
        },project,job.getId(),project,job.getId());
        boolean first=out.isEmpty();
        if(first || !job.getPlan().equals(out.get(out.size()-1).path("plan").asText()) ||
                !job.getTitle().equals(out.get(out.size()-1).path("title").asText()))
            out.addObject().put("kind",first?"earliest":"current").put("plan",job.getPlan()).put("title",job.getTitle());
        return out;
    }
    List<ObjectNode> events(long project,long job,Long before){
        return db.query("select * from panel_job_activity where project_id=? and job_id=? and id<? order by id desc limit 31",
            (rs,i)->event(rs),project,job,before==null?Long.MAX_VALUE:before);
    }
}
