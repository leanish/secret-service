description = "Issues short-lived HS512 tokens signed with a secret-service secret."

dependencies {
    api(project(":secret-service-core"))

    implementation(platform("tools.jackson:jackson-bom:3.3.1"))
    implementation("tools.jackson.core:jackson-databind")

    testImplementation(project(":secret-service-testkit"))
    testImplementation("com.nimbusds:nimbus-jose-jwt:10.11.1")
}
