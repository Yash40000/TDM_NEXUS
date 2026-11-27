package io.forgetdm.policy;

import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.core.mask.MaskContext;
import io.forgetdm.core.mask.MaskFunction;
import io.forgetdm.core.mask.MaskingEngine;
import io.forgetdm.core.mask.MaskingRuleValidator;
import io.forgetdm.core.mask.StructuredMaskingCodec;
import io.forgetdm.provision.ValueListService;
import io.forgetdm.security.AccessPrincipal;
import io.forgetdm.security.GovernedReferenceGuard;
import io.forgetdm.security.OwnershipGuard;
import jakarta.transaction.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@RestController
@RequestMapping("/api/policies")
public class PolicyController {
    private final MaskingPolicyRepository policies;
    private final MaskingRuleRepository rules;
    private final MaskingEngine engine;
    private final AuditService audit;
    private final ValueListService valueLists;
    private final OwnershipGuard ownership;
    private final GovernedReferenceGuard references;

    public PolicyController(MaskingPolicyRepository policies, MaskingRuleRepository rules,
                            MaskingEngine engine, AuditService audit, ValueListService valueLists,
                            OwnershipGuard ownership, GovernedReferenceGuard references) {
        this.policies = policies; this.rules = rules; this.engine = engine; this.audit = audit; this.valueLists = valueLists;
        this.ownership = ownership;
        this.references = references;
    }

    /** Tenant-scoped: callers only see policies they own, their group owns, or that are SHARED. */
    @GetMapping public List<MaskingPolicyEntity> list(@RequestParam(required = false) Long dataSourceId,
                                                      @RequestParam(required = false) String schema) {
        references.dataSource(dataSourceId);
        List<MaskingPolicyEntity> found = (dataSourceId != null && schema != null && !schema.isBlank())
                ? policies.findByDataSourceIdAndSchemaName(dataSourceId, schema)
                : policies.findAll();
        return found.stream()
                .filter(p -> ownership.canSee(p.getOwnerUserId(), p.getOwnerGroupId(), p.getVisibility()))
                .filter(p -> references.canSeeDataSource(p.getDataSourceId()))
                .toList();
    }

    /** Visible scalar policy references only, not a complete inventory of job/structured references. */
    @GetMapping("/script-references")
    public List<Map<String, Object>> scriptReferences(@RequestParam String name) {
        Map<Long, String> visible = list(null, null).stream().collect(java.util.stream.Collectors.toMap(
                MaskingPolicyEntity::getId, MaskingPolicyEntity::getName));
        return rules.findScriptReferences(name.trim()).stream().filter(r -> visible.containsKey(r.getPolicyId()))
                .map(r -> Map.<String, Object>of("policyId", r.getPolicyId(), "policyName", visible.get(r.getPolicyId()),
                        "table", r.getTableName(), "column", r.getColumnName())).toList();
    }

    @PostMapping public MaskingPolicyEntity create(@RequestBody MaskingPolicyEntity p) {
        p.setName(PolicyNameRules.normalize(p.getName()));
        references.dataSource(p.getDataSourceId());
        policies.findByNameIgnoreCase(p.getName()).ifPresent(existing -> {
            throw ApiException.conflict("A policy named '" + p.getName() + "' already exists");
        });
        p.setOwnerUserId(ownership.defaultOwnerUserId());
        p.setOwnerUsername(ownership.defaultOwnerUsername());
        p.setOwnerGroupId(ownership.defaultOwnerGroupId());
        if (p.getVisibility() == null || p.getVisibility().isBlank()) p.setVisibility(ownership.defaultVisibility());
        MaskingPolicyEntity saved = policies.save(p);
        audit.record(ownership.caller().map(AccessPrincipal::username).orElse("system"),
                "POLICY_CREATED", "MASKING", "policy", String.valueOf(saved.getId()), saved.getName(),
                "SUCCESS", saved.getName(), null);
        return saved;
    }

