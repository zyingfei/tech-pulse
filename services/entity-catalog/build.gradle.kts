plugins {
    alias(libs.plugins.spring.boot)
    alias(libs.plugins.spring.dependency.management)
    application
}

application {
    mainClass.set("com.techpulse.entity.catalog.Application")
}

dependencies {
    implementation(project(":techpulse-starter"))
    implementation(project(":proto"))
    implementation("ai.djl:api:0.30.0")
    implementation("ai.djl.huggingface:tokenizers:0.30.0")
    implementation("ai.djl.onnxruntime:onnxruntime-engine:0.30.0")

    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-webflux")

    runtimeOnly("org.postgresql:postgresql")
    implementation(libs.pgvector)
    implementation(libs.flyway.core)
    implementation(libs.flyway.postgres)

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("io.projectreactor:reactor-test")
    testImplementation(libs.testcontainers.postgresql)
}

// Offline evaluation only. Exercise the real comparator without an alpha database.
tasks.register<JavaExec>("replaySearch") {
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("com.techpulse.entity.catalog.grpc.CatalogReplay")
}
