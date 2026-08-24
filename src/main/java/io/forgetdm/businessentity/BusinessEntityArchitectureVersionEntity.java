package io.forgetdm.businessentity;

import jakarta.persistence.*;

import java.time.Instant;

@Entity
@Table(name = "business_entity_architecture_versions",
        uniqueConstraints = @UniqueConstraint(name = "uq_be_architecture_version",
                columnNames = {"entity_id", "version_no"}))
public class BusinessEntityArchitectureVersionEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @Column(name = "entity_id", nullable = false) private Long entityId;
    @Column(name = "version_no", nullable = false) private int versionNo;
    @Column(name = "lifecycle_status", nullable = false) private String lifecycleStatus;
    @Column(name = "definition_json", nullable = false, columnDefinition = "text") private String definitionJson;
    @Column(name = "graph_json", nullable = false, columnDefinition = "text") private String graphJson;
    @Column(name = "layout_json", nullable = false, columnDefinition = "text") private String layoutJson;
    @Column(name = "expanded_state_json", nullable = false, columnDefinition = "text") private String expandedStateJson;
    @Column(name = "plan_mode", nullable = false) private String planMode;
    @Column(name = "change_reason") private String changeReason;
    @Column(name = "created_by") private String createdBy;
    @Column(name = "created_at", nullable = false) private Instant createdAt = Instant.now();

    public Long getId() { return id; }
    public Long getEntityId() { return entityId; }
    public void setEntityId(Long v) { entityId = v; }
    public int getVersionNo() { return versionNo; }
    public void setVersionNo(int v) { versionNo = v; }
    public String getLifecycleStatus() { return lifecycleStatus; }
    public void setLifecycleStatus(String v) { lifecycleStatus = v; }
    public String getDefinitionJson() { return definitionJson; }
    public void setDefinitionJson(String v) { definitionJson = v; }
    public String getGraphJson() { return graphJson; }
    public void setGraphJson(String v) { graphJson = v; }
    public String getLayoutJson() { return layoutJson; }
    public void setLayoutJson(String v) { layoutJson = v; }
    public String getExpandedStateJson() { return expandedStateJson; }
    public void setExpandedStateJson(String v) { expandedStateJson = v; }
    public String getPlanMode() { return planMode; }
    public void setPlanMode(String v) { planMode = v; }
    public String getChangeReason() { return changeReason; }
    public void setChangeReason(String v) { changeReason = v; }
    public String getCreatedBy() { return createdBy; }
    public void setCreatedBy(String v) { createdBy = v; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant v) { createdAt = v; }
}
