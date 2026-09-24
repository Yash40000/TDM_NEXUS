package io.forgetdm.core.temenos;

import org.junit.jupiter.api.Test;
import java.sql.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class OracleTafjMetadataAdapterTest {
    private Connection oracle(String payloadType, boolean composite, boolean virtual) throws Exception {
        Connection c = mock(Connection.class); DatabaseMetaData md = mock(DatabaseMetaData.class);
        when(c.getMetaData()).thenReturn(md); when(md.getDatabaseProductName()).thenReturn("Oracle"); when(md.getDatabaseProductVersion()).thenReturn("19 fixture only");
        PreparedStatement columns = mock(PreparedStatement.class), keys = mock(PreparedStatement.class);
        when(c.prepareStatement(startsWith("SELECT COLUMN_NAME"))).thenReturn(columns);
        when(c.prepareStatement(startsWith("SELECT cc.COLUMN_NAME"))).thenReturn(keys);
        ResultSet rs = mock(ResultSet.class); when(columns.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(true, true, false);
        when(rs.getString(1)).thenReturn("RECID", "XMLRECORD"); when(rs.getString(2)).thenReturn("VARCHAR2", payloadType);
        when(rs.getString(3)).thenReturn(null, "XMLTYPE".equals(payloadType) ? "SYS" : null);
        when(rs.getString(7)).thenReturn("N"); when(rs.getString(8)).thenReturn(virtual ? "YES" : "NO"); when(rs.getString(9)).thenReturn("NO");
        ResultSet pk = mock(ResultSet.class); when(keys.executeQuery()).thenReturn(pk);
        if (composite) { when(pk.next()).thenReturn(true, true, false); when(pk.getString(1)).thenReturn("RECID", "COMPANY"); }
        else { when(pk.next()).thenReturn(true, false); when(pk.getString(1)).thenReturn("RECID"); }
        return c;
    }
    @Test void inspectsXmlTypeWithoutReadingPayloadsOrClaimingCertification() throws Exception {
        Connection c = oracle("XMLTYPE", false, false);
        var result = OracleTafjMetadataAdapter.inspect(c, "24", "BANK", "F_CUSTOMER", "RECID", "XMLRECORD");
        assertEquals("ORACLE_XMLTYPE", result.storage()); assertTrue(result.physicalReady()); assertFalse(result.applicationCertified());
        assertEquals(64, result.fingerprint().length()); assertEquals(2, result.blockers().size());
        var calls = mockingDetails(c).getInvocations().stream().filter(i -> i.getMethod().getName().equals("prepareStatement")).toList();
        assertEquals(2, calls.size()); assertTrue(calls.stream().allMatch(i -> i.getArgument(0, String.class).startsWith("SELECT ")));
        verify(c, never()).createStatement(); verify(c, never()).commit();
    }
    @Test void rejectsOpaqueCompositeAndDerivedProfiles() throws Exception {
        assertFalse(OracleTafjMetadataAdapter.inspect(oracle("BLOB", false, false), "20", "BANK", "F_ACCOUNT", "RECID", "XMLRECORD").physicalReady());
        assertFalse(OracleTafjMetadataAdapter.inspect(oracle("CLOB", true, false), "21", "BANK", "F_ACCOUNT", "RECID", "XMLRECORD").physicalReady());
        assertFalse(OracleTafjMetadataAdapter.inspect(oracle("CLOB", false, true), "22", "BANK", "F_ACCOUNT", "RECID", "XMLRECORD").physicalReady());
    }
    @Test void characterStorageStillRequiresCodecAndDictionaryValidation() throws Exception {
        var profile = OracleTafjMetadataAdapter.inspect(oracle("CLOB", false, false), "23", "BANK", "F_ACCOUNT", "RECID", "XMLRECORD");
        assertEquals("CHARACTER_PAYLOAD_REQUIRES_CODEC_VALIDATION", profile.storage());
        assertFalse(profile.applicationCertified()); assertFalse(profile.blockers().isEmpty());
    }
    @Test void rejectsSqlAndOutOfScopeReleasesBeforeQuerying() throws Exception {
        Connection c = mock(Connection.class);
        assertThrows(IllegalArgumentException.class, () -> OracleTafjMetadataAdapter.inspect(c, "24", "BANK;DROP", "F_ACCOUNT", "RECID", "XMLRECORD"));
        assertThrows(IllegalArgumentException.class, () -> OracleTafjMetadataAdapter.inspect(c, "19", "BANK", "F_ACCOUNT", "RECID", "XMLRECORD"));
        verifyNoInteractions(c);
    }
}
