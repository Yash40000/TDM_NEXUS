package io.forgetdm.ai.requirement.connector;

import io.forgetdm.common.ApiException;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Resolves deployment-owned credential aliases without exposing secret-reference plumbing to APIs. */
public interface RequirementConnectorCredentialResolver {
    List<String> aliasesFor(String provider);
    boolean configured(String alias, String provider);
    String resolve(String alias, String provider);

    @Component
    class EnvironmentResolver implements RequirementConnectorCredentialResolver {
        private final RequirementConnectorProperties properties;

        public EnvironmentResolver(RequirementConnectorProperties properties) {
            this.properties = properties;
        }

        @Override
        public List<String> aliasesFor(String provider) {
            String normalized = normalizeProvider(provider);
            return properties.getCredentials().entrySet().stream()
                    .filter(entry -> providerAllowed(entry.getValue(), normalized))
                    .filter(entry -> validAlias(entry.getKey()))
                    .map(java.util.Map.Entry::getKey)
                    .sorted(Comparator.naturalOrder()).toList();
        }

        @Override
        public boolean configured(String alias, String provider) {
            if (!validAlias(alias)) return false;
            RequirementConnectorProperties.CredentialAlias binding = properties.getCredentials().get(alias);
            if (binding == null || !providerAllowed(binding, normalizeProvider(provider))) return false;
            String variable = binding.getEnvironmentVariable();
            return validEnvironmentVariable(variable) && present(System.getenv(variable));
        }

        @Override
        public String resolve(String alias, String provider) {
            if (!validAlias(alias)) throw ApiException.bad("A configured credential alias is required");
            RequirementConnectorProperties.CredentialAlias binding = properties.getCredentials().get(alias);
            String normalized = normalizeProvider(provider);
            if (binding == null || !providerAllowed(binding, normalized))
                throw ApiException.bad("Credential alias is not approved for " + normalized);
            String variable = binding.getEnvironmentVariable();
            if (!validEnvironmentVariable(variable))
                throw ApiException.bad("Credential alias is not bound to a valid deployment secret reference");
            String value = System.getenv(variable);
            if (!present(value)) throw ApiException.bad("Credential alias is not available in this deployment");
            if (value.length() > 16_384) throw ApiException.bad("Resolved connector credential exceeds the safety limit");
            return value;
        }

        private static boolean providerAllowed(RequirementConnectorProperties.CredentialAlias binding,
                                               String provider) {
            return binding != null && binding.getProviders().stream()
                    .map(EnvironmentResolver::normalizeProvider).anyMatch(provider::equals);
        }

        private static boolean validAlias(String value) {
            return value != null && value.matches("[A-Z][A-Z0-9_-]{2,79}");
        }

        private static boolean validEnvironmentVariable(String value) {
            return value != null && value.matches("[A-Z][A-Z0-9_]{2,119}");
        }

        private static boolean present(String value) { return value != null && !value.isBlank(); }
        private static String normalizeProvider(String value) {
            return value == null ? "" : value.trim().toUpperCase(Locale.ROOT).replace('-', '_');
        }
    }
}
