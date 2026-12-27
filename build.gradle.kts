import com.vanniktech.maven.publish.MavenPublishBaseExtension

plugins {
    alias(libs.plugins.publish) apply false
}

// Tests that need PostgreSQL fail without it, unless -PskipDb says that this is intended.
val skipDb = providers.gradleProperty("skipDb").isPresent

subprojects {
    tasks.withType<Test>().configureEach {
        systemProperty("naite.skipDb", skipDb)
        // Gradle cannot see the database, so it does not know whether an old result still holds.
        outputs.upToDateWhen { skipDb }
        outputs.doNotCacheIf("the tests use a database") { !skipDb }
    }
    plugins.withId("com.vanniktech.maven.publish") {
        extensions.configure<MavenPublishBaseExtension> {
            publishToMavenCentral()
            // Maven Central wants signatures. Building the artifacts must work without the key.
            if (providers.gradleProperty("signingInMemoryKey").isPresent) {
                signAllPublications()
            }
            pom {
                name = project.name
                description = provider { project.description }
                url = "https://github.com/colamong/naite"
                inceptionYear = "2026"
                licenses {
                    license {
                        name = "Apache-2.0"
                        url = "https://www.apache.org/licenses/LICENSE-2.0.txt"
                    }
                }
                developers {
                    developer {
                        id = "colamong"
                        name = "colamong"
                        url = "https://github.com/colamong"
                    }
                }
                scm {
                    url = "https://github.com/colamong/naite"
                    connection = "scm:git:https://github.com/colamong/naite.git"
                    developerConnection = "scm:git:ssh://git@github.com/colamong/naite.git"
                }
            }
        }
        extensions.configure<PublishingExtension> {
            repositories {
                maven {
                    name = "build"
                    url = uri(providers.gradleProperty("repositoryDirectory").orElse("${rootDir}/build/repository").get())
                }
            }
        }
    }
}
