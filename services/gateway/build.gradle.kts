plugins {
    alias(libs.plugins.spring.boot)
    alias(libs.plugins.spring.dependency.management)
    application
}

application {
    mainClass.set("com.techpulse.gateway.GatewayApplication")
}

dependencies {
    implementation(project(":techpulse-starter"))
    implementation(project(":proto"))
    implementation("org.springframework.boot:spring-boot-starter-webflux")

    // GraphQL
    implementation(libs.dgs.spring.boot.starter)

    // gRPC Client
    implementation(libs.grpc.spring.boot.starter)
}
