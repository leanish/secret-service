description = "Hands application code a secret for the duration of an action and recovers from its rotation."

dependencies {
    implementation(platform("tools.jackson:jackson-bom:3.3.1"))
    implementation("tools.jackson.core:jackson-databind")

    testImplementation(project(":secret-service-testkit"))
    testImplementation("org.awaitility:awaitility:4.3.0")
}
