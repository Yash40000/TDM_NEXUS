package io.forgetdm.businessentity;

import io.forgetdm.common.ApiException;
import io.forgetdm.core.mask.MaskContext;
import io.forgetdm.core.mask.MaskFunction;
import io.forgetdm.core.mask.MaskingEngine;
import io.forgetdm.core.mask.MaskingRuleValidator;
import io.forgetdm.core.synth.Generators;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;

/** Bounded illustrative computation only: no datasource, model, script or governed lookup providers. */
@Service
public class EntityRulePreviewService {
    public record Request(String kind, String name, String param1, String param2, String dataType,
                          List<String> samples, Integer count, Long seed) {}
    public record Sample(String input, String output) {}
    public record Response(String kind, String name, String status, String message,
                           List<Sample> samples, List<String> warnings) {}

    private static final String PREVIEW_WARNING = "Illustrative local samples only. No source data was fetched or written. Production identity domains, seeds, relationships and constraints are validated separately.";
    // Public fixture key intentionally cannot reveal or reproduce a production masking secret.
    private final MaskingEngine exampleEngine = new MaskingEngine("forgetdm-rule-catalog-illustration-v1");
    private final EntityRuleCatalogService catalog;

    public EntityRulePreviewService(EntityRuleCatalogService catalog) {
        this.catalog = catalog;
    }

    public Response preview(Request request) {
        if (request == null) throw ApiException.bad("A rule preview request is required");
        EntityRuleCatalogService.Item rule = catalog.requireItem(request.kind(), request.name(), request.dataType());
        String param1 = parameter(request.param1());
        String param2 = parameter(request.param2());
        int count = request.count() == null ? 3 : request.count();
        if (count < 1 || count > 5) throw ApiException.bad("Preview count must be between 1 and 5");
        if (request.samples() != null) {
            if (request.samples().size() > 5) throw ApiException.bad("Preview accepts at most 5 input samples");
            for (String sample : request.samples()) {
                if (sample != null && sample.length() > 256) throw ApiException.bad("Each input sample is limited to 256 characters");
            }
        }
        if (rule.compatibility().equals("INCOMPATIBLE")) return unavailable(rule, "INCOMPATIBLE", rule.compatibilityReason());
        if (!rule.readiness().equals("AVAILABLE")) return unavailable(rule, rule.readiness(), rule.readinessReason());
        // EMAIL accepts seed-list paths in the full governed policy API. This endpoint must never
        // resolve an arbitrary list or expose an uploaded list through the global seed-list cache.
        if (rule.kind().equals("MASK") && rule.name().equals("EMAIL") && param1 != null
                && param1.toLowerCase(Locale.ROOT).endsWith(".txt")) {
            return unavailable(rule, "CONTEXT_REQUIRED", "Custom seed lists must be validated through the governed masking policy; they are not read by this preview.");
        }

        List<Sample> examples = new ArrayList<>();
        try {
            if (rule.kind().equals("MASK")) {
                MaskFunction function = MaskFunction.valueOf(rule.name());
                MaskingRuleValidator.validate(function, param1, param2);
                List<String> inputs = request.samples();
                if (inputs == null || inputs.isEmpty()) {
                    String fixture = rule.example().isBlank() ? "Example-1234" : rule.example();
                    inputs = java.util.Collections.nCopies(count, fixture);
                }
                MaskingEngine seeded = exampleEngine.withSeed(String.valueOf(request.seed() == null ? 42L : request.seed()));
                for (int index = 0; index < inputs.size(); index++) {
                    String input = inputs.get(index);
                    String output = seeded.mask(function, "catalog-preview:" + rule.name(), input,
                            param1, param2, new MaskContext(index + 1));
                    examples.add(new Sample(input, boundedOutput(output)));
                }
            } else {
                Generators.validateConfiguration(rule.name(), param1, param2);
                boundPreviewWork(rule.name(), param1);
                long seed = request.seed() == null ? 42L : request.seed();
                var generator = Generators.of(rule.name(), param1, param2, seed, "catalog-preview:" + rule.name());
                Random random = new Random(seed);
                for (int index = 0; index < count; index++) {
                    examples.add(new Sample(null, boundedOutput(generator.apply(index + 1L, random))));
                }
            }
        } catch (ApiException e) {
            throw e;
        } catch (IllegalArgumentException | IllegalStateException | ArithmeticException e) {
            throw ApiException.bad("The rule could not produce a valid preview. Check its parameters and sample format.");
        }
        List<String> warnings = new ArrayList<>();
        warnings.add(PREVIEW_WARNING);
        if (rule.compatibility().equals("REVIEW")) warnings.add(rule.compatibilityReason());
        if (rule.kind().equals("GENERATE") && Set.of("DOB_ADULT", "DATE_OF_BIRTH", "CARD_EXPIRY", "DATE_RECENT", "DATE_FUTURE", "TIMESTAMP_RECENT").contains(rule.name())) {
            warnings.add("This generator uses the current clock; a repeated seed alone does not freeze the reference date.");
        }
        return new Response(rule.kind(), rule.name(), "PREVIEWED", "Computed " + examples.size() + " illustrative sample(s).", List.copyOf(examples), List.copyOf(warnings));
    }

    private static void boundPreviewWork(String name, String param1) {
        if (param1 == null) return;
        int max = switch (name) {
            case "ALPHA", "ALPHANUMERIC", "NUMERIC_STRING", "ACCOUNT_NUMBER", "PADDED_SEQUENCE" -> 256;
            case "LOREM_SENTENCE" -> 50;
            default -> 0;
        };
        if (max > 0 && Integer.parseInt(param1) > max) throw ApiException.bad("For a quick preview, " + name + " param1 must be at most " + max);
    }

    private static String boundedOutput(String output) {
        if (output != null && output.length() > 4096) throw ApiException.bad("Preview output exceeded the 4096-character limit");
        return output;
    }

    private static String parameter(String value) {
        if (value == null || value.isBlank()) return null;
        return EntityRuleCatalogService.bounded(value, 2048, "Rule parameter");
    }

    private static Response unavailable(EntityRuleCatalogService.Item rule, String status, String reason) {
        return new Response(rule.kind(), rule.name(), status, reason, List.of(), List.of(PREVIEW_WARNING));
    }
}
