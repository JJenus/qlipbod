plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
    id("com.android.library")
    jacoco
}

jacoco { toolVersion = "0.8.13" }

kotlin {
    jvm {}
    androidTarget()
    jvmToolchain(21)

    sourceSets {
        commonMain.dependencies {
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        val jvmAndAndroidMain = create("jvmAndAndroidMain") {
            dependsOn(commonMain.get())
        }
        jvmMain {
            dependsOn(jvmAndAndroidMain)
        }
        getByName("androidMain") {
            dependsOn(jvmAndAndroidMain)
        }
        jvmAndAndroidMain.dependencies {
            implementation("org.bouncycastle:bcprov-jdk18on:1.86")
            implementation("org.bouncycastle:bcpkix-jdk18on:1.86")
        }
        jvmMain.dependencies {
            implementation("org.jmdns:jmdns:3.6.3")
        }
        jvmTest.dependencies {
            implementation(kotlin("test-junit"))
        }
    }
}

android {
    namespace = "dev.qlipbod.sync"
    compileSdk = 35
    defaultConfig {
        minSdk = 26
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

val coverageReport = tasks.register<JacocoReport>("coverageReport") {
    dependsOn("jvmTest", ":linux-app:test")
    // The daemon/TLS integration suite lives in linux-app but executes sync-core.
    executionData(layout.buildDirectory.file("jacoco/jvmTest.exec"),
        project(":linux-app").layout.buildDirectory.file("jacoco/test.exec"))
    classDirectories.setFrom(fileTree(layout.buildDirectory.dir("classes/kotlin/jvm/main")) {
        exclude("**/*\$\$serializer.class")
    })
    sourceDirectories.setFrom(files("src/commonMain/kotlin", "src/jvmAndAndroidMain/kotlin", "src/jvmMain/kotlin"))
    reports {
        xml.required.set(true)
        html.required.set(true)
    }
}

val coverageVerification = tasks.register<JacocoCoverageVerification>("coverageVerification") {
    dependsOn(coverageReport)
    executionData(coverageReport.map { it.executionData })
    classDirectories.setFrom(coverageReport.map { it.classDirectories })
    violationRules {
        rule { limit { counter = "LINE"; minimum = "0.80".toBigDecimal() } }
    }
}

tasks.named("check") { dependsOn(coverageVerification) }