    /** Update policy metadata without replacing its rules or ownership. */
    @PutMapping("/{id}")
    @Transactional
    public MaskingPolicyEntity update(@PathVariable Long id, @RequestBody MaskingPolicyEntity body) {
        MaskingPolicyEntity policy = requireVisiblePolicy(id);
        if (body.getName() != null && !body.getName().isBlank()) {
            String name = PolicyNameRules.normalize(body.getName());
            policies.findByNameIgnoreCase(name).ifPresent(existing -> {
                if (!existing.getId().equals(id)) {
                    throw ApiException.conflict("A policy named '" + name + "' already exists");
                }
            });
            policy.setName(name);
        }
        if (body.getDescription() != null) policy.setDescription(body.getDescription());
        if (body.getDataSourceId() != null) {
            references.dataSource(body.getDataSourceId());
            policy.setDataSourceId(body.getDataSourceId());
        }
        if (body.getSchemaName() != null) policy.setSchemaName(emptyToNull(body.getSchemaName()));
        if (body.getVisibility() != null && !body.getVisibility().isBlank()) {
            String visibility = body.getVisibility().trim().toUpperCase(Locale.ROOT);
            if (!List.of(OwnershipGuard.PRIVATE, OwnershipGuard.GROUP, OwnershipGuard.SHARED).contains(visibility)) {
                throw ApiException.bad("Visibility must be PRIVATE, GROUP, or SHARED");
            }
            policy.setVisibility(visibility);
        }
        MaskingPolicyEntity saved = policies.save(policy);
        audit.record(currentActor(), "POLICY_UPDATED", "MASKING", "policy", String.valueOf(id),
                saved.getName(), "SUCCESS", "Updated masking policy", null);
        return saved;
    }

    @DeleteMapping("/{id}")
    @Transactional
    public void delete(@PathVariable Long id) {
        MaskingPolicyEntity policy = requireVisiblePolicy(id);
        rules.deleteByPolicyId(id);
        policies.deleteById(id);
        audit.record(currentActor(),
                "POLICY_DELETED", "MASKING", "policy", String.valueOf(id), policy.getName(),
                "SUCCESS", "id=" + id + " name=" + policy.getName(), null);
    }

    @GetMapping("/{id}/rules") public List<MaskingRuleEntity> rules(@PathVariable Long id) {
        requireVisiblePolicy(id);
        return rules.findByPolicyId(id);
    }

    /** Object-level tenancy check: the route permission alone must not grant another group's policy. */
    private MaskingPolicyEntity requireVisiblePolicy(Long id) {
        MaskingPolicyEntity policy = policies.findById(id)
                .orElseThrow(() -> ApiException.notFound("Policy " + id + " not found"));
        ownership.assertCanSee("policy", id, policy.getOwnerUserId(), policy.getOwnerGroupId(), policy.getVisibility());
        return policy;
    }

    public record AddressGroupRequest(String schemaName, String tableName, String options, Map<String,String> columns) {}

    @PostMapping("/{id}/address-group")
    @Transactional
    public List<MaskingRuleEntity> addressGroup(@PathVariable Long id, @RequestBody AddressGroupRequest body) {
        requireVisiblePolicy(id);
        if (body.tableName() == null || !body.tableName().matches("[A-Za-z_][A-Za-z0-9_$#]{0,127}")
                || body.columns() == null || body.columns().isEmpty() || body.columns().size() > 32)
            throw ApiException.bad("Choose a table and 1–32 address output columns");
        if (body.options() == null || body.options().isBlank()) throw ApiException.bad("Choose an address matching column");
        var sample = new MaskContext(1);
        for (String token : body.options().split(";")) {
            String[] pair=token.split("=",2);
            if(pair.length==2 && Set.of("SOURCE","KEY","PARTS").contains(pair[0].trim().toUpperCase(Locale.ROOT)))
                for(String column:pair[1].split(",")) sample.row.put(column.trim().toLowerCase(Locale.ROOT),"Fictional address");
        }
        try { engine.mask(MaskFunction.ADDRESS_IN,"addr.in","fictional","FULL",body.options(),sample); }
        catch(IllegalArgumentException ex) { throw ApiException.bad(ex.getMessage()); }
        var existing = rules.findByPolicyId(id);
        var saved = new java.util.ArrayList<MaskingRuleEntity>();
        var seen = new java.util.HashSet<String>();
        for (var output : body.columns().entrySet()) {
            if (output.getKey() == null || !output.getKey().matches("[A-Za-z_][A-Za-z0-9_$#]{0,127}")
                    || !seen.add(output.getKey().toLowerCase(Locale.ROOT)) || output.getValue() == null
                    || !Set.of("FULL","LINE1","LINE2","CITY","STATE","PIN","COUNTRY").contains(output.getValue()))
                throw ApiException.bad("Choose valid, distinct output columns and address components");
            validateRuleConfig(MaskFunction.ADDRESS_IN,output.getValue(),body.options());
            var matches = existing.stream().filter(rule -> java.util.Objects.equals(emptyToNull(rule.getSchemaName()),emptyToNull(body.schemaName()))
                    && rule.getTableName().equalsIgnoreCase(body.tableName()) && rule.getColumnName().equalsIgnoreCase(output.getKey())).toList();
            if (matches.size()>1) throw ApiException.bad("Remove duplicate policy rules for " + output.getKey() + " first");
            if (!matches.isEmpty()) {
                if (matches.get(0).getStructuredConfig()!=null) throw ApiException.bad("Cannot replace a structured-container rule with an address component");
                saved.add(updateRule(matches.get(0).getId(),Map.of("function","ADDRESS_IN","param1",output.getValue(),"param2",body.options(),"semanticSalt","addr.in")));
            } else {
                var rule = new MaskingRuleEntity(); rule.setSchemaName(body.schemaName());rule.setTableName(body.tableName());rule.setColumnName(output.getKey());
                rule.setFunction("ADDRESS_IN");rule.setParam1(output.getValue());rule.setParam2(body.options());rule.setSemanticSalt("addr.in");
                saved.add(addRule(id,rule));
            }
        }
        return saved;
    }

