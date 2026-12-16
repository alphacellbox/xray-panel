package panel.xray;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@Service
public class PanelService {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final JobRepository jobs;
    private final SelectionService selection;

    public PanelService(JdbcTemplate db,ObjectMapper json,JobRepository jobs,SelectionService selection) {
        this.db=db; this.json=json; this.jobs=jobs; this.selection=selection;
    }

    private JsonNode parse(Object data) {
        try { return data==null?NullNode.instance:json.readTree(data.toString()); }
        catch(Exception ex) { throw new IllegalStateException("Invalid stored panel data",ex); }
    }

    private static void require(boolean ok,String message) {
        if(!ok) throw new IllegalArgumentException(message);
    }
    private static void conflict(boolean stale) {
        if(stale) throw new ResponseStatusException(HttpStatus.CONFLICT,"Outdated action");
    }
    static long number(JsonNode input,String key) {
        JsonNode n=input.path(key);
        require(n.isIntegralNumber()&&n.canConvertToLong()&&n.asLong()>0,"Expected positive integer "+key);
        return n.asLong();
    }
    private static String text(JsonNode a,String key) {
        require(a.path(key).isTextual()&&!a.path(key).asText().isBlank(),"Missing "+key);
        return a.get(key).asText().strip();
    }
    private long last(long id) {
        return db.queryForObject("select coalesce(max(id),0) from panel_history where job_id=?",Long.class,id);
    }
    private Job existing(long id) {
        return jobs.findById(id).orElseThrow(()->new IllegalArgumentException("Unknown job"));
    }

    @Transactional
    public Map<String,Object> propose(String op,JsonNode args,String actor) {
        selection.lock();
        ObjectNode a=json.createObjectNode();
        Long id=null;
        if(!Set.of("create_job","clear_selection").contains(op)) {
            id=number(args,"id");
            a.put("id",id);
            a.put("currentTitle",existing(id).getTitle());
        }
        switch(op) {
            case "create_job","edit_job" -> {
                if(op.equals("create_job")||args.has("title")) {
                    String title=text(args,"title");
                    require(title.length()<=200,"Title exceeds 200 characters");
                    a.put("title",title);
                }
                if(op.equals("create_job")||args.has("plan")) a.put("plan",text(args,"plan"));
                require(a.has("title")||a.has("plan"),"Supply a title or plan");
                if(op.equals("create_job"))
                    a.put("status",Job.Status.valueOf(args.path("status").asText("planned")).name());
            }
            case "update_job_status" -> a.put("status",Job.Status.valueOf(text(args,"status")).name());
            case "delete_job" -> { }
            case "clear_selection" -> a.set("ids",json.valueToTree(selection.ids()));
            case "add_job_note" -> {
                String kind=text(args,"kind");
                require(Set.of("idea","discovery","blocker","workaround","unfinished","missing").contains(kind),"Invalid note kind");
                a.put("kind",kind).put("text",text(args,"text"));
                if(kind.equals("workaround")) {
                    String ref=text(args,"blockerId");
                    boolean found=false;
                    for(var n:parse(existing(id).getNotes()))
                        if(n.path("kind").asText().equals("blocker")&&ref.equals(n.path("id").asText()))found=true;
                    require(found,"Choose a blocker on this job");
                    a.put("blockerId",ref);
                }
            }
            default -> throw new IllegalArgumentException("Unknown tool");
        }
        long base=id==null?selection.version():last(id);
        Long request=db.queryForObject("""
            insert into panel_requests(actor,operation,args,base,job_id) values (?,?,?,?,?) returning id
            """,Long.class,actor,op,a.toString(),base,id);
        selection.bump();
        return Map.of("requestId",request,"status","pending","message",
            "Awaiting approval in X-Ray Panel. Nothing changed yet. Do not resubmit. Use get_request to verify.");
    }

    @Transactional(readOnly=true)
    public Map<String,Object> request(long id) {
        var rows=db.queryForList("select id,state,job_id as \"jobId\",operation from panel_requests where id=?",id);
        require(!rows.isEmpty(),"Unknown request");
        return rows.getFirst();
    }

