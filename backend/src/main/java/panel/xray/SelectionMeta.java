package panel.xray;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** One row (id = 1): when the page selection last changed. Lets a chat see if it is stale. */
@Entity
@Table(name = "selection_meta")
public class SelectionMeta {
    @Id
    private Long id = 1L;
    private Instant changedAt;

    public Long getId() { return id; }
    public Instant getChangedAt() { return changedAt; }
    public void setChangedAt(Instant changedAt) { this.changedAt = changedAt; }
}
