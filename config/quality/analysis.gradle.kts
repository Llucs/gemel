import java.security.MessageDigest

val detektTool by configurations.creating {
    isCanBeConsumed = false
    isTransitive = false
}
val diktatTool by configurations.creating {
    isCanBeConsumed = false
    isTransitive = false
}

dependencies {
    add(detektTool.name, "io.gitlab.arturbosch.detekt:detekt-cli:1.23.8:all")
    add(diktatTool.name, "com.saveourtool.diktat:diktat-cli:2.0.0")
}

val qualityRoots = listOf("src", "jvm/src", "embedded/src", "android/src", "android-example/src")
val kotlinQualityFiles = qualityRoots.map { fileTree(it) { include("**/*.kt") } }
val reportDir = layout.buildDirectory.dir("reports/quality")

fun JavaExec.verifyAnalyzer(artifact: Configuration, expected: String) {
    doFirst {
        val digest = MessageDigest.getInstance("SHA-256")
        artifact.singleFile.inputStream().buffered().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
        check(actual == expected) { "Analyzer checksum did not match: $name" }
        reportDir.get().asFile.mkdirs()
    }
}

fun JavaExec.captureFindings(report: Provider<RegularFile>, findingsExitCode: Int) {
    isIgnoreExitValue = true
    doLast {
        val exitCode = executionResult.get().exitValue
        check(exitCode == 0 || exitCode == findingsExitCode) { "$name failed with exit code $exitCode" }
        check(report.get().asFile.isFile) { "$name did not produce an XML report" }
        report.get().asFile.resolveSibling("$name.exit").writeText(exitCode.toString())
    }
}

fun JavaExec.configureDetekt(report: Provider<RegularFile>) {
    group = "verification"
    description = "Runs Detekt source analysis across all Gemel modules."
    classpath = detektTool
    mainClass.set("io.gitlab.arturbosch.detekt.cli.Main")
    jvmArgs("-XX:ActiveProcessorCount=2")
    verifyAnalyzer(detektTool, "3afe89a11120303c73c9bdda3d8fe558dd9070a6937d27819ddc04b275381245")
    doFirst {
        report.get().asFile.parentFile.mkdirs()
        report.get().asFile.delete()
        args(
            "--input", qualityRoots.filter { project.file(it).isDirectory }.joinToString(","),
            "--includes", "**/*.kt", "--base-path", projectDir.path,
            "--config", file("config/quality/detekt.yml").path,
            "--build-upon-default-config", "--report", "xml:${report.get().asFile}",
        )
    }
}

fun JavaExec.configureDiktat(report: Provider<RegularFile>) {
    group = "verification"
    description = "Runs selected DiKTat style checks across Gemel modules without rewriting files."
    classpath = diktatTool
    mainClass.set("com.saveourtool.diktat.DiktatMainKt")
    jvmArgs("-XX:ActiveProcessorCount=2")
    verifyAnalyzer(diktatTool, "0b0339429638a8d8edf789c1dc21f2fd9416e1b962bf112dbf2130d8a897dd79")
    doFirst {
        report.get().asFile.parentFile.mkdirs()
        report.get().asFile.delete()
        args(
            "--config", file("config/quality/diktat.yml").path,
            "--mode", "check", "--reporter", "checkstyle", "--output", report.get().asFile.path,
        )
        args(kotlinQualityFiles.flatMap { it.files }.map { it.relativeTo(projectDir).path }.sorted())
    }
}

val detektReport by tasks.registering(JavaExec::class) {
    configureDetekt(reportDir.map { it.file("detekt.xml") })
}

val diktatReport by tasks.registering(JavaExec::class) {
    configureDiktat(reportDir.map { it.file("diktat.xml") })
}

// Use --continue to collect both strict reports, even when they contain findings.
tasks.register("qualityAnalysis") {
    group = "verification"
    description = "Runs the Gemel static analysis suite and fails on all findings."
    dependsOn(detektReport, diktatReport)
}

val regressionDir = reportDir.map { it.dir("regression") }
val detektRegressionReport by tasks.registering(JavaExec::class) {
    val report = regressionDir.map { it.file("detekt.xml") }
    configureDetekt(report)
    captureFindings(report, findingsExitCode = 2)
}
val diktatRegressionReport by tasks.registering(JavaExec::class) {
    val report = regressionDir.map { it.file("diktat.xml") }
    configureDiktat(report)
    captureFindings(report, findingsExitCode = 1)
}

tasks.register<Exec>("qualityRegression") {
    group = "verification"
    description = "Fails on new findings in changed production Kotlin compared with the reviewed baseline."
    dependsOn(detektRegressionReport, diktatRegressionReport)
    executable = providers.gradleProperty("qualityPython").orElse("python3").get()
    doFirst {
        args(
            "scripts/quality_regression.py", "check",
            "--root", projectDir.path,
            "--baseline", file("config/quality/production-baseline.json").path,
            "--reports", regressionDir.get().asFile.path,
        )
    }
}
