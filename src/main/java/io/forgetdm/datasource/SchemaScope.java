package io.forgetdm.datasource;

import io.forgetdm.common.ApiException;
import java.sql.Connection;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/** Managed metadata scope, not a substitute for database grants on arbitrary SQL. */
public final class SchemaScope {
    private static final Map<Connection, String> SCOPES = Collections.synchronizedMap(new WeakHashMap<>());
    private SchemaScope() {}
    public static Connection attach(Connection c, String scope) {
        if (scope != null && !scope.isBlank()) SCOPES.put(c, scope.trim());
        return c;
    }
    public static String resolve(Connection c, String requested) {
        String scope = SCOPES.get(c);
        if (scope == null) return requested;
        if (requested != null && !requested.isBlank() && !"__default__".equals(requested)
                && !scope.equalsIgnoreCase(requested.trim())) {
            throw ApiException.bad("This connection is scoped to schema '" + scope + "'. Choose that schema or another connection.");
        }
        return scope;
    }
}
