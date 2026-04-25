package com.techpulse.starter.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;

class TechPulseSecurityAutoConfigurationTest {

    private final WebApplicationContextRunner runner =
            new WebApplicationContextRunner()
                    .withConfiguration(
                            AutoConfigurations.of(
                                    SecurityAutoConfiguration.class,
                                    TechPulseSecurityAutoConfiguration.class));

    @Test
    void default_mode_installs_permit_all_chain_and_no_jwt_decoder() {
        runner.run(
                context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasBean("permitAllFilterChain");
                    assertThat(context).doesNotHaveBean(JwtDecoder.class);
                });
    }

    @Test
    void cloudflare_access_mode_installs_jwt_decoder_and_filter_chain() {
        runner.withPropertyValues(
                        "techpulse.security.external-auth.mode=cloudflare-access",
                        "techpulse.security.external-auth.team-domain=https://team.cloudflareaccess.com",
                        "techpulse.security.external-auth.audience=test-aud-123",
                        "techpulse.security.external-auth.required=true")
                .run(
                        context -> {
                            assertThat(context).hasNotFailed();
                            assertThat(context).hasSingleBean(JwtDecoder.class);
                            assertThat(context).hasSingleBean(SecurityFilterChain.class);
                            assertThat(context.getBean(JwtDecoder.class)).isNotNull();
                        });
    }

    @Test
    void cloudflare_access_mode_accepts_multiple_audiences() {
        runner.withPropertyValues(
                        "techpulse.security.external-auth.mode=cloudflare-access",
                        "techpulse.security.external-auth.team-domain=https://team.cloudflareaccess.com",
                        "techpulse.security.external-auth.audiences[0]=alpha-aud",
                        "techpulse.security.external-auth.audiences[1]=admin-aud",
                        "techpulse.security.external-auth.required=true")
                .run(
                        context -> {
                            assertThat(context).hasNotFailed();
                            CloudflareAccessProperties properties =
                                    context.getBean(CloudflareAccessProperties.class);
                            assertThat(properties.audiences())
                                    .containsExactly("alpha-aud", "admin-aud");
                            assertThat(context).hasSingleBean(JwtDecoder.class);
                        });
    }

    @Test
    void cloudflare_access_mode_without_team_domain_fails_fast() {
        runner.withPropertyValues(
                        "techpulse.security.external-auth.mode=cloudflare-access",
                        "techpulse.security.external-auth.audience=test-aud-123")
                .run(
                        context -> {
                            assertThat(context).hasFailed();
                            assertThat(context.getStartupFailure())
                                    .rootCause()
                                    .hasMessageContaining("team-domain");
                        });
    }

    @Test
    void cloudflare_access_mode_without_audience_fails_fast() {
        runner.withPropertyValues(
                        "techpulse.security.external-auth.mode=cloudflare-access",
                        "techpulse.security.external-auth.team-domain=https://team.cloudflareaccess.com")
                .run(
                        context -> {
                            assertThat(context).hasFailed();
                            assertThat(context.getStartupFailure())
                                    .rootCause()
                                    .hasMessageContaining("audiences");
                        });
    }

    @Test
    void alpha_profile_with_allow_dev_header_fails_fast() {
        runner.withPropertyValues(
                        "spring.profiles.active=alpha",
                        "techpulse.security.external-auth.mode=cloudflare-access",
                        "techpulse.security.external-auth.team-domain=https://team.cloudflareaccess.com",
                        "techpulse.security.external-auth.audience=test-aud",
                        "techpulse.security.external-auth.allow-dev-header=true")
                .run(
                        context -> {
                            assertThat(context).hasFailed();
                            assertThat(context.getStartupFailure())
                                    .rootCause()
                                    .hasMessageContaining("allow-dev-header=true is forbidden");
                        });
    }

    @Test
    void alpha_profile_with_mode_disabled_fails_fast() {
        runner.withPropertyValues(
                        "spring.profiles.active=alpha",
                        "techpulse.security.external-auth.mode=disabled")
                .run(
                        context -> {
                            assertThat(context).hasFailed();
                            assertThat(context.getStartupFailure())
                                    .rootCause()
                                    .hasMessageContaining("alpha' profile requires");
                        });
    }

    @Test
    void non_alpha_profile_with_disabled_mode_boots_cleanly() {
        runner.withPropertyValues(
                        "spring.profiles.active=local",
                        "techpulse.security.external-auth.mode=disabled")
                .run(
                        context -> {
                            assertThat(context).hasNotFailed();
                            assertThat(context).hasBean("permitAllFilterChain");
                        });
    }

    @Test
    void non_alpha_profile_allow_dev_header_boots() {
        // Outside of alpha, allow-dev-header is OK (the fail-fast only applies
        // in the alpha profile).
        runner.withPropertyValues(
                        "spring.profiles.active=local",
                        "techpulse.security.external-auth.mode=disabled",
                        "techpulse.security.external-auth.allow-dev-header=true")
                .run(
                        context -> {
                            assertThat(context).hasNotFailed();
                        });
    }
}
