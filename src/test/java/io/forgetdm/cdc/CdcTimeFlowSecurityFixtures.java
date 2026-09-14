package io.forgetdm.cdc;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Test-only bridge to the package-private checkpoint contract; no production visibility changes. */
public final class CdcTimeFlowSecurityFixtures {
    private CdcTimeFlowSecurityFixtures() {}

    public static CdcService activeCapture(Long sourceId, Long captureId) {
        CdcService cdc = mock(CdcService.class);
        when(cdc.checkpoint(sourceId)).thenReturn(new CdcService.CdcCheckpoint(captureId, "core", "ACTIVE", "0/10", 0));
        return cdc;
    }
}
