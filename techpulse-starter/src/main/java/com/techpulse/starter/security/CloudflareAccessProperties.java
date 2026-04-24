package com.techpulse.starter.security;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Config surface for external authentication.
 *
 * <p>The {@code mode} switches behaviour:
 *
 * <ul>
 *   <li>{@code cloudflare-access} — validate a Cloudflare Access JWT on every non-anonymous
 *       request. Used in the {@code alpha} profile.
 *   <li>{@code dev-header} — trust an {@code X-TechPulse-Dev-User} header for a named local dev.
 *       Allowed only outside of {@code alpha}.
 *   <li>{@code disabled} — no auth filter chain is installed; everything is anonymous. Only makes
 *       sense in tests.
 * </ul>
 *
 * <p>Fail-fast: {@code alpha} profile + {@code allowDevHeader=true} refuses to start (enforced by
 * {@code TechPulseSecurityAutoConfiguration}).
 */
@ConfigurationProperties(prefix = "techpulse.security.external-auth")
public record CloudflareAccessProperties(
        Mode mode,
        String teamDomain,
        String audience,
        boolean required,
        boolean allowDevHeader,
        List<String> anonymousPaths) {

    public CloudflareAccessProperties {
        mode = mode == null ? Mode.DISABLED : mode;
        anonymousPaths =
                anonymousPaths == null
                        ? List.of("/actuator/health", "/actuator/info", "/api/browser/config")
                        : List.copyOf(anonymousPaths);
    }

    public enum Mode {
        CLOUDFLARE_ACCESS,
        DEV_HEADER,
        DISABLED
    }
}
