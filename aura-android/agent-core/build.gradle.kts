// The agent, shared by the Android app (:app) and the desktop app (:desktop).
// Plain Kotlin/JVM on purpose: an Android import does not compile here.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    // Fake tools and controls that the tests of :app and :desktop use too.
    `java-test-fixtures`
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    api(project(":mcp-contract"))
    api(libs.koog.agents)
    api(libs.kotlinx.serialization.json)
    api(libs.kotlinx.coroutines.core)
    api(libs.mcp.kotlin.sdk.client)
    // The tables and queries carry Room's annotations; each app builds its own database from them.
    api("androidx.room:room-common:2.7.0")
    implementation(libs.ktor.client.okhttp)
    implementation(libs.okhttp)
    // Built into Android; a library everywhere else.
    implementation("org.json:json:20230618")

    // The fake Live server, which the tests of :desktop use too.
    testFixturesImplementation("com.squareup.okhttp3:mockwebserver3:5.2.1")

    testImplementation(libs.junit)
    testImplementation(kotlin("test"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.7.3")
    testImplementation("com.squareup.okhttp3:mockwebserver3:5.2.1")
}
