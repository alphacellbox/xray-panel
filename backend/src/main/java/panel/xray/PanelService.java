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
    // Only for reading installations that kept earlier requests and audit records.
    private static final String LEGACY_SELECTION="clear_selection";
    private static final List<String> ACTIONS=List.of("create_job","edit_job","update_job_status","delete_job",
        "add_job_note","add_blocker","add_workaround","update_workaround","resolve_blocker",
        "add_idea","archive_idea","restore_idea","delete_idea","create_project","add_gap","set_job_progress",JobActivity.REPORT);
    @org.springframework.beans.factory.annotation.Autowired GapService gaps;
    @org.springframework.beans.factory.annotation.Autowired JobActivity activity;
    public boolean gapsEnabled(){return gaps.enabled;}
    public List<JsonNode> listGaps(long project,JsonNode a){return gaps.list(boardState.resolve(project),a);}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Object listJobs(long project,JsonNode args){
        boardState.resolve(project);
        require(!args.has("compact") || args.get("compact").isBoolean(),"Expected compact boolean");
        Job.Status status=args.hasNonNull("status")?Job.Status.parse(args.get("status").asText()):null;
        Long before=args.has("before")?number(args,"before"):null;
        Long limit=args.has("limit")?number(args,"limit"):null;
        require(limit==null || limit<=500,"Expected limit between 1 and 500");
        if(args.path("compact").asBoolean())return compactJobs(project,status,before,limit);
        var all=jobs.findByProjectIdOrderByIdDesc(project).stream()
            .filter(j->(status==null || j.getStatus()==status) && (before==null || j.getId()<before))
            .limit(limit==null?Long.MAX_VALUE:limit).toList();
        return withProgress(project,all);
    }
    // Keep plans, activity and progress history out of the compact query. A workaround
    // may cover an open blocker; only a resolution removes it from this count.
    private List<ObjectNode> compactJobs(long project,Job.Status status,Long before,Long limit){
        String stored=status==null?null:status.name();
        return db.query("""
            select j.id,j.title,j.status,j.updated_at,j.notes,
                   (p.data::jsonb->>'percent')::integer as percent,(p.data::jsonb->>'estimate')::integer as estimate
            from jobs j left join panel_progress p on ? and p.project_id=j.project_id and p.job_id=j.id
            where j.project_id=? and not j.archived and (?::text is null or j.status=?)
              and (?::bigint is null or j.id<?) order by j.id desc limit ?
            """,(rs,i)->{
                var row=json.createObjectNode().put("id",rs.getLong("id")).put("title",rs.getString("title"))
                    .put("status",Job.Status.parse(rs.getString("status")).apiName())
                    .put("updatedAt",rs.getTimestamp("updated_at").toInstant().toString());
                if(gaps.enabled)row.putObject("progress").put("percent",rs.getObject("percent",Integer.class))
                    .put("estimate",rs.getObject("estimate",Integer.class));
                else row.putNull("progress");
                int open=0;
                for(var note:normalizeNotes(parse(rs.getString("notes"))))if(openBlocker(note))open++;
                return row.put("openBlockers",open);
            },gaps.enabled,project,stored,stored,before,before,limit);
    }
    private static boolean openBlocker(JsonNode note){
        return "blocker".equals(note.path("kind").asText()) && !note.hasNonNull("resolvedAt");
    }
    private Object withProgress(long project,List<Job> all){
        var states=gaps.enabled?gaps.states(project):Map.<Long,ObjectNode>of();
        var summaries=activity.summaries(project,null);
        ArrayNode result=json.valueToTree(all);
        for(var row:result){
            ((ObjectNode)row).set("activity",summaries.get(row.path("id").longValue()));
            if(!gaps.enabled)continue;
            var state=states.get(row.get("id").longValue());
            if(state==null)state=json.createObjectNode().putNull("estimate").put("open",0);
            ((ObjectNode)row).set("progress",state);
        }
        return result;
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public ObjectNode activity(long project,long id,Long before,boolean dashboard){
        if(dashboard)boardState.requireOpen(project);
        else boardState.resolve(project);
        Job job=existing(id);
        require(job.getProjectId()==project,"Job does not belong to this project");
        require(before==null || before>0,"Invalid activity cursor");
        var current=activity.summaries(project,id).get(id);
        var out=json.createObjectNode().put("projectId",project).put("jobId",id).put("status",job.getStatus().apiName())
            .put("archived",job.isArchived()).put("revision",current.path("revision").asLong()).put("planRevision",current.path("planRevision").asLong());
        out.set("current",current);
        if(before==null){
            out.put("title",job.getTitle()).put("plan",job.getPlan());
            out.set("plans",activity.plans(project,job));
            var blockers=out.putArray("blockers");
            for(var n:parse(job.getNotes()))if(openBlocker(n))
                blockers.addObject().put("id",n.path("id").asText()).put("text",JobActivity.brief(n.path("text").asText(),180));
            if(gaps.enabled){
                var open=out.putArray("gaps");
                for(var g:gaps.state(project,id).path("gaps"))if("open".equals(g.path("decision").asText()))
                    open.addObject().put("id",g.path("id").asLong()).put("importance",g.path("importance").asText())
                        .put("text",JobActivity.brief(g.path("text").asText(),180));
            }
        }
        var events=activity.events(project,id,before);
        if(events.size()>30)out.put("before",events.get(29).path("revision").asLong());
        out.set("events",json.valueToTree(events.stream().limit(30).toList()));
        return out;
    }
    private static final Map<String,String> IDEA_TARGETS=Map.of(
        "archive_idea","archived","restore_idea","active","delete_idea","deleted");

    long permissionRevision(long project) {
        return db.queryForObject("select permission_revision from panel_projects where id=?",Long.class,project);
    }

    private List<String> actionOptions(){
        return gaps.enabled?ACTIONS:ACTIONS.stream().filter(a->!Set.of("add_gap","set_job_progress").contains(a)).toList();
    }
    private List<String> permissions(long project) {
        var stored=parse(db.queryForObject("select ai_actions from panel_projects where id=?",String.class,project));
        List<String> allowed=new ArrayList<>();
        var options=actionOptions();
        for(var entry:stored)if(options.contains(entry.asText()))allowed.add(entry.asText());
        return allowed;
    }

    @Transactional
    public void permissions(long project,long revision,List<String> actions) {
        permissions(project,revision,actions,null);
    }
    private boolean autoMode(long project) {
        return db.queryForObject("select auto_mode from panel_projects where id=?",Boolean.class,project);
    }

    private static boolean keepsExecution(boolean auto,boolean authorized,String currentPlan,JsonNode edit) {
        return auto && authorized && edit.hasNonNull("plan") && !edit.get("plan").asText().equals(currentPlan);
    }

    // Called under the board lock. A plan edit can retain a grant, never issue one.
    private void applyEditPolicy(long project,Job job,JsonNode edit) {
        if(!keepsExecution(autoMode(project),governance.active(project,job.getId()),job.getPlan(),edit))
            governance.revoke(job.getId());
    }
    @Transactional
    public void permissions(long project,long revision,List<String> actions,Boolean auto) {
        boardState.lock();
        boardState.requireOpen(project);
        conflict(revision!=permissionRevision(project));
        var options=actionOptions();
        require(actions!=null && actions.stream().allMatch(a->a!=null && options.contains(a)),"Invalid actions");
        var allowed=options.stream().filter(actions::contains).toList();
        boolean previous=autoMode(project), enabled=auto==null?previous:auto;
        if(permissions(project).equals(allowed) && enabled==previous)return;
        db.update("update panel_projects set ai_actions=?,auto_mode=?,permission_revision=permission_revision+1 where id=?",json.valueToTree(allowed).toString(),enabled,project);
        emit(project,null,json.createObjectNode().put("type","permissions").put("autoMode",enabled).set("actions",json.valueToTree(allowed)));
        boardState.alert(project,null,null,"permissions",null);
        boardState.bump();
    }
    @org.springframework.beans.factory.annotation.Autowired private Governance governance;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final JobRepository jobs;
    private final BoardState boardState;

    public PanelService(JdbcTemplate db,ObjectMapper json,JobRepository jobs,BoardState boardState) {
        this.db=db; this.json=json; this.jobs=jobs; this.boardState=boardState;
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
        if(job.getStatus()!=Job.Status.running)
            governance.revoke(job.getId());
    }

    @Transactional
    public void repairBlockedJobs() {
        boardState.lock();
        // Upgrades keep old audit rows intact. Older schemas required a value even for unrelated edits.
        if(db.queryForObject("""
                select exists(select 1 from information_schema.columns where table_schema=current_schema()
                and table_name='panel_history' and column_name='selection_version' and column_default is null)
                """,Boolean.class))
            db.execute("alter table panel_history alter column selection_version set default 0");
        // One-time upgrade. Preserve only currently authorized work, never chat identifiers.
        if(Boolean.TRUE.equals(db.queryForObject(
                "select to_regclass(current_schema() || '.panel_bindings') is not null",Boolean.class))) {
            db.update("""
                insert into panel_execution(project_id,job_id)
                select distinct j.project_id,j.id from jobs j join panel_bindings b
                on j.id=b.job_id and j.project_id=b.project_id
                where j.status='running' and not j.archived on conflict do nothing
                """);
            db.execute("alter table panel_bindings rename to legacy_chat_history");
        }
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
        if(changed) boardState.bump();
    }

    private long last(long id) {
        return db.queryForObject("select coalesce(max(id),0) from panel_history where job_id=?",Long.class,id);
    }
    private Job existing(long id) {
        return jobs.findById(id).orElseThrow(()->new IllegalArgumentException("Unknown job"));
    }

    public List<Map<String,Object>> projects() {
        return projects(boardState.active());
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> projectChoices() {
        return Map.of("projects",projects(0),"folders",folders());
    }

    private List<Map<String,Object>> projects(long viewing) {
        return db.queryForList("""
            select id,name,id=? as viewing
            from panel_projects where deleted_at is null order by lower(name),id
            """,viewing);
    }

    private String name(String raw) {
        return name(raw,0);
    }

    private String name(String raw,long except) {
        String value=raw==null?"":raw.strip();
        require(!value.isBlank() && value.length()<=120 && value.chars().noneMatch(Character::isISOControl),
            "Enter a project name of 1 to 120 characters");
        require(!db.queryForObject("select exists(select 1 from panel_projects where lower(name)=lower(?) and id<>?)",Boolean.class,value,except),
            "This project already exists. Check Deleted projects too.");
        return value;
    }

    private long createProject(String raw) {
        return db.queryForObject("insert into panel_projects(name) values(?) returning id",Long.class,name(raw));
    }

    @Transactional
    public long switchTo(Long from,Long id,String title) {
        boardState.lock();
        boardState.requireOpen(from);
        require((id==null)!=(title==null),"Choose or create one project");
        // Only legacy clients POST a selection. New tabs navigate with a scoped GET.
        if(id!=null)conflict(from!=boardState.active());
        long target=id==null?createProject(title):boardState.resolve(id);
        if(id==null)boardState.alert(target,null,null,"create_project",null);
        db.update("update panel_state set active_project=?,revision=revision+1 where id=1",target);
        return target;
    }

    // Bind the owner's gesture to the snapshot shown when the controls opened, including revision zero.
    private long lockBoard(JsonNode input) {
        boardState.lock();
        long project=number(input,"projectId");
        JsonNode revision=input.path("revision");
        require(revision.isIntegralNumber() && revision.canConvertToLong(),"Missing board revision");
        conflict(boardState.revision()!=revision.longValue());
        return boardState.requireOpen(project);
    }

    // Read live cards only when Overview is open. The board poll invalidates this
    // snapshot for changes in any project, including moves, undo and completion.
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> overview() {
        var selected=db.queryForList("""
            select p.id from panel_projects p join panel_overview_projects s on p.id=s.project_id
            where p.deleted_at is null order by p.id
            """,Long.class);
        // Preserve update order, but fetch the same Job entities and activity summaries as
        // the regular board in batches. Never fetch a board per project or per card.
        var cards=new LinkedHashMap<Long,ObjectNode>();
        db.query("""
            select j.id,p.name,p.auto_mode,o.visible is true as sent,g.data
            from jobs j join panel_projects p on p.id=j.project_id
            left join panel_overview_projects s on s.project_id=p.id
            left join panel_overview_jobs o on o.job_id=j.id
            left join panel_progress g on ? and g.project_id=j.project_id and g.job_id=j.id
            where p.deleted_at is null and coalesce(o.visible,
                s.project_id is not null and not j.archived and j.status in ('running','done'))
            order by j.updated_at desc,j.id desc
            """,rs->{
                var row=json.createObjectNode().put("projectName",rs.getString("name"))
                    .put("autoMode",rs.getBoolean("auto_mode")).put("sent",rs.getBoolean("sent"));
                if(gaps.enabled){
                    var data=rs.getString("data");
                    row.set("progress",data==null?json.createObjectNode():parse(data));
                }
                cards.put(rs.getLong("id"),row);
            },gaps.enabled);
        if(!cards.isEmpty()){
            var summaries=activity.summariesForJobs(cards.keySet());
            for(var job:jobs.findAllById(cards.keySet())){
                var row=cards.get(job.getId());
                row.setAll(json.<ObjectNode>valueToTree(job));
                row.set("activity",summaries.get(job.getId()));
            }
        }
        return Map.of("revision",boardState.revision(),"projectIds",selected,"jobs",cards.values());
    }

    // Visibility changes never enter a job's edit, status, history or approval path.
    @Transactional
    public void manageOverview(JsonNode input) {
        long viewer=lockBoard(input);
        String action=text(input,"action");
        if(action.equals("project")) {
            long target=boardState.requireOpen(number(input,"targetProjectId"));
            require(input.path("selected").isBoolean(),"Choose whether to include this project");
            if(input.get("selected").booleanValue())
                db.update("insert into panel_overview_projects(project_id) values(?) on conflict do nothing",target);
            else db.update("delete from panel_overview_projects where project_id=?",target);
        } else {
            boolean send=action.equals("send");
            require(send || action.equals("remove"),"Unknown Overview action");
            long id=number(input,"id");
            long source=send?viewer:boardState.requireOpen(number(input,"sourceProjectId"));
            conflict(existing(id).getProjectId()!=source);
            db.update("""
                insert into panel_overview_jobs(job_id,visible) values(?,?)
                on conflict(job_id) do update set visible=excluded.visible
                """,id,send);
        }
        boardState.bump();
    }

    @Transactional
    public long manageProject(JsonNode input) {
        long project=lockBoard(input);
        long destination=project;
        String action=text(input,"action");
        long target=number(input,"targetProjectId");
        require(input.path("confirmName").isTextual(),"Confirm the project name");
        String confirmed=input.get("confirmName").asText();
        if(!action.equals("restore"))conflict(target!=project);
        switch(action) {
            case "rename" -> {
                String next=name(text(input,"name"),project);
                conflict(db.update("update panel_projects set name=? where id=? and name=? and deleted_at is null",
                    next,project,confirmed)!=1);
            }
            case "delete" -> {
                var alternatives=db.queryForList("select id from panel_projects where id<>? and deleted_at is null order by lower(name),id limit 1",Long.class,project);
                require(!alternatives.isEmpty(),"Keep at least one project");
                conflict(db.update("""
                    update panel_projects set deleted_at=now(),
                        permission_revision=permission_revision+1 where id=? and name=? and deleted_at is null
                    """,project,confirmed)!=1);
                // Recovery restores the data, never a pending decision or an execution grant.
                for(long id:db.queryForList("select job_id from panel_execution where project_id=?",Long.class,project))
                    activity.state(project,id,"Panel",null,"revoke","Project removed","Review approval after restoring");
                db.update("delete from panel_execution where project_id=?",project);
                db.update("update panel_requests set state='rejected',resolved_at=now() where project_id=? and state='pending'",project);
                destination=alternatives.getFirst();
                db.update("update panel_state set active_project=? where id=1 and active_project=?",destination,project);
            }
            case "restore" -> {
                conflict(db.update("update panel_projects set deleted_at=null where id=? and name=? and deleted_at is not null",
                    target,confirmed)!=1);
                db.update("update panel_state set active_project=? where id=1",target);
                destination=target;
            }
            default -> throw new IllegalArgumentException("Unknown project action");
        }
        boardState.alert(target,null,null,action+"_project",null);
        boardState.bump();
        return destination;
    }

    // Keep the existing flat project list (including MCP) independent of dashboard grouping.
    private List<Map<String,Object>> folders() {
        return db.query("""
            select f.id,f.name,array(select p.id from panel_projects p where p.folder_id=f.id order by p.id) as members
            from panel_project_folders f order by lower(f.name),f.id
            """,(rs,row)->Map.of("id",rs.getLong("id"),"name",rs.getString("name"),
                "projectIds",rs.getArray("members").getArray()));
    }

    @Transactional
    public void manageFolder(JsonNode input) {
        lockBoard(input);
        String action=text(input,"action");
        boolean create=action.equals("create");
        require(create || action.equals("update") || action.equals("remove"),"Unknown folder action");
        long folder=0;
        if(create) {
            require(!input.has("folderId") && !input.has("confirmName"),"Unexpected folder target");
        } else {
            folder=number(input,"folderId");
            conflict(!db.queryForObject("select exists(select 1 from panel_project_folders where id=? and name=?)",
                Boolean.class,folder,text(input,"confirmName")));
        }
        if(action.equals("remove")) {
            // The FK also ungroups deleted projects, so a later restore remains safe.
            db.update("delete from panel_project_folders where id=?",folder);
        } else {
            String name=text(input,"name").strip();
            require(name.length()<=120 && name.chars().noneMatch(Character::isISOControl),"Invalid folder name");
            require(!db.queryForObject("select exists(select 1 from panel_project_folders where lower(name)=lower(?) and id<>?)",
                Boolean.class,name,folder),"This folder already exists");
            require(input.path("projectIds").isArray(),"Choose the folder's projects");
            var members=new HashSet<Long>();
            for(JsonNode id:input.get("projectIds")) {
                require(id.isIntegralNumber() && id.canConvertToLong() && id.longValue()>0 && members.add(id.longValue()),
                    "Invalid or duplicate project ID");
            }
            if(create) {
                folder=db.queryForObject("insert into panel_project_folders(name) values(?) returning id",Long.class,name);
            } else {
                db.update("update panel_project_folders set name=? where id=?",name,folder);
            }
            // Replace only the active membership of this folder. Hidden projects retain their parent.
            Long[] ids=members.toArray(Long[]::new);
            db.update("update panel_projects set folder_id=null where folder_id=? and deleted_at is null and not (id=any(?))",folder,ids);
            conflict(db.update("update panel_projects set folder_id=? where deleted_at is null and id=any(?)",folder,ids)!=ids.length);
        }
        boardState.bump();
    }

    @Transactional
    public void addIdea(Long project,String value) {
        boardState.lock();
        boardState.requireOpen(project);
        insertIdea(project,value,null);
    }

    private void insertIdea(long project,String value,Long request) {
        require(value!=null&&!value.isBlank()&&value.strip().length()<=500,"Enter an idea up to 500 characters");
        if(db.update("insert into panel_ideas(project_id,text) values(?,?) on conflict do nothing",project,value.strip())>0){
            boardState.alert(project,null,request,"add_idea",null);
            boardState.bump();
        }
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
            """,boardState.resolve(requested),state);
    }

    private long ideaVersion(long id) {
        return db.queryForObject("select coalesce(max(id),0) from panel_history where idea_id=?",Long.class,id);
    }

    @Transactional
    public void ownerIdea(long project,long id,long revision,String op,JsonNode fields) {
        boardState.lock();
        boardState.requireOpen(project);
        conflict(revision!=boardState.revision());
        if(op.equals("purge_idea")) {
            require(fields.path("confirmText").isTextual(),"Confirm the idea text");
            conflict(db.update("delete from panel_ideas where project_id=? and id=? and state='deleted' and text=?",
                project,id,fields.get("confirmText").asText())!=1);
            db.update("delete from panel_history where project_id=? and idea_id=?",project,id);
            boardState.alert(project,null,null,"purge_idea","Idea #"+id);
            db.update("""
                delete from panel_requests where project_id=? and
                (args::jsonb->>'ideaId'=? or (operation='add_idea' and lower(args::jsonb->>'text')=lower(?) and state='approved'))
                """,project,String.valueOf(id),fields.get("confirmText").asText());
            boardState.bump();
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
        boardState.lock();
        boardState.requireOpen(project);
        ObjectNode args=json.createObjectNode().put("projectId",project).put("status","backlog")
            .put("title",text(input,"title")).put("plan",text(input,"plan"));
        var request=queue("create_job",args,"Panel");
        applyDecision((Long)request.get("requestId"),true,"owner");
    }

    @Transactional
    public void gapAction(JsonNode input){
        boardState.lock();
        long project=number(input,"projectId");
        boardState.requireOpen(project);
        conflict(!gaps.enabled || boardState.revision()!=number(input,"revision"));
        String op=text(input,"action");
        if(op.equals("weights"))gaps.configure(project,input);
        else {
            long id=number(input,"id");
            require(op.equals("import") || op.equals("decide_gap"),"Invalid action");
            if(op.equals("import"))op="import_gap";
            var target=gapTarget(project,id,op,input);
            var superseded=pendingGap(project,id,op,target);
            applyGap(project,id,target,input,"Owner",null,"owner");
            // A direct owner action settles this target only. No stale proposal can later win.
            for(long request:superseded)applyDecision(request,false,"review");
        }
        boardState.bump();
    }

    private ObjectNode gapTarget(long project,long id,String op,JsonNode a){
        JsonNode notes=null;
        if(op.equals("import_gap")){
            var job=existing(id);
            conflict(job.getProjectId()!=project);
            notes=parse(job.getNotes());
        }
        return gaps.target(project,id,op,a,notes);
    }

    private List<Long> pendingGap(long project,long id,String op,JsonNode target){
        String key=op.equals("import_gap")?"sourceNote":"gapId";
        return db.queryForList("""
            select id from panel_requests where project_id=? and job_id=? and operation=? and state='pending'
                and args::jsonb ->> cast(? as text) = ?
            """,Long.class,project,id,op,key,target.path(key).asText());
    }

    // Owner and MCP decisions use the same transaction, including creation of any linked job.
    private ObjectNode applyGap(long project,long job,ObjectNode target,JsonNode a,String actor,Long request,String source){
        var result=json.createObjectNode();
        boolean importing=target.has("sourceNote");
        if(request!=null){
            var review=target.putObject(importing?"importReview":"decisionReview");
            review.put("requestId",request).put("mode",source).put("model",a.path("model").asText()).put("client",actor);
            if(importing)review.put("reason",a.path("reason").asText()).put("evidence",a.path("evidence").asText());
        }
        if(importing){
            String ref=target.path("sourceNote").asText();
            target.put("reason","other").put("evidence","Job #"+job+" note #"+ref);
            long gap=gaps.record(project,job,"import_gap",target,actor,request);
            return result.put("gapId",gap).put("sourceNote",ref);
        }
        long gap=number(target,"gapId");
        String decision=target.path("decision").asText();
        target.put("reason",GapService.field(a,"reason"));
        if(request!=null || decision.equals("resolved"))target.put("evidence",GapService.field(a,"evidence"));
        Long linked=null;
        if(decision.equals("moved")){
            String title="Gap #"+gap+" from job #"+job+": "+target.path("text").asText();
            String plan=target.path("text").asText()+"\nEvidence: "+target.path("gapEvidence").asText()+"\n"+target.path("reason").asText();
            if(target.has("evidence"))plan+="\nDecision evidence: "+target.path("evidence").asText();
            var args=json.createObjectNode().put("projectId",project).put("title",JobActivity.brief(title,200))
                .put("plan",plan).put("status","planned");
            long create=(Long)queue("create_job",args,request==null?"Panel":actor).get("requestId");
            linked=(Long)applyDecision(create,true,"linked").get("jobId");
            result.put("linkedJobId",linked);
        }
        gaps.decide(project,job,target,linked,actor,request);
        return result.put("gapId",gap).put("decision",decision);
    }

    // Only the owner action below can transfer a job. Never enqueue a move or replay a start.
    private void moveJob(long project,long id,long target) {
        require(target!=project,"Choose another project");
        boardState.resolve(target);
        Job job=existing(id);
        conflict(job.getProjectId()!=project);
        governance.revoke(id);
        db.update("""
            update panel_requests set state='rejected',resolved_at=now()
            where state='pending' and project_id=? and job_id=?
            """,project,id);
        job.moveTo(target);
        jobs.saveAndFlush(job);
        gaps.move(project,target,id);
        boardState.bump();

        // Both histories need a non-undoable boundary. Keep earlier snapshots in their own project.
        var before=moveSummary(job,project);
        var after=moveSummary(job,target);
        log(project,"Panel","move_job",id,null,before,after);
        // Capture the incoming plan even if this job returns after edits elsewhere.
        // Neither the other project's revision trail nor its reports follow the card.
        log(target,"Panel","move_job",id,null,before,after.deepCopy().put("plan",job.getPlan()));
    }

    private ObjectNode moveSummary(Job job,long project) {
        return json.createObjectNode().put("projectId",project)
            .put("projectName",db.queryForObject("select name from panel_projects where id=?",String.class,project))
            .put("title",job.getTitle()).put("status",job.getStatus().apiName()).put("archived",job.isArchived());
    }

    // Owner gestures use the same validated mutation, snapshots and undo path as approvals.
    @Transactional
    public void ownerAction(long project,long id,long revision,String op,JsonNode fields) {
        boardState.lock();
        boardState.requireOpen(project);
        conflict(revision!=boardState.revision() || existing(id).getProjectId()!=project);
        if(op.equals("move_job")) {
            moveJob(project,id,number(fields,"targetProjectId"));
            return;
        }
        if(Set.of("archive_job","restore_job","purge_job").contains(op)) {
            Job job=existing(id);
            conflict(job.getProjectId()!=project);
            governance.revoke(id);
            if(op.equals("purge_job")) {
                require(job.getTitle().equals(fields.path("confirmTitle").asText()),"Confirm the job title");
                db.update("delete from panel_events where job_id=?",id);
                db.update("delete from panel_job_activity where job_id=?",id);
                db.update("delete from panel_history where job_id=?",id);
                db.update("delete from panel_requests where job_id=?",id);
                db.update("delete from panel_overview_jobs where job_id=?",id);
                jobs.delete(job);
                jobs.flush();
                boardState.alert(project,id,null,"purge_job",null);
            } else {
                boolean archive=op.equals("archive_job");
                conflict(job.isArchived()==archive);
                var before=json.valueToTree(job);
                if(archive)db.update("update panel_requests set state='rejected',resolved_at=now() where job_id=? and state='pending'",id);
                job.archive(archive);
                if(archive) jobs.saveAndFlush(job); else saveJob(job);
                log(project,"Panel",op,id,null,before,json.valueToTree(job));
            }
            boardState.bump();
            return;
        }
        require(Set.of("update_job_status","resolve_blocker","update_workaround","edit_job").contains(op),"Unknown action");
        ObjectNode args=json.createObjectNode().put("projectId",project).put("id",id);
        if(op.equals("edit_job")){
            conflict(JobActivity.version(fields,"planRevision")!=activity.planRevision(project,id));
            args.put("plan",text(fields,"plan"));
            require(!args.path("plan").asText().equals(existing(id).getPlan()),"The plan is unchanged");
        }
        for(String key:List.of("status","blockerId","resolution","workaroundId","outcome"))
            if(fields.has(key))args.set(key,fields.get(key));
        // A manual drop reports the current set under the same lock as the board revision check.
        if(gaps.enabled && "done".equals(args.path("status").asText())){
            var ids=args.putArray("gaps");
            for(var gap:gaps.state(project,id).path("gaps"))
                if("open".equals(gap.path("decision").asText()))ids.add(gap.get("id"));
        }
        var request=queue(op,args,"Panel");
        applyDecision((Long)request.get("requestId"),true,"owner");
    }

    @Transactional
    public Map<String,Object> propose(String op,JsonNode args,String actor) {
        if(op.equals(JobActivity.REPORT)){
            boardState.lock();
            long project=boardState.resolve(number(args,"projectId")),job=number(args,"id");
            require(existing(job).getProjectId()==project,"Job does not belong to this project");
            var report=activity.validate(args,actor);
            Long prior=activity.receipt(project,job,report);
            if(prior!=null){
                var result=new LinkedHashMap<>(request(prior));
                result.put("requestId",prior);
                result.put("status",result.get("state"));
                return result;
            }
            require(governance.active(project,job),"Activity requires current execution approval and an Inprogress job");
            require(report.path("revision").asLong()==activity.revision(project,job),"Outdated activity. Read get_job_activity before reporting again.");
            if(report.path("kind").asText().startsWith("tool")){
                require(permissions(project).contains(op),"Automatic tool check-ins are disabled");
                require(!db.queryForObject("select exists(select 1 from panel_requests where project_id=? and job_id=? and operation=? and state='pending')",
                    Boolean.class,project,job,op),"A step report is already awaiting review");
            }
            // The execution grant covers public updates. Only tool categories need the extra opt-in above.
            // Keep the receipt and activity write in this transaction, without a pending alert.
            return approveAutomatically((Long)queue(op,args,actor).get("requestId"));
        }
        var proposal=queue(op,args,actor);
        // MCP completion is checked before queueing commits, and again at approval.
        if("done".equals(args.path("status").asText())) checkReport((Long)proposal.get("projectId"),args);
        long project=(Long)proposal.get("projectId");
        boolean start=startsWork(op,args);
        String permission=op;
        if(op.equals("add_job_note") && Set.of("blocker","workaround").contains(args.path("kind").asText().strip()))
            permission="add_"+args.path("kind").asText().strip();
        long id=(Long)proposal.get("requestId");
        // Older clients can still propose edits, but a blind overwrite always needs review.
        boolean blindEdit=op.equals("edit_job") && !args.has("planRevision");
        boolean automatic=GapService.AUTO_ACTIONS.contains(op) ? autoMode(project)
            : start ? args.has("projectId") && eligibleStart(project,op,args)
            : !blindEdit && permissions(project).contains(permission);
        if(!automatic){
            boardState.alert(project,null,id,"pending",op);
            return proposal;
        }
        return approveAutomatically(id);
    }

    private Map<String,Object> approveAutomatically(long id) {
        applyDecision(id,true,"automatic");
        var result=new LinkedHashMap<>(request(id));
        result.put("requestId",id);
        result.put("status","approved");
        return result;
    }

    private boolean startsWork(String op,JsonNode args) {
        return (op.equals("create_job") || op.equals("update_job_status"))
            && Set.of("running","inprogress").contains(args.path("status").asText());
    }
    private boolean eligibleStart(long project,String op,JsonNode args) {
        if(!autoMode(project))return false;
        if(op.equals("create_job"))return true;
        if(!op.equals("update_job_status"))return false;
        Job job=existing(number(args,"id"));
        return job.getProjectId()==project && !job.isArchived() && job.getStatus()==Job.Status.planned
            && job.getUncoveredBlockerIds().isEmpty() && !db.queryForObject(
                "select exists(select 1 from panel_history where job_id=? and after_data::jsonb->>'status' in ('running','inprogress','paused','blocked','done'))",
                Boolean.class,job.getId());
    }

    private void checkReport(long project, JsonNode args) {
        var rules=governance.effective(project);
        for(String field:List.of("verify","discoveries"))
            if(rules.path(field).asBoolean() && (!args.path(field).isTextual() || args.path(field).asText().isBlank()))
                throw new IllegalArgumentException("Done requires "+field+" in the completion report.");
    }

    private Map<String,Object> queue(String op,JsonNode args,String actor) {
        boardState.lock();
        long project=boardState.resolve(args.has("projectId")?number(args,"projectId"):null);
        ObjectNode a=json.createObjectNode();
        Long id=null;
        if(!IDEA_TARGETS.containsKey(op) && !Set.of("create_job","create_project","add_idea").contains(op)) {
            id=number(args,"id");
            require(existing(id).getProjectId()==project,"Job does not belong to this project");
            // Like Open gaps on the dashboard, these operations only change the gap record.
            require(!existing(id).isArchived() || GapService.AUTO_ACTIONS.contains(op),"Restore this job before changing it");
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
                if(op.equals("edit_job")){
                    long current=activity.planRevision(project,id);
                    if(args.has("planRevision"))require(JobActivity.version(args,"planRevision")==current,"Plan changed. Read the current job before editing.");
                    a.put("planRevision",current);
                }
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
                // Legacy "idea" notes are migrated to project-wide ideas by IdeaMigration.
                require(Set.of("discovery","blocker","workaround","task_idea").contains(kind),"Invalid note kind");
                a.put("kind",kind).put("text",text(args,"text"));
                if(kind.equals("workaround")) {
                    String ref=text(args,"blockerId");
                    var blocker=findNote(existing(id),"blocker",ref);
                    require(!blocker.has("resolvedAt"),"Blocker already resolved");
                    a.put("blockerId",ref).put("outcome",outcome(args));
                }
            }
            case "decide_gap","import_gap" -> {
                gaps.validateRequest(op,args,actor,a);
                var target=gapTarget(project,id,op,args);
                var pending=pendingGap(project,id,op,target);
                if(!pending.isEmpty())throw new IllegalArgumentException("Already awaiting review. Check get_request #"+pending.getFirst());
                a.setAll(target);
            }
            case "add_gap","set_job_progress" -> {
                gaps.validate(op,args,a);
                if(op.equals("set_job_progress")){
                    long current=activity.revision(project,id);
                    if(args.has("revision"))require(JobActivity.version(args,"revision")==current,"Progress is outdated. Read get_job_activity.");
                    a.put("revision",current);
                }
            }
            case JobActivity.REPORT -> a.setAll(activity.validate(args,actor));
            default -> throw new IllegalArgumentException("Unknown tool");
        }
        if(id!=null && "done".equals(a.path("status").asText())) {
            var missing=existing(id).getUncoveredBlockerIds();
            require(missing.isEmpty(),"Cannot mark Done. Resolve or add a partial or successful workaround for blocker IDs "+missing);
        }
        if(gaps.enabled && ("done".equals(a.path("status").asText()) || a.has("gaps"))){
            gaps.report(project,id,args.path("gaps"));
            a.set("gaps",args.get("gaps"));
        }
        if("done".equals(a.path("status").asText()))
            for(String field:List.of("verify","discoveries"))
                if(args.path(field).isTextual()) a.put(field,args.get(field).asText());
        require(!args.has("session"),"Refresh MCP tools. Specify the project and job only.");
        long base=id==null?0:last(id);
        if(a.has("ideaId"))base=ideaVersion(a.get("ideaId").longValue());
        Long request=db.queryForObject("""
            insert into panel_requests(actor,operation,args,base,job_id,project_id,activity_key) values (?,?,?,?,?,?,?::uuid) returning id
            """,Long.class,actor,op,a.toString(),base,id,project,a.path("eventId").asText(null));
        boardState.bump();
        String projectName=db.queryForObject("select name from panel_projects where id=?",String.class,project);
        return Map.of("projectId",project,"projectName",projectName,"requestId",request,"status","pending","message",
            "Awaiting approval in X-Ray Panel. Nothing changed yet. Do not resubmit. Use get_request to verify.");
    }

    @Transactional(readOnly=true)
    public Map<String,Object> request(long id) {
        var rows=db.queryForList("""
            select r.id,r.state,r.project_id as "projectId",p.name as "projectName",
                   r.created_project_id as "createdProjectId",r.job_id as "jobId",r.operation
            from panel_requests r join panel_projects p on p.id=r.project_id where r.id=?
            """,id);
        require(!rows.isEmpty(),"Unknown request");
        rows.getFirst().replace("operation",LEGACY_SELECTION,"retired");
        Object op=rows.getFirst().get("operation");
        if(("add_gap".equals(op) || GapService.AUTO_ACTIONS.contains(op)) && "approved".equals(rows.getFirst().get("state"))){
            var result=parse(db.queryForObject("select args from panel_requests where id=?",String.class,id)).path("result");
            for(String k:List.of("gapId","linkedJobId","decision","sourceNote"))if(result.has(k))
                rows.getFirst().put(k,result.get(k).isIntegralNumber()?result.get(k).longValue():result.get(k).asText());
        }
        if(JobActivity.REPORT.equals(rows.getFirst().get("operation")) && "approved".equals(rows.getFirst().get("state")))
            rows.getFirst().put("activityRevision",db.queryForObject("select id from panel_job_activity where request_id=?",Long.class,id));
        return rows.getFirst();
    }

    @Transactional
    public Map<String,Object> decide(long request,boolean approve,Long projectId) {
        // Older clients can only decide requests for the board they are viewing.
        boardState.lock();
        long expected=projectId==null?boardState.active():projectId;
        conflict(!Boolean.TRUE.equals(db.queryForObject(
            "select exists(select 1 from panel_requests where id=? and project_id=? and state='pending')",
            Boolean.class,request,expected)));
        return applyDecision(request,approve,"review");
    }

    private Map<String,Object> applyDecision(long request,boolean approve,String source) {
        boardState.lock();
        var rows=db.queryForList("""
            select r.* from panel_requests r join panel_projects p on r.project_id=p.id
            where r.id=? and r.state='pending' and p.deleted_at is null
            """,request);
        conflict(rows.isEmpty());
        var row=rows.getFirst();
        Long id=(Long)row.get("job_id");
        long project=(Long)row.get("project_id");
        String op=(String)row.get("operation");
        var a=parse(row.get("args"));
        ObjectNode event=json.createObjectNode().put("type","decision").put("requestId",request)
            .put("operation",op).put("decision",approve?"approved":"rejected");
        if(source.equals("review"))boardState.alert(project,id,request,approve?"approved":"rejected",op);
        if(approve) {
            if(startsWork(op,a) && source.equals("automatic")) conflict(!eligibleStart(project,op,a));
            if(!source.equals("owner") && "done".equals(a.path("status").asText()))checkReport(project,a);
            conflict(op.equals("move_job") || op.equals(LEGACY_SELECTION)); // Legacy requests can only be declined.
            if(gaps.enabled && "done".equals(a.path("status").asText())){
                gaps.report(project,id,a.path("gaps"));
                if(id!=null)conflict(db.queryForObject("select exists(select 1 from panel_requests where project_id=? and job_id=? and operation in ('add_gap','import_gap') and state='pending')",Boolean.class,project,id));
            }
            long base=(Long)row.get("base");
            if(id!=null) {
                // Apply approved fields to the current job in approval order.
                // A deletion has no field-level scope and still needs a current snapshot.
                if(op.equals("delete_job") || startsWork(op,a)) conflict(base!=last(id));
                Job current=jobs.findById(id).orElseThrow(
                    ()->new ResponseStatusException(HttpStatus.CONFLICT,"Job no longer exists"));
                conflict(current.getProjectId()!=project);
                if(op.equals("update_job_status") && "done".equals(a.path("status").asText()))
                    conflict(activity.planRevision(project,id)>base);
                if(op.equals("edit_job")){
                    long version=activity.planRevision(project,id);
                    conflict(current.isArchived() || (a.has("planRevision")?a.path("planRevision").asLong()!=version:version>base));
                }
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
            if(GapService.AUTO_ACTIONS.contains(op)){
                conflict(!gaps.enabled || (source.equals("automatic") && !autoMode(project)) || activity.planRevision(project,id)>base);
                ObjectNode target;
                try{target=gapTarget(project,id,op,a);}
                catch(IllegalArgumentException stale){throw new ResponseStatusException(HttpStatus.CONFLICT,"Gap or note changed");}
                for(String key:List.of("text","importance","gapEvidence"))conflict(!target.path(key).equals(a.path(key)));
                var result=applyGap(project,id,target,a,row.get("actor").toString(),request,source);
                // Keep the original proposal and append the server-created IDs for get_request,
                // even if the gap later moves to a different project.
                ((ObjectNode)a).set("result",result);
                db.update("update panel_requests set state='approved',resolved_at=now(),args=? where id=?",a.toString(),request);
                if(source.equals("review"))emit(project,id,event);
                boardState.bump();
                return json.convertValue(result.put("jobId",id),new com.fasterxml.jackson.core.type.TypeReference<>(){});
            }
            if(op.equals("add_gap") || op.equals("set_job_progress") || op.equals(JobActivity.REPORT)){
                conflict(existing(id).isArchived());
                String actor=row.get("actor").toString();
                Long gapId=null;
                if(a.has("revision"))conflict(a.path("revision").asLong()!=activity.revision(project,id));
                if(op.equals(JobActivity.REPORT)){
                    conflict(!governance.active(project,id));
                    activity.record(project,id,actor,request,a,((java.sql.Timestamp)row.get("created_at")).toInstant());
                }else{
                    gapId=gaps.record(project,id,op,a,actor,request);
                    if(gapId!=null)((ObjectNode)a).putObject("result").put("gapId",gapId);
                    // Estimates can be revised after a pause or completion. Keep the lifecycle state visible.
                    if(op.equals("set_job_progress") && governance.active(project,id))activity.progress(project,id,actor,request,a);
                }
                if(source.equals("review"))emit(project,id,event);
                db.update("update panel_requests set state='approved',resolved_at=now(),args=? where id=?",a.toString(),request);
                boardState.bump();
                return gapId==null?Map.of("jobId",id):Map.of("jobId",id,"gapId",gapId);
            }
            if(op.equals("add_idea")) {
                insertIdea(project,a.get("text").asText(),request);
                if(source.equals("review"))emit(project,null,event);
                db.update("update panel_requests set state='approved',resolved_at=now() where id=?",request);
                boardState.bump();
                return Map.of("ideaId",db.queryForObject("select id from panel_ideas where project_id=? and lower(text)=lower(?)",
                    Long.class,project,a.get("text").asText()));
            }
            if(op.equals("create_project")) {
                long created=createProject(a.get("name").asText());
                boardState.alert(created,null,request,op,null);
                if(source.equals("review"))emit(project,null,event);
                db.update("update panel_requests set state='approved',created_project_id=?,resolved_at=now() where id=?",created,request);
                boardState.bump();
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
            } else if(op.equals("delete_job")) {
                governance.revoke(id);
                jobs.deleteById(id);
                jobs.flush();
            } else {
                Job job=id==null?new Job(project):existing(id);
                if(op.equals("edit_job")) applyEditPolicy(project,job,a);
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
                    if(op.equals("add_job_note"))boardState.alert(project,id,request,op,note.get("kind").asText());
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
                // @JsonRawValue stays opaque in valueToTree. Activity needs the individual note IDs.
                if(a.has("verify") || a.has("discoveries") || Set.of("add_job_note","add_blocker","add_workaround").contains(op))
                    ((ObjectNode)after).set("notes",parse(job.getNotes()));
            }
            if(startsWork(op,a)) {
                conflict(id==null || existing(id).isArchived() || existing(id).getStatus()!=Job.Status.running);
                governance.approve(project,id);
            }
            log(project,row.get("actor").toString(),op,id,request,before,after);
            if(op.equals("update_workaround") && !changedStatus(before,after)){
                boolean failed="failed".equals(a.path("outcome").asText());
                activity.state(project,id,row.get("actor").toString(),request,failed?"failure":"workaround",
                    failed?"Workaround failed":"Workaround updated","Review the related blocker");
            }
            if(!source.equals("automatic") && changedStatus(before,after)){
                event.put("from",before.get("status").asText()).put("to",after.get("status").asText());
                if(source.equals("owner"))event.put("type","status");
            }
        }
        if(source.equals("review") || event.has("to"))emit(project,id,event);
        db.update("update panel_requests set state=?,resolved_at=now(),job_id=? where id=?",
            approve?"approved":"rejected",id,request);
        boardState.bump();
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
        long project=boardState.resolve(requested);
        if(after==null) {
            long head=db.queryForObject("select coalesce(max(id),0) from panel_events where project_id=?",Long.class,project);
            return Map.of("projectId",project,"cursor",head,"events",List.of());
        }
        var rows=db.queryForList("""
            select id,job_id as "jobId",created_at as "createdAt",payload from panel_events
            where project_id=? and id>? order by id limit 50
            """,project,after);
        for(var row:rows) {
            var payload=parse(row.get("payload"));
            if(payload instanceof ObjectNode event) {
                if(LEGACY_SELECTION.equals(event.path("operation").asText()))event.put("operation","retired");
                if(event.get("actions") instanceof ArrayNode actions)
                    for(int i=actions.size()-1;i>=0;i--)if(LEGACY_SELECTION.equals(actions.get(i).asText()))actions.remove(i);
            }
            row.put("payload",payload);
        }
        return Map.of("projectId",project,"cursor",rows.isEmpty()?after:rows.getLast().get("id"),"events",rows);
    }

    private void log(long project,String actor,String op,Long job,Long request,JsonNode before,JsonNode after) {
        if(job!=null)activity.changed(project,job,actor,request,op,before,after);
        String detail=null;
        if(after!=null && (op.equals("create_job") || op.equals("update_job_status") || changedStatus(before,after)))
            detail=after.path("status").asText(null);
        // One dashboard alert per transfer, from the receiving project. Notes alert separately.
        if(op.equals("move_job")) {
            if(project==after.get("projectId").longValue())boardState.alert(project,job,null,op,null);
        } else if(!op.equals("add_job_note"))boardState.alert(project,job,request,op,detail);
        db.update("""
            insert into panel_history(project_id,actor,operation,job_id,request_id,before_data,after_data,idea_id)
            values (?,?,?,?,?,?,?,?)
            """,project,actor,op,job,request,before==null?null:before.toString(),after==null?null:after.toString(),
            before!=null && before.has("ideaId")?before.get("ideaId").longValue():null);
    }

    @Transactional
    public void undo(long event) {undo(event,null);}

    @Transactional
    public void undo(long event,Long requested) {
        boardState.lock();
        var rows=db.queryForList("select * from panel_history where id=?",event);
        conflict(rows.isEmpty());
        var row=rows.getFirst();
        Long id=(Long)row.get("job_id");
        long project=(Long)row.get("project_id");
        conflict(project!=(requested==null?boardState.active():boardState.requireOpen(requested)));
        var before=parse(row.get("before_data"));
        var after=parse(row.get("after_data"));
        conflict(Set.of("undo","return_to_progress","reopen_blocked","archive_job","restore_job").contains(row.get("operation")));
        if(row.get("idea_id") instanceof Long idea) {
            conflict(ideaVersion(idea)!=event);
            conflict(db.update("update panel_ideas set state=? where project_id=? and id=? and state=?",
                before.get("state").asText(),project,idea,after.get("state").asText())!=1);
        } else {
            conflict(id==null); // Retired board-wide actions cannot be replayed.
            conflict(last(id)!=event);
            conflict("move_job".equals(row.get("operation")));
            if(before.isNull()) {
                var current=existing(id);
                after=json.valueToTree(current);
                governance.revoke(id);
                db.update("delete from panel_overview_jobs where job_id=?",id);
                jobs.delete(current);
                jobs.flush();
            } else if(after.isNull()) {
                db.update("""
                    insert into jobs(project_id,id,title,plan,status,created_at,updated_at,notes)
                    values (?,?,?,?,?,?::timestamptz,now(),?)
                    """,project,id,before.get("title").asText(),before.get("plan").asText(),allowedStatus(Job.Status.parse(before.get("status").asText()),jobNotes(before)).name(),
                    before.get("createdAt").asText(),jobNotes(before));
                before=json.valueToTree(existing(id));
            } else {
                Job job=existing(id);
                after=json.valueToTree(job);
                if(!job.getPlan().equals(before.get("plan").asText()) || !job.getTitle().equals(before.get("title").asText()))
                    applyEditPolicy(project,job,before);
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
        boardState.bump();
    }

    public List<Map<String,Object>> alerts(long after) {
        require(after>=0,"Invalid alert cursor");
        var rows=db.queryForList("""
            select a.id,a.operation,a.detail,a.created_at as "createdAt",a.project_id as "projectId",
                   p.name as "projectName",a.job_id as "jobId",a.request_id as "requestId",j.title
            from panel_alerts a join panel_projects p on p.id=a.project_id
            left join jobs j on j.id=a.job_id and j.project_id=a.project_id
            where a.id>? and a.operation not in ('selection',?) order by a.id limit 100
            """,after,LEGACY_SELECTION);
        rows.forEach(row->row.replace("detail",LEGACY_SELECTION,"retired"));
        return rows;
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> board(Long since) {return board(since,null);}

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> board(Long since,Long requested) {
        long project=requested==null?boardState.active():boardState.requireOpen(requested);
        long rev=boardState.revision();
        if(since!=null&&since==rev)return null;
        // The inbox is global. Read the current values from the request's own project,
        // without changing its original arguments or the approval checks.
        var pending=db.queryForList("""
            select r.id,r.actor,r.operation,r.args,r.created_at as "createdAt",
                   r.project_id as "projectId",p.name as "projectName",j.title as "currentTitle",
                   j.status as "currentStatus",p.auto_mode as "autoMode",
                   e.job_id is not null and j.status='running' and not j.archived as "authorized",
                   case when r.operation='edit_job' and r.args::jsonb->'plan' is not null then j.plan end as "currentPlan",
                   case when r.operation in ('update_job_status','update_workaround','resolve_blocker') then j.notes end as "jobNotes",
                   (g.data::jsonb->>'percent')::integer as "currentPercent"
            from panel_requests r join panel_projects p on p.id=r.project_id
            left join jobs j on j.id=r.job_id and j.project_id=r.project_id
            left join panel_execution e on e.job_id=j.id and e.project_id=r.project_id
            left join panel_progress g on g.job_id=j.id and g.project_id=r.project_id and r.operation='set_job_progress'
            where r.state='pending' and p.deleted_at is null order by r.id
            """);
        pending.forEach(p->{
            boolean auto=Boolean.TRUE.equals(p.remove("autoMode"));
            if(LEGACY_SELECTION.equals(p.get("operation"))) {
                p.put("operation","retired");
                p.put("args",json.createObjectNode());
                p.remove("jobNotes");
                return;
            }
            var args=parse(p.get("args"));
            p.put("args",args);
            if("edit_job".equals(p.get("operation")))
                p.put("keepsExecution",keepsExecution(auto,Boolean.TRUE.equals(p.get("authorized")),(String)p.get("currentPlan"),args));
            var raw=p.remove("jobNotes");
            if(raw==null)return;
            var notes=normalizeNotes(parse(raw));
            if("done".equals(args.path("status").asText()))p.put("uncoveredBlockerIds",Job.uncovered(notes));
            if(args.has("workaroundId") || args.has("blockerId")) {
                for(var note:notes) {
                    if(args.has("workaroundId") && args.get("workaroundId").equals(note.get("id"))) {
                        p.put("currentOutcome",note.path("outcome").asText());
                        ((ObjectNode)note).set("outcome",args.get("outcome"));
                    }
                    if(args.has("blockerId") && args.get("blockerId").equals(note.get("id")))
                        ((ObjectNode)note).put("resolvedAt","preview");
                }
            }
            var status=Job.Status.parse(args.path("status").asText(p.get("currentStatus").toString()));
            p.put("resultStatus",allowedStatus(status,notes.toString()).apiName());
        });
        var result=new LinkedHashMap<String,Object>();
        result.put("activity",activity.summaries(project,null));
        if(gaps.enabled){result.put("progress",gaps.states(project));result.put("gapWeights",gaps.weights(project));}
        result.put("governance",governance.settings(project));
        result.put("canMoveJobs",true);
        result.put("overviewSent",db.queryForList("""
            select j.id from jobs j join panel_overview_jobs o on j.id=o.job_id
            where j.project_id=? and o.visible order by j.id
            """,Long.class,project));
        result.put("folders",folders());
        result.put("permissionRevision",permissionRevision(project));
        result.put("autoMode",autoMode(project));
        result.put("approvedJobs",db.queryForList("select job_id from panel_execution where project_id=?",Long.class,project));
        // The cursor must point at a deliverable row or older clients will retry an empty page.
        result.put("alertCursor",db.queryForObject("select coalesce(max(id),0) from panel_alerts where operation not in ('selection',?)",Long.class,LEGACY_SELECTION));
        result.put("archivedIdeas",ideas(project,"archived"));
        result.put("deletedIdeas",ideas(project,"deleted"));
        result.put("deletedProjects",db.queryForList("select id,name from panel_projects where deleted_at is not null order by deleted_at desc,id"));
        result.putAll(Map.of("revision",rev,"jobs",jobs.findByProjectIdOrderByIdDesc(project),"pending",pending,
            "projectId",project,"projects",projects(project),"ideas",ideas(project),
            "aiActions",permissions(project),"actionOptions",actionOptions(),
            "archived",jobs.findByProjectIdAndArchivedTrueOrderByIdDesc(project)));
        return result;
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public List<Map<String,Object>> history(Long before,Long requested) {
        long project=requested==null?boardState.active():boardState.requireOpen(requested);
        var rows=db.queryForList("""
            select h.id, h.actor, h.operation, h.job_id as "jobId", h.request_id as "requestId",
                h.created_at as "createdAt", h.before_data as "before", h.after_data as "after",
                h.operation not in ('undo','move_job','return_to_progress','reopen_blocked','archive_job','restore_job') and not exists(select 1 from panel_history x
                    where x.job_id is not distinct from h.job_id and x.idea_id is not distinct from h.idea_id
                    and x.project_id=h.project_id and x.id>h.id) as "canUndo"
            from panel_history h where project_id=? and id<? and (h.idea_id is not null or h.job_id is not null)
            order by id desc limit 30
            """,project,before==null?Long.MAX_VALUE:before);
        for(var row:rows)for(String key:List.of("before","after")) {
            var snapshot=parse(row.get(key));
            if(snapshot instanceof ObjectNode obj)obj.remove(List.of("selected","selectedAt"));
            row.put(key,snapshot);
        }
        return rows;
    }
}
