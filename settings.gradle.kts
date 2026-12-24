pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
rootProject.name = "gemel-kotlin"
include(":embedded")
if (providers.gradleProperty("withAndroid").orNull == "true") {
    include(":android", ":android-example")
}
