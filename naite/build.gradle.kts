plugins {
    `java-library`
    `java-test-fixtures`
    alias(libs.plugins.publish)
}

description = "Keeps every version of a bundle of text documents in PostgreSQL"

java {
    toolchain { languageVersion = JavaLanguageVersion.of(21) }
}

dependencies {
    implementation(libs.zstd)

    testFixturesApi(platform(libs.junit.bom))
    testFixturesApi(libs.junit.jupiter)
    testFixturesApi(libs.assertj)
    testFixturesApi(libs.hikari)
    testFixturesRuntimeOnly(libs.postgresql)

    testRuntimeOnly(libs.junit.launcher)
    testImplementation(libs.postgresql)
    testImplementation(libs.diffutils) // The judge of what the shortest difference is.
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror"))
}

tasks.withType<Javadoc>().configureEach {
    options.encoding = "UTF-8"
    (options as StandardJavadocDocletOptions).addStringOption("Xdoclint:all,-missing", "-quiet")
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "512m"
    systemProperty("naite.full", providers.gradleProperty("full").isPresent)
    inputs.property("jdbcUrl", providers.environmentVariable("NAITE_TEST_JDBC_URL").orElse(""))
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// The test helpers are not published. The publish plugin adds their sources only after this file has run.
afterEvaluate {
    (components["java"] as AdhocComponentWithVariants).apply {
        for (elements in listOf("Api", "Runtime", "Sources")) {
            withVariantsFromConfiguration(configurations["testFixtures${elements}Elements"]) { skip() }
        }
    }
}
