package panel.xray;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Shared transaction boundary for the dashboard, project switches and approval decisions. */
@Service
public class BoardState {
    private final JdbcTemplate db;

    public BoardState(JdbcTemplate db) { this.db=db; }

    void lock() {
        db.queryForObject("select revision from panel_state where id=1 for update",Long.class);
    }
    // Initial view for a bare URL and older clients. A tab never needs to change it to navigate.
    long active() {
        return db.queryForObject("select active_project from panel_state where id=1",Long.class);
    }
    private boolean available(Long id) {
        return id!=null && Boolean.TRUE.equals(db.queryForObject(
            "select exists(select 1 from panel_projects where id=? and deleted_at is null)",Boolean.class,id));
    }
    // Call under the board lock for writes. Never redirect a stale gesture to another project.
    long requireOpen(Long id) {
        if(!available(id))throw new ResponseStatusException(HttpStatus.CONFLICT,"Project unavailable");
        return id;
    }
    long resolve(Long requested) {
        if(requested==null)return active();
        if(!available(requested))
            throw new IllegalArgumentException("Unknown project. Use list_projects.");
        return requested;
    }
    long revision() {
        return db.queryForObject("select revision from panel_state where id=1",Long.class);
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
}
