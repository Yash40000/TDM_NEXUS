package io.forgetdm.policy;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface MaskingScriptRepository extends JpaRepository<MaskingScriptEntity, Long> {
    Optional<MaskingScriptEntity> findByNameIgnoreCase(String name);

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select s from MaskingScriptEntity s where lower(s.name) = lower(:name)")
    Optional<MaskingScriptEntity> lockByName(@org.springframework.data.repository.query.Param("name") String name);
}
