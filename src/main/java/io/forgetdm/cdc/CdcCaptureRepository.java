package io.forgetdm.cdc;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;

import java.util.Optional;

public interface CdcCaptureRepository extends JpaRepository<CdcCaptureEntity, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from CdcCaptureEntity c where c.id = :id")
    Optional<CdcCaptureEntity> findByIdForUpdate(@Param("id") Long id);
    Optional<CdcCaptureEntity> findByDataSourceId(Long dataSourceId);
    Optional<CdcCaptureEntity> findBySlotName(String slotName);
    boolean existsByDataSourceId(Long dataSourceId);
    java.util.List<CdcCaptureEntity> findByStatus(String status);
}
