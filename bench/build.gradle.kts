plugins {
    application
}

java {
    toolchain { languageVersion = JavaLanguageVersion.of(21) }
}

dependencies {
    implementation(project(":naite"))
    implementation(libs.zstd)
    implementation(libs.jackson)
    implementation(libs.hdrhistogram)
    implementation(libs.hikari)
    implementation(libs.javers)
    implementation(libs.envers)
    runtimeOnly(libs.postgresql)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror"))
}

val databaseVariables = listOf("NAITE_TEST_JDBC_URL", "NAITE_TEST_JDBC_USER", "NAITE_TEST_JDBC_PASSWORD")

application {
    mainClass = "io.github.colamong.naite.bench.Main"
    applicationDefaultJvmArgs = listOf("-Xms8g", "-Xmx8g")
}

tasks.run.configure { workingDir = rootDir }

tasks.test {
    useJUnitPlatform()
    workingDir = rootDir
    maxHeapSize = "4g"
    databaseVariables.forEach { inputs.property(it, providers.environmentVariable(it).orElse("")) }
}
