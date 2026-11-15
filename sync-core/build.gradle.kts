plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
}

kotlin {
    jvm {}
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
