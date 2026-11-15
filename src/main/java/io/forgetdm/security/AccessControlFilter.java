package io.forgetdm.security;

import io.forgetdm.audit.AuditService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.nio.charset.StandardCharsets;
import org.springframework.web.util.UriUtils;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class AccessControlFilter extends OncePerRequestFilter {
    public static final String CORRELATION_ID_ATTRIBUTE = "forgetdm.correlationId";
    public static final String CORRELATION_ID_HEADER = "X-Correlation-ID";
    private final AccessControlService access;
    private final AuditService audit;

    public AccessControlFilter(AccessControlService access, AuditService audit) {
        this.access = access;
        this.audit = audit;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String correlationId = correlationId(request.getHeader(CORRELATION_ID_HEADER));
        request.setAttribute(CORRELATION_ID_ATTRIBUTE, correlationId);
        response.setHeader(CORRELATION_ID_HEADER, correlationId);
        String rawPath = contextRelativePath(request);
        if (unsafeApiPath(rawPath)) {
            writeJson(response, HttpServletResponse.SC_BAD_REQUEST, "Encoded or ambiguous API paths are not allowed");
            return;
        }
        String path = authorizationPath(rawPath);
        if (!path.startsWith("/api/") || isPublicApi(path)) {
            filterChain.doFilter(request, response);
            return;
        }

        Optional<AccessPrincipal> principal = access.principalFromRequest(request);
        if (principal.isEmpty()) {
            writeJson(response, HttpServletResponse.SC_UNAUTHORIZED, "Login required");
            return;
        }

        String permission = requiredPermission(request.getMethod(), path);
        AccessPrincipal p = principal.get();
        if (permission != null && !p.hasPermission(permission)) {
            String detail = request.getMethod() + " " + path + " requires " + permission;
            audit.record(p.username(), "ACCESS_DENIED", "SECURITY", "api-request", null, path,
                    "FAILURE", detail,
                    "{\"correlationId\":\"" + correlationId + "\",\"method\":\""
                            + request.getMethod() + "\",\"path\":\"" + json(path) + "\"}");
            writeJson(response, HttpServletResponse.SC_FORBIDDEN, "You do not have permission: " + permission);
            return;
        }

        String additionalPermission = requiredAdditionalPermission(request.getMethod(), path);
        if (additionalPermission != null && !p.hasPermission(additionalPermission)) {
            String detail = request.getMethod() + " " + path + " also requires " + additionalPermission;
            audit.record(p.username(), "ACCESS_DENIED", "SECURITY", "api-request", null, path,
                    "FAILURE", detail,
                    "{\"correlationId\":\"" + correlationId + "\",\"method\":\""
                            + request.getMethod() + "\",\"path\":\"" + json(path) + "\"}");
            writeJson(response, HttpServletResponse.SC_FORBIDDEN,
                    "You do not have permission: " + additionalPermission);
            return;
        }

        try {
            // Stash the caller's token too, so in-process self-calls (AI assistant tools) authenticate as this user.
            AccessContext.set(p, access.tokenFromRequest(request).orElse(null));
            filterChain.doFilter(request, response);
            auditMaterialSuccessIfNeeded(request, response, p, correlationId);
        } finally {
            AccessContext.clear();
        }
    }

    private static String correlationId(String supplied) {
        if (supplied != null && supplied.matches("[A-Za-z0-9._-]{8,64}")) return supplied;
        return UUID.randomUUID().toString();
    }

    /**
     * Servlet containers may retain matrix parameters in requestURI even though handler mapping
     * resolves the segment before ';'. Permission selection must use the same normalized path or a
     * suffix such as `/samples;x=1` could fall through to the broader Business Entity permission.
     */
    static String authorizationPath(String rawPath) {
        if (rawPath == null) return null;
        String decoded = UriUtils.decode(rawPath, StandardCharsets.UTF_8);
        if (decoded.indexOf('%') >= 0)
            throw new IllegalArgumentException("Residual path encoding is not allowed");
        if (decoded.indexOf(';') < 0) return decoded;
        StringBuilder clean = new StringBuilder(decoded.length());
        boolean matrix = false;
        for (int index = 0; index < decoded.length(); index++) {
            char current = decoded.charAt(index);
            if (current == ';') {
                matrix = true;
            } else if (current == '/') {
                matrix = false;
                clean.append(current);
            } else if (!matrix) {
                clean.append(current);
            }
        }
        return clean.toString();
    }

    static boolean unsafeApiPath(String rawPath) {
        if (rawPath == null) return false;
        String matrixFree;
        try { matrixFree = authorizationPath(rawPath); }
        catch (IllegalArgumentException exception) { return rawPath.startsWith("/"); }
        if (matrixFree.contains("//")) return true;
        if (!matrixFree.startsWith("/api/")) return false;
        if (matrixFree.indexOf('\\') >= 0 || matrixFree.indexOf('\u0000') >= 0) return true;
        return java.util.Arrays.stream(matrixFree.split("/", -1))
                .anyMatch(segment -> ".".equals(segment) || "..".equals(segment));
    }

    private static String contextRelativePath(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String context = request.getContextPath();
        if (uri != null && context != null && !context.isEmpty() && uri.startsWith(context))
            return uri.substring(context.length());
        if (uri != null) return uri;
        String servlet = request.getServletPath();
        String info = request.getPathInfo();
        return servlet == null ? null : servlet + (info == null ? "" : info);
    }

    private boolean isPublicApi(String path) {
        return path.equals("/api/auth/login") || path.equals("/api/auth/logout") || path.equals("/api/auth/me");
    }

    String requiredPermission(String method, String path) {
        String m = method.toUpperCase(Locale.ROOT);
        boolean read = "GET".equals(m);
        if (path.equals("/api/environments") || path.startsWith("/api/environments/")) return read ? "datascope.read" : "datascope.manage";
        if (path.equals("/api/tasks") || path.startsWith("/api/tasks/"))
            return read ? "datascope.read" : path.contains("/runs") ? "provision.run" : "datascope.manage";
        if (path.startsWith("/api/business-entities/") && path.endsWith("/parameter-index/count")) return "datascope.read";
        if (path.equals("/api/api-flows") || path.startsWith("/api/api-flows/")) {
            // A run input upload is not a definition edit; the controller also requires flow-read access.
            if ("POST".equals(m) && path.equals("/api/api-flows/documents/text")) return "provision.run";
            if (read && path.endsWith("/download")) return "provision.read";
            if (read) return "datascope.read";
            if (path.endsWith("/approve") || path.endsWith("/review")) return "provision.approve";
            if (path.endsWith("/runs") || path.endsWith("/launch") || path.endsWith("/cancel") || path.endsWith("/resume")) return "provision.run";
            return "datascope.manage";
        }
        if (path.startsWith("/api/security")) return "security.admin";
        if (path.startsWith("/api/auth/tokens")) return null; // Any authenticated user manages only their own tokens.
        if (path.startsWith("/api/integrations")) return read ? "integration.read" : "integration.manage";
        if (path.startsWith("/api/scenario-fabric")) {
            if (read) return "scenario.read";
            if (path.startsWith("/api/scenario-fabric/missions")) return "scenario.run";
            return "scenario.manage";
        }
        if (path.startsWith("/api/self-service")) {
            if (path.startsWith("/api/self-service/data-recipes/"))
                return path.startsWith("/api/self-service/data-recipes/kafka/") && !read ? "provision.run" : "provision.read";
            if (path.startsWith("/api/self-service/find-fill")) {
                if (path.startsWith("/api/self-service/find-fill/fulfillments"))
                    return read ? "datascope.read" : path.equals("/api/self-service/find-fill/fulfillments")
                            ? "datascope.read" : "provision.run";
                if (path.endsWith("/interpret")) return "assistant.use";
                if (path.endsWith("/refresh")) return "datascope.manage";
                if (read || path.endsWith("/search")) return "datascope.read";
                if (path.endsWith("/adjustment")) return "provision.run";
                if (path.endsWith("/generation")) return "synthetic.run";
                if (path.contains("/top-up")) return "datascope.manage";
                return "reservation.manage";
            }
            if (path.startsWith("/api/self-service/architecture-generation")) {
                if (read || path.endsWith("/preview")) return "assistant.use";
                return "provision.run";
            }
            if (path.contains("/decision/")) return "provision.approve";
            if (path.startsWith("/api/self-service/v2/products") || path.startsWith("/api/self-service/v2/candidates")) {
                return "datascope.manage";
            }
            if (path.contains("/templates/")) return "datascope.manage";
            return read ? "provision.read" : "provision.run";
        }
        if (path.startsWith("/api/demo/guidewire")) {
            return read ? "provision.read" : "admin.all";
        }
        if (path.equals("/api/audit/verify") ||
                ("POST".equals(m) && path.equals("/api/audit/reanchor"))) return "admin.all";
        if (path.startsWith("/api/diagnostics")) return read ? "audit.read" : "admin.all";
        if (path.startsWith("/api/audit")) return "audit.read";
        if (path.startsWith("/api/dashboard")) return "dashboard.read";
        if (path.startsWith("/api/datasources")) return read ? "datasource.read" : "datasource.manage";
        if (path.startsWith("/api/topologies")) {
            if ("DELETE".equals(m)) return "topology.delete";
            if (path.endsWith("/approve") || path.endsWith("/reject")) return "topology.approve";
            if (path.endsWith("/publish")) return "topology.publish";
            if (read) return "topology.read";
            if ("POST".equals(m) && (path.equals("/api/topologies") || path.equals("/api/topologies/sample"))) {
                return "topology.create";
            }
            return "topology.manage";
        }
        if (path.equals("/api/query/execute")
                || path.startsWith("/api/query/table/insert")
                || path.startsWith("/api/query/table/update")
                || path.startsWith("/api/query/table/delete")) return "datasource.manage";
        if (path.startsWith("/api/query")) return "query.run";
        if (path.startsWith("/api/discovery")) return read ? "discovery.read" : "discovery.manage";
        if (path.startsWith("/api/policies")) return read || path.endsWith("/functions") || path.endsWith("/preview") ? "policy.read" : "policy.manage";
        if (path.startsWith("/api/ri")) return read ? "ri.read" : "ri.manage";
        if (path.startsWith("/api/schema-drift") &&
                (path.endsWith("/baseline") || path.endsWith("/accept"))) {
            return "provision.approve";
        }
        if (path.startsWith("/api/schema-drift")) return read ? "datascope.read" : "datascope.manage";
        if (path.startsWith("/api/datasets") &&
                (path.endsWith("/drift/baseline") || path.endsWith("/drift/accept"))) {
            return "provision.approve";
        }
        if (path.startsWith("/api/datasets")) return read ? "datascope.read" : "datascope.manage";
        if (path.startsWith("/api/datascope")) return read ? "datascope.read" : "datascope.manage";
        if (path.startsWith("/api/entity-architectures")) return read ? "datascope.read" : "datascope.manage";
        if (path.startsWith("/api/business-entities")) {
            if (read && (path.matches("/api/business-entities/execution-plans/[^/]+/(samples|logs|artifacts)/?")
                    || path.matches("/api/business-entities/execution-plans/[^/]+/artifacts/[^/]+/download/?"))) {
                return "provision.read";
            }
            if (path.contains("/governance-requests/") && (path.endsWith("/approve") || path.endsWith("/reject"))) {
                return "provision.approve";
            }
            return read ? "datascope.read" : "datascope.manage";
        }
        if (path.startsWith("/api/subset")) return "datascope.manage";
        if (path.startsWith("/api/jobs")) {
            if (path.contains("/approval/")) return "provision.approve";
            return read ? "provision.read" : "provision.run";
        }
        if (path.startsWith("/api/synthetic")) return syntheticPermission(m, path);
        if (path.startsWith("/api/mappings")) return mappingPermission(m, path);
        if (path.startsWith("/api/unstructured")) return unstructuredPermission(m, path);
        if (path.startsWith("/api/reservations")) return read ? "reservation.read" : "reservation.manage";
        if (path.startsWith("/api/validation")) return read ? "validation.read" : "validation.run";
        if (path.startsWith("/api/compliance")) {
            // Approving or revoking an exception is the four-eyes control — it must not be
            // reachable with the same permission that lets someone request one.
            if (path.contains("/exceptions/") && (path.endsWith("/approve") || path.endsWith("/reject")
                    || path.endsWith("/revoke"))) {
                return "compliance.approve";
            }
            // The evidence pack is a read-only compilation even though it is fetched with POST.
            if (path.startsWith("/api/compliance/evidence-pack")) return "compliance.read";
            return read ? "compliance.read" : "compliance.run";
        }
        if (path.startsWith("/api/virtualization")) return read ? "virtualization.read" : "virtualization.manage";
        if (path.startsWith("/api/cdc")) return read ? "virtualization.read" : "virtualization.manage";
        if (path.startsWith("/api/test-data")) return read ? "provision.read" : "provision.run";
        if (path.startsWith("/api/sync")) return read ? "virtualization.read" : "virtualization.manage";
        if (path.startsWith("/api/mainframe") || path.startsWith("/api/copybook")) return read ? "mainframe.read" : "mainframe.manage";
        if (path.startsWith("/api/agent/requirements/connectors")) {
            if (read || path.endsWith("/preview") || path.endsWith("/import")) return "assistant.use";
            return "assistant.manage";
        }
        if (path.startsWith("/api/agent/requirements/learning-candidates")) return "assistant.manage";
        if (path.startsWith("/api/agent/requirements/")
                && (path.endsWith("/approve") || path.endsWith("/reject"))) return "provision.approve";
        if (path.startsWith("/api/agent/requirements/")
                && !read
                && (path.matches("/api/agent/requirements/[^/]+/fulfillments/?")
                || path.matches("/api/agent/requirements/[^/]+/fulfillments/[^/]+/launch/?"))) {
            return "provision.run";
        }
        if (path.startsWith("/api/agent/requirements")) return "assistant.use";
        if (path.startsWith("/api/agent/data-store") && !read) return "assistant.manage";
        if (path.startsWith("/api/agent/runs/") && path.endsWith("/approve-plan")) return "provision.approve";
        if (path.startsWith("/api/ai") || path.startsWith("/api/agent")) return "assistant.use";
        return read ? "dashboard.read" : "admin.all";
    }

    String requiredAdditionalPermission(String method, String path) {
        if (path.startsWith("/api/agent/requirements/")
                && !path.startsWith("/api/agent/requirements/learning-candidates")
                && (path.endsWith("/approve") || path.endsWith("/reject"))) {
            return "assistant.use";
        }
        if (path.startsWith("/api/agent/requirements/")
                && (path.matches("/api/agent/requirements/[^/]+/fulfillments/?")
                || path.matches("/api/agent/requirements/[^/]+/fulfillments/[^/]+/launch/?"))) {
            return "assistant.use";
        }
        if ("GET".equalsIgnoreCase(method)
                && (path.matches("/api/agent/requirements/[^/]+/fulfillments/[^/]+/artifacts/?")
                || path.matches("/api/agent/requirements/[^/]+/fulfillments/[^/]+/artifacts/[^/]+/download/?"))) {
            return "query.run";
        }
        if ("GET".equalsIgnoreCase(method)
                && (path.matches("/api/business-entities/execution-plans/[^/]+/samples/?")
                || path.matches("/api/business-entities/execution-plans/[^/]+/artifacts/[^/]+/download/?"))) {
            return "query.run";
        }
        if ("POST".equalsIgnoreCase(method) && path.equals("/api/topologies/sample")) {
            return "datasource.manage";
        }
        if ("POST".equalsIgnoreCase(method) && path.equals("/api/validation/apply-fix")) {
            return "policy.manage";
        }
        return null;
    }

    private String syntheticPermission(String method, String path) {
        boolean read = "GET".equals(method);
        if (path.startsWith("/api/synthetic/assets")) {
            if (read || path.endsWith("/compile")) return "synthetic.read";
            if (path.endsWith("/launch")) return "synthetic.run";
            return "synthetic.manage";
        }
        if (path.contains("/value-lists")) return read ? "synthetic.read" : "synthetic.manage";
        // Generated files leave the platform: downloading them is an export, not a read.
        if (path.matches("/api/synthetic/jobs/[^/]+/download$")) return "synthetic.export";
        if (read || path.endsWith("/preview") || path.endsWith("/generators") || path.endsWith("/plan-summary")
                || path.endsWith("/consistency-check")) return "synthetic.read";
        if (path.endsWith("/profile")) return "synthetic.profile";
        if (path.matches(".*/jobs/[^/]+/cancel$")
                || path.matches(".*/jobs/[^/]+/partitions/[^/]+/cancel$")) return "synthetic.cancel";
        if (path.endsWith("/approval/request")) return "synthetic.manage";
        if (path.contains("/approval/")) return "synthetic.approve";
        if (path.endsWith("/export")) return "synthetic.export";
        if (path.endsWith("/generate") || path.endsWith("/generate/start")) return "synthetic.direct.run";
        if (path.matches(".*/saved-jobs/[^/]+/run$")) return "synthetic.run";
        if (path.startsWith("/api/synthetic/saved-jobs")) return "synthetic.manage";
        return "synthetic.run";
    }

    private String mappingPermission(String method, String path) {
        boolean read = "GET".equals(method);
        if (read) return "mapping.read";
        if (path.matches(".*/runs/[^/]+/(cancel|retry)$")
                || path.matches(".*/[^/]+/runs$")
                || path.matches(".*/workflows/[^/]+/run$")
                || path.endsWith("/load")
                || path.endsWith("/load-multi")) return "mapping.run";
        if (path.endsWith("/preview") || path.endsWith("/preview-spec") || path.endsWith("/federated") || path.endsWith("/validate")) return "mapping.read";
        return "mapping.manage";
    }

    private String unstructuredPermission(String method, String path) {
        boolean read = "GET".equals(method);
        if (read || path.endsWith("/preview")) return "unstructured.read";
        if (path.matches(".*/jobs/[^/]+/cancel$")) return "unstructured.cancel";
        if (path.equals("/api/unstructured/jobs") || path.equals("/api/unstructured/reviews")) return "unstructured.run";
        // Column discovery samples an uploaded file for review, as a runner does before a masking run.
        // Saving the approved columns creates a profile and stays with unstructured.manage.
        if (path.equals("/api/unstructured/scan")) return "unstructured.run";
        return "unstructured.manage";
    }

    private void writeJson(HttpServletResponse response, int status, String error) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.getWriter().write("{\"error\":\"" + error.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}");
    }

    private void auditMaterialSuccessIfNeeded(HttpServletRequest request, HttpServletResponse response,
                                               AccessPrincipal principal, String correlationId) {
        if (!isMaterialRequest(request)) return;
        if (response.getStatus() >= 400) return;
        if (Boolean.TRUE.equals(request.getAttribute(AuditService.AUDIT_RECORDED_ATTRIBUTE))) return;

        String method = request.getMethod().toUpperCase(Locale.ROOT);
        String path = request.getRequestURI();
        String detail = method + " " + path + " completed without a domain-specific audit event";
        String metadata = "{\"correlationId\":\"" + json(correlationId)
                + "\",\"method\":\"" + json(method)
                + "\",\"path\":\"" + json(path)
                + "\",\"status\":" + response.getStatus()
                + ",\"fallback\":true}";
        audit.record(principal.username(), "HTTP_MATERIAL_ACTION", "SYSTEM", "api-request",
                null, path, "SUCCESS", detail, metadata);
    }

    private boolean isMaterialRequest(HttpServletRequest request) {
        String method = request.getMethod().toUpperCase(Locale.ROOT);
        if ("POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method) || "DELETE".equals(method)) {
            return true;
        }
        if (!"GET".equals(method)) return false;
        String path = request.getRequestURI().toLowerCase(Locale.ROOT);
        return path.contains("export") || path.contains("download") || path.endsWith(".csv")
                || path.endsWith(".xlsx") || path.endsWith(".pdf");
    }

    private static String json(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
