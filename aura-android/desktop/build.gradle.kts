// AURA on the PC: the agent from :agent-core in a terminal and a window.
// Must not depend on :app or :mcp-server; a phone is reached only through the bridge.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.ksp)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.desktop)
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

// The screens both apps share; see shared-ui/README.md.
sourceSets["main"].kotlin.srcDir("../shared-ui/src")

application {
    applicationName = "aura"
    mainClass.set("com.aura.desktop.MainKt")
}

dependencies {
    implementation(project(":agent-core"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.jetbrains.compose.material:material-icons-extended:1.7.3")
    implementation("dev.chrisbanes.haze:haze:1.6.10")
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
    testImplementation(compose.desktop.uiTestJUnit4)
    testImplementation("com.squareup.okhttp3:mockwebserver3:5.2.1")
}

// The phone's own fonts and mark, so there is one copy of them.
tasks.processResources {
    from("../app/src/main/res/font") { into("font") }
    from("../app/src/main/res/drawable-nodpi/aura_mark.png")
}

tasks.startScripts {
    doLast {
        // The listed jars make a line longer than cmd.exe accepts.
        windowsScript.writeText(windowsScript.readText().replace(Regex("set CLASSPATH=.*"), """set CLASSPATH=%APP_HOME%\\\\lib\\\\*"""))
    }
}
