package io.forgetdm.virtualization;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Pinned SSH, fixed remote program, JSON stdin; never accepts a client command or credential. */
@Component
public class OracleNativeWorkerClient {
    public record Worker(String id, String label, Long sourceId, String host, String user, int port,
                         String identityFile, String knownHostsFile, OracleNativeService.PlanRequest settings) {}
    private final Environment env;
    private final ObjectMapper json = new ObjectMapper();
    public OracleNativeWorkerClient(Environment env) { this.env = env; }

    public boolean enabled() { return env.getProperty("scenara.oracle-native.enabled", Boolean.class, false); }
    public boolean lifecycleEnabled() { return enabled() && env.getProperty("scenara.oracle-native.lifecycle-enabled", Boolean.class, false); }
    public List<Worker> workers() {
        if (!enabled()) return List.of();
        try {
            var file = regular(env.getProperty("scenara.oracle-native.workers-file"));
            if (Files.size(file) > 128_000) throw new IOException();
            var workers = Arrays.asList(json.readValue(Files.readAllBytes(file), Worker[].class));
            Set<String> ids = new HashSet<>();
            for (var w : workers) {
                if (w.id() == null || !w.id().matches("[A-Za-z0-9_-]{1,64}") || !ids.add(w.id())
                        || w.host() == null || !w.host().matches("[A-Za-z0-9][A-Za-z0-9.-]{0,252}")
                        || w.user() == null || !w.user().matches("[a-z_][a-z0-9_-]{0,31}")
                        || w.port() < 1 || w.port() > 65535 || w.sourceId() == null || w.settings() == null
                        || !Objects.equals(w.sourceId(), w.settings().dataSourceId())
                        || !Objects.equals(w.host(), w.settings().stagingHost())) throw new IOException();
                regular(w.identityFile()); regular(w.knownHostsFile());
            }
            return workers;
        } catch (Exception e) { throw ApiException.bad("Native worker configuration is invalid. Check the server-managed registry and SSH files."); }
    }
    public Worker worker(String id) {
        return workers().stream().filter(w -> w.id().equals(id)).findFirst()
                .orElseThrow(() -> ApiException.bad("No enabled, administrator-configured native worker matches this selection."));
    }
    List<String> command(Worker w) {
        Path ssh = regular(env.getProperty("scenara.oracle-native.ssh-binary"));
        return List.of(ssh.toString(), "-F", "none", "-T", "-o", "BatchMode=yes", "-o", "IdentitiesOnly=yes",
                "-o", "StrictHostKeyChecking=yes", "-o", "UserKnownHostsFile=" + regular(w.knownHostsFile()),
                "-o", "GlobalKnownHostsFile=" + regular(w.knownHostsFile()), "-o", "ConnectTimeout=15",
                "-o", "ServerAliveInterval=15", "-o", "ServerAliveCountMax=3", "-o", "ClearAllForwardings=yes",
                "-i", regular(w.identityFile()).toString(), "-p", String.valueOf(w.port()), w.user() + "@" + w.host(),
                "/usr/bin/python3 -I /opt/scenara/oracle-native/worker.py");
    }
    public Map<String, Object> call(Worker w, Map<String, Object> payload) {
        Process process = null;
        try {
            process = new ProcessBuilder(command(w)).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            final Process running = process;
            try (var input = process.getOutputStream()) { input.write(json.writeValueAsBytes(payload)); }
            // Worker returns bounded JSON only; raw RMAN/SQL output remains on the isolated host.
            var capture = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                try { return running.getInputStream().readNBytes(65_537); }
                catch (IOException e) { throw new java.util.concurrent.CompletionException(e); }
            });
            int seconds = "execute".equals(payload.get("action")) ? 14_400 : 120;
            if (!process.waitFor(seconds, TimeUnit.SECONDS)) throw new IOException();
            byte[] bytes = capture.get(10, TimeUnit.SECONDS);
            if (process.exitValue() != 0 || bytes.length > 65_536) throw new IOException();
            var result = json.readValue(new String(bytes, StandardCharsets.UTF_8), new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {});
            if (!Objects.equals(payload.get("runId"), result.get("runId"))) throw new IOException();
            return result;
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            throw ApiException.bad("Native worker outcome is unavailable. Reconcile the saved run; never repeat an uncertain execution.");
        } finally {
            // End only our SSH client, not an Oracle instance. Remote uncertain work is never retried.
            if (process != null && process.isAlive()) process.destroyForcibly();
        }
    }
    private static Path regular(String path) {
        if (path == null) throw ApiException.bad("Required worker path is not configured.");
        Path p = Path.of(path);
        if (!p.isAbsolute() || !Files.isRegularFile(p) || Files.isSymbolicLink(p))
            throw ApiException.bad("Worker paths must be absolute regular files.");
        return p;
    }
}
