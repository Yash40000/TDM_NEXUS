package io.forgetdm.config;

import org.flywaydb.core.internal.resolver.ChecksumCalculator;
import org.flywaydb.core.internal.resource.filesystem.FileSystemResource;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Flyway refuses to start on any database whose applied migration text no longer matches the file
 * (checksum mismatch). This test pins the checksums of migrations that may already have run, using
 * Flyway's own calculator, so an in-place edit fails here instead of at a user's startup. To change
 * the schema, add a new Vnnn file. Regenerate the list only for migrations that never left a dev box:
 * {@code java ... MigrationChecksumTest --print}.
 */
class MigrationChecksumTest {
    private static final Path MIGRATIONS = Path.of("src/main/resources/db/migration");
    private static final Pattern VERSION = Pattern.compile("V(\\d+)__.+\\.sql");

    static int checksum(Path file) {
        FileSystemResource resource = new FileSystemResource(null, file.toString(), StandardCharsets.UTF_8, false);
        return ChecksumCalculator.calculate(resource);
    }

    private static Properties pinned() throws Exception {
        Properties p = new Properties();
        try (InputStream in = MigrationChecksumTest.class.getResourceAsStream("/db/migration-checksums.properties")) {
            if (in != null) { p.load(in); return p; }
        }
        try (InputStream in = Files.newInputStream(Path.of("src/test/resources/db/migration-checksums.properties"))) {
            p.load(in);
        }
        return p;
    }

    @Test
    void appliedMigrationsAreNotEditedInPlace() throws Exception {
        Properties pinned = pinned();
        assertFalse(pinned.isEmpty(), "No pinned migration checksums were found");
        List<String> changed = new ArrayList<>();
        for (String name : new TreeSet<>(pinned.stringPropertyNames())) {
            Path file = MIGRATIONS.resolve(name);
            if (!Files.exists(file)) { changed.add(name + " was deleted or renamed"); continue; }
            int expected = Integer.parseInt(pinned.getProperty(name).trim());
            int actual = checksum(file);
            if (expected != actual) changed.add(name + " (pinned " + expected + ", now " + actual + ")");
        }
        assertTrue(changed.isEmpty(), "Migrations changed after they may have been applied: " + changed
                + ". Revert them and put the change in a new migration.");
    }

    @Test
    void versionsAreUnique() throws Exception {
        Map<Integer, String> seen = new HashMap<>();
        try (var files = Files.list(MIGRATIONS)) {
            for (Path f : files.toList()) {
                Matcher m = VERSION.matcher(f.getFileName().toString());
                if (!m.matches()) continue;
                String previous = seen.put(Integer.parseInt(m.group(1)), f.getFileName().toString());
                assertNull(previous, "Two migrations share version " + m.group(1) + ": " + previous + " and " + f.getFileName());
            }
        }
    }

    /** Prints the pinned-checksum file for all current migrations. */
    public static void main(String[] args) throws Exception {
        List<Path> files;
        try (var list = Files.list(MIGRATIONS)) {
            files = list.filter(f -> VERSION.matcher(f.getFileName().toString()).matches())
                    .sorted(Comparator.comparingInt(f -> {
                        Matcher m = VERSION.matcher(f.getFileName().toString());
                        m.matches();
                        return Integer.parseInt(m.group(1));
                    })).toList();
        }
        for (Path f : files) System.out.println(f.getFileName() + "=" + checksum(f));
    }
}
