plugins {
    id("com.android.library")
    kotlin("android")
    `maven-publish`
}

group = "io.gemel"
version = rootProject.version
repositories { google(); mavenCentral() }

android {
    namespace = "gemel.android"
    compileSdk = 35
    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures { buildConfig = false }
    publishing { singleVariant("release") { withSourcesJar() } }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11) }
    sourceSets.named("main") {
        kotlin.srcDir(rootProject.file("src/main/kotlin"))
        kotlin.srcDir(rootProject.file("embedded/src/main/kotlin"))
    }
}

dependencies {
    api("com.google.code.gson:gson:2.13.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.apache.commons:commons-compress:1.28.0")
    implementation("org.jsoup:jsoup:1.21.1")
    implementation("io.ktor:ktor-server-cio:3.2.3")
    implementation("org.tukaani:xz:1.10")
    // Android-specific artifact for the optional Zstd paths visible to R8.
    runtimeOnly("com.github.luben:zstd-jni:1.5.7-4@aar")
}

publishing {
    publications {
        create<MavenPublication>("androidRelease") {
            artifactId = "gemel-android"
            afterEvaluate { from(components["release"]) }
        }
    }
    repositories { maven { name = "bundle"; url = uri(rootProject.layout.buildDirectory.dir("bundle-repo")) } }
}
