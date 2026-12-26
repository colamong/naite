plugins {
    java
    id("org.springframework.boot")
}

java {
    toolchain { languageVersion = JavaLanguageVersion.of(21) }
}

repositories {
    // Where scripts/check-quickstart.sh puts the build under test, or a published repository.
    maven { url = uri(providers.gradleProperty("naiteRepository").get()) }
    mavenCentral()
}

dependencies {
    implementation(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
    implementation("io.github.colamong:naite-spring-boot-starter:${providers.gradleProperty("naiteVersion").get()}")
    runtimeOnly("org.postgresql:postgresql")
}
