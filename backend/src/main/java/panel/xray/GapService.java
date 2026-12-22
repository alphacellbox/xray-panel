package panel.xray;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** All writes run inside the panel's serialized mutation transaction. */
@Service
class GapService {
    static final String RULE="Record skipped, unread or unverified work immediately using add_gap. At each milestone and Done use set_job_progress with percent (null if unmeasured), evidence-based reason and counted units. Explain decreases when scope grows. Never increase without evidence. Before Done use list_gaps and supply gaps: all open numeric IDs, [] only for none. Use decide_gap or import_gap with a public reason, evidence and your model name. Auto mode applies new gap decisions and imports immediately; otherwise wait for approval and verify get_request. A moved gap creates a Planned job. Request Inprogress separately for linkedJobId when asked to start it.";
    static final Set<String> AUTO_ACTIONS=Set.of("decide_gap","import_gap");
    private static final Set<String> DECISIONS=Set.of("resolved","accepted","dropped","moved");
    @Value("${panel.gaps:true}") boolean enabled;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final BoardState boardState;
    GapService(JdbcTemplate db,ObjectMapper json,BoardState boardState){
        this.db=db;this.json=json;this.boardState=boardState;
    }
    static void check(boolean ok,String message){if(!ok)throw new IllegalArgumentException(message);}
    static String field(JsonNode a,String key){
        String s=a.path(key).asText("").strip();
        check(a.path(key).isTextual() && !s.isBlank() && s.length()<=4000,"Expected "+key+" (1–4000 characters)");
        return s;
    }
    private ObjectNode parse(String s){
        try{return (ObjectNode)json.readTree(s);}catch(Exception ex){throw new IllegalStateException(ex);}
    }
    ObjectNode weights(long project){
        return parse(db.queryForObject("select gap_weights from panel_projects where id=?",String.class,project));
    }
    Map<Long,ObjectNode> states(long project){
        Map<Long,ObjectNode> out=new LinkedHashMap<>();
        db.query("select job_id,data from panel_progress where project_id=? order by job_id",rs->{
            out.put(rs.getLong(1),parse(rs.getString(2)));
        },project);
        return out;
    }
    ObjectNode state(long project,long job){
        var rows=db.queryForList("select data from panel_progress where project_id=? and job_id=?",String.class,project,job);
        return rows.isEmpty()?parse("{\"percent\":null,\"estimate\":null,\"gaps\":[],\"history\":[],\"open\":0}"):parse(rows.getFirst());
    }
    List<JsonNode> list(long project,JsonNode a){
        check(enabled,"Gaps disabled");
        long job=a.has("id")?PanelService.number(a,"id"):0;
        String status=a.path("status").asText("all");
        check(Set.of("all","open","closed").contains(status) || DECISIONS.contains(status),"Unknown gap status");
        List<JsonNode> out=new ArrayList<>();
        states(project).forEach((id,s)->{
            if(job!=0 && job!=id)return;
            for(var g:s.path("gaps")){
                String d=g.path("decision").asText();
                if(status.equals("all") || d.equals(status) || status.equals("closed")&&!d.equals("open"))out.add(g);
            }
        });
        return out;
    }
    void validate(String op,JsonNode args,ObjectNode a){
        check(enabled,"Gaps disabled");
        a.put("reason",field(args,"reason"));
        if(op.equals("add_gap")){
            check(Set.of("needs login","out of scope","tool failed","not enough time","other").contains(a.get("reason").asText()),"Invalid gap reason");
            check(Set.of("low","medium","high").contains(field(args,"importance")),"Invalid importance");
            for(String key:List.of("text","evidence","importance"))a.put(key,field(args,key));
            if(args.has("measured"))a.put("measured",field(args,"measured"));
        }else{
            var p=args.path("percent");
            check(p.isNull() || p.isIntegralNumber() && p.canConvertToInt() && p.intValue()>=0 && p.intValue()<=100,"Supply percent 0–100 or null");
            a.set("percent",p);a.put("counted",field(args,"counted"));
            if(args.has("gaps"))a.set("gaps",args.get("gaps"));
        }
    }
    // Only the two new MCP actions use Auto mode. Never accept caller-supplied job fields,
    // permission flags, client labels, or a replacement for the original gap or note text.
    void validateRequest(String op,JsonNode args,String actor,ObjectNode a){
        check(enabled,"Gaps disabled");
        check(JobActivity.source(actor).startsWith("MCP · "),"Initialize an MCP connection before proposing gap changes");
        var keys=op.equals("decide_gap") ? Set.of("projectId","id","gapId","decision","reason","evidence","model")
                                       : Set.of("projectId","id","sourceNote","reason","evidence","model");
        args.fieldNames().forEachRemaining(k->check(keys.contains(k),"Unexpected gap field"));
        PanelService.number(args,"projectId");
        a.put("model",JobActivity.field(args,"model",160)).put("reason",JobActivity.field(args,"reason",4000))
            .put("evidence",JobActivity.field(args,"evidence",4000));
    }
    // Snapshot exactly what the owner will review. Re-read under the board lock at approval.
    ObjectNode target(long project,long job,String op,JsonNode args,JsonNode notes){
        check(enabled,"Gaps disabled");
        var items=state(project,job).path("gaps");
        if(op.equals("import_gap")){
            String ref=field(args,"sourceNote");
            for(var g:items)check(!ref.equals(g.path("sourceNote").asText()),"This note was already imported");
            for(var note:notes){
                String text=note.path("text").asText();
                if(ref.equals(note.path("id").asText()) && text.startsWith("GAP:")){
                    String body=text.substring(4).strip();
                    check(!body.isBlank(),"Empty GAP: note");
                    return json.createObjectNode().put("sourceNote",ref).put("text",body).put("importance","medium");
                }
            }
            throw new IllegalArgumentException("Choose an existing GAP: note on this job");
        }
        check(op.equals("decide_gap"),"Invalid gap action");
        long id=PanelService.number(args,"gapId");
        String decision=field(args,"decision");
        check(DECISIONS.contains(decision),"Unknown gap decision");
        for(var g:items)if(g.path("id").asLong()==id && "open".equals(g.path("decision").asText()))
            return json.createObjectNode().put("gapId",id).put("decision",decision).put("text",g.path("text").asText())
                .put("importance",g.path("importance").asText()).put("gapEvidence",g.path("evidence").asText());
        throw new IllegalArgumentException("Unknown or already decided gap on this job");
    }
    void report(long project,Long job,JsonNode ids){
        if(!enabled)return;
        check(ids.isArray(),"Done requires gaps: all open gap IDs, or [] for no gaps");
        Set<Long> open=new TreeSet<>();
        if(job!=null)for(var g:state(project,job).path("gaps"))if(g.path("decision").asText().equals("open"))open.add(g.get("id").asLong());
        var supplied=new HashSet<Long>();
        for(var id:ids)if(!id.isIntegralNumber() || !id.canConvertToLong() || !open.contains(id.longValue()) || !supplied.add(id.longValue()))
            throw new IllegalArgumentException("Invalid or duplicate gap ID. Use gapId, not requestId. Open gap IDs: "+open);
        if(!supplied.equals(open))throw new IllegalArgumentException("Missing open gaps. Open gap IDs: "+open);
    }
    private void save(long project,long job,ObjectNode s,String why,String actor,ObjectNode w){
        int penalty=0,count=0;
        for(var g:s.path("gaps"))if(g.path("decision").asText().equals("open")){
            penalty+=w.get(g.get("importance").asText()).asInt();count++;
        }
        var old=s.get("estimate");
        if(s.hasNonNull("percent"))s.put("estimate",Math.clamp(s.get("percent").asInt()-penalty,0,count>0?99:100));
        else s.putNull("estimate");
        s.put("open",count).put("penalty",penalty).put("updatedAt",Instant.now().toString());
        var h=s.withArray("history").addObject().put("why",why).put("actor",actor);
        h.set("previous",old);
        for(String k:List.of("updatedAt","estimate","percent","penalty","counted","reason"))h.set(k,s.get(k));
        db.update("insert into panel_progress(project_id,job_id,data) values(?,?,?) on conflict(project_id,job_id) do update set data=excluded.data",project,job,s.toString());
    }
    // Stored estimates also follow archived cards and moves while the gaps UI is disabled.
    void move(long project,long target,long job){
        if(db.update("update panel_progress set project_id=? where project_id=? and job_id=?",target,project,job)==0)return;
        var s=state(target,job);
        for(var gap:s.path("gaps"))((ObjectNode)gap).put("projectId",target);
        save(target,job,s,"Moved from project #"+project+" to #"+target+" · destination gap weights applied","Owner",weights(target));
    }
    Long record(long project,long job,String op,JsonNode a,String actor,Long request){
        check(enabled,"Gaps disabled");
        var s=state(project,job);
        String why;
        Long id=null;
        if(op.equals("add_gap") || op.equals("import_gap")){
            id=db.queryForObject("select nextval('panel_gap_ids')",Long.class);
            var g=s.withArray("gaps").addObject().put("id",id).put("jobId",job).put("projectId",project)
                .put("createdBy",actor).put("createdAt",Instant.now().toString()).put("decision","open");
            for(String k:List.of("text","reason","importance","evidence","measured","sourceNote","importReview"))if(a.has(k))g.set(k,a.get(k));
            s.remove("reported");why="Gap #"+id+" opened · "+g.path("importance").asText();
        }else{
            for(String k:List.of("percent","counted","reason"))s.set(k,a.get(k));
            if(a.has("gaps")){report(project,job,a.get("gaps"));s.set("reported",a.get("gaps"));}
            why=a.get("reason").asText();
        }
        save(project,job,s,why,actor,weights(project));
        boardState.alert(project,job,request,op,null);
        return id;
    }
    void decide(long project,long job,JsonNode a,Long linked,String actor,Long request){
        long id=PanelService.number(a,"gapId");
        String decision=field(a,"decision"),reason=field(a,"reason");
        check(DECISIONS.contains(decision) && decision.equals("moved")== (linked!=null),"Invalid gap decision or link");
        var s=state(project,job);
        for(var g:s.path("gaps"))if(g.path("id").asLong()==id && g.path("decision").asText().equals("open")){
            var item=(ObjectNode)g;
            item.put("decision",decision).put("decisionReason",reason).put("decidedAt",Instant.now().toString()).put("decidedBy",actor);
            if(a.has("decisionReview"))item.set("decisionReview",a.get("decisionReview"));
            if(a.has("evidence") || decision.equals("resolved"))item.put("decisionEvidence",field(a,"evidence"));
            if(linked!=null)item.put("linkedJobId",linked);
            s.remove("reported");
            save(project,job,s,"Gap #"+id+" "+decision+": "+reason,actor,weights(project));
            boardState.alert(project,job,request,"decide_gap",decision);return;
        }
        throw new IllegalArgumentException("Unknown or already decided gap");
    }
    void configure(long project,JsonNode a){
        int prev=-1;
        var w=json.createObjectNode();
        for(String key:List.of("low","medium","high")){
            var n=a.path(key);
            check(n.isIntegralNumber() && n.canConvertToInt() && n.intValue()>prev && n.intValue()<=100,"Use 0 ≤ low < medium < high ≤ 100");
            w.put(key,prev=n.intValue());
        }
        if(weights(project).equals(w))return;
        db.update("update panel_projects set gap_weights=? where id=?",w.toString(),project);
        states(project).forEach((job,s)->{if(s.path("open").asInt()>0)save(project,job,s,"Penalty weights changed: "+w,"Owner",w);});
        boardState.alert(project,null,null,"gap_weights",null);
    }
}
