package io.forgetdm.policy;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.core.mask.MaskingEngine;
import io.forgetdm.provision.ValueListService;
import io.forgetdm.security.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
class AddressGroupPolicyTest {
 @Test void multiColumnRulesShareAddressSourceAndSemanticDomain() {
  var policies=mock(MaskingPolicyRepository.class);var rules=mock(MaskingRuleRepository.class);
  var policy=new MaskingPolicyEntity();policy.setName("Address group test");
  when(policies.findById(1L)).thenReturn(Optional.of(policy));when(rules.findByPolicyId(1L)).thenReturn(List.of());
  when(rules.save(any())).thenAnswer(call->call.getArgument(0));
  var controller=new PolicyController(policies,rules,new MaskingEngine("test-only"),mock(AuditService.class),mock(ValueListService.class),mock(OwnershipGuard.class),mock(GovernedReferenceGuard.class));
  var saved=controller.addressGroup(1L,new PolicyController.AddressGroupRequest("DEMO","ADDRESSES","SOURCE=LINE1",Map.of("LINE1","LINE1","FULL_ADDRESS","FULL")));
  assertEquals(2,saved.size());
  for(var rule:saved){assertEquals("ADDRESS_IN",rule.getFunction());assertEquals("SOURCE=LINE1",rule.getParam2());assertEquals("addr.in",rule.getSemanticSalt());assertEquals(1L,rule.getPolicyId());}
 }
 @Test void missingMatchingSourceIsRejectedWithoutSaving() {
  var policies=mock(MaskingPolicyRepository.class);var rules=mock(MaskingRuleRepository.class);
  when(policies.findById(1L)).thenReturn(Optional.of(new MaskingPolicyEntity()));
  var controller=new PolicyController(policies,rules,new MaskingEngine("test-only"),mock(AuditService.class),mock(ValueListService.class),mock(OwnershipGuard.class),mock(GovernedReferenceGuard.class));
  assertThrows(ApiException.class,()->controller.addressGroup(1L,new PolicyController.AddressGroupRequest("DEMO","ADDRESSES","GROUP=home",Map.of("LINE1","LINE1"))));
  verify(rules,never()).save(any());
 }
}
