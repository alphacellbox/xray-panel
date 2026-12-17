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
    private static final List<String> ACTIONS=List.of("create_job","edit_job","update_job_status","delete_job",
        "add_job_note","add_blocker","add_workaround","update_workaround","resolve_blocker",
        "clear_selection","add_idea","archive_idea","restore_idea","delete_idea","create_project");
    private static final Map<String,String> IDEA_TARGETS=Map.of(
        "archive_idea","archived","restore_idea","active","delete_idea","deleted");

    long permissionRevision(long project) {
        return db.queryForObject("select permission_revision from panel_projects where id=?",Long.class,project);
    }

    private List<String> permissions(long project) {
        var stored=parse(db.queryForObject("select ai_actions from panel_projects where id=?",String.class,project));
        List<String> allowed=new ArrayList<>();
        for(var entry:stored)if(ACTIONS.contains(entry.asText()))allowed.add(entry.asText());
        return allowed;
    }

    @Transactional
    public void permissions(long project,long revision,List<String> actions) {
        selection.lock();
        conflict(project!=selection.active() || revision!=permissionRevision(project));
        require(actions!=null && actions.stream().allMatch(a->a!=null && ACTIONS.contains(a)),"Invalid actions");
        var allowed=ACTIONS.stream().filter(actions::contains).toList();
        if(permissions(project).equals(allowed))return;
        db.update("update panel_projects set ai_actions=?,permission_revision=permission_revision+1 where id=?",json.valueToTree(allowed).toString(),project);
        emit(project,null,json.createObjectNode().put("type","permissions").set("actions",json.valueToTree(allowed)));
        selection.bump();
    }
    @org.springframework.beans.factory.annotation.Autowired private Governance governance;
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
    // Also normalize pre-migration undo snapshots without rewriting audit history.
    static ArrayNode normalizeNotes(JsonNode source) {
        var notes=JsonNodeFactory.instance.arrayNode();
        for(var n:source) {
            if(!Set.of("unfinished","missing").contains(n.path("kind").asText())) { notes.add(n); continue; }
            if("2026-12-17T00:59:08.384197300Z".equals(n.path("createdAt").asText()) &&
                "93".equals(n.path("id").asText())) {
                var existing=source.findValues("id").stream().anyMatch(id->"95".equals(id.asText()));
                if(existing) {
                    notes.add(((ObjectNode)n.deepCopy()).put("kind","discovery").put("blockerId","95"));
                    continue;
                }
            }
            ObjectNode blocker=(ObjectNode)n.deepCopy();
            blocker.put("kind","blocker");
            if("87".equals(n.path("id").asText()) &&
               "2026-12-17T00:52:53.449755800Z".equals(n.path("createdAt").asText())) {
                for(var evidence:source)
                    if("88".equals(evidence.path("id").asText()) && evidence.hasNonNull("createdAt")
                        && evidence.path("text").asText().startsWith("After MCP reload"))
                        blocker.put("resolvedAt",evidence.get("createdAt").asText())
                            .put("resolution","MCP reload restored session linking and authorization checks (discovery #88).");
            }
            notes.add(blocker);
        }
        return notes;
    }

    private String jobNotes(JsonNode snapshot) {
        var notes=json.createArrayNode();
        for(var note:snapshot.path("notes"))if(!note.path("kind").asText().equals("idea"))notes.add(note);
        return normalizeNotes(notes).toString();
    }

    // Status and notes must be committed and undone as one change.
    private Job.Status allowedStatus(Job.Status status,String notes) {
        // A new blocker or a failed attempt must not leave an invalid Done card behind.
        if(status==Job.Status.done && !Job.uncovered(parse(notes)).isEmpty()) return Job.Status.blocked;
        if(status!=Job.Status.blocked) return status;
        for(var n:parse(notes))
            if("blocker".equals(n.path("kind").asText()) && !n.hasNonNull("resolvedAt"))
                return Job.Status.blocked;
        return Job.Status.running;
    }

    private void saveJob(Job job) {
        job.setStatus(allowedStatus(job.getStatus(),job.getNotes()));
        jobs.saveAndFlush(job);
        if(job.getStatus()==Job.Status.backlog || job.getStatus()==Job.Status.done || job.getStatus()==Job.Status.blocked)
            governance.revoke(job.getId());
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
        for(Job job:jobs.findByStatus(Job.Status.done)) {
            if(job.isArchived() || job.getUncoveredBlockerIds().isEmpty()) continue;
            JsonNode before=json.valueToTree(job);
            saveJob(job);
            log(job.getProjectId(),"Panel","reopen_blocked",job.getId(),null,before,json.valueToTree(job));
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
        else require("active".equals(db.queryForObject("select state from panel_ideas where project_id=? and lower(text)=lower(?)",
            String.class,project,value.strip())),"Idea already exists. Check Archived or Deleted ideas.");
    }

    public List<Map<String,Object>> ideas(Long requested) {
        return ideas(requested,"active");
    }

    List<Map<String,Object>> ideas(Long requested,String state) {
        return db.queryForList("""
            select id,project_id as "projectId",text,created_at as "createdAt",state,
            (select max(h.id) from panel_history h where h.idea_id=i.id) as "historyId"
            from panel_ideas i where project_id=? and state=? order by id desc
            """,selection.resolve(requested),state);
    }

    private long ideaVersion(long id) {
        return db.queryForObject("select coalesce(max(id),0) from panel_history where idea_id=?",Long.class,id);
    }

    @Transactional
    public void ownerIdea(long project,long id,long revision,String op,JsonNode fields) {
        selection.lock();
        conflict(project!=selection.active() || revision!=selection.revision());
        if(op.equals("purge_idea")) {
            require(fields.path("confirmText").isTextual(),"Confirm the idea text");
            conflict(db.update("delete from panel_ideas where project_id=? and id=? and state='deleted' and text=?",
                project,id,fields.get("confirmText").asText())!=1);
            db.update("delete from panel_history where project_id=? and idea_id=?",project,id);
            db.update("""
                delete from panel_requests where project_id=? and
                (args::jsonb->>'ideaId'=? or (operation='add_idea' and lower(args::jsonb->>'text')=lower(?) and state='approved'))
                """,project,String.valueOf(id),fields.get("confirmText").asText());
            selection.bump();
            return;
        }
        require(IDEA_TARGETS.containsKey(op),"Unknown idea action");
        var request=queue(op,json.createObjectNode().put("projectId",project).put("id",id),"Panel");
        applyDecision((Long)request.get("requestId"),true,"owner");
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

    @Transactional
    public void addBacklog(long project,JsonNode input) {
        selection.lock();
        conflict(project!=selection.active());
        ObjectNode args=json.createObjectNode().put("projectId",project).put("status","backlog")
            .put("title",text(input,"title")).put("plan",text(input,"plan"));
        var request=queue("create_job",args,"Panel");
        applyDecision((Long)request.get("requestId"),true,"owner");
    }

    // Owner gestures use the same validated mutation, snapshots and undo path as approvals.
    @Transactional
    public void ownerAction(long project,long id,long revision,String op,JsonNode fields) {
        selection.lock();
        conflict(project!=selection.active() || revision!=selection.revision());
        if(Set.of("archive_job","restore_job","purge_job").contains(op)) {
            Job job=existing(id);
            conflict(job.getProjectId()!=project);
            governance.revoke(id);
            if(op.equals("purge_job")) {
                require(job.getTitle().equals(fields.path("confirmTitle").asText()),"Confirm the job title");
                db.update("delete from panel_events where job_id=?",id);
                db.update("delete from panel_history where job_id=?",id);
                db.update("delete from panel_requests where job_id=?",id);
                jobs.delete(job);
                jobs.flush();
            } else {
                boolean archive=op.equals("archive_job");
                conflict(job.isArchived()==archive);
                var before=json.valueToTree(job);
                if(archive)db.update("update panel_requests set state='rejected',resolved_at=now() where job_id=? and state='pending'",id);
                job.archive(archive);
                if(archive) jobs.saveAndFlush(job); else saveJob(job);
                log(project,"Panel",op,id,null,before,json.valueToTree(job));
            }
            selection.touch(project);
            return;
        }
        require(Set.of("update_job_status","resolve_blocker","update_workaround").contains(op),"Unknown action");
        ObjectNode args=json.createObjectNode().put("projectId",project).put("id",id);
        for(String key:List.of("status","blockerId","resolution","workaroundId","outcome"))
            if(fields.has(key))args.set(key,fields.get(key));
        var request=queue(op,args,"Panel");
        applyDecision((Long)request.get("requestId"),true,"owner");
    }

    @Transactional
    public Map<String,Object> propose(String op,JsonNode args,String actor) {
        var proposal=queue(op,args,actor);
        // MCP completion is checked before queueing commits, and again at approval.
        if("done".equals(args.path("status").asText())) checkReport((Long)proposal.get("projectId"),args);
        long project=(Long)proposal.get("projectId");
        // Automatic board permissions cannot grant execution or resume a suspended session.
        if(args.has("session")) return proposal;
        if(op.equals("update_job_status")) {
            long job=number(args,"id");
            if(existing(job).getStatus()!=Job.Status.running && db.queryForObject(
                    "select exists(select 1 from panel_bindings where job_id=?)",Boolean.class,job))
                return proposal;
        }
        String permission=op;
        if(op.equals("add_job_note") && Set.of("blocker","workaround").contains(args.path("kind").asText().strip()))
            permission="add_"+args.path("kind").asText().strip();
        if(project!=selection.active() || !permissions(project).contains(permission))return proposal;
        long id=(Long)proposal.get("requestId");
        applyDecision(id,true,"automatic");
        var result=new LinkedHashMap<>(request(id));
        result.put("requestId",id);
        result.put("status","approved");
        return result;
    }

    private void checkReport(long project, JsonNode args) {
        var rules=governance.effective(project);
        for(String field:List.of("verify","discoveries"))
            if(rules.path(field).asBoolean() && (!args.path(field).isTextual() || args.path(field).asText().isBlank()))
                throw new IllegalArgumentException("Done requires "+field+" in the completion report.");
    }

    private Map<String,Object> queue(String op,JsonNode args,String actor) {
        selection.lock();
        long project=selection.resolve(args.has("projectId")?number(args,"projectId"):null);
        ObjectNode a=json.createObjectNode();
        Long id=null;
        if(!IDEA_TARGETS.containsKey(op) && !Set.of("create_job","clear_selection","create_project","add_idea").contains(op)) {
            id=number(args,"id");
            require(existing(id).getProjectId()==project,"Job does not belong to this project");
            require(!existing(id).isArchived(),"Restore this job before changing it");
            a.put("id",id);
            a.put("currentTitle",existing(id).getTitle());
        }
        switch(op) {
            case "archive_idea","restore_idea","delete_idea" -> {
                long idea=number(args,"id");
                var rows=db.queryForList("select state,text from panel_ideas where project_id=? and id=?",project,idea);
                require(!rows.isEmpty(),"Unknown idea in this project");
                var current=rows.getFirst();
                String state=current.get("state").toString();
                require(!state.equals("deleted") && !state.equals(IDEA_TARGETS.get(op)),"Invalid idea transition");
                a.put("ideaId",idea).put("text",current.get("text").toString()).put("state",state);
            }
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
                require(Set.of("discovery","blocker","workaround").contains(kind),"Invalid note kind");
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
        if(id!=null && "done".equals(a.path("status").asText())) {
            var missing=existing(id).getUncoveredBlockerIds();
            require(missing.isEmpty(),"Cannot mark Done. Resolve or add a partial or successful workaround for blocker IDs "+missing);
        }
        if("done".equals(a.path("status").asText()))
            for(String field:List.of("verify","discoveries"))
                if(args.path(field).isTextual()) a.put(field,args.get(field).asText());
        if(args.has("session")) {
            require(args.has("projectId") && args.path("session").isTextual(),"Linking requires a session and explicit projectId");
            require((op.equals("create_job") && Set.of("planned","inprogress","paused").contains(a.path("status").asText()))
                || (op.equals("update_job_status") && "inprogress".equals(a.path("status").asText())),
                "Only new jobs or an inprogress proposal can request a session link");
            governance.describeLink(project,args.path("session").asText(),a);
        }
        long base=id==null?selection.version(project):last(id);
        if(a.has("ideaId"))base=ideaVersion(a.get("ideaId").longValue());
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
    public Map<String,Object> decide(long request,boolean approve) {
        return applyDecision(request,approve,"review");
    }

    private Map<String,Object> applyDecision(long request,boolean approve,String source) {
        selection.lock();
        var rows=db.queryForList("select * from panel_requests where id=? and state='pending'",request);
        conflict(rows.isEmpty());
        var row=rows.getFirst();
        Long id=(Long)row.get("job_id");
        long project=(Long)row.get("project_id");
        conflict(project!=selection.active());
        String op=(String)row.get("operation");
        var a=parse(row.get("args"));
        ObjectNode event=json.createObjectNode().put("type","decision").put("requestId",request)
            .put("operation",op).put("decision",approve?"approved":"rejected");
        if(approve) {
            if(!source.equals("owner") && "done".equals(a.path("status").asText()))checkReport(project,a);
            conflict(op.equals("move_job")); // Legacy requests can only be declined.
            long base=(Long)row.get("base");
            if(id!=null) {
                // Apply approved fields to the current job in approval order.
                // A deletion has no field-level scope and still needs a current snapshot.
                if(op.equals("delete_job") || a.has("session")) conflict(base!=last(id));
                Job current=jobs.findById(id).orElseThrow(
                    ()->new ResponseStatusException(HttpStatus.CONFLICT,"Job no longer exists"));
                conflict(current.getProjectId()!=project);
                // Recheck the current notes under the same lock as approval.
                if("done".equals(a.path("status").asText()))
                    conflict(!current.getUncoveredBlockerIds().isEmpty());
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
                if(source.equals("review"))emit(project,null,event);
                db.update("update panel_requests set state='approved',resolved_at=now() where id=?",request);
                selection.bump();
                return Map.of("ideaId",db.queryForObject("select id from panel_ideas where project_id=? and lower(text)=lower(?)",
                    Long.class,project,a.get("text").asText()));
            }
            if(op.equals("create_project")) {
                long created=createProject(a.get("name").asText());
                if(source.equals("review"))emit(project,null,event);
                db.update("update panel_requests set state='approved',created_project_id=?,resolved_at=now() where id=?",created,request);
                selection.bump();
                return Map.of("createdProjectId",created);
            }
            JsonNode before=id==null?null:json.valueToTree(existing(id));
            JsonNode after=null;
            if(IDEA_TARGETS.containsKey(op)) {
                long idea=number(a,"ideaId");
                conflict(base!=ideaVersion(idea));
                String target=IDEA_TARGETS.get(op);
                conflict(db.update("update panel_ideas set state=? where project_id=? and id=? and state=?",
                    target,project,idea,a.get("state").asText())!=1);
                before=a;
                after=((ObjectNode)a.deepCopy()).put("state",target);
            } else if(op.equals("clear_selection")) {
                conflict(base!=selection.version(project));
                before=a.get("ids");
                selection.set(project,List.of(),base);
                after=json.createArrayNode();
            } else if(op.equals("delete_job")) {
                boolean wasSelected=existing(id).isSelected();
                governance.revoke(id);
                jobs.deleteById(id);
                jobs.flush();
                if(wasSelected)selection.touch(project);
            } else {
                Job job=id==null?new Job(project):existing(id);
                if(id!=null && (a.has("title")||a.has("plan"))) governance.revoke(id);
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
                if(a.has("verify") || a.has("discoveries")) {
                    var notes=(ArrayNode)parse(job.getNotes());
                    notes.addObject().put("kind","completion").put("id",String.valueOf(request))
                        .put("createdAt",Instant.now().toString()).put("text","Verification: "+a.path("verify").asText("not supplied")
                         +" · Discoveries: "+a.path("discoveries").asText("not supplied"));
                    job.setNotes(notes.toString());
                }
                saveJob(job);
                id=job.getId();
                after=json.valueToTree(job);
            }
            if(a.has("session")) {
                conflict(!source.equals("review") || id==null || existing(id).isArchived());
                governance.bind(project,a.get("session").asText(),id,a.get("linkRevision").longValue());
            }
            log(project,row.get("actor").toString(),op,id,request,before,after);
            if(!source.equals("automatic") && changedStatus(before,after)){
                event.put("from",before.get("status").asText()).put("to",after.get("status").asText());
                if(source.equals("owner"))event.put("type","status");
            }
        }
        if(source.equals("review") || event.has("to"))emit(project,id,event);
        db.update("update panel_requests set state=?,resolved_at=now(),job_id=? where id=?",
            approve?"approved":"rejected",id,request);
        selection.bump();
        return approve && id!=null && !op.equals("delete_job") ? Map.of("jobId",id) : Map.of();
    }

    private boolean changedStatus(JsonNode before,JsonNode after) {
        return before!=null && after!=null && before.hasNonNull("status") && after.hasNonNull("status")
            && !before.get("status").equals(after.get("status"));
    }

    // Called under the same panel_state lock as the mutation. A reader cannot
    // advance past an earlier event that hasn't committed yet.
    private void emit(long project,Long job,ObjectNode payload) {
        db.update("insert into panel_events(project_id,job_id,payload) values (?,?,?)",project,job,payload.toString());
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> events(Long requested,Long after) {
        long project=selection.resolve(requested);
        if(after==null) {
            long head=db.queryForObject("select coalesce(max(id),0) from panel_events where project_id=?",Long.class,project);
            return Map.of("projectId",project,"cursor",head,"events",List.of());
        }
        var rows=db.queryForList("""
            select id,job_id as "jobId",created_at as "createdAt",payload from panel_events
            where project_id=? and id>? order by id limit 50
            """,project,after);
        rows.forEach(row->row.put("payload",parse(row.get("payload"))));
        return Map.of("projectId",project,"cursor",rows.isEmpty()?after:rows.getLast().get("id"),"events",rows);
    }

    private void log(long project,String actor,String op,Long job,Long request,JsonNode before,JsonNode after) {
        db.update("""
            insert into panel_history(project_id,actor,operation,job_id,request_id,before_data,after_data,selection_version,idea_id)
            values (?,?,?,?,?,?,?,?,?)
            """,project,actor,op,job,request,before==null?null:before.toString(),after==null?null:after.toString(),selection.version(project),
            before!=null && before.has("ideaId")?before.get("ideaId").longValue():null);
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
        conflict(Set.of("undo","return_to_progress","reopen_blocked","archive_job","restore_job").contains(row.get("operation")));
        if(row.get("idea_id") instanceof Long idea) {
            conflict(ideaVersion(idea)!=event);
            conflict(db.update("update panel_ideas set state=? where project_id=? and id=? and state=?",
                before.get("state").asText(),project,idea,after.get("state").asText())!=1);
        } else if(id==null) {
            conflict(selection.version(project)!=(Long)row.get("selection_version") ||
                db.queryForObject("select max(id) from panel_history where job_id is null and idea_id is null and project_id=?",Long.class,project)!=event);
            List<Long> selected=new ArrayList<>();
            before.forEach(n->selected.add(n.asLong()));
            selection.set(project,selected,selection.version(project));
        } else {
            conflict(last(id)!=event);
            conflict("move_job".equals(row.get("operation")));
            if(before.isNull()) {
                var current=existing(id);
                after=json.valueToTree(current);
                governance.revoke(id);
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
                if(!job.getPlan().equals(before.get("plan").asText()) || !job.getTitle().equals(before.get("title").asText())) governance.revoke(id);
                job.setTitle(before.get("title").asText());
                job.setPlan(before.get("plan").asText());
                job.setNotes(jobNotes(before));
                job.setStatus(Job.Status.parse(before.get("status").asText()));
                saveJob(job);
                before=json.valueToTree(job);
            }
        }
        log(project,"Panel","undo",id,(Long)row.get("request_id"),after,before);
        if(changedStatus(after,before))emit(project,id,json.createObjectNode().put("type","status")
            .put("operation","undo").put("from",after.get("status").asText()).put("to",before.get("status").asText()));
        selection.bump();
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> board(Long since) {
        long rev=selection.revision();
        if(since!=null&&since==rev)return null;
        long project=selection.active();
        var pending=db.queryForList("select id,actor,operation,args,created_at as \"createdAt\" from panel_requests where state='pending' and project_id=? order by id",project);
        pending.forEach(p->p.put("args",parse(p.get("args"))));
        var result=new LinkedHashMap<String,Object>();
        result.put("governance",governance.settings(project));
        result.put("permissionRevision",permissionRevision(project));
        result.put("archivedIdeas",ideas(project,"archived"));
        result.put("deletedIdeas",ideas(project,"deleted"));
        result.putAll(Map.of("revision",rev,"version",selection.version(project),"jobs",jobs.findByProjectIdOrderByIdDesc(project),"pending",pending,
            "projectId",project,"projects",projects(),"ideas",ideas(project),
            "aiActions",permissions(project),"actionOptions",ACTIONS,
            "archived",jobs.findByProjectIdAndArchivedTrueOrderByIdDesc(project)));
        return result;
    }

    @Transactional(readOnly=true)
    public List<Map<String,Object>> history(Long before,Long requested) {
        long project=selection.active();
        conflict(requested!=null && requested!=project);
        var rows=db.queryForList("""
            select h.id, h.actor, h.operation, h.job_id as "jobId", h.request_id as "requestId",
                h.created_at as "createdAt", h.before_data as "before", h.after_data as "after",
                h.operation not in ('undo','move_job','return_to_progress','reopen_blocked','archive_job','restore_job') and not exists(select 1 from panel_history x
                    where x.job_id is not distinct from h.job_id and x.idea_id is not distinct from h.idea_id
                    and x.project_id=h.project_id and x.id>h.id)
                and (h.idea_id is not null or h.job_id is not null or h.selection_version=(select selection_version from panel_projects where id=h.project_id)) as "canUndo"
            from panel_history h where project_id=? and id<? order by id desc limit 30
            """,project,before==null?Long.MAX_VALUE:before);
        rows.forEach(r->{r.put("before",parse(r.get("before")));r.put("after",parse(r.get("after")));});
        return rows;
    }
}
