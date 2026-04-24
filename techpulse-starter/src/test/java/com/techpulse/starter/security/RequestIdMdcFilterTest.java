package com.techpulse.starter.security;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestIdMdcFilterTest {

    private final RequestIdMdcFilter filter = new RequestIdMdcFilter();

    @Test
    void honors_x_request_id_header_and_echoes_it_back() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/browser/config");
        request.addHeader("X-Request-Id", "req-abc-123");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MdcCaptureChain chain = new MdcCaptureChain();

        filter.doFilter(request, response, chain);

        assertThat(chain.capturedRequestId).isEqualTo("req-abc-123");
        assertThat(response.getHeader("X-Request-Id")).isEqualTo("req-abc-123");
        assertThat(MDC.get(RequestIdMdcFilter.MDC_KEY)).isNull(); // cleared after filter
    }

    @Test
    void falls_back_to_cf_ray_when_x_request_id_absent() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/health");
        request.addHeader("Cf-Ray", "8a1b2c3d-SFO");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MdcCaptureChain chain = new MdcCaptureChain();

        filter.doFilter(request, response, chain);

        assertThat(chain.capturedRequestId).isEqualTo("8a1b2c3d-SFO");
        assertThat(response.getHeader("X-Request-Id")).isEqualTo("8a1b2c3d-SFO");
    }

    @Test
    void generates_uuid_when_no_header_present() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/graphql");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MdcCaptureChain chain = new MdcCaptureChain();

        filter.doFilter(request, response, chain);

        assertThat(chain.capturedRequestId).isNotBlank();
        assertThat(response.getHeader("X-Request-Id")).isEqualTo(chain.capturedRequestId);
        // UUID shape
        assertThat(chain.capturedRequestId).matches("[0-9a-f-]{36}");
    }

    @Test
    void mdc_is_cleared_after_exception_in_chain() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/graphql");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain =
                (req, resp) -> {
                    throw new RuntimeException("boom");
                };

        try {
            filter.doFilter(request, response, chain);
        } catch (Exception ignored) {
            // expected
        }
        assertThat(MDC.get(RequestIdMdcFilter.MDC_KEY)).isNull();
    }

    private static final class MdcCaptureChain extends MockFilterChain {
        String capturedRequestId;

        @Override
        public void doFilter(ServletRequest request, ServletResponse response) {
            capturedRequestId = MDC.get(RequestIdMdcFilter.MDC_KEY);
        }
    }
}
