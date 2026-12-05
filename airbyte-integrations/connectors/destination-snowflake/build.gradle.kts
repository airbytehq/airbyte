plugins {
    id("application")
    id("airbyte-bulk-connector")
    id("io.airbyte.gradle.docker")
    id("airbyte-connector-docker-convention")
}

airbyteBulkConnector {
    core = "load"
    toolkits = listOf("load-csv", "load-fusion")
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.add("-Xlint:-this-escape")
}

application {
    mainClass = "io.airbyte.integrations.destination.snowflake.SnowflakeDestinationKt"
// enable when profiling
    applicationDefaultJvmArgs = listOf(
            "-XX:+ExitOnOutOfMemoryError",
            "-XX:MaxRAMPercentage=75.0",
            "-XX:NativeMemoryTracking=detail",
            "-XX:+UnlockDiagnosticVMOptions",
            "-XX:GCLockerRetryAllocationCount=100",
            "-Dnet.snowflake.jdbc.enableBouncyCastle=TRUE",
//            "-XX:NativeMemoryTracking=detail",
//            "-Djava.rmi.server.hostname=localhost",
//            "-Dcom.sun.management.jmxremote=true",
//            "-Dcom.sun.management.jmxremote.port=6000",
//            "-Dcom.sun.management.jmxremote.rmi.port=6000",
//            "-Dcom.sun.management.jmxremote.local.only=false"
//            "-Dcom.sun.management.jmxremote.authenticate=false",
//            "-Dcom.sun.management.jmxremote.ssl=false",
    )
}

val hikariCpVersion = "7.0.2"
val junitVersion = "5.13.4"
val junitPlatformVersion = "1.13.4"
val snowflakeJdbcThinVersion = "3.26.1"
val bouncyCastleVersion = "1.86"

dependencies {
    implementation("net.snowflake:snowflake-jdbc-thin:$snowflakeJdbcThinVersion")
    implementation("com.zaxxer:HikariCP:$hikariCpVersion")
    implementation("com.google.guava:guava:32.1.1-jre")
    implementation("de.siegmar:fastcsv:4.0.0")
    implementation("io.micronaut.cache:micronaut-cache-caffeine:4.3.1")

    constraints {
        implementation("org.jsoup:jsoup:1.23.2") {
            because("CVE-2026-75140: snowflake-jdbc-thin $snowflakeJdbcThinVersion pulls jsoup 1.15.3")
        }
    }

    testImplementation("org.bouncycastle:bcpkix-jdk18on:$bouncyCastleVersion")
    testImplementation("io.mockk:mockk:1.14.11")
    testImplementation("uk.org.webcompere:system-stubs-jupiter:2.1.7")
    testImplementation("org.junit.jupiter:junit-jupiter-api:$junitVersion")
    testImplementation("org.junit.jupiter:junit-jupiter:$junitVersion")
    testRuntimeOnly("org.junit.platform:junit-platform-engine:$junitPlatformVersion")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:$junitPlatformVersion")
    testRuntimeOnly("org.junit.jupiter:junit-jupiter-engine:$junitVersion")

    integrationTestImplementation(project(":airbyte-cdk:java:airbyte-cdk:airbyte-cdk-dependencies"))
}
