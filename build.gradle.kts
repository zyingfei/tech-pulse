import com.diffplug.gradle.spotless.SpotlessExtension

val grpcVersion = libs.versions.grpc.get()
val protobufVersion = libs.versions.protobuf.get()

plugins {
    alias(libs.plugins.spring.boot) apply false
    alias(libs.plugins.spring.dependency.management) apply false
    alias(libs.plugins.spotless) apply false
    java
}

allprojects {
    group = "com.techpulse"
    version = "1.0.0-SNAPSHOT"

    repositories {
        mavenCentral()
        maven { url = uri("https://repo.spring.io/milestone") } // Required for Spring AI M5
    }
}

subprojects {
    apply(plugin = "java")

    extensions.configure<JavaPluginExtension> {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    dependencies {
        implementation(platform("io.grpc:grpc-bom:$grpcVersion"))
        implementation("com.google.protobuf:protobuf-java:$protobufVersion")

        testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    }

    tasks.withType<Test> {
        useJUnitPlatform()
    }
}

tasks.named("assemble") {
    dependsOn(":proto:generateProto", ":services:gateway:generateJava")
}

tasks.named("test") {
    dependsOn(":proto:generateProto", ":services:gateway:generateJava")
}
