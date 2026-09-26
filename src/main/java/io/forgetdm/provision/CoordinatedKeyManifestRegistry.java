package io.forgetdm.provision;

import io.forgetdm.common.ApiException;
import io.forgetdm.core.util.Determinism;
import io.forgetdm.subset.SubsetService;
import io.forgetdm.vault.MaskingSecretResolver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Holds the frozen per-application subset plans of one coordinated cross-application extraction.
 *
 * <p>The coordinator selects the root application's keys once, pushes them into every linked application and
 * freezes the resulting plans here before any job is submitted. Each application job then loads exactly the frozen
 * plan instead of choosing its own driver rows.</p>
 *
 * <p>Storage: one file per manifest in {@code FORGETDM_COORDINATED_MANIFEST_DIR} (default
 * {@code <java.io.tmpdir>/forgetdm-key-manifests}), gzip-compressed, numeric keys stored as 8-byte longs, and
 * sealed with AES-256-GCM under a key derived from the masking secret. The expiry time is authenticated with the
 * content. Nothing stays on the heap between jobs, a manifest survives a server restart within its retention
 * ({@code FORGETDM_COORDINATED_MANIFEST_RETENTION_HOURS}, default 24), and the file is deleted as soon as every
 * application in it has completed. Point the directory at encrypted, persistent storage in production.</p>
 *
 * <p>A plan is never re-selected when it is missing, expired, unreadable or does not match the digest in the job
 * spec: the job fails and the operator builds a new approved plan. Re-selecting keys silently would break the
 * guarantee that every application delivers the same business entities.</p>
 */
@Component
public class CoordinatedKeyManifestRegistry {

    static final String DIGEST_CONTEXT = "forgetdm/coordinated-key-manifest/v1";
    private static final String FILE_KEY_CONTEXT = "forgetdm/coordinated-key-manifest/file-key/v1";
    private static final byte[] MAGIC = {'F', 'C', 'K', 'M'};
    private static final byte VERSION = 1;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final String SUFFIX = ".ckm";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Path dir;
    private final Duration retention;
    private final Supplier<String> secret;
    private final Set<String> released = ConcurrentHashMap.newKeySet();

    @Autowired
    public CoordinatedKeyManifestRegistry(MaskingSecretResolver secrets) {
        this(defaultDir(), defaultRetention(), memoized(() -> secrets.resolve().secret()));
    }

    /** Test/standalone registry: private temp directory and a random per-JVM key. */
    public CoordinatedKeyManifestRegistry() {
        this(defaultRetention());
    }

    CoordinatedKeyManifestRegistry(Duration retention) {
        this(tempDir(), retention, randomSecret());
    }

    public CoordinatedKeyManifestRegistry(Path dir, Duration retention, Supplier<String> secret) {
        this.dir = dir;
        this.retention = retention == null || retention.isNegative() || retention.isZero() ? defaultRetention() : retention;
        this.secret = secret;
    }

    /**
     * Freeze the plans of one coordinated run in a sealed file.
     *
     * @param plans   application slice key → frozen subset plan
     * @param digests application slice key → keyed digest of that plan (see {@link #planDigest})
     */
    public void register(String manifestId, Map<String, SubsetService.SubsetPlan> plans, Map<String, String> digests) {
        requireId(manifestId);
        purgeExpired();
        long expiresAt = Instant.now().plus(retention).toEpochMilli();
        try {
            Files.createDirectories(dir);
            byte[] plain = encode(plans, digests);
            byte[] sealed = seal(plain, expiresAt);
            Path file = file(manifestId);
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp-" + Thread.currentThread().getId());
            Files.write(tmp, sealed);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw ApiException.conflict("The coordinated key manifest could not be stored: " + e.getMessage());
        }
    }

