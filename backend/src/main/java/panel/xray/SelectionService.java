package panel.xray;

import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@Service
public class SelectionService {
    private final JobRepository jobs;
    private final SelectionMetaRepository meta;
    private final JdbcTemplate db;

    public SelectionService(JobRepository jobs, SelectionMetaRepository meta, JdbcTemplate db) {
        this.jobs = jobs;
        this.meta = meta;
        this.db = db;
    }

    // All writers take this singleton row first, including approvals and undo.
    void lock() {
        db.queryForObject("select revision from panel_state where id=1 for update", Long.class);
    }

    long revision() {
        return db.queryForObject("select revision from panel_state where id=1", Long.class);
    }

    long version() {
        return db.queryForObject("select selection_version from panel_state where id=1", Long.class);
    }

    void bump() {
        db.update("update panel_state set revision=revision+1 where id=1");
    }

    void touch() {
        SelectionMeta s=meta.findById(1L).orElseGet(SelectionMeta::new);
        s.setChangedAt(Instant.now());
        meta.saveAndFlush(s);
        db.update("update panel_state set selection_version=selection_version+1,revision=revision+1 where id=1");
    }

    public List<Long> ids() {
        return db.queryForList("select id from jobs where selected order by id desc",Long.class);
    }

    @Transactional
    public Map<String,Object> set(List<Long> input, Long expected) {
        lock();
        if (expected==null || expected!=version())
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Selection changed. Review it before retrying.");
        if(input==null || input.stream().anyMatch(i->i==null || i<=0))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid selection");
        Set<Long> want=new HashSet<>(input);
        if(!want.isEmpty() && jobs.countByIdIn(want)!=want.size())
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Jobs changed");
        int changed=want.isEmpty()?jobs.clearSelection():
            jobs.deselectExcept(want)+jobs.selectNew(want,Instant.now());
        if(changed>0) touch();
        return Map.of("ids",ids(),"version",version());
    }

    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Map<String,Object> snapshot() {
        Map<String,Object> m=new LinkedHashMap<>();
        m.put("selectionChangedAt",meta.findById(1L).map(SelectionMeta::getChangedAt).orElse(null));
        m.put("version",version());
        List<Job> list=jobs.findBySelectedTrueOrderByIdDesc();
        m.put("count",list.size());
        m.put("jobs",list);
        return m;
    }
}
