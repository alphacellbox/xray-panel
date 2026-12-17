package panel.xray;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface JobRepository extends JpaRepository<Job, Long> {
    List<Job> findByStatus(Job.Status status);
    @Query("select j from Job j where j.projectId=?1 and j.archived=false order by j.id desc")
    List<Job> findByProjectIdOrderByIdDesc(long projectId);
    List<Job> findByProjectIdAndArchivedTrueOrderByIdDesc(long projectId);

    List<Job> findByProjectIdAndSelectedTrueOrderByIdDesc(long projectId);

    long countByProjectIdAndArchivedFalseAndIdIn(long projectId,Collection<Long> ids);

    // Bulk updates on purpose: they do not touch updatedAt, a selection is not an edit of the job.
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update Job j set j.selected = false, j.selectedAt = null where j.projectId = :project and j.selected = true")
    int clearSelection(@Param("project") long project);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update Job j set j.selected = false, j.selectedAt = null where j.projectId = :project and j.selected = true and j.id not in :ids")
    int deselectExcept(@Param("project") long project,@Param("ids") Collection<Long> ids);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update Job j set j.selected = true, j.selectedAt = :now where j.projectId = :project and j.selected = false and j.id in :ids")
    int selectNew(@Param("project") long project,@Param("ids") Collection<Long> ids, @Param("now") Instant now);
}
