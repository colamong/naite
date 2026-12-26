pluginManagement {
    plugins {
        id("org.springframework.boot") version providers.gradleProperty("springBoot").orElse("4.2.1").get()
    }
}

rootProject.name = "naite-quickstart"