    @PostMapping("/{id}/rules") public MaskingRuleEntity addRule(@PathVariable Long id, @RequestBody MaskingRuleEntity r) {
        MaskingPolicyEntity policy = requireVisiblePolicy(id);
        MaskFunction fn = parseFunction(r.getFunction());
        r.setFunction(fn.name());
        r.setParam1(emptyToNull(r.getParam1()));
        r.setParam2(emptyToNull(r.getParam2()));
        validateRuleConfig(fn, r.getParam1(), r.getParam2());
        validateLookupReference(fn, r.getParam1());
        validateLookupConfiguration(fn, r.getParam1(), r.getParam2());
        validateStructuredConfig(r.getStructuredConfig());
        r.setPolicyId(id);
        MaskingRuleEntity saved = rules.save(r);
        audit.record(currentActor(), "POLICY_RULE_CREATED", "MASKING", "policy-rule",
                String.valueOf(saved.getId()), r.getTableName() + "." + r.getColumnName(), "SUCCESS",
                "Added rule to policy " + policy.getName(), "{\"policyId\":" + id + "}");
        return saved;
    }

    /** Edit an existing rule in place — change function and/or params without delete+re-add. */
    @PatchMapping("/rules/{ruleId}")
    public MaskingRuleEntity updateRule(@PathVariable Long ruleId, @RequestBody Map<String, String> body) {
        MaskingRuleEntity r = rules.findById(ruleId)
                .orElseThrow(() -> ApiException.notFound("Rule " + ruleId + " not found"));
        MaskingPolicyEntity policy = requireVisiblePolicy(r.getPolicyId());   // a rule inherits its policy's tenancy
        if (body.containsKey("function") && body.get("function") != null && !body.get("function").isBlank()) {
            validateFunction(body.get("function"));
            r.setFunction(body.get("function").trim().toUpperCase());
        }
        if (body.containsKey("param1")) r.setParam1(emptyToNull(body.get("param1")));
        if (body.containsKey("param2")) r.setParam2(emptyToNull(body.get("param2")));
        if (body.containsKey("semanticSalt")) r.setSemanticSalt(emptyToNull(body.get("semanticSalt")));
        if (body.containsKey("structuredConfig")) r.setStructuredConfig(emptyToNull(body.get("structuredConfig")));
        MaskFunction effectiveFunction = parseFunction(r.getFunction());
        validateRuleConfig(effectiveFunction, r.getParam1(), r.getParam2());
        validateLookupReference(effectiveFunction, r.getParam1());
        validateLookupConfiguration(effectiveFunction, r.getParam1(), r.getParam2());
        validateStructuredConfig(r.getStructuredConfig());
        MaskingRuleEntity saved = rules.save(r);
        audit.record(currentActor(), "POLICY_RULE_UPDATED", "MASKING", "policy-rule",
                String.valueOf(saved.getId()), r.getTableName() + "." + r.getColumnName(), "SUCCESS",
                "Updated rule in policy " + policy.getName(), "{\"policyId\":" + r.getPolicyId() + "}");
        return saved;
    }

