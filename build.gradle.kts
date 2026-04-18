import com.diffplug.gradle.spotless.SpotlessExtension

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

    tasks.withType<Test> {
        useJUnitPlatform()
    }
}