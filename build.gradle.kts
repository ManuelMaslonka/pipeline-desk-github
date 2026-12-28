import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.tasks.BuildPluginTask
import org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask
import org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode

plugins {
    kotlin("jvm") version "2.4.10"
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = "com.maslonka"
version = "1.2.0"

kotlin {
    jvmToolchain(25)
    compilerOptions {
        // Without this every implemented platform interface drags its deprecated defaults along.
        jvmDefault = JvmDefaultMode.NO_COMPATIBILITY
    }
}

sourceSets {
    main {
        kotlin.setSrcDirs(listOf("src"))
        resources.setSrcDirs(listOf("resources"))
    }
    test {
        kotlin.setSrcDirs(listOf("test"))
    }
}

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    intellijPlatform {
        intellijIdea("2026.3.1")
        bundledPlugins("Git4Idea", "org.jetbrains.plugins.github", "org.jetbrains.plugins.gitlab")
        pluginVerifier("1.411")
        testFramework(TestFrameworkType.Platform)
    }
    testImplementation("junit:junit:4.13.2")
}

intellijPlatform {
    pluginConfiguration {
        ideaVersion {
            sinceBuild = "263"
            untilBuild = "263.*"
        }
    }
    pluginVerification {
        // Reported but accepted: the accounts of the GitHub and GitLab plugins are only reachable through internal classes.
        failureLevel = VerifyPluginTask.FailureLevel.ALL - VerifyPluginTask.FailureLevel.INTERNAL_API_USAGES -
            VerifyPluginTask.FailureLevel.EXPERIMENTAL_API_USAGES
        // Part of the bundled Git plugin's API that the verifier does not find in the IDE layout.
        externalPrefixes.add("com.intellij.dvcs")
        ides {
            current()
        }
    }
}

tasks.named<BuildPluginTask>("buildPlugin") {
    archiveFileName = "ci-runner.zip"
}

tasks.named<VerifyPluginTask>("verifyPlugin") {
    offline = true
}
