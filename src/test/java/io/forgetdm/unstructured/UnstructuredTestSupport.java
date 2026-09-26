package io.forgetdm.unstructured;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.config.ForgeProps;
import io.forgetdm.core.mask.MaskingEngine;
import io.forgetdm.filevault.ManagedFileVault;
import io.forgetdm.security.OwnershipGuard;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** In-memory repositories and a real vault, engine and service, without a database or Spring. */
final class UnstructuredTestSupport implements AutoCloseable {

    final Map<Long, UnstructuredProfileEntity> profiles = new ConcurrentHashMap<>();
    final Map<Long, UnstructuredJobEntity> jobs = new ConcurrentHashMap<>();
    final AuditService audit = new AuditService(null, null, new ObjectMapper()) {
        @Override public void record(String actor, String action, String category, String resourceType, String resourceId,
                                     String resourceName, String outcome, String detail, String metadataJson) { }
    };
    final UnstructuredMaskingService service;
    private final AtomicLong ids = new AtomicLong(100);

    UnstructuredTestSupport() throws Exception {
        UnstructuredProfileRepository profileRepository = repository(UnstructuredProfileRepository.class, profiles);
        UnstructuredJobRepository jobRepository = repository(UnstructuredJobRepository.class, jobs);
        ForgeProps props = new ForgeProps(); props.setMaskingSecret("test-secret"); props.setCapsuleSecret("test-secret");
        ManagedFileVault vault = new ManagedFileVault(props, Files.createTempDirectory("forgetdm-unstructured-test").toString());
        Method init = ManagedFileVault.class.getDeclaredMethod("init"); init.setAccessible(true); init.invoke(vault);
        service = new UnstructuredMaskingService(profileRepository, jobRepository, vault, new MaskingEngine("secret"),
                new ObjectMapper(), audit, new OwnershipGuard(audit), 10_000_000, 1_000_000, 72);
    }

    UnstructuredProfileEntity profile(String name, String rulesJson) {
        UnstructuredProfileEntity profile = new UnstructuredProfileEntity();
        profile.setName(name); profile.setStatus("ACTIVE"); profile.setVersionNo(1); profile.setCreatedBy("system");
        profile.setRulesJson(rulesJson);
        long id = ids.incrementAndGet();
        profile.setId(id);
        profiles.put(id, profile);
        return profile;
    }

    /** Uploads the bytes as a masking job and waits for it to finish. */
    UnstructuredJobEntity run(Long profileId, String fileName, byte[] bytes) throws Exception {
        UnstructuredJobEntity started = service.start(profileId, file(fileName, bytes), "seed-a");
        for (int i = 0; i < 400; i++) {
            UnstructuredJobEntity job = jobs.get(started.getId());
            if (Set.of("COMPLETED", "FAILED", "CANCELED").contains(job.getStatus())) return job;
            Thread.sleep(50);
        }
        throw new AssertionError("job did not finish: " + jobs.get(started.getId()).getMessage());
    }

    byte[] output(Long jobId) throws Exception {
        try (InputStream in = service.output(jobId).stream()) { return in.readAllBytes(); }
    }

    @Override public void close() { service.shutdown(); }

    static MultipartFile file(String name, byte[] bytes) { return new BytesFile(name, bytes); }

    /** Every part of an OOXML package, inflated, as one string: used to prove no source value survives anywhere. */
    static String allPackageText(byte[] zip) throws Exception {
        StringBuilder text = new StringBuilder();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            for (ZipEntry entry; (entry = in.getNextEntry()) != null; ) {
                ByteArrayOutputStream part = new ByteArrayOutputStream();
                in.transferTo(part);
                text.append("\n=== ").append(entry.getName()).append('\n').append(part.toString(StandardCharsets.UTF_8));
            }
        }
        return text.toString();
    }

    static List<String> partNames(byte[] zip) throws Exception {
        List<String> names = new ArrayList<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            for (ZipEntry entry; (entry = in.getNextEntry()) != null; ) names.add(entry.getName());
        }
        return names;
    }

    @SuppressWarnings("unchecked")
    private <R, E> R repository(Class<R> type, Map<Long, E> store) {
        return (R) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> switch (method.getName()) {
            case "findById" -> Optional.ofNullable(store.get((Long) args[0]));
            case "save" -> {
                E entity = (E) args[0];
                Long id = (Long) read(entity, "id");
                if (id == null) { id = ids.incrementAndGet(); write(entity, "id", id); }
                store.put(id, entity);
                yield entity;
            }
            case "findByNameIgnoreCase" -> store.values().stream()
                    .filter(e -> String.valueOf(read(e, "name")).equalsIgnoreCase((String) args[0])).findFirst();
            case "findAll", "findTop100ByOrderByCreatedAtDesc" -> new ArrayList<>(store.values());
            case "findByStatusIn", "findByFinishedAtBefore" -> List.of();
            case "count" -> (long) store.size();
            case "delete" -> { store.values().remove(args[0]); yield null; }
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            case "toString" -> type.getSimpleName() + " (in memory)";
            default -> throw new UnsupportedOperationException(method.getName());
        });
    }

    private static Object read(Object entity, String field) {
        try { Field f = entity.getClass().getDeclaredField(field); f.setAccessible(true); return f.get(entity); }
        catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }

    private static void write(Object entity, String field, Object value) {
        try { Field f = entity.getClass().getDeclaredField(field); f.setAccessible(true); f.set(entity, value); }
        catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }

    private record BytesFile(String name, byte[] bytes) implements MultipartFile {
        @Override public String getName() { return "file"; }
        @Override public String getOriginalFilename() { return name; }
        @Override public String getContentType() { return "application/octet-stream"; }
        @Override public boolean isEmpty() { return bytes.length == 0; }
        @Override public long getSize() { return bytes.length; }
        @Override public byte[] getBytes() { return bytes.clone(); }
        @Override public InputStream getInputStream() { return new ByteArrayInputStream(bytes); }
        @Override public void transferTo(File dest) { throw new UnsupportedOperationException(); }
    }
}
