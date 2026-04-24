plugins {
    alias(libs.plugins.spring.boot) apply false
    alias(libs.plugins.spring.dependency.management)
    `java-library`
}

dependencies {
    api(platform(libs.spring.boot.dependencies))

    // Core Spring Boot
    api(libs.spring.boot.starter.webflux)
    api(libs.spring.boot.starter.actuator)
    api(libs.spring.boot.starter.cache)
    api(libs.spring.boot.starter.validation)

    // Security — Cloudflare Access JWT validation + future internal service
    // JWTs. compileOnly so we can ship the servlet-based auto-config in the
    // starter without forcing a servlet container on services that run
    // webflux-only (entity-catalog, recommendation, graph-adjacency,
    // trend-signal, streaming-signal, insight). Services that actually need
    // the filter chain (gateway, admin-service) add these as runtime deps
    // themselves; the auto-config's @ConditionalOnClass(SecurityFilterChain)
    // keeps it inert elsewhere.
    compileOnly(libs.spring.boot.starter.security)
    compileOnly(libs.spring.boot.starter.oauth2.resource.server)
    // Servlet API is compile-only because the starter ships servlet-based
    // security code but doesn't bring its own container; each consuming
    // service provides Tomcat (via dgs/web) or skips the filter chain.
    compileOnly("jakarta.servlet:jakarta.servlet-api:6.0.0")

    // gRPC
    api(libs.grpc.spring.boot.starter)

    // Resilience & Rate Limiting
    api(libs.resilience4j.spring.boot3)
    api(libs.bucket4j.core)
    api(libs.caffeine)

    // Observability
    api(libs.micrometer.registry.prometheus)
    api(libs.opentelemetry.api)
    // Bridges Spring Boot's Micrometer ObservationRegistry to OTel spans.
    // Without this, Observation.createNotStarted(...) runs but emits no
    // spans — the auto-instrumented HTTP/DB/gRPC spans still work (those
    // are patched in by the javaagent), but manual business spans like
    // `techpulse.browser.annotate.infer_entities` never reach Tempo. The
    // javaagent supplies the OTel SDK at runtime; this bridge just wires
    // the Spring-managed ObservationRegistry to it. Version is BOM-managed
    // by Spring Boot Dependencies.
    api("io.micrometer:micrometer-tracing-bridge-otel")

    // Testing
    testImplementation(libs.spring.boot.starter.test)
    testImplementation(libs.spring.boot.starter.security)
    testImplementation(libs.spring.boot.starter.oauth2.resource.server)
    testImplementation(libs.spring.security.test)
    testImplementation("io.grpc:grpc-inprocess:${libs.versions.grpc.get()}")
    testImplementation("jakarta.servlet:jakarta.servlet-api:6.0.0")
}
