// AURA on the PC: the agent from :agent-core in a terminal and a window.
// Must not depend on :app or :mcp-server; a phone is reached only through the bridge.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.ksp)
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

application {
    applicationName = "aura"
    mainClass.set("com.aura.desktop.MainKt")
}

dependencies {
    implementation(project(":agent-core"))
    implementation(libs.ktor.client.okhttp)
    implementation("androidx.room:room-runtime:2.7.0")
    ksp("androidx.room:room-compiler:2.7.0")
    implementation("androidx.sqlite:sqlite-bundled:2.5.0")
    // Windows' own encryption for the saved keys (DPAPI).
    implementation("net.java.dev.jna:jna-platform:5.17.0")
    // The text of attached PDFs.
    implementation("org.apache.pdfbox:pdfbox:3.0.8")
    // The libraries log through slf4j; the run log is AURA's own.
    runtimeOnly("org.slf4j:slf4j-nop:2.0.13")

    testImplementation(testFixtures(project(":agent-core")))
    testImplementation(libs.junit)
    testImplementation(kotlin("test"))
    testImplementation("com.squareup.okhttp3:mockwebserver3:5.2.1")
}

tasks.startScripts {
    doLast {
        // The listed jars make a line longer than cmd.exe accepts.
        windowsScript.writeText(windowsScript.readText().replace(Regex("set CLASSPATH=.*"), """set CLASSPATH=%APP_HOME%\\\\lib\\\\*"""))
    }
}
