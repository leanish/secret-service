pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }

    plugins {
        id("io.github.leanish.java-conventions") version "0.8.0"
    }
}

rootProject.name = "secret-service"

include("secret-service-core", "secret-service-aws", "secret-service-jwt", "secret-service-testkit")
