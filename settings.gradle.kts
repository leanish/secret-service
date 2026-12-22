pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }

    plugins {
        id("io.github.leanish.java-conventions") version "0.7.1"
    }
}

rootProject.name = "secret-service"

include("secret-service-core", "secret-service-aws", "secret-service-jwt", "secret-service-testkit")
