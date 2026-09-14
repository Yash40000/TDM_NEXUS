package io.forgetdm.ai.requirement;

import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Deterministic guardrails for approved per-test extraction and generation contracts. */
@Component
public class RequirementCapabilityMatrix {
    private static final Set<String> TARGETS = Set.of(
            "DATABASE", "CSV", "XLSX", "JSON", "SQL_SCRIPT", "HTTP_API");
    private static final Set<String> OPERATORS = Set.of(
            "EQ", "NE", "GT", "GTE", "LT", "LTE", "IN", "NOT_IN", "LIKE",
            "IS_NULL", "IS_NOT_NULL", "BETWEEN");

    public record Assessment(RequirementContracts.Delivery delivery,
                             List<RequirementContracts.Finding> findings) {}

    public Assessment assess(RequirementContracts.DataRequirement requirement, int ordinal,
                             boolean criteriaMetadataValidated) {
        List<String> blockers = new ArrayList<>();
        List<RequirementContracts.Finding> findings = new ArrayList<>();
        String mode = upper(requirement.mode(), "EXTRACT");
        RequirementContracts.Delivery proposed = requirement.delivery();
        String target = upper(proposed == null ? null : proposed.targetType(), "DATABASE");

        if (!Set.of("EXTRACT", "GENERATE").contains(mode)) {
            block(blockers, findings, ordinal, "DATA_MODE_UNSUPPORTED",
                    "This test case requires an unsupported data operation: " + mode,
                    "Choose EXTRACT or GENERATE against published mappings; mixed operations require separate approved test cases");
        }

        if ("XML".equals(target) || containsXml(proposed)) {
            block(blockers, findings, ordinal, "XML_NOT_EXECUTABLE",
                    "XML/XSD delivery is not executable in the current output engine",
                    "Choose CSV, XLSX, JSON, SQL script, HTTP API for generated data, or database delivery");
        } else if (!TARGETS.contains(target)) {
            block(blockers, findings, ordinal, "OUTPUT_TARGET_UNSUPPORTED",
                    "The requested output target is not supported: " + target,
                    "Choose DATABASE, CSV, XLSX, JSON, SQL_SCRIPT, or HTTP_API");
        }

        String destination = text(proposed == null ? null : proposed.destination());
        if (Set.of("CSV", "XLSX", "JSON", "SQL_SCRIPT").contains(target)) {
            if (destination != null && destination.equalsIgnoreCase("Managed ForgeTDM artifact")) {
                destination = "Managed ForgeTDM artifact";
            } else {
                block(blockers, findings, ordinal, "FILE_RECEIVER_UNSUPPORTED",
                        "Downloadable output is available only through the managed ForgeTDM artifact vault",
                        "Choose the Managed ForgeTDM artifact destination; external buckets and paths are not configured receivers");
            }
        }
        if ("DATABASE".equals(target)) {
            block(blockers, findings, ordinal, "DATABASE_TARGET_UNPINNED",
                    "Requirement self-service delivers governed downloads rather than writing a database target",
                    "Choose XLSX, CSV, JSON, or SQL_SCRIPT in the managed artifact vault");
        }
        if ("HTTP_API".equals(target) && !safeHttps(destination)) {
            block(blockers, findings, ordinal, "HTTPS_ENDPOINT_REQUIRED",
                    "HTTP API delivery requires an explicit HTTPS endpoint",
                    "Provide an approved HTTPS receiver; allowlist and secret-reference checks occur before execution");
        }
        if ("HTTP_API".equals(target)) {
            block(blockers, findings, ordinal, "HTTP_RECEIVER_POLICY_UNRESOLVED",
                    "An HTTPS string in a requirement is not an approved or allowlisted HTTP receiver",
                    "Configure and validate the receiver, method, allowlist, idempotency, and secret-reference policy in a later governed phase");
        }
        if (destination != null && destination.toLowerCase(Locale.ROOT).contains("production")) {
            block(blockers, findings, ordinal, "PRODUCTION_DESTINATION_BLOCKED",
                    "A production destination cannot be approved from a self-service requirement plan",
                    "Select a governed non-production target");
        }

        RequirementContracts.Serialization serialization = canonicalSerialization(
                proposed == null ? null : proposed.serialization(), target, blockers, findings, ordinal);
        String fileName = text(proposed == null ? null : proposed.fileName());
        if (fileName != null && !safeArtifactName(fileName)) {
            block(blockers, findings, ordinal, "UNSAFE_ARTIFACT_NAME",
                    "Artifact names must be a bounded plain filename without paths, control characters, or unsafe filesystem/header characters",
                    "Provide a plain filename such as customer-test-data.xlsx; the managed vault chooses the physical path");
            fileName = null;
        }

        Long count = requirement.rootRecordCount();
        if (count == null || count < 1) {
            block(blockers, findings, ordinal, "ROOT_COUNT_REQUIRED",
                    "An exact positive root business-object count is required",
                    "Specify the number of root records required for this test case");
        } else if (count > 100_000L) {
            block(blockers, findings, ordinal, "ROOT_COUNT_LIMIT",
                    "The requested root count exceeds the governed extraction limit of 100,000",
                    "Reduce the count or use a separately governed large-volume workflow");
        }

        validateCriteria(requirement.criteriaOverlay(), criteriaMetadataValidated,
                ordinal, blockers, findings);
        if ("GENERATE".equals(mode) && requirement.criteriaOverlay() != null
                && !requirement.criteriaOverlay().criteria().isEmpty()) {
            block(blockers, findings, ordinal, "GENERATION_CRITERIA_REVIEW_REQUIRED",
                    "This generation case includes selection criteria that are not compiled into generator constraints",
                    "Have the publisher encode the required values in reviewed generation mappings; the criteria cannot be discarded or executed as a source filter");
        }
        if (!"INHERIT".equalsIgnoreCase(requirement.privacyMode())) {
            block(blockers, findings, ordinal, "PRIVACY_CONTROL_LOCKED",
                    "Self-service requesters cannot select masking, generation, or pass-through behavior",
                    "Inherit the field treatment frozen in the published Entity Architecture");
        }

        String canonicalMediaType = mediaType(target);
        String requestedMediaType = text(proposed == null ? null : proposed.mediaType());
        if (requestedMediaType != null && !requestedMediaType.equalsIgnoreCase(canonicalMediaType)) {
            block(blockers, findings, ordinal, "MEDIA_TYPE_MISMATCH",
                    "The requested media type does not match the selected output target",
                    "Use " + canonicalMediaType + " for " + target);
        }
        RequirementContracts.Delivery validated = new RequirementContracts.Delivery(
                target, destination, fileName, canonicalMediaType, serialization,
                blockers.isEmpty(), List.copyOf(blockers));
        return new Assessment(validated, List.copyOf(findings));
    }

