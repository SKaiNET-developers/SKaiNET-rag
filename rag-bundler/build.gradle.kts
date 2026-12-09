plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
    `maven-publish`
}

group = "sk.ainet.rag"
version = "0.1.0"

// The leaf cartridge exists only in the local Maven repository (published from the blueprints
// repo), so an environment without it — CI indexing with the weight-free HRP embedder — builds
// with -Plocalrag.noLeaf=true: the dependency is dropped and `--embedder leaf` becomes a clear
// runtime refusal (src/main-noleaf) instead of a compile failure. The default build is unchanged.
val noLeaf = providers.gradleProperty("localrag.noLeaf").orNull == "true"

// The quantized vector index (rag-index-turbovec) needs a newer SKaiNET than the rest of this
// build uses, so the opposite default applies: it is compiled in only with -Plocalrag.turbovec=true
// (the same property that adds the module to the build in settings.gradle.kts). Without it
// `--vector-index turbovec` is a clear runtime refusal (src/main-noturbovec).
val turbovec = providers.gradleProperty("localrag.turbovec").orNull == "true"

kotlin {
    jvmToolchain(21)
    sourceSets.main {
        kotlin.srcDir(if (noLeaf) "src/main-noleaf/kotlin" else "src/main-leaf/kotlin")
        kotlin.srcDir(if (turbovec) "src/main-turbovec/kotlin" else "src/main-noturbovec/kotlin")
    }
}

application {
    mainClass.set("sk.ainet.rag.bundler.MainKt")
    // SKaiNET picks SIMD kernels where the JVM offers them.
    applicationDefaultJvmArgs = listOf("--add-modules", "jdk.incubator.vector")
}

dependencies {
    implementation(project(":rag-core"))
    implementation(project(":rag-embedder-skainet"))
    if (!noLeaf) {
        // Exposes the embedding-leaf-skainet cartridge (from ~/.m2) for --embedder leaf.
        implementation(project(":rag-embedder-leaf"))
    }
    if (turbovec) {
        implementation(project(":rag-index-turbovec"))
    }
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(kotlin("test"))
}
