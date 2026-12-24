package gemel

import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO

private fun syntheticPdf(marker: Int): ByteArray {
    val out = ByteArrayOutputStream()
    fun add(data: String) {
        out.write(data.toByteArray(Charsets.US_ASCII))
    }
    val content = "BT /F1 20 Tf 36 140 Td (Validation marker $marker) Tj ET\n"
    val objects =
        listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 320 180] /Resources << /Font << /F1 4 0 R >> >> " +
                "/Contents 5 0 R >>",
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
            "<< /Length ${content.length} >>\nstream\n${content}endstream",
        )
    add("%PDF-1.4\n")
    val offsets = objects.mapIndexed { index, text -> out.size().also { add("${index + 1} 0 obj\n$text\nendobj\n") } }
    val xref = out.size()
    add("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
    offsets.forEach { add(String.format(Locale.ROOT, "%010d 00000 n \n", it)) }
    add("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
    return out.toByteArray()
}

private fun syntheticZip(marker: Int): ByteArray =
    ByteArrayOutputStream()
        .apply {
            ZipOutputStream(this).use { archive ->
                archive.putNextEntry(ZipEntry("tests/marker.txt"))
                archive.write("Validation marker: $marker\n".toByteArray(Charsets.UTF_8))
                archive.closeEntry()
            }
        }
        .toByteArray()

internal fun livePublicImage(urlFile: Path, preview: Path?): Int {
    val url = Files.readString(urlFile).trim()
    val downloaded = Attachment.imageUrl(url)
    check(downloaded.mimeType == "image/png" && downloaded.attachmentType == "image") {
        "the download was not a validated PNG image"
    }
    val bytes = downloaded.bytes()
    val raster = ImageIO.read(bytes.inputStream()) ?: error("downloaded bytes did not decode to a PNG raster")
    check(raster.width == 100 && raster.height == 100) { "public test image has unexpected dimensions" }
    val rgb = raster.getRGB(50, 50)
    val green = rgb ushr 8 and 0xff
    check(green > (rgb ushr 16 and 0xff) && green > (rgb and 0xff)) { "public test image is not green" }
    if (preview != null) Files.write(preview, bytes)
    println(
        "PASS LIVE direct public image URL downloaded, checked as PNG and decoded (${raster.width}×${raster.height})")
    val guest = GeminiGuest(Duration.ofSeconds(55), "pt-BR", diagnostics = true)
    val result =
        guest.ask(
            "Name the color of the attached square. Reply only with the color name.", "auto", listOf(downloaded))
    check(Regex("\\b(verde|green)\\b", RegexOption.IGNORE_CASE).containsMatchIn(result.text)) {
        "actual provider did not identify the expected color"
    }
    println("PASS LIVE downloaded image uploaded and recognized as green by Gemini")
    return 4
}

internal fun liveOfficeAndOtherImages(directory: Path): Int {
    val guest = GeminiGuest(Duration.ofSeconds(70), "pt-BR", diagnostics = true)
    check(guest.listModels().any { it.id == "auto" }) { "catalog does not offer auto" }
    val documents = listOf("document.docx", "sheet.xlsx", "slides.pptx").map { Attachment.file(directory.resolve(it)) }
    val report =
        guest.ask(
            "Read the marker in each attached file. List the numbers you find in the Word document, spreadsheet " +
                "and slide. If you cannot read a format, say so.",
            "auto",
            documents)
    val expected = listOf("DOCX" to 49136, "XLSX" to 82751, "PPTX" to 36289)
    val docsPassed = expected.filter { (_, code) -> Regex("\\b$code\\b").containsMatchIn(report.text) }
    for ((format, _) in docsPassed) println("PASS LIVE $format marker returned by the provider")
    val images = listOf("image-4.gif", "image-5.webp").map { Attachment.imageFile(directory.resolve(it)) }
    val answers =
        guest.ask(
            "Identify the colors of image-4.gif and image-5.webp. " +
                "Reply in the form image-4 = color; image-5 = color. If you cannot see an image, say so.",
            "auto",
            images)
    val words = answers.text.lowercase(Locale.ROOT)
    val red = Regex("(?:image-4(?:\\.gif)?|4)\\W{0,16}(?:vermelh[oa]|red)\\b").containsMatchIn(words)
    val blue = Regex("(?:image-5(?:\\.webp)?|5)\\W{0,16}(?:azul|blue)\\b").containsMatchIn(words)
    if (red) println("PASS LIVE GIF recognized as red by the provider")
    if (blue) println("PASS LIVE WebP recognized as blue by the provider")
    check(docsPassed.size == expected.size && red && blue) {
        val missingDocuments = expected.filterNot(docsPassed::contains).map { it.first }
        val missingImages = listOfNotNull(if (red) null else "GIF", if (blue) null else "WebP")
        "Unknown result for: ${missingDocuments + missingImages}"
    }
    return 5
}

internal fun liveAttachmentFormats(): Int {
    val guest = GeminiGuest(Duration.ofSeconds(55), "pt-BR", diagnostics = true)
    check(guest.listModels().any { it.id == "auto" }) { "catalog does not offer auto" }
    var assertions = 0
    fun expect(label: String, expected: Int, action: () -> ModelOutput) {
        val result = action()
        check(Regex("\\b$expected\\b").containsMatchIn(result.text)) {
            "$label: expected marker from actual upstream not found"
        }
        assertions++
        println("PASS LIVE $label")
    }
    expect("temporary request produced the expected answer (not a retention claim)", 62831) {
        guest.ask("Reply only with the number 62831.", "auto", Turn(), temporary = true)
    }
    expect("PDF content read by the provider", 65947) {
        guest.ask(
            "Read the attached PDF and reply only with its marker number.",
            "auto",
            listOf(Attachment.of("marker.pdf", syntheticPdf(65947))))
    }
    expect("ZIP expanded by the library and member read by the provider", 27936) {
        val doc = Attachment.of("validation.zip", syntheticZip(27936))
        guest.ask("Read the attached text file and reply only with its marker number.", "auto", listOf(doc))
    }
    return assertions
}
