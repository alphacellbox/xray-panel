package panel.xray;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "jobs")
public class Job {
    public enum Status {
        // Keep the stored name for existing rows and PostgreSQL constraints.
        // Backlog is a parking location, outside the workflow columns.
        backlog, planned, paused, running, blocked, done;

        @com.fasterxml.jackson.annotation.JsonValue
        public String apiName() { return this == running ? "inprogress" : name(); }

        @com.fasterxml.jackson.annotation.JsonCreator
        public static Status parse(String status) {
            return "inprogress".equals(status) ? running : valueOf(status);
        }
    }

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

    @Column(nullable=false,columnDefinition="boolean default false")
    private boolean archived;
    public boolean isArchived() { return archived; }
    void archive(boolean value) {
        archived=value;
        selected=false;
        selectedAt=null;
    }

    @Column(nullable=false, columnDefinition="text default '[]'")
    private String notes = "[]";

    @com.fasterxml.jackson.annotation.JsonRawValue
    public String getNotes() {
        // Read old notes as actionable blockers without rewriting linked jobs.
        if(!notes.contains("\"missing\""))return notes;
        try {
            return PanelService.normalizeNotes(NOTE_JSON.readTree(notes)).toString();
        } catch(com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new IllegalStateException("Invalid stored notes",ex);
        }
    }
    // Each open blocker needs its own qualifying attempt. Previous outcomes are history only.
    static java.util.List<String> uncovered(com.fasterxml.jackson.databind.JsonNode notes) {
        var covered=new java.util.HashSet<String>();
        var open=new java.util.ArrayList<String>();
        for(var n:notes) {
            String kind=n.path("kind").asText();
            if(kind.equals("blocker") && !n.hasNonNull("resolvedAt"))
                open.add(n.path("id").asText(""));
            if(kind.equals("workaround") && !n.path("blockerId").asText("").isBlank()) {
                String outcome=n.path("outcome").asText();
                if(outcome.equals("partial") || outcome.equals("successful"))
                    covered.add(n.path("blockerId").asText());
            }
        }
        open.removeIf(covered::contains);
        return open;
    }

    public java.util.List<String> getUncoveredBlockerIds() {
        try { return uncovered(NOTE_JSON.readTree(getNotes())); }
        catch(com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new IllegalStateException("Invalid stored notes",ex);
        }
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper NOTE_JSON=new com.fasterxml.jackson.databind.ObjectMapper();
    public void setNotes(String notes) { this.notes = notes; }

    @Column(nullable=false,columnDefinition="bigint default 1 references panel_projects(id)")
    private Long projectId=1L;
    public Long getProjectId() { return projectId; }
    void moveTo(long project) {
        projectId=project;
        selected=false;
        selectedAt=null;
    }
    protected Job() {}
    Job(long project) { projectId=project; }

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