    private RequirementContracts.Serialization canonicalSerialization(
            RequirementContracts.Serialization supplied, String target, List<String> blockers,
            List<RequirementContracts.Finding> findings, int ordinal) {
        String encoding = upper(supplied == null ? null : supplied.encoding(), "UTF-8").replace('_', '-');
        if (!"UTF-8".equals(encoding)) {
            block(blockers, findings, ordinal, "ENCODING_UNSUPPORTED",
                    "Only UTF-8 output encoding is supported", "Use UTF-8 encoding");
            encoding = "UTF-8";
        }
        String layout = upper(supplied == null ? null : supplied.jsonLayout(), "DOCUMENT");
        if (!Set.of("DOCUMENT", "ARRAY", "NDJSON").contains(layout)) {
            block(blockers, findings, ordinal, "JSON_LAYOUT_UNSUPPORTED",
                    "JSON layout must be DOCUMENT, ARRAY, or NDJSON", "Choose a supported JSON layout");
            layout = "DOCUMENT";
        }
        String delimiter = text(supplied == null ? null : supplied.delimiter());
        if (delimiter == null) delimiter = ",";
        if (delimiter.codePointCount(0, delimiter.length()) != 1 || delimiter.contains("\r") || delimiter.contains("\n")) {
            block(blockers, findings, ordinal, "DELIMITER_INVALID",
                    "CSV delimiter must be exactly one non-line-break character", "Provide one delimiter character");
            delimiter = ",";
        }
        String compression = upper(supplied == null ? null : supplied.compression(), "NONE");
        if (!Set.of("NONE", "ZIP", "AUTO").contains(compression)
                || (Set.of("XLSX", "SQL_SCRIPT", "HTTP_API").contains(target) && "ZIP".equals(compression))) {
            block(blockers, findings, ordinal, "COMPRESSION_UNSUPPORTED",
                    "The requested compression is not supported for " + target,
                    "Use NONE for XLSX, SQL script, and HTTP API output");
            compression = "NONE";
        }
        return new RequirementContracts.Serialization(encoding, layout, delimiter,
                supplied == null || supplied.includeHeader() == null ? Boolean.TRUE : supplied.includeHeader(),
                supplied == null || supplied.prettyPrint() == null ? Boolean.TRUE : supplied.prettyPrint(),
                compression);
    }

