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
