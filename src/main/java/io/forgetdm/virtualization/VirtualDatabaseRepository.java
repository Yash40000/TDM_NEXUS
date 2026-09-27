package io.forgetdm.virtualization;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface VirtualDatabaseRepository extends JpaRepository<VirtualDatabaseEntity, Long> {
    Optional<VirtualDatabaseEntity> findByName(String name);

    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("update VirtualDatabaseEntity v set v.status = 'MAINTENANCE' where v.id = :id and v.status = 'ACTIVE'")
    int claimMaintenance(@org.springframework.data.repository.query.Param("id") Long id);
}
