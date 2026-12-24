plugins {
    kotlin("jvm") version "2.1.21"
    kotlin("android") version "2.1.21" apply false
    id("com.android.library") version "8.10.1" apply false
    id("com.android.application") version "8.10.1" apply false
    `java-library`
    `maven-publish`
    application
}
group = "io.gemel"
version = "0.2.1"

repositories { mavenCentral() }

dependencies {
    api("com.google.code.gson:gson:2.13.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.apache.commons:commons-compress:1.28.0")
    implementation("org.tukaani:xz:1.10")
    implementation("org.jsoup:jsoup:1.21.1")
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11) }
    sourceSets.named("main") { kotlin.srcDir("jvm/src/main/kotlin") }
}
java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
    withSourcesJar()
}
tasks.withType<JavaCompile>().configureEach {
    options.release.set(11)
    options.encoding = "UTF-8"
}
application { mainClass = "gemel.CliKt" }

val verifyBehavior by tasks.registering(JavaExec::class) {
    group = "verification"
    description = "Checks committed behavioral fixtures and runs local integration and concurrency tests."
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "gemel.TestMainKt"
}

tasks.register("verifyParity") {
    description = "Compatibility alias for verifyBehavior."
    dependsOn(verifyBehavior)
}
tasks.test { finalizedBy(verifyBehavior) }
tasks.check { dependsOn(verifyBehavior) }

tasks.register<JavaExec>("liveSmoke") {
    group = "verification"
    description = "Runs an opt-in guest-mode Gemini Web smoke test without user credentials."
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "gemel.TestMainKt"
    args("live")
}

tasks.register<JavaExec>("liveImageSmoke") {
    group = "verification"
    description = "Sends a synthetic image to Gemini Web and checks the reported color."
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "gemel.LiveImageTest"
}

tasks.register<JavaExec>("liveAttachmentFormats") {
    group = "verification"
    description = "Runs opt-in PDF, ZIP, and temporary-mode checks with synthetic data."
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "gemel.TestMainKt"
    args("live-formats")
}

tasks.register<JavaExec>("liveOfficeAndImages") {
    group = "verification"
    description = "Checks synthetic Office, GIF, and WebP attachments."
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "gemel.TestMainKt"
    args("live-office-images", providers.gradleProperty("liveInputDirectory").orElse("build/live-inputs").get())
}

tasks.register<JavaExec>("livePublicImage") {
    group = "verification"
    description = "Validates a public HTTPS image and checks the color reported by Gemini."
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "gemel.TestMainKt"
    args("live-public-image", providers.gradleProperty("liveUrlFile").orElse("build/live-public-url.txt").get())
}

tasks.register<JavaExec>("liveToolRecovery") {
    group = "verification"
    description = "Checks tool response formatting over two normal Gemini responses."
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "gemel.TestMainKt"
    args("live-tool-recovery")
}

listOf("liveJsonMode" to "live-json-mode", "liveConversation" to "live-conversation").forEach { (taskName, command) ->
    tasks.register<JavaExec>(taskName) {
        group = "verification"
        description = "Runs opt-in Gemini requests through the loopback HTTP adapter."
        dependsOn(tasks.testClasses)
        classpath = sourceSets.test.get().runtimeClasspath
        mainClass = "gemel.TestMainKt"
        args(command)
    }
}

publishing {
    publications { create<MavenPublication>("jvm") { from(components["java"]) } }
    repositories { maven { name = "bundle"; url = uri(layout.buildDirectory.dir("bundle-repo")) } }
}

apply(from = "config/quality/analysis.gradle.kts")
