package io.forgetdm.core.temenos;

import org.junit.jupiter.api.Test;
import java.io.StringReader;
import java.sql.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class OracleTafjViewAdapterTest {
    @Test void readsFullDefinitionFromCatalogOnly() throws Exception {
        Connection c = mock(Connection.class); DatabaseMetaData md = mock(DatabaseMetaData.class);
        when(c.getMetaData()).thenReturn(md); when(md.getDatabaseProductName()).thenReturn("Oracle");
        PreparedStatement dependencies = mock(PreparedStatement.class), definition = mock(PreparedStatement.class);
        when(c.prepareStatement(startsWith("SELECT DISTINCT NAME"))).thenReturn(dependencies);
        when(c.prepareStatement(startsWith("SELECT TEXT_LENGTH, TEXT"))).thenReturn(definition);
        ResultSet deps = mock(ResultSet.class), ddl = mock(ResultSet.class);
        when(dependencies.executeQuery()).thenReturn(deps); when(deps.next()).thenReturn(true, false); when(deps.getString(1)).thenReturn("V_CUSTOMER");
        when(definition.executeQuery()).thenReturn(ddl); when(ddl.next()).thenReturn(true);
        String sql = "SELECT " + " ".repeat(4100) + "extractValue(a.XMLRECORD, '/row/c1[1]') NAME FROM BANK.F_CUSTOMER a";
        when(ddl.getInt(1)).thenReturn(sql.length()); when(ddl.getCharacterStream(2)).thenReturn(new StringReader(sql));
        var inventory = OracleTafjViewAdapter.inspect(c, "BANK", "F_CUSTOMER", "XMLRECORD", "RECID");
        assertEquals("/row/c1[1]", inventory.views().get(0).proposal().fields().get(0).selector());
        verify(dependencies).setString(3, "F_CUSTOMER"); verify(dependencies).setMaxRows(21); verify(definition).setString(2, "V_CUSTOMER");
        verify(c, never()).createStatement(); verify(c, never()).commit();
        assertTrue(mockingDetails(c).getInvocations().stream().filter(i -> i.getMethod().getName().equals("prepareStatement")).allMatch(i -> i.getArgument(0, String.class).startsWith("SELECT ")));
    }
    @Test void noVisibleViewsIsNotClaimedAsCompleteInventory() throws Exception {
        Connection c = mock(Connection.class); DatabaseMetaData md = mock(DatabaseMetaData.class); when(c.getMetaData()).thenReturn(md); when(md.getDatabaseProductName()).thenReturn("Oracle");
        PreparedStatement ps = mock(PreparedStatement.class); ResultSet r = mock(ResultSet.class); when(c.prepareStatement(anyString())).thenReturn(ps); when(ps.executeQuery()).thenReturn(r);
        var result = OracleTafjViewAdapter.inspect(c, "BANK", "F_CUSTOMER", "XMLRECORD", "RECID");
        assertTrue(result.views().isEmpty()); assertTrue(result.limitations().stream().anyMatch(s -> s.contains("does not prove")));
    }
    @Test void rejectsInvalidIdentifiersBeforeAccess() {
        Connection c = mock(Connection.class);
        assertThrows(IllegalArgumentException.class, () -> OracleTafjViewAdapter.inspect(c, "BANK;DROP", "X", "Y", "Z")); verifyNoInteractions(c);
    }
}