    /**
     * The frozen plan for one application of a coordinated run. Fails closed when the manifest is gone, expired,
     * unreadable with the current masking secret, or does not match the digest recorded in the job spec.
     */
    public SubsetService.SubsetPlan take(String manifestId, String sliceKey, String expectedDigest) {
        Decoded decoded = read(manifestId);
        Frozen frozen = decoded.slices().get(sliceKey);
        if (frozen == null) {
            throw ApiException.conflict("The coordinated key manifest " + manifestId + " has no frozen plan for application "
                    + sliceKey + ".");
        }
        if (expectedDigest != null && !expectedDigest.equals(frozen.digest())) {
            throw ApiException.conflict("The frozen plan for application " + sliceKey + " does not match the digest "
                    + "recorded in the job. The job was not started.");
        }
        return frozen.plan();
    }

    public boolean holds(String manifestId) {
        try {
            if (manifestId == null || !manifestId.matches("[a-z0-9-]{1,80}")) return false;
            Path file = file(manifestId);
            return Files.exists(file) && expiresAt(header(file)) > System.currentTimeMillis();
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /**
     * Mark one application of a manifest as completed. When every application has completed, the file is deleted.
     * A failed or cancelled application keeps its plan so a retry loads the same keys.
     */
    public void release(String manifestId, String sliceKey) {
        if (manifestId == null || sliceKey == null || !manifestId.matches("[a-z0-9-]{1,80}")) return;
        released.add(manifestId + "|" + sliceKey);
        try {
            Decoded decoded = read(manifestId);
            boolean all = decoded.slices().keySet().stream().allMatch(s -> released.contains(manifestId + "|" + s));
            if (all) {
                Files.deleteIfExists(file(manifestId));
                decoded.slices().keySet().forEach(s -> released.remove(manifestId + "|" + s));
            }
        } catch (RuntimeException | IOException ignored) {
            // Already gone or unreadable; retention cleanup handles leftovers.
        }
    }

    /**
     * Keyed digest of a plan's selected keys: table names and sorted key values, HMAC-SHA256 under the masking
     * secret. Low-entropy identifiers therefore cannot be recovered from the digest by guessing.
     */
    public static String planDigest(String secret, SubsetService.SubsetPlan plan) {
        StringBuilder canonical = new StringBuilder();
        List<String> tables = new ArrayList<>(plan.slices.keySet());
        tables.sort(String.CASE_INSENSITIVE_ORDER);
        for (String table : tables) {
            SubsetService.TableSlice slice = plan.slices.get(table);
            canonical.append(table.toLowerCase(Locale.ROOT)).append('\u001e');
            if (slice.keyless()) {
                canonical.append("keyless:").append(slice.filter()).append(':').append(slice.rowLimit());
            } else {
                List<String> keys = new ArrayList<>(slice.pkValues());
                Collections.sort(keys);
                for (String key : keys) canonical.append(key).append('\u001f');
            }
            canonical.append('\u001d');
        }
        return valueDigest(secret, canonical.toString());
    }

    /** Keyed digest of one value set, for evidence that must not expose the values themselves. */
    public static String valuesDigest(String secret, java.util.Collection<String> values) {
        List<String> sorted = new ArrayList<>(values == null ? List.of() : values);
        Collections.sort(sorted);
        return valueDigest(secret, String.join("\u001f", sorted));
    }

    private static String valueDigest(String secret, String canonical) {
        byte[] mac = Determinism.hmac(secret == null || secret.isBlank() ? DIGEST_CONTEXT : secret,
                DIGEST_CONTEXT, canonical);
        return HexFormat.of().formatHex(mac);
    }

    // ------------------------------------------------------------------ storage

    private record Frozen(String digest, SubsetService.SubsetPlan plan) {}

    private record Decoded(Map<String, Frozen> slices) {}

    private Decoded read(String manifestId) {
        if (manifestId == null || !manifestId.matches("[a-z0-9-]{1,80}")) throw missing(manifestId);
        Path file = file(manifestId);
        byte[] sealed;
        try {
            if (!Files.exists(file)) throw missing(manifestId);
            sealed = Files.readAllBytes(file);
        } catch (IOException e) {
            throw missing(manifestId);
        }
        if (expiresAt(sealed) < System.currentTimeMillis()) {
            try { Files.deleteIfExists(file); } catch (IOException ignored) { /* retention cleanup retries */ }
            throw missing(manifestId);
        }
        byte[] plain;
        try {
            plain = open(sealed);
        } catch (RuntimeException e) {
            throw ApiException.conflict("The coordinated key manifest " + manifestId + " cannot be read with the current "
                    + "masking secret (it was changed, or the file was altered). Keys are never re-selected silently; "
                    + "build and approve a new execution plan.");
        }
        try {
            return decode(plain);
        } catch (IOException e) {
            throw ApiException.conflict("The coordinated key manifest " + manifestId + " is damaged: " + e.getMessage());
        }
    }

    private ApiException missing(String manifestId) {
        return ApiException.conflict("The coordinated key manifest " + manifestId + " for this cross-application "
                + "extraction is no longer available (it expired after " + retention.toHours() + " hours, or its storage "
                + "was cleared). Keys are never re-selected silently; build and approve a new execution plan to run again.");
    }

    private void purgeExpired() {
        if (!Files.isDirectory(dir)) return;
        long now = System.currentTimeMillis();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "*" + SUFFIX)) {
            for (Path f : files) {
                try {
                    if (expiresAt(header(f)) < now) Files.deleteIfExists(f);
                } catch (IOException | RuntimeException ignored) {
                    // Leave unreadable files for an operator; never fail a registration over cleanup.
                }
            }
        } catch (IOException ignored) {
            // Directory listing is best effort.
        }
    }