    @Transactional
    public void decide(long request,boolean approve) {
        selection.lock();
        var rows=db.queryForList("select * from panel_requests where id=? and state='pending'",request);
        conflict(rows.isEmpty());
        var row=rows.getFirst();
        Long id=(Long)row.get("job_id");
        String op=(String)row.get("operation");
        var a=parse(row.get("args"));
        if(approve) {
            long base=(Long)row.get("base");
            if(id!=null)conflict(base!=last(id));
            JsonNode before=id==null?null:json.valueToTree(existing(id));
            JsonNode after=null;
            if(op.equals("clear_selection")) {
                conflict(base!=selection.version());
                before=a.get("ids");
                selection.set(List.of(),base);
                after=json.createArrayNode();
            } else if(op.equals("delete_job")) {
                boolean wasSelected=existing(id).isSelected();
                jobs.deleteById(id);
                jobs.flush();
                if(wasSelected)selection.touch();
            } else {
                Job job=id==null?new Job():existing(id);
                if(a.has("title"))job.setTitle(a.get("title").asText());
                if(a.has("plan"))job.setPlan(a.get("plan").asText());
                if(a.has("status"))job.setStatus(Job.Status.valueOf(a.get("status").asText()));
                if(op.equals("add_job_note")){
                    var notes=(ArrayNode)parse(job.getNotes());
                    ObjectNode note=notes.addObject().put("id",String.valueOf(request))
                        .put("kind",a.get("kind").asText()).put("text",a.get("text").asText())
                        .put("createdAt",Instant.now().toString());
                    if(a.has("blockerId"))note.set("blockerId",a.get("blockerId"));
                    job.setNotes(notes.toString());
                }
                jobs.saveAndFlush(job);
                id=job.getId();
                after=json.valueToTree(job);
            }
            log(row.get("actor").toString(),op,id,request,before,after);
        }
        db.update("update panel_requests set state=?,resolved_at=now(),job_id=? where id=?",
            approve?"approved":"rejected",id,request);
        selection.bump();
    }

    private void log(String actor,String op,Long job,Long request,JsonNode before,JsonNode after) {
        db.update("""
            insert into panel_history(actor,operation,job_id,request_id,before_data,after_data,selection_version)
            values (?,?,?,?,?,?,?)
            """,actor,op,job,request,before==null?null:before.toString(),after==null?null:after.toString(),selection.version());
    }

    @Transactional
    public void undo(long event) {
        selection.lock();
        var rows=db.queryForList("select * from panel_history where id=?",event);
        conflict(rows.isEmpty());
        var row=rows.getFirst();
        Long id=(Long)row.get("job_id");
        var before=parse(row.get("before_data"));
        var after=parse(row.get("after_data"));
        conflict(row.get("operation").equals("undo"));
        if(id==null) {
            conflict(selection.version()!=(Long)row.get("selection_version") ||
                db.queryForObject("select max(id) from panel_history where job_id is null",Long.class)!=event);
            List<Long> selected=new ArrayList<>();
            before.forEach(n->selected.add(n.asLong()));
            selection.set(selected,selection.version());
        } else {
            conflict(last(id)!=event);
            if(before.isNull()) {
                var current=existing(id);
                after=json.valueToTree(current);
                jobs.delete(current);
                jobs.flush();
                if(current.isSelected())selection.touch();
            } else if(after.isNull()) {
                boolean selected=before.get("selected").asBoolean()&&selection.version()==(Long)row.get("selection_version");
                db.update("""
                    insert into jobs(id,title,plan,status,created_at,updated_at,notes,selected,selected_at)
                    values (?,?,?,?,?::timestamptz,now(),?,?,case when ? then now() else null end)
                    """,id,before.get("title").asText(),before.get("plan").asText(),before.get("status").asText(),
                    before.get("createdAt").asText(),before.get("notes").toString(),selected,selected);
                if(selected)selection.touch();
                before=json.valueToTree(existing(id));
            } else {
                Job job=existing(id);
                after=json.valueToTree(job);
                job.setTitle(before.get("title").asText());
                job.setPlan(before.get("plan").asText());
                job.setNotes(before.get("notes").toString());
                job.setStatus(Job.Status.valueOf(before.get("status").asText()));
                jobs.saveAndFlush(job);
                before=json.valueToTree(job);
            }
        }
        log("Panel","undo",id,(Long)row.get("request_id"),after,before);
        selection.bump();
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> board(Long since) {
        long rev=selection.revision();
        if(since!=null&&since==rev)return null;
        var pending=db.queryForList("select id,actor,operation,args,created_at as \"createdAt\" from panel_requests where state='pending' order by id");
        pending.forEach(p->p.put("args",parse(p.get("args"))));
        return Map.of("revision",rev,"version",selection.version(),"jobs",jobs.findAllByOrderByIdDesc(),"pending",pending);
    }

    @Transactional(readOnly=true)
    public List<Map<String,Object>> history(Long before) {
        var rows=db.queryForList("""
            select h.id, h.actor, h.operation, h.job_id as "jobId", h.request_id as "requestId",
                h.created_at as "createdAt", h.before_data as "before", h.after_data as "after",
                h.operation <> 'undo' and not exists(select 1 from panel_history x
                    where x.job_id is not distinct from h.job_id and x.id>h.id)
                and (h.job_id is not null or h.selection_version=(select selection_version from panel_state where id=1)) as "canUndo"
            from panel_history h where id<? order by id desc limit 30
            """,before==null?Long.MAX_VALUE:before);
        rows.forEach(r->{r.put("before",parse(r.get("before")));r.put("after",parse(r.get("after")));});
        return rows;
    }
}
