package com.techpulse.starter.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Stamps every request with a request ID so access-auth, internal-auth, authorization denials,
 * and downstream logs can be correlated.
 *
 * <p>Precedence: incoming {@code X-Request-Id} header (or Cloudflare's {@code Cf-Ray}) is
 * preferred; otherwise a fresh UUID is generated. The value is placed into SLF4J MDC under the
 * {@code requestId} key and echoed back on the response so the caller can log the same id.
 *
 * <p>Runs very early so the id is available to every other filter / interceptor (in particular
 * {@link com.techpulse.starter.security.internal.GrpcInternalAuthClientInterceptor}, which
 * copies it into the internal JWT {@code request_id} claim for cross-service correlation).
 */
public class RequestIdMdcFilter extends OncePerRequestFilter implements Ordered {

    public static final String MDC_KEY = "requestId";
    public static final String HEADER = "X-Request-Id";
    public static final String CF_RAY_HEADER = "Cf-Ray";

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 10;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String id = request.getHeader(HEADER);
        if (id == null || id.isBlank()) {
            id = request.getHeader(CF_RAY_HEADER);
        }
        if (id == null || id.isBlank()) {
            id = UUID.randomUUID().toString();
        }
        MDC.put(MDC_KEY, id);
        response.setHeader(HEADER, id);
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove(MDC_KEY);
        }
    }
}
