package io.forgetdm.businessentity;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface BusinessEntityArchitectureVersionRepository
        extends JpaRepository<BusinessEntityArchitectureVersionEntity, Long> {
    List<BusinessEntityArchitectureVersionEntity> findByEntityIdOrderByVersionNoDesc(Long entityId);
    Optional<BusinessEntityArchitectureVersionEntity> findByEntityIdAndVersionNo(Long entityId, int versionNo);
}
