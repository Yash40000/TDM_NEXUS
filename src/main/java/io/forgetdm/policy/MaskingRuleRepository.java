package io.forgetdm.policy;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface MaskingRuleRepository extends JpaRepository<MaskingRuleEntity, Long> {
    List<MaskingRuleEntity> findByPolicyId(Long policyId);
    void deleteByPolicyId(Long policyId);
    @org.springframework.data.jpa.repository.Query("select r from MaskingRuleEntity r where upper(r.function) = 'SCRIPT' and lower(trim(r.param1)) = lower(:name)")
    List<MaskingRuleEntity> findScriptReferences(@org.springframework.data.repository.query.Param("name") String name);
}
