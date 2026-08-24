package io.forgetdm.ai.requirement.connector;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class RequirementConnectorRequestSizeFilterTest {
    @Test
    void declaredOversizedConnectorJsonIsRejectedBeforeControllerDispatch() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST",
                "/api/agent/requirements/connectors/normalized/preview");
        request.setContent(new byte[(int) RequirementConnectorRequestSizeFilter.MAX_REQUEST_BYTES + 1]);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean dispatched = new AtomicBoolean();

        new RequirementConnectorRequestSizeFilter().doFilter(request, response,
                (ignoredRequest, ignoredResponse) -> dispatched.set(true));

        assertEquals(413, response.getStatus());
        assertFalse(dispatched.get());
    }

    @Test
    void chunkedAndContextPathBodiesAreBoundWhileStreaming() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST",
                "/forge/api/agent/requirements/connectors/normalized/preview") {
            @Override public long getContentLengthLong() { return -1; }
        };
        request.setContextPath("/forge");
        request.setServletPath("/api/agent/requirements/connectors/normalized/preview");
        request.setContent(new byte[(int) RequirementConnectorRequestSizeFilter.MAX_REQUEST_BYTES + 1]);
        MockHttpServletResponse response = new MockHttpServletResponse();

        new RequirementConnectorRequestSizeFilter().doFilter(request, response,
                (bounded, ignored) -> bounded.getInputStream().transferTo(java.io.OutputStream.nullOutputStream()));

        assertEquals(413, response.getStatus());
    }
}