    private static String emptyToNull(String s) { return s == null || s.isBlank() ? null : s; }

    private void validateStructuredConfig(String configJson) {
        if (configJson == null || configJson.isBlank()) return;
        try {
            StructuredMaskingCodec.Config config = StructuredMaskingCodec.decode(configJson);
            String format = String.valueOf(config.format()).trim().toUpperCase(Locale.ROOT);
            if (!Set.of("XML", "TEMENOS").contains(format)) {
                throw new IllegalArgumentException("format must be XML or TEMENOS");
            }
            if (config.rules().size() > 256) {
                throw new IllegalArgumentException("no more than 256 leaf rules are allowed");
            }
            Set<String> selectors = new java.util.HashSet<>();
            for (StructuredMaskingCodec.RuleSpec leaf : config.rules()) {
                if (leaf.selector() == null || leaf.selector().isBlank()) {
                    throw new IllegalArgumentException("every leaf rule requires a selector");
                }
                String normalizedSelector = StructuredMaskingCodec.normalize(leaf.selector());
                if (!selectors.add(normalizedSelector)) {
                    throw new IllegalArgumentException("duplicate selector " + normalizedSelector);
                }
                MaskFunction function = parseFunction(leaf.function());
                validateRuleConfig(function, emptyToNull(leaf.param1()), emptyToNull(leaf.param2()));
                validateLookupReference(function, emptyToNull(leaf.param1()));
                validateLookupConfiguration(function, emptyToNull(leaf.param1()), emptyToNull(leaf.param2()));
            }
        } catch (ApiException e) {
            throw e;
        } catch (IllegalArgumentException e) {
            throw ApiException.bad("Invalid structured masking configuration: " + e.getMessage());
        }
    }

    @DeleteMapping("/rules/{ruleId}") public void deleteRule(@PathVariable Long ruleId) {
        MaskingRuleEntity rule = rules.findById(ruleId)
                .orElseThrow(() -> ApiException.notFound("Rule " + ruleId + " not found"));
        MaskingPolicyEntity policy = requireVisiblePolicy(rule.getPolicyId());
        rules.deleteById(ruleId);
        audit.record(currentActor(), "POLICY_RULE_DELETED", "MASKING", "policy-rule",
                String.valueOf(ruleId), rule.getTableName() + "." + rule.getColumnName(), "SUCCESS",
                "Deleted rule from policy " + policy.getName(), "{\"policyId\":" + rule.getPolicyId() + "}");
    }

    private String currentActor() {
        return ownership.caller().map(AccessPrincipal::username).orElse("system");
    }

    @GetMapping("/functions") public List<String> functions() {
        return Arrays.stream(MaskFunction.values()).map(Enum::name).toList();
    }

    @GetMapping("/lookup-references") public List<String> lookupReferences() {
        return valueLists.maskingLookupReferences();
    }

    /** Masking Studio: live preview of any function against a sample value.
     *  Optional body.seed re-keys determinism the same way job spec.maskingSeed does. */
    @PostMapping("/preview")
    public Map<String, String> preview(@RequestBody Map<String, String> body) {
        String structuredConfig = emptyToNull(body.get("structuredConfig"));
        String value = body.get("value");
        if (structuredConfig != null) {
            try {
                String masked = engine.withSeed(body.get("seed"))
                        .maskStructured(structuredConfig, value, new MaskContext(1));
                return previewResponse(value, masked);
            } catch (IllegalArgumentException | IllegalStateException e) {
                throw ApiException.bad("Invalid structured masking configuration: " + e.getMessage());
            }
        }
        MaskFunction fn = parseFunction(body.get("function"));
        String param1 = emptyToNull(body.get("param1"));
        String param2 = emptyToNull(body.get("param2"));
        validateRuleConfig(fn, param1, param2);
        validateLookupReference(fn, param1);
        validateLookupConfiguration(fn, param1, param2);
        try {
            MaskContext context = new MaskContext(1);
            if (fn == MaskFunction.ADDRESS_IN || fn == MaskFunction.ADDRESS_US) {
                // Explicit fictional context supplied by the preview form; never query a source row.
                body.forEach((key, sample) -> {
                    if (key.startsWith("field.")) context.row.put(key.substring(6).toLowerCase(java.util.Locale.ROOT), sample);
                });
            }
            if (fn == MaskFunction.DERIVED) {
                // A single-value preview has no row: show each referenced field as a sample value
                // ("field.<name>" in the body) or as a [name] placeholder, so the shape is visible.
                for (String field : io.forgetdm.core.expr.FieldTemplate.compile(param1).fields()) {
                    String sample = body.get("field." + field);
                    context.masked.put(field.toLowerCase(java.util.Locale.ROOT), sample != null ? sample : "[" + field + "]");
                }
            }
            String masked = engine.withSeed(body.get("seed")).mask(fn, body.getOrDefault("salt", previewSalt(fn)),
                    value, param1, param2, context);
            return previewResponse(value, masked);
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw ApiException.bad("Invalid " + fn.name() + " configuration: " + e.getMessage());
        }
    }

