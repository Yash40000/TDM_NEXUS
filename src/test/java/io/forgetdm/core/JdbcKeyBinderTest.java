package io.forgetdm.core;

import org.junit.jupiter.api.Test;
import java.sql.*;
import static org.junit.jupiter.api.Assertions.*;

class JdbcKeyBinderTest {
    @Test void usesDriverQuotingForMysqlMetadataReads() throws Exception {
        Connection c = org.mockito.Mockito.mock(Connection.class);
        DatabaseMetaData db = org.mockito.Mockito.mock(DatabaseMetaData.class);
        PreparedStatement p = org.mockito.Mockito.mock(PreparedStatement.class);
        ResultSet r = org.mockito.Mockito.mock(ResultSet.class);
        ResultSetMetaData shape = org.mockito.Mockito.mock(ResultSetMetaData.class);
        org.mockito.Mockito.when(c.getMetaData()).thenReturn(db);
        org.mockito.Mockito.when(db.getIdentifierQuoteString()).thenReturn("`");
        org.mockito.Mockito.when(c.prepareStatement("SELECT `id` FROM `bank`.`accounts` WHERE 1=0")).thenReturn(p);
        org.mockito.Mockito.when(p.executeQuery()).thenReturn(r);
        org.mockito.Mockito.when(r.getMetaData()).thenReturn(shape);
        org.mockito.Mockito.when(shape.getColumnType(1)).thenReturn(Types.VARCHAR);
        org.mockito.Mockito.when(shape.getColumnTypeName(1)).thenReturn("VARCHAR");
        assertEquals(Types.VARCHAR, JdbcKeyBinder.column(c, "bank", "accounts", "id").jdbcType());
        org.mockito.Mockito.verify(p).setQueryTimeout(30);
    }
    @Test void preservesTextZerosAndBindsLargeNumbersFromMetadata() throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:h2:mem:typedkeys")) {
            c.createStatement().execute("CREATE TABLE \"keys\" (\"text\" VARCHAR(50), \"number\" DECIMAL(38,0))");
            try (var p = c.prepareStatement("INSERT INTO \"keys\" VALUES (?,?)")) {
                JdbcKeyBinder.bind(p, 1, "000123", JdbcKeyBinder.column(c, "PUBLIC", "keys", "text"));
                JdbcKeyBinder.bind(p, 2, "123456789012345678901234567890", JdbcKeyBinder.column(c, "PUBLIC", "keys", "number"));
                p.executeUpdate();
            }
            try (var p = c.prepareStatement("SELECT \"text\", \"number\" FROM \"keys\" WHERE \"text\"=?")) {
                JdbcKeyBinder.bind(p, 1, "000123", JdbcKeyBinder.column(c, "PUBLIC", "keys", "text"));
                try (var r = p.executeQuery()) { assertTrue(r.next()); assertEquals("000123", r.getString(1)); assertEquals("123456789012345678901234567890", r.getString(2)); }
            }
        }
    }
    @Test void failsClosedForIncompatibleKeyTypes() throws Exception {
        PreparedStatement p = org.mockito.Mockito.mock(PreparedStatement.class);
        assertThrows(SQLException.class, () -> JdbcKeyBinder.bind(p, 1, "1.2", new JdbcKeyBinder.KeyType(Types.INTEGER, "INTEGER")));
        assertThrows(SQLException.class, () -> JdbcKeyBinder.bind(p, 1, "secret-id", new JdbcKeyBinder.KeyType(Types.SQLXML, "XML")));
        JdbcKeyBinder.bind(p, 1, null, new JdbcKeyBinder.KeyType(Types.INTEGER, "INTEGER"));
        org.mockito.Mockito.verify(p).setNull(1, Types.INTEGER);
        org.mockito.Mockito.verify(p, org.mockito.Mockito.never()).setLong(org.mockito.Mockito.anyInt(), org.mockito.Mockito.anyLong());
    }
}
