plugins {
    alias(libs.plugins.protobuf)
}

// Disable spotless for proto module - all Java is generated
tasks.matching { it.name.startsWith("spotless") }.configureEach {
    enabled = false
}

dependencies {
    implementation("com.google.protobuf:protobuf-java:${libs.versions.protobuf.get()}")
    implementation(libs.grpc.protobuf)
    implementation(libs.grpc.stub)
    compileOnly("javax.annotation:javax.annotation-api:1.3.2")
}

protobuf {
    protoc {
        artifact = "com.google.protobuf:protoc:${libs.versions.protobuf.get()}"
    }
    plugins {
        register("grpc") {
            artifact = "io.grpc:protoc-gen-grpc-java:${libs.versions.grpc.get()}"
        }
    }
    generateProtoTasks {
        all().forEach {
            it.plugins {
                register("grpc")
            }
        }
    }
}
