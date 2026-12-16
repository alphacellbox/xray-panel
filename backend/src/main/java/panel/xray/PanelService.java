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
    private String jobNotes(JsonNode snapshot) {
        var notes=json.createArrayNode();
        for(var note:snapshot.path("notes"))if(!note.path("kind").asText().equals("idea"))notes.add(note);
        return notes.toString();
    }

    // Status and notes must be committed and undone as one change.
    private Job.Status allowedStatus(Job.Status status,String notes) {
        if(status!=Job.Status.blocked) return status;
        for(var n:parse(notes))
            if("blocker".equals(n.path("kind").asText()) && !n.hasNonNull("resolvedAt"))
                return Job.Status.blocked;
        return Job.Status.running;
    }

    private void saveJob(Job job) {
        job.setStatus(allowedStatus(job.getStatus(),job.getNotes()));
        jobs.saveAndFlush(job);
    }

    @Transactional
    public void repairBlockedJobs() {
        selection.lock();
        boolean changed=false;
        for(Job job:jobs.findByStatus(Job.Status.blocked)) {
            if(allowedStatus(job.getStatus(),job.getNotes())==Job.Status.blocked) continue;
            JsonNode before=json.valueToTree(job);
            saveJob(job);
            log(job.getProjectId(),"Panel","return_to_progress",job.getId(),null,before,json.valueToTree(job));
            changed=true;
        }
        if(changed) selection.bump();
    }

    private long last(long id) {
        return db.queryForObject("select coalesce(max(id),0) from panel_history where job_id=?",Long.class,id);
    }
    private Job existing(long id) {
        return jobs.findById(id).orElseThrow(()->new IllegalArgumentException("Unknown job"));
    }

    public List<Map<String,Object>> projects() {
        return db.queryForList("select id,name,id=(select active_project from panel_state where id=1) as active from panel_projects order by lower(name),id");
    }

    private String name(String raw) {
        String value=raw==null?"":raw.strip();
        require(!value.isBlank() && value.length()<=120 && value.chars().noneMatch(Character::isISOControl),
            "Enter a project name of 1 to 120 characters");
        require(!db.queryForObject("select exists(select 1 from panel_projects where lower(name)=lower(?))",Boolean.class,value),
            "This project already exists");
        return value;
    }

    private long createProject(String raw) {
        return db.queryForObject("insert into panel_projects(name) values(?) returning id",Long.class,name(raw));
    }

    @Transactional
    public void switchTo(Long from,Long id,String title) {
        selection.lock();
        conflict(from==null||from!=selection.active());
        require((id==null)!=(title==null),"Choose or create one project");
        long target=id==null?createProject(title):selection.resolve(id);
        db.update("update panel_state set active_project=?,revision=revision+1 where id=1",target);
    }

    @Transactional
    public void addIdea(Long project,String value) {
        selection.lock();
        conflict(project==null||project!=selection.active());
        require(value!=null&&!value.isBlank()&&value.strip().length()<=500,"Enter an idea up to 500 characters");
        if(db.update("insert into panel_ideas(project_id,text) values(?,?) on conflict do nothing",project,value.strip())>0)
            selection.bump();
    }

    public List<Map<String,Object>> ideas(Long requested) {
        return db.queryForList("select id,project_id as \"projectId\",text,created_at as \"createdAt\" from panel_ideas where project_id=? order by id desc",selection.resolve(requested));
    }

    private String outcome(JsonNode args) {
        String value=text(args,"outcome");
        require(Set.of("failed","partial","successful").contains(value),"Invalid workaround outcome");
        return value;
    }

    private ObjectNode findNote(Job job,String kind,String ref) {
        for(var n:parse(job.getNotes()))
            if(kind.equals(n.path("kind").asText())&&ref.equals(n.path("id").asText()))return (ObjectNode)n;
        throw new IllegalArgumentException("Choose a "+kind+" on this job");
    }

    // Owner gestures use the same validated mutation, snapshots and undo path as approvals.
    @Transactional
    public void ownerAction(long project,long id,long revision,String op,JsonNode fields) {
        selection.lock();
        conflict(project!=selection.active() || revision!=selection.revision());
        require(Set.of("update_job_status","resolve_blocker","update_workaround").contains(op),"Unknown action");
        ObjectNode args=json.createObjectNode().put("projectId",project).put("id",id);
        for(String key:List.of("status","blockerId","resolution","workaroundId","outcome"))
            if(fields.has(key))args.set(key,fields.get(key));
        var request=propose(op,args,"Panel");
        decide((Long)request.get("requestId"),true);
    }

    @Transactional
    public Map<String,Object> propose(String op,JsonNode args,String actor) {
        selection.lock();
        long project=selection.resolve(args.has("projectId")?number(args,"projectId"):null);
        ObjectNode a=json.createObjectNode();
        Long id=null;
        if(!Set.of("create_job","clear_selection","create_project","add_idea").contains(op)) {
            id=number(args,"id");
            require(existing(id).getProjectId()==project,"Job does not belong to this project");
            a.put("id",id);
            a.put("currentTitle",existing(id).getTitle());
        }
        switch(op) {
            case "add_idea" -> {
                String idea=text(args,"text");
                require(idea.length()<=500,"Idea exceeds 500 characters");
                a.put("text",idea);
            }
            case "create_project" -> a.put("name",name(text(args,"name")));
            case "create_job","edit_job" -> {
                if(op.equals("create_job")||args.has("title")) {
                    String title=text(args,"title");
                    require(title.length()<=200,"Title exceeds 200 characters");
                    a.put("title",title);
                }
                if(op.equals("create_job")||args.has("plan")) a.put("plan",text(args,"plan"));
                require(a.has("title")||a.has("plan"),"Supply a title or plan");
                if(op.equals("create_job"))
                    a.put("status",Job.Status.parse(args.path("status").asText("planned")).apiName());
            }
            case "update_job_status" -> a.put("status",Job.Status.parse(text(args,"status")).apiName());
            case "delete_job" -> { }
            case "clear_selection" -> a.set("ids",json.valueToTree(selection.ids(project)));
            case "resolve_blocker","update_workaround" -> {
                boolean resolve=op.equals("resolve_blocker");
                String key=resolve?"blockerId":"workaroundId";
                String ref=text(args,key);
                var note=findNote(existing(id),resolve?"blocker":"workaround",ref);
                a.put(key,ref).put("noteText",note.path("text").asText());
                if(resolve) {
                    require(!note.has("resolvedAt"),"Blocker already resolved");
                    a.put("resolution",text(args,"resolution"));
                } else a.put("outcome",outcome(args));
            }
            case "add_job_note","add_blocker","add_workaround" -> {
                String kind=op.equals("add_job_note")?text(args,"kind"):op.substring(4);
                require(Set.of("discovery","blocker","workaround","unfinished","missing").contains(kind),"Invalid note kind");
                a.put("kind",kind).put("text",text(args,"text"));
                if(kind.equals("workaround")) {
                    String ref=text(args,"blockerId");
                    var blocker=findNote(existing(id),"blocker",ref);
                    require(!blocker.has("resolvedAt"),"Blocker already resolved");
                    a.put("blockerId",ref).put("outcome",outcome(args));
                }
            }
            default -> throw new IllegalArgumentException("Unknown tool");
        }
        long base=id==null?selection.version(project):last(id);
        Long request=db.queryForObject("""
            insert into panel_requests(actor,operation,args,base,job_id,project_id) values (?,?,?,?,?,?) returning id
            """,Long.class,actor,op,a.toString(),base,id,project);
        selection.bump();
        return Map.of("projectId",project,"requestId",request,"status","pending","message",
            "Awaiting approval in X-Ray Panel. Nothing changed yet. Do not resubmit. Use get_request to verify.");
    }

    @Transactional(readOnly=true)
    public Map<String,Object> request(long id) {
        var rows=db.queryForList("select id,state,project_id as \"projectId\",created_project_id as \"createdProjectId\",job_id as \"jobId\",operation from panel_requests where id=?",id);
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
        long project=(Long)row.get("project_id");
        conflict(project!=selection.active());
        String op=(String)row.get("operation");
        var a=parse(row.get("args"));
        if(approve) {
            conflict(op.equals("move_job")); // Legacy requests can only be declined.
            long base=(Long)row.get("base");
            if(id!=null) {
                // Apply approved fields to the current job in approval order.
                // A deletion has no field-level scope and still needs a current snapshot.
                if(op.equals("delete_job")) conflict(base!=last(id));
                Job current=jobs.findById(id).orElseThrow(
                    ()->new ResponseStatusException(HttpStatus.CONFLICT,"Job no longer exists"));
                conflict(current.getProjectId()!=project);
                // Undo may have removed a referenced note since this request was made.
                if(a.has("blockerId") || a.has("workaroundId")) {
                    boolean attempt=a.has("workaroundId");
                    String ref=a.get(attempt?"workaroundId":"blockerId").asText();
                    try {
                        findNote(current,attempt?"workaround":"blocker",ref);
                    } catch(IllegalArgumentException missing) {
                        throw new ResponseStatusException(HttpStatus.CONFLICT,"Note no longer exists");
                    }
                }
            }
            if(op.equals("add_idea")) {
                addIdea(project,a.get("text").asText());
                db.update("update panel_requests set state='approved',resolved_at=now() where id=?",request);
                selection.bump();
                return;
            }
            if(op.equals("create_project")) {
                long created=createProject(a.get("name").asText());
                db.update("update panel_requests set state='approved',created_project_id=?,resolved_at=now() where id=?",created,request);
                selection.bump();
                return;
            }
            JsonNode before=id==null?null:json.valueToTree(existing(id));
            JsonNode after=null;
            if(op.equals("clear_selection")) {
                conflict(base!=selection.version(project));
                before=a.get("ids");
                selection.set(project,List.of(),base);
                after=json.createArrayNode();
            } else if(op.equals("delete_job")) {
                boolean wasSelected=existing(id).isSelected();
                jobs.deleteById(id);
                jobs.flush();
                if(wasSelected)selection.touch(project);
            } else {
                Job job=id==null?new Job(project):existing(id);
                if(a.has("title"))job.setTitle(a.get("title").asText());
                if(a.has("plan"))job.setPlan(a.get("plan").asText());
                if(a.has("status"))job.setStatus(Job.Status.parse(a.get("status").asText()));
                if(op.equals("resolve_blocker")||op.equals("update_workaround")) {
                    var notes=(ArrayNode)parse(job.getNotes());
                    boolean resolve=op.equals("resolve_blocker");
                    String ref=a.path(resolve?"blockerId":"workaroundId").asText();
                    var updated=findNote(job,resolve?"blocker":"workaround",ref);
                    if(resolve) updated.put("resolvedAt",Instant.now().toString()).set("resolution",a.get("resolution"));
                    else if(!a.get("outcome").equals(updated.get("outcome"))) {
                        if(updated.hasNonNull("outcome"))
                            updated.withArray("previousOutcomes").add(updated.get("outcome"));
                        updated.set("outcome",a.get("outcome"));
                    }
                    for(int i=0;i<notes.size();i++)
                        if(ref.equals(notes.get(i).path("id").asText()))notes.set(i,updated);
                    job.setNotes(notes.toString());
                }
                if(Set.of("add_job_note","add_blocker","add_workaround").contains(op)){
                    var notes=(ArrayNode)parse(job.getNotes());
                    ObjectNode note=notes.addObject().put("id",String.valueOf(request))
                        .put("kind",a.get("kind").asText()).put("text",a.get("text").asText())
                        .put("createdAt",Instant.now().toString());
                    if(a.has("outcome"))note.set("outcome",a.get("outcome"));
                    if(a.has("blockerId"))note.set("blockerId",a.get("blockerId"));
                    job.setNotes(notes.toString());
                }
                saveJob(job);
                id=job.getId();
                after=json.valueToTree(job);
            }
            log(project,row.get("actor").toString(),op,id,request,before,after);
        }
        db.update("update panel_requests set state=?,resolved_at=now(),job_id=? where id=?",
            approve?"approved":"rejected",id,request);
        selection.bump();
    }

    private void log(long project,String actor,String op,Long job,Long request,JsonNode before,JsonNode after) {
        db.update("""
            insert into panel_history(project_id,actor,operation,job_id,request_id,before_data,after_data,selection_version)
            values (?,?,?,?,?,?,?,?)
            """,project,actor,op,job,request,before==null?null:before.toString(),after==null?null:after.toString(),selection.version(project));
    }

    @Transactional
    public void undo(long event) {
        selection.lock();
        var rows=db.queryForList("select * from panel_history where id=?",event);
        conflict(rows.isEmpty());
        var row=rows.getFirst();
        Long id=(Long)row.get("job_id");
        long project=(Long)row.get("project_id");
        conflict(project!=selection.active());
        var before=parse(row.get("before_data"));
        var after=parse(row.get("after_data"));
        conflict(Set.of("undo","return_to_progress").contains(row.get("operation")));
        if(id==null) {
            conflict(selection.version(project)!=(Long)row.get("selection_version") ||
                db.queryForObject("select max(id) from panel_history where job_id is null and project_id=?",Long.class,project)!=event);
            List<Long> selected=new ArrayList<>();
            before.forEach(n->selected.add(n.asLong()));
            selection.set(project,selected,selection.version(project));
        } else {
            conflict(last(id)!=event);
            conflict("move_job".equals(row.get("operation")));
            if(before.isNull()) {
                var current=existing(id);
                after=json.valueToTree(current);
                jobs.delete(current);
                jobs.flush();
                if(current.isSelected())selection.touch(project);
            } else if(after.isNull()) {
                boolean selected=before.get("selected").asBoolean()&&selection.version(project)==(Long)row.get("selection_version");
                db.update("""
                    insert into jobs(project_id,id,title,plan,status,created_at,updated_at,notes,selected,selected_at)
                    values (?,?,?,?,?,?::timestamptz,now(),?,?,case when ? then now() else null end)
                    """,project,id,before.get("title").asText(),before.get("plan").asText(),allowedStatus(Job.Status.parse(before.get("status").asText()),jobNotes(before)).name(),
                    before.get("createdAt").asText(),jobNotes(before),selected,selected);
                if(selected)selection.touch(project);
                before=json.valueToTree(existing(id));
            } else {
                Job job=existing(id);
                after=json.valueToTree(job);
                job.setTitle(before.get("title").asText());
                job.setPlan(before.get("plan").asText());
                job.setNotes(jobNotes(before));
                job.setStatus(Job.Status.parse(before.get("status").asText()));
                saveJob(job);
                before=json.valueToTree(job);
            }
        }
        log(project,"Panel","undo",id,(Long)row.get("request_id"),after,before);
        selection.bump();
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> board(Long since) {
        long rev=selection.revision();
        if(since!=null&&since==rev)return null;
        long project=selection.active();
        var pending=db.queryForList("select id,actor,operation,args,created_at as \"createdAt\" from panel_requests where state='pending' and project_id=? order by id",project);
        pending.forEach(p->p.put("args",parse(p.get("args"))));
        return Map.of("revision",rev,"version",selection.version(project),"jobs",jobs.findByProjectIdOrderByIdDesc(project),"pending",pending,
            "projectId",project,"projects",projects(),"ideas",ideas(project));
    }

    @Transactional(readOnly=true)
    public List<Map<String,Object>> history(Long before,Long requested) {
        long project=selection.active();
        conflict(requested!=null && requested!=project);
        var rows=db.queryForList("""
            select h.id, h.actor, h.operation, h.job_id as "jobId", h.request_id as "requestId",
                h.created_at as "createdAt", h.before_data as "before", h.after_data as "after",
                h.operation not in ('undo','move_job','return_to_progress') and not exists(select 1 from panel_history x
                    where x.job_id is not distinct from h.job_id and (h.job_id is not null or x.project_id=h.project_id) and x.id>h.id)
                and (h.job_id is not null or h.selection_version=(select selection_version from panel_projects where id=h.project_id)) as "canUndo"
            from panel_history h where project_id=? and id<? order by id desc limit 30
            """,project,before==null?Long.MAX_VALUE:before);
        rows.forEach(r->{r.put("before",parse(r.get("before")));r.put("after",parse(r.get("after")));});
        return rows;
    }
}
