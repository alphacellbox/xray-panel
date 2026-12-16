package panel.xray;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class StatusMigration implements ApplicationRunner {
    private final JdbcTemplate db;
    StatusMigration(JdbcTemplate db) { this.db=db; }

    @Transactional
    public void run(ApplicationArguments ignored) {
        // Hibernate does not expand existing enum constraints during schema updates.
        if (Boolean.TRUE.equals(db.queryForObject("""
            select exists(select 1 from pg_constraint where conrelid='jobs'::regclass
            and conname='jobs_status_check' and pg_get_constraintdef(oid) not like '%blocked%')
            """, Boolean.class))) {
            db.execute("""
                alter table jobs drop constraint jobs_status_check,
                add constraint jobs_status_check check (status in ('planned','running','blocked','done'))
                """);
        }
    }
}