    /** Only the plaintext header and nonce, enough to read the expiry without loading the whole file. */
    private static byte[] header(Path file) throws IOException {
        try (var in = Files.newInputStream(file)) {
            return in.readNBytes(MAGIC.length + 1 + 8 + NONCE_BYTES);
        }
    }

    private Path file(String manifestId) {
        return dir.resolve(manifestId + SUFFIX);
    }

    private static void requireId(String manifestId) {
        if (manifestId == null || !manifestId.matches("[a-z0-9-]{1,80}")) {
            throw new IllegalArgumentException("manifestId must be lower-case letters, digits and dashes");
        }
    }

    // File layout: MAGIC(4) VERSION(1) EXPIRES_AT(8) NONCE(12) AES-GCM(ciphertext+tag); header is authenticated.
    private byte[] seal(byte[] plain, long expiresAt) {
        try {
            byte[] header = ByteBuffer.allocate(MAGIC.length + 1 + 8).put(MAGIC).put(VERSION).putLong(expiresAt).array();
            byte[] nonce = new byte[NONCE_BYTES];
            RANDOM.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(), new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(header);
            byte[] body = cipher.doFinal(plain);
            return ByteBuffer.allocate(header.length + nonce.length + body.length).put(header).put(nonce).put(body).array();
        } catch (Exception e) {
            throw new IllegalStateException("Sealing the key manifest failed", e);
        }
    }

    private byte[] open(byte[] sealed) {
        try {
            int headerLength = MAGIC.length + 1 + 8;
            byte[] header = java.util.Arrays.copyOfRange(sealed, 0, headerLength);
            byte[] nonce = java.util.Arrays.copyOfRange(sealed, headerLength, headerLength + NONCE_BYTES);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(header);
            return cipher.doFinal(sealed, headerLength + NONCE_BYTES, sealed.length - headerLength - NONCE_BYTES);
        } catch (Exception e) {
            throw new IllegalStateException("Opening the key manifest failed", e);
        }
    }

    private static long expiresAt(byte[] sealed) {
        if (sealed.length < MAGIC.length + 1 + 8 + NONCE_BYTES) throw new IllegalStateException("Truncated manifest");
        for (int i = 0; i < MAGIC.length; i++) if (sealed[i] != MAGIC[i]) throw new IllegalStateException("Not a manifest");
        if (sealed[MAGIC.length] != VERSION) throw new IllegalStateException("Unsupported manifest version");
        return ByteBuffer.wrap(sealed, MAGIC.length + 1, 8).getLong();
    }

