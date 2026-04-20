pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "com.google.protobuf" && requested.version != null) {
                useModule("com.google.protobuf:protobuf-gradle-plugin:${requested.version}")
            }
        }
    }
}

rootProject.name = "tech-pulse"

include("proto")
include("techpulse-starter")

// Services
include("services:gateway")
include("services:entity-catalog")
include("services:trend-signal")
include("services:recommendation")
include("services:graph-adjacency")
include("services:insight")
include("services:streaming-signal")
include("services:admin-service")
