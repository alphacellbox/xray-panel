package panel.xray;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "jobs")
public class Job {
    public enum Status { planned, running, done }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 200)
    private String title;

    @Column(nullable = false, columnDefinition = "text")
    private String plan;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status = Status.planned;

    @Column(nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();

    @Column(nullable = false, columnDefinition = "boolean default false")
    private boolean selected = false;

    private Instant selectedAt;

    @Column(nullable=false, columnDefinition="text default '[]'")
    private String notes = "[]";

    @com.fasterxml.jackson.annotation.JsonRawValue
    public String getNotes() { return notes; }
    public void setNotes(String notes) { this.notes = notes; }

    @Column(nullable=false,columnDefinition="bigint default 1 references panel_projects(id)")
    private Long projectId=1L;
    public Long getProjectId() { return projectId; }
    public void moveTo(long project) {
        projectId=project;
        selected=false;
        selectedAt=null;
    }

    public boolean isSelected() { return selected; }
    public Instant getSelectedAt() { return selectedAt; }

    @PreUpdate
    void touch() { updatedAt = Instant.now(); }

    public Long getId() { return id; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getPlan() { return plan; }
    public void setPlan(String plan) { this.plan = plan; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
