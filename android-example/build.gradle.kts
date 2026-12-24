import java.security.MessageDigest
import java.util.Locale

plugins {
    id("com.android.application")
    kotlin("android")
}
repositories {
    maven { url = uri(rootProject.layout.buildDirectory.dir("bundle-repo")) }
    google(); mavenCentral()
}
val libraryVersion = rootProject.version.toString()
val usePublishedAar = providers.gradleProperty("publishedAndroid").orNull == "true"
val aar = rootProject.layout.buildDirectory.file("bundle-repo/io/gemel/gemel-android/$libraryVersion/gemel-android-$libraryVersion.aar")
val identityAssets = layout.buildDirectory.dir("generated/validation-identity")
val writeLibraryIdentity by tasks.registering {
    if (usePublishedAar) inputs.file(aar)
    inputs.property("published", usePublishedAar)
    inputs.property("libraryVersion", libraryVersion)
    outputs.dir(identityAssets)
    doLast {
        val artifact = "io.gemel:gemel-android:$libraryVersion"
        val description = if (usePublishedAar) {
            val digest = MessageDigest.getInstance("SHA-256")
            aar.get().asFile.inputStream().use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
            "$artifact\nAAR SHA-256: $hash"
        } else "$artifact (local source module, not a published AAR)"
        identityAssets.get().asFile.apply { mkdirs() }.resolve("library-identity.txt").writeText(description)
    }
}
tasks.named("preBuild") { dependsOn(writeLibraryIdentity) }
android {
    namespace = "gemel.example"
    compileSdk = 35
    defaultConfig {
        applicationId = "gemel.example"
        minSdk = 26
        targetSdk = 35
        versionCode = 10
        versionName = libraryVersion
        testInstrumentationRunner = "gemel.example.DeviceChecks"
    }
    buildTypes.named("release") {
        if (providers.gradleProperty("minifiedAndroid").orNull == "true") {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    sourceSets.named("main") { assets.srcDir(identityAssets) }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11) } }
dependencies {
    if (usePublishedAar) implementation("io.gemel:gemel-android:$libraryVersion")
    else implementation(project(":android"))
}
