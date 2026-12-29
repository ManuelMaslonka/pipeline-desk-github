import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.tasks.BuildPluginTask
import org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask

plugins {
    java
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = "com.maslonka"
version = Regex("<version>([^<]+)</version>")
    .find(file("resources/META-INF/plugin.xml").readText())
    ?.groupValues
    ?.get(1)
    ?: error("Plugin version is missing from plugin.xml")

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:deprecation", "-Xlint:unchecked"))
}

sourceSets {
    main {
        java.setSrcDirs(listOf("src"))
        resources.setSrcDirs(listOf("resources"))
    }
    test {
        java.setSrcDirs(listOf("test"))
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
    archiveFileName = "pipeline-desk-github.zip"
}

tasks.named<VerifyPluginTask>("verifyPlugin") {
    offline = true
}
