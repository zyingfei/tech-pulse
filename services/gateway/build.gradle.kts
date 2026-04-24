import com.netflix.graphql.dgs.codegen.gradle.GenerateJavaTask

plugins {
    alias(libs.plugins.spring.boot)
    alias(libs.plugins.spring.dependency.management)
    alias(libs.plugins.dgs.codegen)
    application
}

application {
    mainClass.set("com.techpulse.gateway.Application")
}

dependencies {
    implementation(project(":techpulse-starter"))
    implementation(project(":proto"))
    implementation("org.springframework.boot:spring-boot-starter-webflux")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    // Spring Security + OAuth2 resource server for Cloudflare Access JWT
    // validation. Declared here (not in starter) because only the gateway
    // runs the servlet filter chain — other services stay webflux-only.
    implementation(libs.spring.boot.starter.security)
    implementation(libs.spring.boot.starter.oauth2.resource.server)
    implementation("com.meilisearch.sdk:meilisearch-java:0.20.1")
    implementation("org.ahocorasick:ahocorasick:0.6.3")
    implementation(libs.caffeine)

    // GraphQL
    implementation(libs.dgs.spring.boot.starter)

    // gRPC Client
    implementation(libs.grpc.spring.boot.starter)

    runtimeOnly("org.postgresql:postgresql")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml")
    testImplementation("io.grpc:grpc-inprocess:${libs.versions.grpc.get()}")
    testImplementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation(libs.micrometer.observation.test)
    testImplementation(libs.spring.security.test)
    testRuntimeOnly("com.h2database:h2")
}

extensions.configure<com.netflix.graphql.dgs.codegen.gradle.CodegenPluginExtension>("codegen") {
    clientCoreConventionsEnabled.set(false)
}

tasks.named<GenerateJavaTask>("generateJava") {
    schemaPaths = mutableListOf("${projectDir}/src/main/resources/schema")
    packageName = "com.techpulse.gateway.generated"
    generateClient = false
    generateDataTypes = true
}
