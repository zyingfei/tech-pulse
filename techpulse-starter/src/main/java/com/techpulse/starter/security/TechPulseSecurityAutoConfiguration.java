package com.techpulse.starter.security;

import com.techpulse.starter.security.internal.ComponentAuthorizationInterceptor;
import com.techpulse.starter.security.internal.ComponentAuthorizationPolicy;
import com.techpulse.starter.security.internal.GrpcInternalAuthClientInterceptor;
import com.techpulse.starter.security.internal.GrpcInternalAuthServerInterceptor;
import com.techpulse.starter.security.internal.HttpInternalAuthClientFilter;
import com.techpulse.starter.security.internal.InternalServiceJwtAuthenticationConverter;
import com.techpulse.starter.security.internal.InternalServiceJwtDecoderFactory;
import com.techpulse.starter.security.internal.InternalServiceJwtProperties;
import com.techpulse.starter.security.internal.InternalServiceJwtSigner;
import com.techpulse.starter.security.internal.InternalServiceScopeRegistry;
import com.techpulse.starter.security.internal.YamlPropertySourceFactory;
import io.grpc.ClientInterceptor;
import io.grpc.ServerInterceptor;
import java.util.List;
import net.devh.boot.grpc.server.interceptor.GlobalServerInterceptorConfigurer;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.PropertySource;
import org.springframework.core.convert.converter.Converter;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;

/**
 * Auto-configures the external-auth filter chain.
 *
 * <p>Behaviour is gated by {@code techpulse.security.external-auth.mode}:
 *
 * <ul>
 *   <li>{@code cloudflare-access} — validates {@code Cf-Access-Jwt-Assertion} via Spring Security
 *       {@code oauth2-resource-server}, using a Nimbus {@link JwtDecoder} keyed on Cloudflare's
 *       JWKS URL, with issuer and audience validators. Anonymous paths pass through; everything
 *       else requires authentication.
 *   <li>{@code dev-header} — reserved for local-dev convenience (not implemented in this slice).
 *       Fails fast if enabled in the {@code alpha} profile.
 *   <li>{@code disabled} (default) — installs a permit-all chain so downstream services that
 *       include this starter don't accidentally inherit Spring Security's default form-login.
 * </ul>
 *
 * <p>Fail-fast: booting with {@code alpha} profile and {@code allowDevHeader=true} throws in {@link
 * #validateProfile()} before any request is served. This is a safety net so a stray YAML flip can't
 * silently disable auth in the live alpha cluster.
 */
@AutoConfiguration
@ConditionalOnClass({SecurityFilterChain.class, NimbusJwtDecoder.class})
@EnableConfigurationProperties({
    CloudflareAccessProperties.class,
    InternalServiceJwtProperties.class,
    ComponentAuthorizationPolicy.class
})
public class TechPulseSecurityAutoConfiguration implements InitializingBean {

    private final CloudflareAccessProperties properties;
    private final Environment environment;

    public TechPulseSecurityAutoConfiguration(
            CloudflareAccessProperties properties, Environment environment) {
        this.properties = properties;
        this.environment = environment;
    }

    // --- Slice 7: security observability. Gated on Micrometer being present
    // so the starter stays usable in minimal test contexts. ---

    @Bean
    @ConditionalOnClass(io.micrometer.core.instrument.MeterRegistry.class)
    @org.springframework.boot.autoconfigure.condition.ConditionalOnBean(
            io.micrometer.core.instrument.MeterRegistry.class)
    @ConditionalOnMissingBean
    SecurityMetrics techPulseSecurityMetrics(io.micrometer.core.instrument.MeterRegistry registry) {
        return new SecurityMetrics(registry);
    }

    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnBean(SecurityMetrics.class)
    @ConditionalOnMissingBean
    CloudflareAccessEventListener cloudflareAccessEventListener(SecurityMetrics metrics) {
        return new CloudflareAccessEventListener(metrics);
    }

    @Bean
    @ConditionalOnMissingBean
    RequestIdMdcFilter requestIdMdcFilter() {
        return new RequestIdMdcFilter();
    }

    @Override
    public void afterPropertiesSet() {
        validateProfile();
    }

