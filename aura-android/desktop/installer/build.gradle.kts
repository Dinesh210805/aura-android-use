// The Windows installer for :desktop: `packageExe`. It brings its own Java, so the installed app needs no JDK.
// Why a module: Compose's packaging and the `application` plugin in :desktop both add a task named `run`.
import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.desktop)
}

dependencies {
    implementation(project(":desktop"))
}

compose.desktop {
    application {
        mainClass = "com.aura.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Exe)
            packageName = "AURA"
            // Rises with every commit, like the phone app's: Windows replaces only an older version.
            val commits = providers.exec { commandLine("git", "rev-list", "--count", "HEAD") }.standardOutput.asText.get().trim().toInt()
            packageVersion = "1.0.${providers.gradleProperty("aura.versionBase").get().toInt() + commits}"
            description = "AURA"
            vendor = "AURA"
            // The libraries load parts of Java by name, which a list of modules would miss.
            includeAllModules = true
            windows {
                // The same drawing as `Mark` in ui/Window.kt.
                iconFile.set(file("aura.ico"))
                // No administrator prompt.
                perUserInstall = true
                dirChooser = false
                shortcut = true
                menuGroup = "AURA"
                // Never change this: it is how an installer finds the AURA it replaces.
                upgradeUuid = "310c103a-3f90-42a8-8d43-ab9de8acdba8"
            }
        }
    }
}
