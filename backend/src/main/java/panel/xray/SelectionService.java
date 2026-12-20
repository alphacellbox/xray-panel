package panel.xray;

import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@Service
public class SelectionService {
    private final JobRepository jobs;
    private final SelectionMetaRepository meta;
    private final JdbcTemplate db;

    public SelectionService(JobRepository jobs, SelectionMetaRepository meta, JdbcTemplate db) {
        this.jobs=jobs;
        this.meta=meta;
        this.db=db;
    }

    // Serialize project switches, moves, decisions and selection writes together.
    void lock() {
        db.queryForObject("select revision from panel_state where id=1 for update", Long.class);
    }
    long active() {
        return db.queryForObject("select active_project from panel_state where id=1",Long.class);
    }
    long resolve(Long requested) {
        if(requested==null)return active();
        if(!db.queryForObject("select exists(select 1 from panel_projects where id=? and deleted_at is null)",Boolean.class,requested))
            throw new IllegalArgumentException("Unknown project. Use list_projects.");
        return requested;
    }
    long revision() {
        return db.queryForObject("select revision from panel_state where id=1", Long.class);
    }
    long version(long project) {
        return db.queryForObject("select selection_version from panel_projects where id=?",Long.class,project);
    }
    void bump() {
        db.update("update panel_state set revision=revision+1 where id=1");
    }
    // Writers hold the panel_state lock, so IDs follow commit order. Store no note or plan text.
    void alert(long project,Long job,Long request,String operation,String detail) {
        long id=db.queryForObject("insert into panel_alerts(project_id,job_id,request_id,operation,detail) values(?,?,?,?,?) returning id",
            Long.class,project,job,request,operation,detail);
        if(id%256==0)db.update("delete from panel_alerts where id<=?",id-10000);
    }
    void touch(long project) {
        SelectionMeta s=meta.findById(project).orElseGet(()->new SelectionMeta(project));
        s.setChangedAt(Instant.now());
        meta.saveAndFlush(s);
        db.update("update panel_projects set selection_version=selection_version+1 where id=?",project);
        bump();
    }
    public List<Long> ids(long project) {
        return db.queryForList("select id from jobs where project_id=? and selected order by id desc",Long.class,project);
    }

    @Transactional
    public Map<String,Object> set(Long project,List<Long> input,Long expected) {
        lock();
        if(project==null || project!=active())throw new ResponseStatusException(HttpStatus.CONFLICT);
        return replace(project,input,expected);
    }

    void clearApproved(long project,long expected) {
        // Called inside the locked decision transaction, scoped by the stored request.
        replace(project,List.of(),expected);
    }

    private Map<String,Object> replace(long project,List<Long> input,Long expected) {
        if(expected==null || expected!=version(project))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Project or selection changed. Review it before retrying.");
        if(input==null || input.stream().anyMatch(i->i==null || i<=0))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid selection");
        Set<Long> want=new HashSet<>(input);
        if(!want.isEmpty() && jobs.countByProjectIdAndArchivedFalseAndIdIn(project,want)!=want.size())
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Jobs changed");
        int changed=want.isEmpty()?jobs.clearSelection(project):
            jobs.deselectExcept(project,want)+jobs.selectNew(project,want,Instant.now());
        if(changed>0){
            touch(project);
            alert(project,null,null,"selection",want.size()+" selected");
        }
        return Map.of("ids",ids(project),"version",version(project));
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> snapshot(Long requested) {
        long project=resolve(requested);
        Map<String,Object> m=new LinkedHashMap<>();
        m.put("projectId",project);
        m.put("selectionChangedAt",meta.findById(project).map(SelectionMeta::getChangedAt).orElse(null));
        m.put("version",version(project));
        List<Job> list=jobs.findByProjectIdAndSelectedTrueOrderByIdDesc(project);
        m.put("count",list.size());
        m.put("jobs",list);
        return m;
    }
}
