package io.forgetdm.ai.requirement.connector;

import io.forgetdm.common.ApiException;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Component
public class RequirementConnectorRegistry {
    private final Map<String, RequirementConnectorAdapter> adapters;

    public RequirementConnectorRegistry(List<RequirementConnectorAdapter> values) {
        Map<String, RequirementConnectorAdapter> mapped = new LinkedHashMap<>();
        for (RequirementConnectorAdapter adapter : values) {
            String key = normalize(adapter.provider());
            if (mapped.put(key, adapter) != null)
                throw new IllegalStateException("Duplicate requirement connector adapter " + key);
        }
        this.adapters = Map.copyOf(mapped);
    }

    public RequirementConnectorAdapter require(String provider) {
        RequirementConnectorAdapter adapter = adapters.get(normalize(provider));
        if (adapter == null) throw ApiException.bad("Unsupported remote requirement connector provider");
        return adapter;
    }

    public List<RequirementConnectorAdapter> all() { return adapters.values().stream().toList(); }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT).replace('-', '_');
    }
}
