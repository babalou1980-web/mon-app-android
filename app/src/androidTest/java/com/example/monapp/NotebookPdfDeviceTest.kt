package com.example.monapp

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class NotebookPdfDeviceTest {
    @Test fun exportedPagesOpenAndContainInkOnAndroid() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(context.cacheDir, "pdf-test").apply { mkdirs() }
        val names = listOf("2026-11-30.json", "2026-11-30_p2.json")
        val data = """{"strokes":[{"id":"A","width":15,"points":[{"x":100,"y":100},{"x":800,"y":900}]}]}"""
        names.forEach { File(dir, it).writeText(data) }
        val file = File(dir, "export.pdf")
        file.outputStream().use { writeNotebookPdf(context, dir, names, it) }
        PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)).use { pdf ->
            assertEquals(2, pdf.pageCount)
            for (index in 0 until pdf.pageCount) pdf.openPage(index).use { page ->
                val bitmap = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                val ink = pixels.drop(40 * bitmap.width).count { android.graphics.Color.alpha(it) == 255 && android.graphics.Color.red(it) < 45 }
                assertTrue("Encre absente de la page", ink > 200)
                bitmap.recycle()
            }
        }
    }
}
