import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// A VectorIndex served by a retrieval cartridge pack: the pack is verified, its runtime library is loaded and
// every search is one call through the Cartridge Runtime ABI. The host library (cartridge-host-jvm, consumed
// from ~/.m2 like the other cartridge artifacts) calls native code with java.lang.foreign, so this module is
// JVM only and needs Java 22 or newer; the rest of the repository stays on 21.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

group = "sk.ainet.rag"
version = "0.1.0"

kotlin {
    jvmToolchain(25)
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_22)
        freeCompilerArgs.add("-Xjdk-release=22")
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(22)
}

dependencies {
    api(project(":rag-core"))
    // api: a host names its trusted keys with PackVerifier.parsePublicKey and may catch PackException.
    api(libs.cartridge.host.jvm)

    testImplementation(kotlin("test"))
    testImplementation(project(":rag-runtime"))
    testImplementation(libs.kotlinx.coroutines.test)
}

tasks.test {
    useJUnitPlatform()
    // Calling native code is a restricted operation; a host says so when it starts the JVM.
    jvmArgs("--enable-native-access=ALL-UNNAMED", "--add-modules", "jdk.incubator.vector")
    // The test against a real pack runs when these are given, and says so when they are not (see the README).
    for (name in listOf("localrag.cartridge.pack", "localrag.cartridge.key", "localrag.cartridge.bundle")) {
        providers.gradleProperty(name).orNull?.let { systemProperty(name, it) }
    }
    testLogging { showStandardStreams = true }
}
