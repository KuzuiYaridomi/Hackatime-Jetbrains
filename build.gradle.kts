import org.jetbrains.changelog.Changelog
import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    id("java")
    id("org.jetbrains.intellij.platform")
    id("org.jetbrains.changelog")
}

// group / version come from gradle.properties

dependencies {
    testImplementation("junit:junit:4.13.2")
    implementation("com.google.code.gson:gson:2.14.0")

    // IntelliJ Platform Gradle Plugin Dependencies Extension - read more: https://plugins.jetbrains.com/docs/intellij/tools-intellij-platform-gradle-plugin-dependencies-extension.html
    intellijPlatform {
        // The IDE we compile against and that `runIde` launches.
        // Optional, machine-specific: `localPlatformPath=<extracted IntelliJ IDEA folder>` in GRADLE_USER_HOME/gradle.properties
        // uses an already-downloaded IDE instead of letting Gradle download it (Gradle can't resume a broken 1.9 GB download).
        // It must be IntelliJ IDEA (Ultimate) `platformVersion`, otherwise you compile against a different platform.
        val localPlatformPath = providers.gradleProperty("localPlatformPath").orNull
        if (localPlatformPath != null) {
            local(localPlatformPath)
        } else {
            intellijIdea(providers.gradleProperty("platformVersion"))
        }
        testFramework(TestFrameworkType.Platform)
    }
}

// Oldest supported IDE (2023.1) runs on Java 17, so the plugin must be Java 17 bytecode.
// Without this the build follows the target platform (2025.2 -> Java 21) and old IDEs refuse to load the plugin.
tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
    options.encoding = "UTF-8"
}

intellijPlatform {
    pluginConfiguration {
        ideaVersion {
            // Lowest supported build. 231 = 2023.1. Without this, Gradle silently writes the target platform's
            // build (252) into plugin.xml and the plugin only installs on 2025.2+.
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
            // No upper limit, so new IDE releases can install it right away (verify with `verifyPlugin`).
            untilBuild = provider { null }
        }

        // <change-notes> in plugin.xml is generated from CHANGELOG.md (section matching `version`).
        // Rendered eagerly: a lazy lambda would capture `project`, which the configuration cache rejects.
        val pluginVersion = project.version.toString()
        changeNotes = with(changelog) {
            renderItem(
                (getOrNull(pluginVersion) ?: getUnreleased())
                    .withHeader(false)
                    .withEmptySections(false),
                Changelog.OutputType.HTML,
            )
        }
    }

    // `verifyPlugin` checks binary compatibility against these IDEs (oldest supported, our target, newest).
    // Update the newest one when JetBrains ships a new major release.
    pluginVerification {
        ides {
            create(IntelliJPlatformType.IntellijIdeaCommunity, "2023.1.7")
            current()
            create(IntelliJPlatformType.IntellijIdea, providers.gradleProperty("verifyLatestVersion"))
        }
    }
}

// Optional, machine-specific: keep the Plugin Verifier's own download cache (~/.pluginVerifier, can be GBs) off a full
// system drive. Set `pluginVerifierHomeDir=G:/gradle-home/pluginVerifier` in GRADLE_USER_HOME/gradle.properties.
providers.gradleProperty("pluginVerifierHomeDir").orNull?.let { verifierHome ->
    tasks.named<org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask>("verifyPlugin") {
        jvmArgs("-Dplugin.verifier.home.dir=$verifierHome")
    }
}

// Bakes the plugin version into a resource the code reads at startup (Hackatime.readPluginVersion). Every platform API
// for "my own plugin descriptor" is internal in newer IDEs (D36). The version is a local String *inside* this block:
// a script-level val would make the lambda capture the build script, which the configuration cache rejects.
tasks.processResources {
    val pluginVersion = project.version.toString()
    inputs.property("pluginVersion", pluginVersion)
    filesMatching("**/hackatime-plugin.properties") {
        expand("version" to pluginVersion)
    }
}

changelog {
    groups.empty()
    repositoryUrl = providers.gradleProperty("pluginRepositoryUrl")
}
