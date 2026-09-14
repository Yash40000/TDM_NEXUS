package io.forgetdm.businessentity;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface BusinessEntityReservationRepository extends JpaRepository<BusinessEntityReservationEntity, Long> {
    // Locks are held by reserve's transaction until both the reservation and member keys commit.
    @Query(value = "SELECT id FROM business_entities WHERE id = :entityId FOR UPDATE", nativeQuery = true)
    Long lockEntity(@Param("entityId") Long entityId);

    @Query(value = "SELECT id FROM data_sources WHERE id IN (:ids) ORDER BY id FOR UPDATE", nativeQuery = true)
    List<Long> lockSources(@Param("ids") List<Long> ids);
    List<BusinessEntityReservationEntity> findByEntityIdOrderByCreatedAtDesc(Long entityId);
    List<BusinessEntityReservationEntity> findByEntityIdAndStatus(Long entityId, String status);
    List<BusinessEntityReservationEntity> findByStatus(String status);
}
