description = "Reads secret-service's secrets from AWS Secrets Manager."

dependencies {
    api(project(":secret-service-core"))

    api(platform("software.amazon.awssdk:bom:2.60.4"))
    api("software.amazon.awssdk:secretsmanager") {
        // The store only uses the synchronous client.
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    }

    testImplementation(platform("org.testcontainers:testcontainers-bom:2.0.5"))
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-localstack")
}

// Integration tests need Docker and take long to start, so mutation testing leaves them out.
pitest {
    excludedGroups = listOf("integration")
}
