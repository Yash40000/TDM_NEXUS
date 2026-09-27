package io.forgetdm.virtualization;

import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceEntity;
import org.junit.jupiter.api.Test;

import java.sql.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OracleNativeInspectorTest {
    @Test void oldOracleReturnsVersionWithoutQueryingNewReleaseViews() throws Exception {
        ConnectionFactory factory = mock(ConnectionFactory.class);
        Connection c = mock(Connection.class); DatabaseMetaData metadata = mock(DatabaseMetaData.class);
        when(factory.open(any())).thenReturn(c); when(c.getMetaData()).thenReturn(metadata);
        when(metadata.getDatabaseMajorVersion()).thenReturn(11);
        when(metadata.getDatabaseProductVersion()).thenReturn("11.2 XE");
        var result = new OracleNativeInspector(factory).inspect(new DataSourceEntity());
        assertEquals(11, result.inventory().majorVersion());
        verify(c, never()).createStatement(); verify(c).close();
    }

    @Test void credentialsNeverLeakOnConnectOrPrivilegeFailure() {
        ConnectionFactory factory = mock(ConnectionFactory.class);
        when(factory.open(any())).thenThrow(new RuntimeException("password=super-secret jdbc:oracle:thin:app/pass@host"));
        var result = new OracleNativeInspector(factory).inspect(new DataSourceEntity());
        assertNull(result.inventory()); assertNotNull(result.error());
        assertFalse(result.error().contains("secret")); assertFalse(result.error().contains("jdbc:"));
    }

    @Test void inventoryUsesOnlyBoundedSelectsAndKeepsExactScn() throws Exception {
        ConnectionFactory factory = mock(ConnectionFactory.class);
        Connection c = mock(Connection.class); DatabaseMetaData meta = mock(DatabaseMetaData.class);
        when(factory.open(any())).thenReturn(c); when(c.getMetaData()).thenReturn(meta);
        when(meta.getDatabaseMajorVersion()).thenReturn(19); when(meta.getDatabaseProductVersion()).thenReturn("19c");
        Statement st = mock(Statement.class); when(c.createStatement()).thenReturn(st);
        when(st.executeQuery(anyString())).thenAnswer(call -> {
            String sql = call.getArgument(0);
            assertTrue(sql.startsWith("SELECT ")); assertFalse(sql.contains(";"));
            ResultSet rs = mock(ResultSet.class); when(rs.next()).thenReturn(true, false);
            if (sql.contains("SYS_CONTEXT")) when(rs.getString(1)).thenReturn("1");
            else if (sql.contains("v$parameter")) when(rs.getString(1)).thenReturn("FALSE");
            else if (sql.contains("COUNT(*)")) when(rs.getString(1)).thenReturn("0");
            else if (sql.contains("FROM v$database")) {
                String[] values = {"PROD", "PROD_SITE", "123456", "100", "9007199254740993", "ARCHIVELOG",
                        "PRIMARY", "READ WRITE", "Linux x86 64-bit", "YES"};
                for (int index = 0; index < values.length; index++) when(rs.getString(index + 1)).thenReturn(values[index]);
            } else when(rs.getString(1)).thenReturn("/source/data/system.dbf");
            return rs;
        });
        var result = new OracleNativeInspector(factory).inspect(new DataSourceEntity());
        assertNull(result.error()); assertEquals("9007199254740993", result.inventory().currentScn());
        assertEquals(1, result.inventory().physicalFiles().size());
        verify(st, times(5)).setQueryTimeout(15);
        verify(st).setMaxRows(10_001); verify(st, never()).execute(anyString());
        verify(c, never()).commit(); verify(c).close();
    }
}
