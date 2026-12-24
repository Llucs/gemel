plugins { kotlin("jvm") }
repositories { mavenCentral() }

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11) } }
java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

dependencies {
    implementation(project(":"))
    implementation("io.ktor:ktor-server-cio:3.2.3")
    testRuntimeOnly("org.slf4j:slf4j-simple:2.0.17")
}

tasks.register("writeListenerClasspath") {
    dependsOn(tasks.testClasses)
    val destination = layout.buildDirectory.file("listener-classpath.txt")
    outputs.file(destination)
    doLast { destination.get().asFile.writeText(sourceSets.test.get().runtimeClasspath.asPath) }
}

tasks.register<JavaExec>("verifyListener") {
    group = "verification"
    description = "Exercises the embedded listener on actual JVM loopback sockets."
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "gemel.EmbeddedTestKt"
    maxHeapSize = "192m"
    if (providers.gradleProperty("liveListener").orNull == "true") args("live")
}
