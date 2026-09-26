package io.forgetdm.discovery;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import java.util.List;
import java.util.Optional;

public interface ClassificationRepository extends JpaRepository<ClassificationEntity, Long> {
    List<ClassificationEntity> findByDataSourceId(Long dataSourceId);
    List<ClassificationEntity> findByDataSourceIdAndSchemaName(Long dataSourceId, String schemaName);
    List<ClassificationEntity> findByDataSourceIdAndStatus(Long dataSourceId, String status);
    List<ClassificationEntity> findByDataSourceIdAndSchemaNameAndStatus(Long dataSourceId, String schemaName, String status);
    List<ClassificationEntity> findByDataSourceIdAndSchemaNameAndTableName(Long dataSourceId, String schemaName, String tableName);
    Optional<ClassificationEntity> findByDataSourceIdAndTableNameAndColumnName(Long ds, String t, String c);
    Optional<ClassificationEntity> findByDataSourceIdAndSchemaNameAndTableNameAndColumnName(Long ds, String schema, String t, String c);
    void deleteByDataSourceId(Long dataSourceId);
    void deleteByDataSourceIdAndSchemaName(Long dataSourceId, String schemaName);

    /** Rows of [dataSourceId, piiType, status, count] for dashboard aggregation. */
    @Query("select c.dataSourceId, c.piiType, c.status, count(c) from ClassificationEntity c group by c.dataSourceId, c.piiType, c.status")
    List<Object[]> countByDataSourceTypeAndStatus();

    /** Rows of [dataSourceId, latest discoveredAt]. */
    @Query("select c.dataSourceId, max(c.discoveredAt) from ClassificationEntity c group by c.dataSourceId")
    List<Object[]> latestDiscoveryBySource();

    /** Rows of [dataSourceId, schemaName, tableName, columnName] for approved PII. */
    @Query("select c.dataSourceId, c.schemaName, c.tableName, c.columnName from ClassificationEntity c where c.status = 'APPROVED'")
    List<Object[]> approvedColumns();
}
