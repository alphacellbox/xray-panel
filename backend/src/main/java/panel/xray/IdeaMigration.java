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
        var legacy=db.queryForList("""
            select id,notes from jobs where exists(
                select 1 from jsonb_array_elements(notes::jsonb) n where n->>'kind'='unfinished')
            """);
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        for(var row:legacy) {
            try {
                var notes=PanelService.normalizeNotes(mapper.readTree(row.get("notes").toString()));
                db.update("update jobs set notes=? where id=?",notes.toString(),row.get("id"));
            } catch(com.fasterxml.jackson.core.JsonProcessingException ex) {
                throw new IllegalStateException("Invalid legacy notes",ex);
            }
        }
        changed+=db.update("""
            update panel_requests set args=jsonb_set(args::jsonb,'{kind}','"blocker"')::text
            where operation='add_job_note' and state='pending' and args::jsonb->>'kind' in ('unfinished','missing')
            """);
        if(moved+changed+legacy.size()>0)db.update("update panel_state set revision=revision+1 where id=1");
    }
}
