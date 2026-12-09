import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("sk.ainet.multiplatform")
    `maven-publish`
}

group = "sk.ainet.rag"
version = "0.1.0"

skainet {
    // SKaiNET publishes Java 21 bytecode, so this module cannot offer a lower JVM variant.
    jvmTarget = JvmTarget.JVM_21
    explicitApi = false
}

kotlin {
    jvmToolchain(21)

    sourceSets {
        commonMain.dependencies {
            api(project(":rag-core"))
            // The quantized index of SKaiNET (skainet-index-turbovec). It brings skainet-lang-core with it;
            // no backend, no model.
            implementation(project.dependencies.platform(libs.skainet.bom))
            implementation(libs.skainet.index.turbovec)
        }
    }
}

// The index scans faster on a JVM that has the Vector API module; results are the same without.
tasks.withType<Test>().configureEach {
    jvmArgs("--add-modules", "jdk.incubator.vector")
}
