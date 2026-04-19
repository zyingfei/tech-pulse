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

    // GraphQL
    implementation(libs.dgs.spring.boot.starter)

    // gRPC Client
    implementation(libs.grpc.spring.boot.starter)

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("io.grpc:grpc-inprocess:${libs.versions.grpc.get()}")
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
