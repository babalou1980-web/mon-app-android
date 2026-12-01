package com.example.monapp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.MotionEvent
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class NotebookTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test fun concurrentInkAndErasureConvergeWithoutRestoringDeletedStrokes() {
        val crypto = CryptoNoteManager(context)
        fun stroke(id: String) = JSONObject().put("id", id).put("ts", 1).put("points", JSONArray().put(JSONObject().put("x", 1).put("y", 2)))
        val a = JSONObject().put("strokes", JSONArray().put(stroke("a")).put(stroke("gone"))).put("updatedAt", 1)
        val b = JSONObject().put("strokes", JSONArray().put(stroke("b"))).put("updatedAt", 2)
            .put("context", JSONObject().put("title", "Audience simulée").put("ts", 2))
            .put("deletedIds", JSONArray().put(JSONObject().put("id", "gone").put("ts", 2)))
        val merged = crypto.mergeNotes(a.toString(), b.toString(), "book")
        val result = JSONObject(merged)
        assertEquals("Audience simulée", result.getJSONObject("context").getString("title"))
        assertEquals(2, result.getJSONArray("strokes").length())
        assertEquals("a", result.getJSONArray("strokes").getJSONObject(0).getString("id"))
        assertEquals("b", result.getJSONArray("strokes").getJSONObject(1).getString("id"))
        assertEquals(merged, crypto.mergeNotes(merged, merged, "book"))
        assertTrue(crypto.configurePassphrase("essai-1234"))
        assertEquals(merged, crypto.decryptNotePayload(crypto.encryptNotePayload(merged)))
    }

    @Test fun booxPortraitContainsVisibleAgendaLinkAndKeepsToolbarInFullscreen() {
        org.robolectric.shadows.ShadowBuild.setModel("TabX")
        val controller=Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity=controller.get()
        assertEquals("Lier l’agenda",activity.findViewById<android.widget.Button>(R.id.btnSelectCalendars).text)
        assertTrue(activity.findViewById<HandwritingView>(R.id.handwritingView).booxPaper)
        activity.findViewById<android.view.View>(R.id.btnFullscreen).performClick()
        assertTrue(activity.findViewById<android.view.View>(R.id.toolbarSection).isShown)
        controller.pause().stop().destroy()
    }

    @Test fun phoneLaunchAndRecreationKeepTheNoteSurface() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        assertNotNull(activity.get().findViewById<HandwritingView>(R.id.handwritingView))
        activity.recreate()
        assertNotNull(activity.get().findViewById<HandwritingView>(R.id.handwritingView))
        activity.pause().stop().destroy()
    }

    @Test fun pageSwipeDoesNotDrawAndFingerInkCanBeSaved() {
        val view = HandwritingView(context)
        view.layout(0, 0, 1000, 1400)
        var turned = 0
        view.onPageSwipe = { turned += it }
        fun touch(action: Int, x: Float) {
            val p = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
            val coord = MotionEvent.PointerCoords().apply { this.x = x; y = 300f; pressure = 1f }
            val event = MotionEvent.obtain(1, 2, action, 1, arrayOf(p), arrayOf(coord), 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
            view.onTouchEvent(event)
            event.recycle()
        }
        touch(MotionEvent.ACTION_DOWN, 900f)
        touch(MotionEvent.ACTION_UP, 30f)
        assertEquals(1, turned)
        assertEquals(0, JSONObject(view.toJson()).getJSONArray("strokes").length())
        view.allowFingerInk = true
        touch(MotionEvent.ACTION_DOWN, 100f)
        touch(MotionEvent.ACTION_MOVE, 105f)
        touch(MotionEvent.ACTION_UP, 105f)
        val copy = HandwritingView(context)
        copy.loadFromJson(view.toJson())
        assertEquals(1, JSONObject(copy.toJson()).getJSONArray("strokes").length())
        assertTrue(copy.undo())
        assertEquals(1, JSONObject(copy.toJson()).getJSONArray("deletedIds").length())
    }
}
