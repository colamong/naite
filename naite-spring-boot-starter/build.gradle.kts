plugins {
    `java-library`
    alias(libs.plugins.publish)
}

description = "Spring Boot starter for naite"

java {
    toolchain { languageVersion = JavaLanguageVersion.of(21) }
}

// The oldest supported version, unless -PspringBoot names another one to test with.
val springBoot = providers.gradleProperty("springBoot").orElse(libs.versions.spring.boot)

dependencies {
    val bom = platform("org.springframework.boot:spring-boot-dependencies:${springBoot.get()}")
    api(project(":naite"))
    api(bom)
    api(libs.spring.boot.jdbc)
    annotationProcessor(bom)
    annotationProcessor(libs.spring.boot.processor)

    testImplementation(libs.spring.boot.test)
    testImplementation(testFixtures(project(":naite")))
    testRuntimeOnly(libs.postgresql)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all,-processing", "-Werror"))
}

tasks.withType<Javadoc>().configureEach {
    options.encoding = "UTF-8"
    (options as StandardJavadocDocletOptions).addStringOption("Xdoclint:all,-missing", "-quiet")
}

tasks.test {
    useJUnitPlatform()
    inputs.property("jdbcUrl", providers.environmentVariable("NAITE_TEST_JDBC_URL").orElse(""))
}
