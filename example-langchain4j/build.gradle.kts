plugins {
    java
    application
}

java {
    toolchain { languageVersion = JavaLanguageVersion.of(21) }
}

dependencies {
    implementation(project(":naite"))
    implementation(platform(libs.langchain4j.bom))
    implementation(libs.langchain4j.skills)
    implementation(libs.langchain4j.test) // A model that needs no network. Yours would be here instead.
    implementation(libs.postgresql)

    testImplementation(testFixtures(project(":naite")))
    testRuntimeOnly(libs.junit.launcher)
}

application { mainClass = "io.github.colamong.naite.example.langchain4j.SkillsExample" }

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror"))
}

tasks.test {
    useJUnitPlatform()
}
