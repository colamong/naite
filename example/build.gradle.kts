plugins {
    java
    application
}

java {
    toolchain { languageVersion = JavaLanguageVersion.of(21) }
}

val springBoot = providers.gradleProperty("springBoot").orElse(libs.versions.spring.boot)

dependencies {
    implementation(platform("org.springframework.boot:spring-boot-dependencies:${springBoot.get()}"))
    implementation(project(":naite-spring-boot-starter"))
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    runtimeOnly(libs.postgresql)

    testImplementation(libs.spring.boot.test)
    testImplementation(testFixtures(project(":naite")))
    testRuntimeOnly(libs.junit.launcher)
}

application { mainClass = "io.github.colamong.naite.example.ExampleApp" }

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all,-processing", "-Werror", "-parameters"))
}

tasks.test {
    useJUnitPlatform()
    inputs.property("jdbcUrl", providers.environmentVariable("NAITE_TEST_JDBC_URL").orElse(""))
}
