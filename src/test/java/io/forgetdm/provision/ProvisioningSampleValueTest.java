package io.forgetdm.provision;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import javax.sql.rowset.serial.SerialBlob;
import javax.sql.rowset.serial.SerialClob;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The Data Scope source-vs-target sample returns plain JSON values. Oracle hands back vendor objects for
 * TIMESTAMP, TIMESTAMP WITH TIME ZONE, INTERVAL, ROWID and LOB columns, which the JSON writer cannot serialise
 * after the connection closes; that surfaced as "Unexpected server error" in the comparison panel.
 */
class ProvisioningSampleValueTest {

    /** Stands in for oracle.sql.TIMESTAMP: a driver object whose getters the JSON writer cannot handle. */
    static final class VendorTimestamp {
        public java.io.InputStream getStream() { return new java.io.ByteArrayInputStream(new byte[] {1, 2}); }
        @Override public String toString() { return "oracle.sql.TIMESTAMP@1f2e3d"; }
    }

    @Test
    void vendorObjectsBecomeTheDriversTextAndTheSampleSerialises() throws Exception {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("CREATED_AT", ProvisioningService.sampleValue(resultSet(new VendorTimestamp(), "2026-11-27 13:52:51.123456", null, null), 1, Types.TIMESTAMP));
        row.put("BALANCE", ProvisioningService.sampleValue(resultSet(new BigDecimal("1050.25"), "1050.25", null, null), 1, Types.NUMERIC));
        row.put("NOTES", ProvisioningService.sampleValue(resultSet(null, null, new SerialClob("masked note".toCharArray()), null), 1, Types.CLOB));
        row.put("PHOTO", ProvisioningService.sampleValue(resultSet(null, null, null, new SerialBlob(new byte[5])), 1, Types.BLOB));
        row.put("EMPTY", ProvisioningService.sampleValue(resultSet(null, null, null, null), 1, Types.VARCHAR));

        assertEquals("2026-11-27 13:52:51.123456", row.get("CREATED_AT"));
        assertEquals(new BigDecimal("1050.25"), row.get("BALANCE"));
        assertEquals("masked note", row.get("NOTES"));
        assertEquals("[5 bytes]", row.get("PHOTO"));
        assertEquals(null, row.get("EMPTY"));
        assertDoesNotThrow(() -> new ObjectMapper().writeValueAsString(Map.of("sourceRows", java.util.List.of(row))));
    }

    @Test
    void anUnreadableCellShowsItsTypeInsteadOfFailingTheSample() {
        ResultSet broken = (ResultSet) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {ResultSet.class},
                (proxy, method, args) -> { throw new SQLException("ORA-17004: Invalid column type"); });
        assertEquals("[unreadable TIMESTAMP_WITH_TIMEZONE]",
                ProvisioningService.sampleValue(broken, 1, Types.TIMESTAMP_WITH_TIMEZONE));
    }

    private static ResultSet resultSet(Object object, String text, java.sql.Clob clob, java.sql.Blob blob) {
        return (ResultSet) Proxy.newProxyInstance(ProvisioningSampleValueTest.class.getClassLoader(), new Class<?>[] {ResultSet.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getObject" -> object;
                    case "getString" -> text;
                    case "getClob", "getNClob" -> clob;
                    case "getBlob" -> blob;
                    case "getBytes" -> null;
                    case "wasNull" -> object == null && text == null;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }
}
