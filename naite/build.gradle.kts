plugins {
    `java-library`
    `java-test-fixtures`
    `maven-publish`
}

java {
    toolchain { languageVersion = JavaLanguageVersion.of(21) }
    withSourcesJar()
    withJavadocJar()
}

dependencies {
    implementation(libs.zstd)
    implementation(libs.diffutils)

    testFixturesApi(platform(libs.junit.bom))
    testFixturesApi(libs.junit.jupiter)
    testFixturesApi(libs.assertj)
    testFixturesApi(libs.hikari)
    testFixturesRuntimeOnly(libs.postgresql)

    testRuntimeOnly(libs.junit.launcher)
    testImplementation(libs.postgresql)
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

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
            suppressAllPomMetadataWarnings()
        }
    }
}
// 시험 도우미는 배포하지 않는다.
(components["java"] as AdhocComponentWithVariants).apply {
    withVariantsFromConfiguration(configurations["testFixturesApiElements"]) { skip() }
    withVariantsFromConfiguration(configurations["testFixturesRuntimeElements"]) { skip() }
}
