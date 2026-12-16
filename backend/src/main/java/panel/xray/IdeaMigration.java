package panel.xray;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Move old standalone suggestions out of job notes without rewriting audit snapshots. */
@Component
public class IdeaMigration implements ApplicationRunner {
    private final JdbcTemplate db;
    public IdeaMigration(JdbcTemplate db){this.db=db;}

    @Transactional
    public void run(ApplicationArguments ignored) {
        db.queryForObject("select revision from panel_state where id=1 for update", Long.class);
        db.update("""
            insert into panel_ideas(project_id,text,created_at)
            select j.project_id,trim(n->>'text'),coalesce((n->>'createdAt')::timestamptz,now())
            from jobs j cross join lateral jsonb_array_elements(j.notes::jsonb) n
            where n->>'kind'='idea' order by j.id on conflict do nothing
            """);
        int moved=db.update("""
            update jobs j set notes=coalesce((select jsonb_agg(n order by pos)
              from jsonb_array_elements(j.notes::jsonb) with ordinality as elem(n,pos)
              where n->>'kind' is distinct from 'idea'),'[]'::jsonb)::text
            where exists(select 1 from jsonb_array_elements(j.notes::jsonb) n where n->>'kind'='idea')
            """);
        int changed=db.update("""
            update panel_requests set operation='add_idea',job_id=null,
                args=jsonb_build_object('text',args::jsonb->>'text')::text
            where operation='add_job_note' and state='pending' and args::jsonb->>'kind'='idea'
            """);
        if(moved+changed>0)db.update("update panel_state set revision=revision+1 where id=1");
    }
}
