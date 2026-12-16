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
    List<Job> findAllByOrderByIdDesc();

    List<Job> findBySelectedTrueOrderByIdDesc();

    long countByIdIn(Collection<Long> ids);

    // Bulk updates on purpose: they do not touch updatedAt, a selection is not an edit of the job.
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update Job j set j.selected = false, j.selectedAt = null where j.selected = true")
    int clearSelection();

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update Job j set j.selected = false, j.selectedAt = null where j.selected = true and j.id not in :ids")
    int deselectExcept(@Param("ids") Collection<Long> ids);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update Job j set j.selected = true, j.selectedAt = :now where j.selected = false and j.id in :ids")
    int selectNew(@Param("ids") Collection<Long> ids, @Param("now") Instant now);
}
