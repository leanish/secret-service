plugins {
    id("io.github.leanish.java-conventions") apply false
}

val targetJavaVersion = 21
val testRuntimeJavaVersion = providers.gradleProperty("secretService.testRuntimeJdkVersion").map(String::toInt).orElse(25)

subprojects {
    group = "io.github.leanish"
    version = "0.1.0-SNAPSHOT"

    apply(plugin = "java-library")
    apply(plugin = "io.github.leanish.java-conventions")

    extensions.configure<PublishingExtension> {
        publications.named<MavenPublication>("mavenJava") {
            pom {
                licenses {
                    license {
                        name = "The MIT License"
                        url = "https://opensource.org/licenses/MIT"
                    }
                }
            }
        }
    }

    extensions.configure<JavaPluginExtension> {
        // Keep IDE and tooling metadata aligned with the compile release target.
        sourceCompatibility = JavaVersion.toVersion(targetJavaVersion)
    }
    tasks.withType<JavaCompile>().configureEach {
        options.release.set(targetJavaVersion)
    }

    val testLauncher = extensions.getByType<JavaToolchainService>().launcherFor {
        languageVersion.set(testRuntimeJavaVersion.map(JavaLanguageVersion::of))
    }
    tasks.withType<Test>().configureEach {
        javaLauncher.set(testLauncher)
    }
}
