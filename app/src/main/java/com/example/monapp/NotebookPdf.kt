package com.example.monapp

import android.content.Context
import java.io.File
import java.io.OutputStream

internal fun writeNotebookPdf(context: Context, notesDir: File, files: List<String>, output: OutputStream) {
    val pdf = android.graphics.pdf.PdfDocument()
    try {
        files.forEachIndexed { index, name ->
            val raw = File(notesDir, name).takeIf { it.exists() }?.readText()
            val out = pdf.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(595, 842, index + 1).create())
            val view = HandwritingView(context)
            view.layout(0, 0, 595, 813)
            view.loadFromJson(raw)
            out.canvas.save()
            out.canvas.translate(0f, 25f)
            view.draw(out.canvas)
            out.canvas.restore()
            val info = raw?.let { org.json.JSONObject(it).optJSONObject("context") }
            val label = info?.optString("title")?.takeIf { it.isNotBlank() } ?: name.substringBefore('_').removeSuffix(".json")
            out.canvas.drawText(label.take(85) + "   •   " + (index + 1), 12f, 17f, android.graphics.Paint(1).apply { textSize = 10f })
            pdf.finishPage(out)
        }
        pdf.writeTo(output)
    } finally { pdf.close() }
}