    private void validateProfile() {
        boolean inAlpha = false;
        for (String profile : environment.getActiveProfiles()) {
            if ("alpha".equalsIgnoreCase(profile)) {
                inAlpha = true;
                break;
            }
        }
        if (inAlpha && properties.allowDevHeader()) {
            throw new IllegalStateException(
                    "techpulse.security.external-auth.allow-dev-header=true is forbidden in the"
                            + " 'alpha' profile. This safety check prevents accidentally disabling"
                            + " Cloudflare Access in production. Either remove the profile or the"
                            + " allow-dev-header flag.");
        }
        if (inAlpha && properties.mode() != CloudflareAccessProperties.Mode.CLOUDFLARE_ACCESS) {
            throw new IllegalStateException(
                    "The 'alpha' profile requires techpulse.security.external-auth.mode"
                            + "=cloudflare-access (currently "
                            + properties.mode()
                            + ").");
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(
            prefix = "techpulse.security.external-auth",
            name = "mode",
            havingValue = "cloudflare-access")
    static class CloudflareAccessConfiguration {

        @Bean
        @ConditionalOnMissingBean
        JwtDecoder cloudflareAccessJwtDecoder(CloudflareAccessProperties properties) {
            String teamDomain = requireNonBlank(properties.teamDomain(), "team-domain");
            List<String> audiences = requireNonEmpty(properties.audiences(), "audiences");
            String jwkSetUri = stripTrailingSlash(teamDomain) + "/cdn-cgi/access/certs";
            NimbusJwtDecoder decoder =
                    NimbusJwtDecoder.withJwkSetUri(jwkSetUri)
                            .jwsAlgorithm(
                                    org.springframework.security.oauth2.jose.jws.SignatureAlgorithm
                                            .RS256)
                            .build();

            OAuth2TokenValidator<Jwt> issuerValidator = new JwtIssuerValidator(teamDomain);
            OAuth2TokenValidator<Jwt> audienceValidator =
                    new JwtClaimValidator<Object>(
                            "aud", aud -> containsAllowedAudience(aud, audiences));
            OAuth2TokenValidator<Jwt> defaults = JwtValidators.createDefault();
            decoder.setJwtValidator(
                    new DelegatingOAuth2TokenValidator<>(
                            defaults,
                            new JwtTimestampValidator(),
                            issuerValidator,
                            audienceValidator));
            return decoder;
        }

        @Bean
        @ConditionalOnMissingBean
        BearerTokenResolver cloudflareAccessBearerTokenResolver() {
            return new CloudflareAccessBearerTokenResolver();
        }

        @Bean
        @ConditionalOnMissingBean
        Converter<Jwt, AbstractAuthenticationToken> cloudflareAccessJwtAuthenticationConverter() {
            return new CloudflareAccessJwtAuthenticationConverter();
        }

        @Bean
        SecurityFilterChain cloudflareAccessSecurityFilterChain(
                HttpSecurity http,
                CloudflareAccessProperties properties,
                BearerTokenResolver bearerTokenResolver,
                Converter<Jwt, AbstractAuthenticationToken> authenticationConverter)
                throws Exception {
            String[] anonymousPaths = properties.anonymousPaths().toArray(String[]::new);
            // CORS handling stays in each app's own CorsFilter bean (e.g.
            // gateway's ServletCorsConfiguration); no .cors() here so Spring
            // Security doesn't demand a CorsConfigurationSource we don't own.
            http.csrf(csrf -> csrf.disable())
                    .sessionManagement(
                            session ->
                                    session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                    .authorizeHttpRequests(
                            auth -> {
                                if (anonymousPaths.length > 0) {
                                    auth.requestMatchers(anonymousPaths).permitAll();
                                }
                                if (properties.required()) {
                                    auth.anyRequest().authenticated();
                                } else {
                                    auth.anyRequest().permitAll();
                                }
                            })
                    .oauth2ResourceServer(
                            oauth2 ->
                                    oauth2.bearerTokenResolver(bearerTokenResolver)
                                            .jwt(
                                                    jwt ->
                                                            jwt.jwtAuthenticationConverter(
                                                                    authenticationConverter))
                                            .authenticationEntryPoint(
                                                    new HttpStatusEntryPoint(
                                                            HttpStatus.UNAUTHORIZED)));
            return http.build();
        }

        private static String requireNonBlank(String value, String field) {
            if (value == null || value.isBlank()) {
                throw new IllegalStateException(
                        "techpulse.security.external-auth."
                                + field
                                + " must be set when"
                                + " mode=cloudflare-access.");
            }
            return value;
        }

        private static List<String> requireNonEmpty(List<String> values, String field) {
            if (values == null || values.isEmpty()) {
                throw new IllegalStateException(
                        "techpulse.security.external-auth."
                                + field
                                + " must be set when"
                                + " mode=cloudflare-access.");
            }
            return values;
        }

        private static boolean containsAllowedAudience(Object audClaim, List<String> audiences) {
            if (audClaim instanceof String aud) {
                return audiences.contains(aud);
            }
            if (audClaim instanceof List<?> auds) {
                return auds.stream()
                        .filter(String.class::isInstance)
                        .map(String.class::cast)
                        .anyMatch(audiences::contains);
            }
            return false;
        }

        private static String stripTrailingSlash(String value) {
            return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
        }
    }

    /**
     * When the starter is pulled in by a service that doesn't configure external auth, install a
     * permit-all chain so Spring Security's default form-login doesn't kick in and break health
     * probes or gRPC sidecars. Internal service JWT protection lands on these services in a later
     * slice via its own filter chain.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(
            prefix = "techpulse.security.external-auth",
            name = "mode",
            havingValue = "disabled",
            matchIfMissing = true)
    static class PermitAllConfiguration {

        @Bean
        SecurityFilterChain permitAllFilterChain(HttpSecurity http) throws Exception {
            http.csrf(csrf -> csrf.disable())
                    .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                    .sessionManagement(
                            session ->
                                    session.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
            return http.build();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(
            prefix = "techpulse.security.internal",
            name = "enabled",
            havingValue = "true")
    @PropertySource(
            value = "classpath:component-policy.alpha.yml",
            factory = YamlPropertySourceFactory.class)
    static class InternalServiceConfiguration {

        @Bean
        InternalServiceJwtSigner internalServiceJwtSigner(
                InternalServiceJwtProperties properties, Environment environment) {
            return new InternalServiceJwtSigner(properties, environment);
        }

        @Bean
        InternalServiceJwtDecoderFactory internalServiceJwtDecoderFactory(
                InternalServiceJwtProperties properties) {
            return new InternalServiceJwtDecoderFactory(properties);
        }

        @Bean
        @Qualifier("internalJwtDecoder")
        JwtDecoder internalJwtDecoder(InternalServiceJwtDecoderFactory factory) {
            return factory.internalJwtDecoder();
        }

        @Bean
        InternalServiceScopeRegistry internalServiceScopeRegistry(
                InternalServiceJwtProperties properties) {
            return new InternalServiceScopeRegistry(
                    properties.getGrpcScopes(), properties.getHttpScopes());
        }

        @Bean
        GrpcInternalAuthClientInterceptor grpcInternalAuthClientInterceptor(
                InternalServiceJwtProperties properties, InternalServiceJwtSigner signer) {
            return new GrpcInternalAuthClientInterceptor(properties, signer);
        }

        @Bean
        GrpcInternalAuthServerInterceptor grpcInternalAuthServerInterceptor(
                InternalServiceJwtProperties properties,
                @Qualifier("internalJwtDecoder") JwtDecoder decoder) {
            return new GrpcInternalAuthServerInterceptor(
                    properties,
                    decoder,
                    new InternalServiceJwtAuthenticationConverter(properties.getAudiencePrefix()));
        }

        @Bean
        ComponentAuthorizationInterceptor componentAuthorizationInterceptor(
                InternalServiceJwtProperties properties,
                ComponentAuthorizationPolicy policy,
                InternalServiceScopeRegistry scopeRegistry,
                org.springframework.beans.factory.ObjectProvider<SecurityMetrics> securityMetrics) {
            return new ComponentAuthorizationInterceptor(
                    properties, policy, scopeRegistry, securityMetrics.getIfAvailable());
        }

        @Bean
        HttpInternalAuthClientFilter httpInternalAuthClientFilter(
                InternalServiceJwtProperties properties, InternalServiceJwtSigner signer) {
            return new HttpInternalAuthClientFilter(properties, signer);
        }

        @Bean
        org.springframework.web.reactive.function.client.ExchangeFilterFunction
                internalAuthExchangeFilterFunction(HttpInternalAuthClientFilter filter) {
            return filter.exchangeFilterFunction();
        }

        @Bean
        @ConditionalOnClass({GlobalServerInterceptorConfigurer.class, ServerInterceptor.class})
        GlobalServerInterceptorConfigurer internalAuthGlobalServerInterceptorConfigurer(
                GrpcInternalAuthServerInterceptor authInterceptor,
                ComponentAuthorizationInterceptor authorizationInterceptor) {
            return interceptors -> {
                interceptors.add(authInterceptor);
                interceptors.add(authorizationInterceptor);
            };
        }

        @Bean
        ClientInterceptor internalAuthClientInterceptor(
                GrpcInternalAuthClientInterceptor interceptor) {
            return interceptor;
        }
    }
}
