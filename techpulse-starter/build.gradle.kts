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

    // gRPC
    api(libs.grpc.spring.boot.starter)

    // Resilience & Rate Limiting
    api(libs.resilience4j.spring.boot3)
    api(libs.bucket4j.core)
    api(libs.caffeine)

    // Observability
    api(libs.micrometer.registry.prometheus)
    api(libs.opentelemetry.api)

    // Testing
    testImplementation(libs.spring.boot.starter.test)
}
