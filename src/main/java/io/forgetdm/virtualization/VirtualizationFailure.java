package io.forgetdm.virtualization;

import io.forgetdm.common.ApiException;
import org.springframework.http.HttpStatus;

/** Only fixed explanations and validated metadata identifiers may cross the operation boundary. */
final class VirtualizationFailure extends ApiException {
    static final String INVALID_TIMESTAMP = "INVALID_SNAPSHOT_TIMESTAMP";
    private final String table;
    private final String column;

    private VirtualizationFailure(String table, String column) {
        super(HttpStatus.BAD_REQUEST, publicMessage(INVALID_TIMESTAMP, table, column));
        this.table = identifier(table);
        this.column = identifier(column);
        // Do not retain the parsing exception: it can contain the original sensitive value.
    }

    static VirtualizationFailure invalidTimestamp(String table, String column) {
        return new VirtualizationFailure(table, column);
    }

    String code() { return INVALID_TIMESTAMP; }
    String table() { return table; }
    String column() { return column; }

    static String publicMessage(Object code, Object table, Object column) {
        if (!INVALID_TIMESTAMP.equals(code)) return null;
        return "Snapshot timestamp cannot be restored in " + identifier(table) + "." + identifier(column)
                + ". Check the timestamp format and timezone offset, then capture a corrected snapshot. "
                + "Raw values are not shown.";
    }

    private static String identifier(Object value) {
        String text = value == null ? "" : String.valueOf(value);
        return text.matches("[A-Za-z_][A-Za-z0-9_$]{0,127}") ? text : "[field]";
    }
}
