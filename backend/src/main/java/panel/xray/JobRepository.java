package panel.xray;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface JobRepository extends JpaRepository<Job, Long> {
    List<Job> findByStatus(Job.Status status);
    @Query("select j from Job j where j.projectId=?1 and j.archived=false order by j.id desc")
    List<Job> findByProjectIdOrderByIdDesc(long projectId);
    List<Job> findByProjectIdAndArchivedTrueOrderByIdDesc(long projectId);
}
