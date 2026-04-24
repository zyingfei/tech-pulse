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
    // spans — auto-instrumented HTTP/DB/gRPC spans still flow via the
    // javaagent, but manual business spans like
    // `techpulse.browser.annotate.infer_entities` never reach Tempo.
    api("io.micrometer:micrometer-tracing-bridge-otel")
    // OTel SDK on the APPLICATION classpath. Required even with the OTel
    // javaagent active: Spring Boot's OpenTelemetryAutoConfiguration uses
    // @ConditionalOnClass(SdkTracerProvider.class) against the application
    // classloader. The javaagent injects SDK classes into its own
    // classloader, invisible to Spring's condition check — so without this
    // dependency the `OtelTracer` bean never registers and the bridge
    // above has no tracer to dispatch to. Verified on alpha 2026-04-24:
    // after landing the bridge alone, zero manual spans reached Tempo
    // despite healthy auto-instrumentation.
    // The javaagent coexists fine with an app-classpath SDK; it detects
    // and attaches to the existing SDK instead of double-initializing.
    // `opentelemetry-exporter-otlp` brings `opentelemetry-sdk` as a
    // transitive.
    api("io.opentelemetry:opentelemetry-exporter-otlp")

    // Testing
    testImplementation(libs.spring.boot.starter.test)
    testImplementation(libs.spring.boot.starter.security)
    testImplementation(libs.spring.boot.starter.oauth2.resource.server)
    testImplementation(libs.spring.security.test)
    testImplementation("io.grpc:grpc-inprocess:${libs.versions.grpc.get()}")
    testImplementation("jakarta.servlet:jakarta.servlet-api:6.0.0")
}
