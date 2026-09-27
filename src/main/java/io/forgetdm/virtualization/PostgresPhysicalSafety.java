package io.forgetdm.virtualization;

import io.forgetdm.common.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.regex.Pattern;

/** Pure, testable contracts shared by physical capture and branch recovery. */
final class PostgresPhysicalSafety {
    private PostgresPhysicalSafety() {}
    /** Only application-authored, credential-free explanations may cross the API boundary. */
    static final class Rejection extends ApiException {
        private Rejection(String message) { super(org.springframework.http.HttpStatus.BAD_REQUEST, message); }
    }
    static Rejection rejected(String message) { return new Rejection(message); }
    record Evidence(String systemId, String kind, String controlHash) {
        String encode() { return "SCENARA_PG_V1\nMAJOR=17\nSYSTEM_ID=" + systemId
                + "\nKIND=" + kind + "\nCONTROL_SHA256=" + controlHash + "\n"; }
    }

    static String digest(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    static Evidence decode(String text, String expectedHash) {
        // exec() trims stdout, so the canonical representation ends with exactly one newline.
        String canonical = text.strip() + "\n";
        if (!("PG17:" + digest(canonical)).equals(expectedHash))
            throw PostgresPhysicalSafety.rejected("PostgreSQL snapshot evidence is missing or changed. Capture a new verified snapshot.");
        var match = Pattern.compile("SCENARA_PG_V1\\nMAJOR=17\\nSYSTEM_ID=([0-9]{1,20})\\nKIND=(BASEBACKUP|BOOKMARK)\\nCONTROL_SHA256=([0-9a-f]{64})\\n").matcher(canonical);
        if (!match.matches()) throw PostgresPhysicalSafety.rejected("Invalid PostgreSQL snapshot evidence.");
        return new Evidence(match.group(1), match.group(2), match.group(3));
    }

    static String systemId(String controlOutput) {
        var match = Pattern.compile("(?m)^Database system identifier:\\s*([0-9]{1,20})\\s*$").matcher(controlOutput);
        if (!match.find()) throw PostgresPhysicalSafety.rejected("PostgreSQL control-file identity could not be verified.");
        return match.group(1);
    }

    static void cleanShutdown(String controlOutput) {
        if (!Pattern.compile("(?m)^Database cluster state:\\s*shut down\\s*$").matcher(controlOutput).find())
            throw PostgresPhysicalSafety.rejected("PostgreSQL did not shut down cleanly. No bookmark was created.");
    }

    static void major(String value) {
        if (!"17".equals(value.trim())) throw PostgresPhysicalSafety.rejected("This physical PostgreSQL adapter targets version 17 only; no cross-major restore is allowed.");
    }

    static String snapshotRef(String value, String pool) {
        if (value == null || !value.startsWith(pool + "/") || !value.matches("[A-Za-z0-9_/.-]+@[A-Za-z0-9_-]+")
                || value.contains("..")) throw PostgresPhysicalSafety.rejected("Snapshot is outside the configured ZFS pool.");
        return value;
    }

    static String mount(String value) {
        if (value == null || !value.startsWith("/") || value.equals("/") || value.contains("..")
                || !value.matches("/[A-Za-z0-9_./-]+")) throw PostgresPhysicalSafety.rejected("Unsafe PostgreSQL dataset mountpoint.");
        return value;
    }

    static String bind(String value) {
        if (value == null || !value.matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}")) throw PostgresPhysicalSafety.rejected("Configure an explicit PostgreSQL IPv4 bind address.");
        for (String octet : value.split("\\.")) if (Integer.parseInt(octet) > 255 || !Integer.toString(Integer.parseInt(octet)).equals(octet)) throw PostgresPhysicalSafety.rejected("Invalid PostgreSQL bind address.");
        String[] parts = value.split("\\.");
        if (!(value.startsWith("127.") || value.startsWith("10.") || value.startsWith("192.168.")
                || (parts[0].equals("172") && Integer.parseInt(parts[1]) >= 16 && Integer.parseInt(parts[1]) <= 31)))
            throw PostgresPhysicalSafety.rejected("PostgreSQL VDBs require a loopback or private network bind address.");
        return value;
    }

    // Do not inherit source archive/restore commands, preload workers, replication connections,
    // includes, TLS key paths or absolute data/tablespace locations. A supported lab has no extensions.
    static String isolatedConfig() {
        return "listen_addresses = '*'\nport = 5432\nshared_buffers = '64MB'\nmax_connections = 100\nhot_standby = off\n"
                + "wal_level = replica\nmax_wal_senders = 10\nmax_worker_processes = 8\nmax_prepared_transactions = 0\n"
                + "max_locks_per_transaction = 64\narchive_mode = off\narchive_command = ''\n"
                + "restore_command = ''\nprimary_conninfo = ''\nprimary_slot_name = ''\n"
                + "shared_preload_libraries = ''\nsession_preload_libraries = ''\nlocal_preload_libraries = ''\n"
                + "max_logical_replication_workers = 0\nmax_sync_workers_per_subscription = 0\nsynchronous_standby_names = ''\n"
                + "ssl = off\nlogging_collector = off\nfsync = on\nfull_page_writes = on\n"
                + "hba_file = '/var/lib/postgresql/data/scenara_hba.conf'\n"
                + "ident_file = '/var/lib/postgresql/data/pg_ident.conf'\n";
    }
}
