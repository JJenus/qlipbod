plugins {
    kotlin("jvm")
    application
    jacoco
}

jacoco { toolVersion = "0.8.13" }

kotlin { jvmToolchain(21) }

tasks.test {
    doFirst { systemProperty("qlipbod.test.classpath", sourceSets.test.get().runtimeClasspath.asPath) }
}

application {
    mainClass.set("dev.qlipbod.app.linux.cli.MainKt")
}

tasks.jacocoTestReport {
    dependsOn(tasks.test)
    reports {
        xml.required.set(true)
        html.required.set(true)
    }
}

tasks.jacocoTestCoverageVerification {
    dependsOn(tasks.test)
    violationRules {
        rule { limit { counter = "LINE"; minimum = "0.80".toBigDecimal() } }
    }
}

tasks.check { dependsOn(tasks.jacocoTestCoverageVerification) }

dependencies {
    implementation(project(":sync-core"))
    // The CLI composition root owns the JmDNS instance lifecycle (it must be closed at
    // exit — its threads are non-daemon). Keep this coordinate in sync with sync-core.
    implementation("org.jmdns:jmdns:3.6.3")
    // XFixes selection notifications without a native build toolchain (plan §8).
    implementation("net.java.dev.jna:jna:5.17.0")
    // Browser companion: JSON and a separate LAN HTTPS identity, never the sync key (§14).
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.86")
    testImplementation(kotlin("test"))
    testImplementation(kotlin("test-junit"))
}