    private SecretKeySpec key() throws Exception {
        String material = secret.get();
        if (material == null || material.isBlank()) throw new IllegalStateException("No masking secret for manifests");
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        sha.update(FILE_KEY_CONTEXT.getBytes(StandardCharsets.UTF_8));
        sha.update((byte) 0);
        sha.update(material.getBytes(StandardCharsets.UTF_8));
        return new SecretKeySpec(sha.digest(), "AES");
    }

    // ------------------------------------------------------------------ compact encoding

    private static final byte LONG_KEYS = 0;
    private static final byte TEXT_KEYS = 1;

    static byte[] encode(Map<String, SubsetService.SubsetPlan> plans, Map<String, String> digests) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(bytes, 1 << 16))) {
            out.writeInt(plans.size());
            for (Map.Entry<String, SubsetService.SubsetPlan> entry : plans.entrySet()) {
                SubsetService.SubsetPlan p = entry.getValue();
                writeString(out, entry.getKey());
                writeString(out, digests.get(entry.getKey()));
                writeString(out, p.driverTable);
                writeString(out, p.schemaName);
                writeString(out, p.filter);
                writeInteger(out, p.driverRowLimit);
                out.writeBoolean(p.seeded);
                out.writeBoolean(p.includeRelated);
                out.writeBoolean(p.includeParents);
                out.writeBoolean(p.includeChildren);
                writeString(out, p.mode);
                out.writeInt(p.criteria.size());
                for (SubsetService.TableCriterion c : p.criteria) {
                    writeString(out, c.table());
                    writeString(out, c.filter());
                    writeInteger(out, c.rowLimit());
                }
                writeStrings(out, p.warnings);
                writeStrings(out, p.loadOrder);
                out.writeInt(p.rowCounts.size());
                for (Map.Entry<String, Integer> rc : p.rowCounts.entrySet()) {
                    writeString(out, rc.getKey());
                    writeInteger(out, rc.getValue());
                }
                out.writeLong(p.totalRows);
                out.writeInt(p.slices.size());
                for (Map.Entry<String, SubsetService.TableSlice> se : p.slices.entrySet()) {
                    SubsetService.TableSlice s = se.getValue();
                    writeString(out, se.getKey());
                    writeString(out, s.table());
                    writeString(out, s.pkColumn());
                    writeString(out, s.filter());
                    writeInteger(out, s.rowLimit());
                    out.writeBoolean(s.keyless());
                    boolean numeric = s.pkValues().stream().allMatch(CoordinatedKeyManifestRegistry::canonicalLong);
                    out.writeByte(numeric ? LONG_KEYS : TEXT_KEYS);
                    out.writeInt(s.pkValues().size());
                    for (String key : s.pkValues()) {
                        if (numeric) out.writeLong(Long.parseLong(key));
                        else writeString(out, key);
                    }
                }
            }
        }
        return bytes.toByteArray();
    }

    static Decoded decode(byte[] plain) throws IOException {
        Map<String, Frozen> slices = new LinkedHashMap<>();
        try (DataInputStream in = new DataInputStream(new GZIPInputStream(new ByteArrayInputStream(plain), 1 << 16))) {
            int count = in.readInt();
            for (int i = 0; i < count; i++) {
                String sliceKey = readString(in);
                String digest = readString(in);
                SubsetService.SubsetPlan p = new SubsetService.SubsetPlan();
                p.driverTable = readString(in);
                p.schemaName = readString(in);
                p.filter = readString(in);
                p.driverRowLimit = readInteger(in);
                p.seeded = in.readBoolean();
                p.includeRelated = in.readBoolean();
                p.includeParents = in.readBoolean();
                p.includeChildren = in.readBoolean();
                p.mode = readString(in);
                int criteria = in.readInt();
                p.criteria = new ArrayList<>();
                for (int c = 0; c < criteria; c++) {
                    p.criteria.add(new SubsetService.TableCriterion(readString(in), readString(in), readInteger(in)));
                }
                p.warnings = readStrings(in);
                p.loadOrder = readStrings(in);
                int rowCounts = in.readInt();
                p.rowCounts = new LinkedHashMap<>();
                for (int r = 0; r < rowCounts; r++) p.rowCounts.put(readString(in), readInteger(in));
                p.totalRows = in.readLong();
                int tables = in.readInt();
                for (int t = 0; t < tables; t++) {
                    String mapKey = readString(in);
                    String table = readString(in);
                    String pkColumn = readString(in);
                    String filter = readString(in);
                    Integer rowLimit = readInteger(in);
                    boolean keyless = in.readBoolean();
                    byte encoding = in.readByte();
                    int keys = in.readInt();
                    LinkedHashSet<String> values = new LinkedHashSet<>(Math.max(16, (int) (keys / 0.75f) + 1));
                    for (int k = 0; k < keys; k++) {
                        values.add(encoding == LONG_KEYS ? Long.toString(in.readLong()) : readString(in));
                    }
                    p.slices.put(mapKey, new SubsetService.TableSlice(table, pkColumn, values, filter, rowLimit, keyless));
                }
                slices.put(sliceKey, new Frozen(digest, p));
            }
        }
        return new Decoded(slices);
    }

    private static boolean canonicalLong(String value) {
        if (value == null || value.isEmpty() || value.length() > 19) return false;
        try {
            return Long.toString(Long.parseLong(value)).equals(value);
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static void writeString(DataOutputStream out, String value) throws IOException {
        if (value == null) { out.writeInt(-1); return; }
        byte[] b = value.getBytes(StandardCharsets.UTF_8);
        out.writeInt(b.length);
        out.write(b);
    }

    private static String readString(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length < 0) return null;
        byte[] b = in.readNBytes(length);
        if (b.length != length) throw new IOException("truncated string");
        return new String(b, StandardCharsets.UTF_8);
    }

    private static void writeInteger(DataOutputStream out, Integer value) throws IOException {
        out.writeBoolean(value != null);
        if (value != null) out.writeInt(value);
    }

    private static Integer readInteger(DataInputStream in) throws IOException {
        return in.readBoolean() ? in.readInt() : null;
    }

    private static void writeStrings(DataOutputStream out, List<String> values) throws IOException {
        out.writeInt(values == null ? 0 : values.size());
        if (values != null) for (String v : values) writeString(out, v);
    }

    private static List<String> readStrings(DataInputStream in) throws IOException {
        int n = in.readInt();
        List<String> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) out.add(readString(in));
        return out;
    }

    // ------------------------------------------------------------------ configuration

    private static Path defaultDir() {
        String configured = System.getenv("FORGETDM_COORDINATED_MANIFEST_DIR");
        return configured != null && !configured.isBlank() ? Path.of(configured.trim())
                : Path.of(System.getProperty("java.io.tmpdir")).resolve("forgetdm-key-manifests");
    }

    private static Duration defaultRetention() {
        try {
            String value = System.getenv("FORGETDM_COORDINATED_MANIFEST_RETENTION_HOURS");
            return Duration.ofHours(value == null || value.isBlank() ? 24 : Math.max(1L, Long.parseLong(value.trim())));
        } catch (RuntimeException e) {
            return Duration.ofHours(24);
        }
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("forgetdm-key-manifests-");
        } catch (IOException e) {
            throw new IllegalStateException("Cannot create a temporary manifest directory", e);
        }
    }

    private static Supplier<String> randomSecret() {
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        String value = HexFormat.of().formatHex(b);
        return () -> value;
    }

    private static Supplier<String> memoized(Supplier<String> source) {
        return new Supplier<>() {
            private volatile String value;

            @Override
            public String get() {
                String v = value;
                if (v == null) {
                    v = source.get();
                    value = v;
                }
                return v;
            }
        };
    }
}
