rootProject.name = "naite-root"

dependencyResolutionManagement {
    repositories { mavenCentral() }
}

include("naite")
include("naite-spring-boot-starter")
include("bench")
include("example")
include("example-langchain4j")
