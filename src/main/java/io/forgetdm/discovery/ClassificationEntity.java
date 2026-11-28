package io.forgetdm.discovery;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "classifications")
public class ClassificationEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @Version @Column(name = "review_version", nullable = false) private long reviewVersion;
    @Column(name = "review_note", length = 2000) private String reviewNote;
    @Column(name = "reviewed_by", length = 255) private String reviewedBy;
    @Column(name = "reviewed_at") private Instant reviewedAt;
    @Column(name = "data_source_id", nullable = false) private Long dataSourceId;
    @Column(name = "schema_name") private String schemaName;
    @Column(name = "table_name", nullable = false) private String tableName;
    @Column(name = "column_name", nullable = false) private String columnName;
    @Column(name = "data_type") private String dataType;
    @Column(name = "pii_type", nullable = false) private String piiType;
    @Column(nullable = false) private double confidence;
    @Column(name = "suggested_function") private String suggestedFunction;
    @Column(name = "suggested_param1") private String suggestedParam1;
    @Column(name = "suggested_param2") private String suggestedParam2;
    @Column(nullable = false) private String status = "SUGGESTED";
    @Column(name = "sample_value") private String sampleValue;
    @Column(name = "content_format", length = 40) private String contentFormat;
    @Column(name = "logical_paths", length = 4000) private String logicalPaths;
    @Column(name = "structured_review", columnDefinition = "text") private String structuredReview;
    @Column(name = "path_review_required", nullable = false) private boolean pathReviewRequired;
    /** SCAN when the scanner found the column, MANUAL when a reviewer marked it by hand. */
    @Column(name = "origin", nullable = false, length = 16) private String origin = ORIGIN_SCAN;

    public static final String ORIGIN_SCAN = "SCAN";
    public static final String ORIGIN_MANUAL = "MANUAL";
    @Column(name = "discovered_at") private Instant discoveredAt = Instant.now();
    /** TABLE, VIEW, MATERIALIZED_VIEW or SYNONYM. Only TABLE findings become masking rules. */
    @Column(name = "object_type", nullable = false, length = 30) private String objectType = "TABLE";
    /** Why the scanner flagged the column: name form, value counts, alternatives, FK inheritance, sampling. */
    @Column(name = "evidence", length = 2000) private String evidence;

    public Long getId() { return id; }
    public long getReviewVersion() { return reviewVersion; }
    public String getReviewNote() { return reviewNote; }
    public void setReviewNote(String v) { reviewNote = v; }
    public String getReviewedBy() { return reviewedBy; }
    public void setReviewedBy(String v) { reviewedBy = v; }
    public Instant getReviewedAt() { return reviewedAt; }
    public void setReviewedAt(Instant v) { reviewedAt = v; }
    public Long getDataSourceId() { return dataSourceId; }
    public void setDataSourceId(Long v) { dataSourceId = v; }
    public String getSchemaName() { return schemaName; }
    public void setSchemaName(String v) { schemaName = v; }
    public String getTableName() { return tableName; }
    public void setTableName(String v) { tableName = v; }
    public String getColumnName() { return columnName; }
    public void setColumnName(String v) { columnName = v; }
    public String getDataType() { return dataType; }
    public void setDataType(String v) { dataType = v; }
    public String getPiiType() { return piiType; }
    public void setPiiType(String v) { piiType = v; }
    public double getConfidence() { return confidence; }
    public void setConfidence(double v) { confidence = v; }
    public String getSuggestedFunction() { return suggestedFunction; }
    public void setSuggestedFunction(String v) { suggestedFunction = v; }
    public String getSuggestedParam1() { return suggestedParam1; }
    public void setSuggestedParam1(String v) { suggestedParam1 = v; }
    public String getSuggestedParam2() { return suggestedParam2; }
    public void setSuggestedParam2(String v) { suggestedParam2 = v; }
    public String getStatus() { return status; }
    public void setStatus(String v) { status = v; }
    /** Not serialized: samples are read through the audited reveal endpoint, which needs discovery.manage. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public String getSampleValue() { return sampleValue; }
    @com.fasterxml.jackson.annotation.JsonProperty("sampleAvailable")
    public boolean isSampleAvailable() { return sampleValue != null && !sampleValue.isBlank(); }
    public void setSampleValue(String v) { sampleValue = v; }
    public String getContentFormat() { return contentFormat; }
    public void setContentFormat(String v) { contentFormat = v; }
    public String getLogicalPaths() { return logicalPaths; }
    public void setLogicalPaths(String v) { logicalPaths = v; }
    /** Serialized without the per-field samples; see {@link #getSampleValue()}. */
    @com.fasterxml.jackson.databind.annotation.JsonSerialize(using = StructuredReviewCodec.WithoutSamples.class)
    public String getStructuredReview() { return structuredReview; }
    public void setStructuredReview(String v) { structuredReview = v; }
    public String getOrigin() { return origin; }
    public void setOrigin(String v) { origin = v == null || v.isBlank() ? ORIGIN_SCAN : v; }
    /** A reviewer's own mark: rejecting it undoes the mark instead of recording a rejection. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public boolean isManual() { return ORIGIN_MANUAL.equals(origin); }
    public boolean isPathReviewRequired() { return pathReviewRequired; }
    public void setPathReviewRequired(boolean v) { pathReviewRequired = v; }
    public Instant getDiscoveredAt() { return discoveredAt; }
    public String getObjectType() { return objectType; }
    public void setObjectType(String v) { objectType = v == null || v.isBlank() ? "TABLE" : v; }
    @com.fasterxml.jackson.annotation.JsonIgnore
    public boolean isBaseTable() { return objectType == null || "TABLE".equals(objectType); }
    public String getEvidence() { return evidence; }
    public void setEvidence(String v) { evidence = v == null || v.length() <= 2000 ? v : v.substring(0, 2000); }
    public void setDiscoveredAt(Instant v) { discoveredAt = v; }
}
