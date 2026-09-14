package io.forgetdm.apiflow;

import com.fasterxml.jackson.annotation.JsonIgnoreType;
import io.forgetdm.common.ApiException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Launch-only credentials. Never put this object in a definition, checkpoint or audit event. */
@JsonIgnoreType
public final class FlowSessionCredentials implements AutoCloseable {
    private final Map<String, char[]> keys = new LinkedHashMap<>();
    private boolean closed;

    public FlowSessionCredentials(Map<String, String> supplied) {
        try {
            if (supplied == null) return;
            if (supplied.size() > 12) throw ApiException.bad("Too many session model keys");
            supplied.forEach((node, value) -> {
                if (node == null || !node.matches("[A-Za-z][A-Za-z0-9_]{0,63}"))
                    throw ApiException.bad("Session model keys must identify a valid agent node");
                if (value == null || value.isBlank() || value.length() > 8192
                        || value.chars().anyMatch(c -> c <= 32 || c >= 127))
                    throw ApiException.bad("Enter a valid session API key for each agent node");
                keys.put(node, value.toCharArray());
            });
        } catch (RuntimeException failure) { close(); throw failure; }
    }

    public synchronized boolean contains(String node) { return !closed && keys.containsKey(node); }
    public synchronized Set<String> nodeKeys() { return Set.copyOf(keys.keySet()); }
    public synchronized String require(String node) {
        if (closed || !keys.containsKey(node)) throw ApiException.bad("Enter a session API key for agent " + node);
        return new String(keys.get(node));
    }

    /** Block accidental key reflection without including the reflected value in diagnostics. */
    public synchronized void assertNoSecrets(String value) {
        if (value == null) return;
        for (char[] key : keys.values()) {
            if (value.contains(new String(key))) throw ApiException.bad("Agent content included session credentials and was blocked");
        }
    }

    @Override public synchronized void close() {
        keys.values().forEach(value -> Arrays.fill(value, '\0'));
        keys.clear();
        closed = true;
    }

    @Override public String toString() { return "FlowSessionCredentials[REDACTED]"; }
}
