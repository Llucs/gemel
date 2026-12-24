package gemel.example

import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import gemel.Attachment
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private const val PDF_FIXTURE_WIDTH = 320
private const val PDF_FIXTURE_HEIGHT = 180
private const val PDF_FIXTURE_LABEL_X = 24f
private const val PDF_FIXTURE_LABEL_Y = 75f
private const val PDF_FIXTURE_LABEL_SIZE = 18f

internal class ValidationFixtures(val asset: (String) -> ByteArray) {
    fun zipFixture(path: String, contents: String): ByteArray =
        ByteArrayOutputStream()
            .apply {
                ZipOutputStream(this).use { archive ->
                    archive.putNextEntry(ZipEntry(path))
                    archive.write(contents.toByteArray())
                    archive.closeEntry()
                }
            }
            .toByteArray()

    fun pdfFixture(contents: String): ByteArray {
        val doc = PdfDocument()
        try {
            val page = doc.startPage(PdfDocument.PageInfo.Builder(PDF_FIXTURE_WIDTH, PDF_FIXTURE_HEIGHT, 1).create())
            try {
                page.canvas.drawText(
                    contents,
                    PDF_FIXTURE_LABEL_X,
                    PDF_FIXTURE_LABEL_Y,
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        textSize = PDF_FIXTURE_LABEL_SIZE
                        color = Color.BLACK
                    })
            } finally {
                doc.finishPage(page)
            }
            return ByteArrayOutputStream().use { bytes ->
                doc.writeTo(bytes)
                bytes.toByteArray()
            }
        } finally {
            doc.close()
        }
    }

    fun officeFixtures() =
        listOf("document.docx", "sheet.xlsx", "slides.pptx").map { Attachment.of(it, asset(it)) }

    fun extraImages() = listOf("image-4.gif", "image-5.webp").map { Attachment.image(asset(it), it) }
}