    private static void validateFunction(String fn) { parseFunction(fn); }

    // Preserve JSON null, empty strings and literal "(null)" as distinct values.
    static Map<String, String> previewResponse(String original, String masked) {
        Map<String, String> response = new java.util.LinkedHashMap<>();
        response.put("original", original);
        response.put("masked", masked);
        return response;
    }

    private static MaskFunction parseFunction(String fn) {
        try { return MaskFunction.valueOf(String.valueOf(fn).trim().toUpperCase(Locale.ROOT)); }
        catch (Exception e) { throw ApiException.bad("Unknown masking function: " + fn); }
    }

    static void validateRuleConfig(MaskFunction fn, String param1, String param2) {
        MaskingRuleValidator.validate(fn, param1, param2);
    }

    private void validateLookupReference(MaskFunction fn, String param1) {
        if (fn != MaskFunction.SECURE_LOOKUP && fn != MaskFunction.DIRECT_LOOKUP && fn != MaskFunction.HASH_LOOKUP) return;
        if (param1 == null || !param1.trim().startsWith("@")) return;
        String reference = param1.trim().toLowerCase(Locale.ROOT);
        if (fn == MaskFunction.DIRECT_LOOKUP && reference.startsWith("@lookup:hash:"))
            throw ApiException.bad("DIRECT_LOOKUP needs an @lookup:direct:name reference");
        if (fn == MaskFunction.HASH_LOOKUP && reference.startsWith("@lookup:direct:"))
            throw ApiException.bad("HASH_LOOKUP needs an @lookup:hash:name reference");
        if (fn == MaskFunction.SECURE_LOOKUP && reference.startsWith("@lookup:"))
            throw ApiException.bad("SECURE_LOOKUP uses a regular @value-list; use DIRECT_LOOKUP or HASH_LOOKUP for relational lookups");
        valueLists.validateMaskingReference(param1);
    }

    private void validateLookupConfiguration(MaskFunction fn, String param1, String param2) {
        try { engine.validateLookupConfiguration(fn, param1, param2); }
        catch (ApiException e) { throw e; }
        catch (IllegalArgumentException | IllegalStateException e) {
            throw ApiException.bad("Invalid " + fn.name() + " configuration: " + e.getMessage());
        }
    }

    private static String previewSalt(MaskFunction fn) {
        return switch (fn) {
            case FIRST_NAME -> "name.first";
            case MIDDLE_NAME -> "name.middle";
            case LAST_NAME -> "name.last";
            case FULL_NAME -> "name.full";
            case EMAIL -> "email";
            case SSN -> "ssn";
            case CREDIT_CARD -> "ccn";
            case PHONE -> "phone";
            case CITY_STATE_ZIP -> "geo";
            case ADDRESS_STREET -> "addr";
            case ADDRESS_US -> "addr.us";
            case ADDRESS_IN -> "addr.in";
            case COMPANY -> "company";
            case DOB_AGE_BAND -> "dob";
            case BANK_ACCOUNT -> "bank.account";
            case IBAN -> "iban";
            case SWIFT_BIC -> "swift.bic";
            case ABA_ROUTING -> "routing.aba";
            case NATIONAL_ID -> "national.id";
            case IP_ADDRESS -> "network.ip";
            case MAC_ADDRESS -> "network.mac";
            case HASH_LOOKUP -> "lookup.hash";
            case DIRECT_LOOKUP -> "lookup.direct";
            default -> "preview";
        };
    }
}
