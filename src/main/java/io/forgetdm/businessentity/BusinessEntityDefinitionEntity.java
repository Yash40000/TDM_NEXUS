package io.forgetdm.businessentity;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "business_entities")
public class BusinessEntityDefinitionEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @Column(nullable = false, unique = true) private String name;
    @Column(columnDefinition = "text") private String description;
    private String domain;
    @Column(name = "owner_user_id") private Long ownerUserId;
    @Column(name = "owner_username") private String ownerUsername;
    @Column(name = "owner_group_id") private Long ownerGroupId;
    @Column(nullable = false) private String visibility = "GROUP";
    @Transient private boolean visibilitySpecified;
    @Column(name = "primary_dataset_id") private Long primaryDatasetId;
    @Column(name = "root_table") private String rootTable;
    @Column(name = "business_key_columns", columnDefinition = "text") private String businessKeyColumns;
    @Column(nullable = false) private String status = "ACTIVE";
    @Column(name = "architecture_json", columnDefinition = "text") private String architectureJson;
    @Column(name = "architecture_graph_json", columnDefinition = "text") private String architectureGraphJson;
    @Column(name = "architecture_layout_json", columnDefinition = "text") private String architectureLayoutJson;
    @Column(name = "architecture_expanded_json", columnDefinition = "text") private String architectureExpandedJson;
    @Column(name = "architecture_plan_mode") private String architecturePlanMode;
    @Column(name = "root_application_id") private String rootApplicationId;
    @Column(name = "current_version_no", nullable = false) private int currentVersionNo;
    @Column(name = "published_version_no") private Integer publishedVersionNo;
    @Column(name = "published_at") private Instant publishedAt;
    @Column(name = "created_at") private Instant createdAt = Instant.now();
    @Column(name = "updated_at") private Instant updatedAt = Instant.now();

    public Long getId() { return id; }
    public void setId(Long v) { id = v; }
    public String getName() { return name; }
    public void setName(String v) { name = v; }
    public String getDescription() { return description; }
    public void setDescription(String v) { description = v; }
    public String getDomain() { return domain; }
    public void setDomain(String v) { domain = v; }
    public Long getOwnerUserId() { return ownerUserId; }
    public void setOwnerUserId(Long v) { ownerUserId = v; }
    public String getOwnerUsername() { return ownerUsername; }
    public void setOwnerUsername(String v) { ownerUsername = v; }
    public Long getOwnerGroupId() { return ownerGroupId; }
    public void setOwnerGroupId(Long v) { ownerGroupId = v; }
    public String getVisibility() { return visibility; }
    public void setVisibility(String v) { visibility = v; visibilitySpecified = true; }
    public boolean isVisibilitySpecified() { return visibilitySpecified; }
    public Long getPrimaryDatasetId() { return primaryDatasetId; }
    public void setPrimaryDatasetId(Long v) { primaryDatasetId = v; }
    public String getRootTable() { return rootTable; }
    public void setRootTable(String v) { rootTable = v; }
    public String getBusinessKeyColumns() { return businessKeyColumns; }
    public void setBusinessKeyColumns(String v) { businessKeyColumns = v; }
    public String getStatus() { return status; }
    public void setStatus(String v) { status = v; }
    public String getArchitectureJson() { return architectureJson; }
    public void setArchitectureJson(String v) { architectureJson = v; }
    public String getArchitectureGraphJson() { return architectureGraphJson; }
    public void setArchitectureGraphJson(String v) { architectureGraphJson = v; }
    public String getArchitectureLayoutJson() { return architectureLayoutJson; }
    public void setArchitectureLayoutJson(String v) { architectureLayoutJson = v; }
    public String getArchitectureExpandedJson() { return architectureExpandedJson; }
    public void setArchitectureExpandedJson(String v) { architectureExpandedJson = v; }
    public String getArchitecturePlanMode() { return architecturePlanMode; }
    public void setArchitecturePlanMode(String v) { architecturePlanMode = v; }
    public String getRootApplicationId() { return rootApplicationId; }
    public void setRootApplicationId(String v) { rootApplicationId = v; }
    public int getCurrentVersionNo() { return currentVersionNo; }
    public void setCurrentVersionNo(int v) { currentVersionNo = v; }
    public Integer getPublishedVersionNo() { return publishedVersionNo; }
    public void setPublishedVersionNo(Integer v) { publishedVersionNo = v; }
    public Instant getPublishedAt() { return publishedAt; }
    public void setPublishedAt(Instant v) { publishedAt = v; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant v) { createdAt = v; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant v) { updatedAt = v; }
}
