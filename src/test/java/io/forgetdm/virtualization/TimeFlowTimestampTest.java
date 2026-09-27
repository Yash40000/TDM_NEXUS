package io.forgetdm.virtualization;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.datasource.SqlDialect;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Path;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.ExecutorService;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TimeFlowTimestampTest {
    @TempDir Path directory;
    private final ObjectMapper json = new ObjectMapper();

    @ParameterizedTest
    @CsvSource({
            "2026-10-03 12:34:56-04,2026-10-03T16:34:56Z",
            "2026-10-03 12:34:56-04:00,2026-10-03T16:34:56Z",
            "2026-10-03 12:34:56-0430,2026-10-03T17:04:56Z",
            "2026-10-03 12:34:56+05,2026-10-03T07:34:56Z",
            "2026-10-03 12:34:56+05:30,2026-10-03T07:04:56Z",
            "2026-10-03 12:34:56+0530,2026-10-03T07:04:56Z",
            "2026-10-03T12:34:56Z,2026-10-03T12:34:56Z",
            "2026-10-03 12:34:56.123456789-04,2026-10-03T16:34:56.123456789Z",
            "2026-10-03 12:34:56.123456 +02:30,2026-10-03T10:04:56.123456Z",
            "2026-10-03 12:34:56+05:30:15,2026-10-03T07:04:41Z",
            "2026-10-03 12:34:56-043012,2026-10-03T17:05:08Z"
    })
    void restoresPgTimestamptzEvenWhenDriverReportsTimestamp93(String source, String expected) throws Exception {
        ChunkStore pool = new ChunkStore(directory);
        TimeFlowEngine engine = new TimeFlowEngine(pool);
        var manifest = manifest(pool, zoned(Types.TIMESTAMP, "timestamptz"), source);
        try (Connection target = memory()) {
            target.createStatement().execute("SET TIME ZONE '+09:00'");
            assertEquals(2, engine.materialize(target, SqlDialect.H2, manifest));
            try (ResultSet rows = target.createStatement().executeQuery("SELECT event_ts FROM events ORDER BY id")) {
                assertEquals(Types.TIMESTAMP_WITH_TIMEZONE, rows.getMetaData().getColumnType(1));
                assertTrue(rows.next());
                assertEquals(Instant.parse(expected), rows.getObject(1, OffsetDateTime.class).toInstant());
                assertTrue(rows.next()); assertNull(rows.getObject(1));
            }
            // A new bookmark must retain the offset semantics on a second restore.
            var capture = engine.ingest(target, "public");
            try (Connection second = memory()) {
                assertEquals(2, engine.materialize(second, SqlDialect.H2, engine.loadManifest(capture.manifestHash())));
                try (ResultSet rows = second.createStatement().executeQuery("SELECT event_ts FROM events WHERE id=1")) {
                    assertTrue(rows.next());
                    assertEquals(Instant.parse(expected), rows.getObject(1, OffsetDateTime.class).toInstant());
                }
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-10-03 12:34:56", "2026-10-03T12:34:56.123456789", "2026-10-03"})
    void plainTimestampsKeepWallTimeWithoutAddingAServerTimezone(String value) throws Exception {
        var pool = new ChunkStore(directory);
        try (Connection target = memory()) {
            target.createStatement().execute("SET TIME ZONE '-07:00'");
            var column = new SnapshotManifest.ColumnInfo("event_ts", Types.TIMESTAMP, "timestamp", 29, 9, true);
            new TimeFlowEngine(pool).materialize(target, SqlDialect.H2, manifest(pool, column, value));
            try (ResultSet rows = target.createStatement().executeQuery("SELECT event_ts FROM events WHERE id=1")) {
                assertTrue(rows.next());
                LocalDateTime expected = value.length() == 10 ? LocalDate.parse(value).atStartOfDay()
                        : LocalDateTime.parse(value.replace(' ', 'T'));
                assertEquals(expected, rows.getObject(1, LocalDateTime.class));
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"not-a-date private-customer-data", "2026-10-03T12:00:00", "2026-10-03T12:00:00-25:00", "infinity"})
    void invalidOrAmbiguousZonedValuesFailBeforeTargetDdlAndNeverExposeTheValue(String invalid) throws Exception {
        var pool = new ChunkStore(directory);
        try (Connection target = memory()) {
            target.createStatement().execute("CREATE TABLE events(id int primary key)");
            target.createStatement().execute("INSERT INTO events VALUES(99)");
            var manifest = manifest(pool, zoned(Types.TIMESTAMP, "timestamptz"), invalid);
            var failure = assertThrows(VirtualizationFailure.class,
                    () -> new TimeFlowEngine(pool).materialize(target, SqlDialect.H2, manifest));
            assertEquals(VirtualizationFailure.INVALID_TIMESTAMP, failure.code());
            assertTrue(failure.getMessage().contains("events.event_ts"));
            assertFalse(failure.getMessage().contains(invalid));
            assertNull(failure.getCause());
            try (ResultSet rows = target.createStatement().executeQuery("SELECT id FROM events")) {
                assertTrue(rows.next()); assertEquals(99, rows.getInt(1)); assertFalse(rows.next());
            }
        }
    }

    @Test void zoneTypeNamesAndJdbcTypeBothSelectOffsetAwareDdl() {
        var engine = new TimeFlowEngine(new ChunkStore(directory));
        for (var column : List.of(zoned(Types.TIMESTAMP, "timestamptz"), zoned(Types.TIMESTAMP_WITH_TIMEZONE, "other"),
                zoned(Types.TIMESTAMP, "TIMESTAMP(6) WITH TIME ZONE"), zoned(Types.TIMESTAMP, "datetimeoffset"))) {
            assertEquals("TIMESTAMP(9) WITH TIME ZONE", engine.columnType(column, SqlDialect.H2));
            assertEquals("TIMESTAMP(6) WITH TIME ZONE", engine.columnType(column, SqlDialect.POSTGRES));
            assertEquals("DATETIMEOFFSET(7)", engine.columnType(column, SqlDialect.SQLSERVER));
        }
    }

    @Test void offsetLessTargetUsesExplicitUtcNotTheJvmTimezone() throws Exception {
        var engine = new TimeFlowEngine(new ChunkStore(directory));
        PreparedStatement statement = mock(PreparedStatement.class);
        ReflectionTestUtils.invokeMethod(engine, "bindRow", statement, SqlDialect.DB2, "events",
                List.of(zoned(Types.TIMESTAMP, "timestamptz")), List.of("2026-10-03 12:34:56-04"));
        verify(statement).setObject(1, LocalDateTime.parse("2026-10-03T16:34:56"), Types.TIMESTAMP);
    }

    @Test void actualOperationRetainsTimestampErrorCodeAndFailedStageWithoutRawData() throws Exception {
        var ops = new VirtOps();
        try {
            var pool = new ChunkStore(directory);
            var engine = new TimeFlowEngine(pool);
            ReflectionTestUtils.setField(engine, "operations", ops);
            var invalid = manifest(pool, zoned(Types.TIMESTAMP, "timestamptz"), "private-customer-data");
            String id = ops.run("PROVISION", "Regression fixture", () -> {
                try (Connection target = memory()) { return engine.materialize(target, SqlDialect.H2, invalid); }
                catch (SQLException unexpected) { throw new AssertionError(unexpected); }
            });
            for (int retry = 0; retry < 200 && !ops.view(id).containsKey("finishedAt"); retry++) Thread.sleep(10);
            var result = ops.view(id);
            assertEquals("FAILED", result.get("status"));
            assertEquals(VirtualizationFailure.INVALID_TIMESTAMP, result.get("errorCode"));
            assertEquals("event_ts", result.get("errorColumn"));
            assertTrue(result.get("stages").toString().contains("FAILED"));
            assertFalse(result.toString().contains("private-customer-data"));
        } finally { ((ExecutorService) ReflectionTestUtils.getField(ops, "exec")).shutdownNow(); }
    }

    private SnapshotManifest manifest(ChunkStore pool, SnapshotManifest.ColumnInfo column, String value) throws Exception {
        String chunk = pool.put(json.writeValueAsBytes(List.of(List.of("1", value), Arrays.asList("2", null)))).hash();
        return new SnapshotManifest(1, "public", List.of(new SnapshotManifest.TableManifest("events",
                List.of(new SnapshotManifest.ColumnInfo("id", Types.INTEGER, "int4", 10, 0, false), column),
                List.of("id"), 2, List.of(chunk))), List.of());
    }

    private static SnapshotManifest.ColumnInfo zoned(int type, String name) {
        return new SnapshotManifest.ColumnInfo("event_ts", type, name, 35, 9, true);
    }

    private static Connection memory() throws SQLException {
        return DriverManager.getConnection("jdbc:h2:mem:timestamp_" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE", "sa", "");
    }
}
