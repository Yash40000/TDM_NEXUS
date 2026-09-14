package io.forgetdm.cdc;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Collection;

public interface CdcChangeRepository extends JpaRepository<CdcChangeEntity, Long> {

    List<CdcChangeEntity> findByDataSourceIdOrderByIdDesc(Long dataSourceId, Pageable page);

    List<CdcChangeEntity> findByCaptureIdAndIdGreaterThanOrderByIdAsc(Long captureId, Long afterId, Pageable page);

    long countByDataSourceId(Long dataSourceId);

    @Query("select c from CdcChangeEntity c where c.captureId = :captureId and c.sourceEventKey in :keys")
    List<CdcChangeEntity> findExistingEvents(@Param("captureId") Long captureId, @Param("keys") Collection<String> keys);

    @Query("select coalesce(max(c.id),0) from CdcChangeEntity c where c.captureId = :captureId")
    long maxIdForCapture(@Param("captureId") Long captureId);

    long deleteByCaptureIdAndIdLessThanEqual(Long captureId, Long id);
}
