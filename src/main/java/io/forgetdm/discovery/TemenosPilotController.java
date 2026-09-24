package io.forgetdm.discovery;

import io.forgetdm.common.ApiException;
import io.forgetdm.core.temenos.*;
import io.forgetdm.datasource.*;
import io.forgetdm.security.AccessContext;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import java.util.concurrent.Semaphore;

@RestController
@RequestMapping("/api/discovery/temenos")
public class TemenosPilotController {
    private final DataSourceService sources;
    private final ConnectionFactory connections;
    private final Semaphore capacity = new Semaphore(2);
    public TemenosPilotController(DataSourceService sources, ConnectionFactory connections) { this.sources = sources; this.connections = connections; }
    public record Inspect(Long dataSourceId, String release, String owner, String table, String keyColumn, String payloadColumn) {}

    @GetMapping("/view-example")
    public ResponseEntity<?> viewExample() {
        require("discovery.read");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(TemenosViewMappings.example());
    }

    @PostMapping("/view-analysis")
    public ResponseEntity<?> analyzeView(@RequestBody TemenosViewMappings.Request request) {
        require("discovery.manage");
        try { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(TemenosViewMappings.analyze(request)); }
        catch (IllegalArgumentException e) { throw ApiException.bad(e.getMessage()); }
    }

    @PostMapping("/oracle-views")
    public ResponseEntity<?> inspectViews(@RequestBody Inspect request) {
        require("discovery.manage"); require("datasource.read");
        if (request == null || request.dataSourceId() == null) throw ApiException.bad("Oracle source is required");
        try { for (String id : java.util.Arrays.asList(request.owner(), request.table(), request.payloadColumn(), request.keyColumn())) TemenosViewMappings.identifier(id); }
        catch (IllegalArgumentException e) { throw ApiException.bad(e.getMessage()); }
        var source = sources.getSourceCapable(request.dataSourceId());
        if (!"ORACLE".equalsIgnoreCase(source.getKind())) throw ApiException.bad("Choose an Oracle source connection");
        if (!capacity.tryAcquire()) throw ApiException.conflict("Metadata inspection is busy; retry shortly");
        try (var connection = connections.openPooled(source)) {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(OracleTafjViewAdapter.inspect(connection,
                    request.owner(), request.table(), request.payloadColumn(), request.keyColumn()));
        } catch (Exception e) { throw ApiException.bad("View inspection failed. Check catalog visibility and connection access; no database data was modified."); }
        finally { capacity.release(); }
    }

    @GetMapping("/demo")
    public ResponseEntity<?> demo() {
        require("discovery.read");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(TemenosCustomerAccountPilot.demo());
    }

    @PostMapping("/pilot")
    public ResponseEntity<?> pilot() {
        require("discovery.manage");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(TemenosCustomerAccountPilot.run());
    }

    @PostMapping("/oracle-profile")
    public ResponseEntity<?> inspect(@RequestBody Inspect request) {
        require("discovery.manage"); require("datasource.read");
        if (request == null || request.dataSourceId() == null || request.release() == null || request.owner() == null
                || request.table() == null || request.keyColumn() == null || request.payloadColumn() == null)
            throw ApiException.bad("Source, release, owner, table, key and payload are required");
        var source = sources.getSourceCapable(request.dataSourceId()); // Includes object-level ownership.
        if (!"ORACLE".equalsIgnoreCase(source.getKind())) throw ApiException.bad("Choose an Oracle source connection");
        if (!capacity.tryAcquire()) throw ApiException.conflict("Metadata inspection is busy; retry shortly");
        try (var connection = connections.openPooled(source)) {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(OracleTafjMetadataAdapter.inspect(connection,
                    request.release(), request.owner(), request.table(), request.keyColumn(), request.payloadColumn()));
        } catch (IllegalArgumentException e) { throw ApiException.bad(e.getMessage()); }
        catch (Exception e) { throw ApiException.bad("Oracle metadata inspection failed. Check connection access and object visibility; no data was modified."); }
        finally { capacity.release(); }
    }

    private static void require(String permission) {
        var actor = AccessContext.current().orElseThrow(() -> ApiException.forbidden("Authentication required"));
        if (!actor.hasPermission(permission)) throw ApiException.forbidden("Permission required: " + permission);
    }
}
