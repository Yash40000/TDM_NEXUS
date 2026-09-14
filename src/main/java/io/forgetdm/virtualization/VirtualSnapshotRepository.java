package io.forgetdm.virtualization;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface VirtualSnapshotRepository extends JpaRepository<VirtualSnapshotEntity, Long> {
    List<VirtualSnapshotEntity> findByVdbIdOrderByCreatedAtDesc(Long vdbId);
    List<VirtualSnapshotEntity> findBySourceIdAndSnapshotTypeOrderByCreatedAtDesc(Long sourceId, String snapshotType);

    @Query("select count(m) from BusinessEntitySnapshotMemberEntity m where m.virtualSnapshotId = :snapshotId")
    long countEntitySnapshotReferences(@Param("snapshotId") Long snapshotId);

    @Query("select count(s) from VirtualSnapshotEntity s where s.cdcBaseSnapshotId = :snapshotId")
    long countCdcSnapshotReferences(@Param("snapshotId") Long snapshotId);
}