    private void validateCriteria(RequirementContracts.CriteriaOverlay overlay,
                                  boolean metadataValidated, int ordinal,
                                  List<String> blockers, List<RequirementContracts.Finding> findings) {
        if (overlay == null) return;
        if (!overlay.baseCriteriaPreserved()) {
            block(blockers, findings, ordinal, "BASE_CRITERIA_OVERRIDE_BLOCKED",
                    "A request overlay cannot remove or replace published Entity Architecture criteria",
                    "Preserve base criteria and add only request-scoped typed conditions");
        }
        if (!overlay.criteria().isEmpty() && !metadataValidated) {
            block(blockers, findings, ordinal, "CRITERIA_METADATA_VALIDATION_REQUIRED",
                    "Typed criteria remain proposal-only until every field is resolved against the pinned Entity Architecture version",
                    "Resolve an unambiguous published entity and choose fields from that version");
        }
        int index = 0;
        for (RequirementContracts.Criterion criterion : overlay.criteria()) {
            index++;
            String field = text(criterion.field());
            String operator = upper(criterion.operator(), "");
            if (field == null || !field.matches("[A-Za-z][A-Za-z0-9_.]{0,199}")) {
                block(blockers, findings, ordinal, "CRITERION_FIELD_INVALID",
                        "Criterion " + index + " has an unsafe or missing typed field",
                        "Select a field from the published Entity Architecture metadata");
            }
            if (!OPERATORS.contains(operator)) {
                block(blockers, findings, ordinal, "CRITERION_OPERATOR_INVALID",
                        "Criterion " + index + " uses an unsupported operator",
                        "Use a typed operator supported by the criteria compiler");
            }
            if (criterion.values().size() > 100) {
                block(blockers, findings, ordinal, "CRITERION_VALUE_LIMIT",
                        "Criterion " + index + " has more than 100 values",
                        "Use a smaller reviewed value set");
            }
            boolean hasScalar = text(criterion.value()) != null;
            int listValues = criterion.values().size();
            boolean wrongCardinality = switch (operator) {
                case "IS_NULL", "IS_NOT_NULL" -> hasScalar || listValues != 0;
                case "BETWEEN" -> hasScalar || listValues != 2;
                case "IN", "NOT_IN" -> hasScalar || listValues < 1;
                default -> OPERATORS.contains(operator) && (!hasScalar || listValues != 0);
            };
            if (wrongCardinality) {
                block(blockers, findings, ordinal, "CRITERION_CARDINALITY_INVALID",
                        "Criterion " + index + " has the wrong number of values for " + operator,
                        "Provide the operator's required scalar, list, range, or no-value shape");
            }
            if (criterion.negative() && "BETWEEN".equals(operator)) {
                block(blockers, findings, ordinal, "CRITERION_NEGATION_UNSUPPORTED",
                        "Criterion " + index + " requests NOT BETWEEN, which the bound criteria compiler does not support",
                        "Express the approved range as separate LT/GT conditions or remove the negation");
            }
            if (Set.of("IN", "NOT_IN").contains(operator)
                    && criterion.values().stream().anyMatch(value -> value.contains(","))) {
                block(blockers, findings, ordinal, "CRITERION_LIST_VALUE_AMBIGUOUS",
                        "Criterion " + index + " contains a comma inside a list value",
                        "Use values without embedded commas until structured list binding is available");
            }
            if ((criterion.value() != null && criterion.value().length() > 2000)
                    || criterion.values().stream().anyMatch(value -> value.length() > 2000)) {
                block(blockers, findings, ordinal, "CRITERION_VALUE_TOO_LONG",
                        "Criterion " + index + " contains a value longer than 2,000 characters",
                        "Use bounded typed values; raw expressions are not accepted");
            }
        }
    }

    private static boolean containsXml(RequirementContracts.Delivery delivery) {
        if (delivery == null) return false;
        String mediaType = text(delivery.mediaType());
        if (mediaType != null) {
            String normalized = mediaType.toLowerCase(Locale.ROOT).split(";", 2)[0].trim();
            if ("application/xml".equals(normalized) || "text/xml".equals(normalized)
                    || normalized.endsWith("+xml")) return true;
        }
        return upper(delivery.fileName(), "").endsWith(".XML");
    }

    private static boolean safeArtifactName(String value) {
        if (value == null || value.isBlank() || value.length() > 240 || !value.equals(value.trim())
                || value.equals(".") || value.equals("..") || value.contains("..")) {
            return false;
        }
        for (int offset = 0; offset < value.length();) {
            int codePoint = value.codePointAt(offset);
            if (Character.isISOControl(codePoint) || "/\\:*?\"<>|".indexOf(codePoint) >= 0) return false;
            offset += Character.charCount(codePoint);
        }
        return true;
    }

    /** Syntax-only check. Passing this method never authorizes network access or satisfies SSRF policy. */
    private static boolean safeHttps(String value) {
        if (value == null) return false;
        try {
            URI uri = URI.create(value);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                    && uri.getUserInfo() == null && uri.getQuery() == null && uri.getFragment() == null;
        } catch (Exception ignored) { return false; }
    }

    private static String mediaType(String target) {
        return switch (target) {
            case "CSV" -> "text/csv";
            case "XLSX" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            case "JSON", "HTTP_API" -> "application/json";
            case "SQL_SCRIPT" -> "application/sql";
            default -> "application/vnd.forgetdm.database-rows";
        };
    }

    private static void block(List<String> blockers, List<RequirementContracts.Finding> findings,
                              int ordinal, String code, String message, String remediation) {
        if (!blockers.contains(message)) blockers.add(message);
        findings.add(new RequirementContracts.Finding("CAP-" + ordinal + "-" + code,
                "BLOCKER", code, message, remediation, "POLICY_REVIEW"));
    }

    private static String upper(String value, String fallback) {
        String text = text(value); return text == null ? fallback : text.toUpperCase(Locale.ROOT);
    }

    private static String text(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
