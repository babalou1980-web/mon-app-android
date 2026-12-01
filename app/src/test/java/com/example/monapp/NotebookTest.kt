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

    @Test @Config(qualifiers="w900dp-h1200dp-port")
    fun booxPortraitFullscreen() = verifyBooxModes(android.widget.LinearLayout.VERTICAL)

    @Test @Config(qualifiers="w1200dp-h900dp-land")
    fun booxLandscapeFullscreen() = verifyBooxModes(android.widget.LinearLayout.HORIZONTAL)

    private fun verifyBooxModes(direction:Int) {
        org.robolectric.shadows.ShadowBuild.setModel("TabX")
        val controller=Robolectric.buildActivity(MainActivity::class.java).setup()
        fun root()=controller.get().findViewById<android.widget.LinearLayout>(R.id.rootLayout)
        fun view(id:Int)=controller.get().findViewById<android.view.View>(id)
        assertEquals(direction,root().orientation)
        assertTrue(view(R.id.toolbarSection).isShown)
        view(R.id.btnAgendaFullscreen).performClick()
        assertFalse(view(R.id.toolbarSection).isShown)
        assertTrue(view(R.id.calendarGrid).isShown)
        controller.recreate()
        assertFalse(view(R.id.toolbarSection).isShown)
        view(R.id.btnAgendaFullscreen).performClick()
        val matching=ArrayList<android.view.View>()
        root().findViewsWithText(matching,"Agrandir la feuille",android.view.View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        matching.single().performClick()
        assertFalse(view(R.id.calendarGrid).isShown)
        assertTrue(view(R.id.toolbarSection).isShown)
        matching.single().performClick()
        assertTrue(view(R.id.calendarGrid).isShown)
        controller.pause().stop().destroy()
    }

    @Test fun booxPageChangeFlushesInkDuringDebounce() {
        org.robolectric.shadows.ShadowBuild.setModel("TabX")
        val controller=Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity=controller.get()
        val paper=activity.findViewById<HandwritingView>(R.id.handwritingView)
        paper.booxPaper=false // Fixed coordinates for simulated touch input.
        paper.allowFingerInk=true
        paper.layout(0,0,1000,1400)
        fun dot(x:Float){
            for(action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)){
                val touch=MotionEvent.obtain(1,2,action,x,100f,0)
                paper.onTouchEvent(touch)
                touch.recycle()
            }
        }
        fun ink()=JSONObject(paper.toJson()).getJSONArray("strokes")
        dot(100f)
        val first=ink().getJSONObject(0).getString("id")
        paper.onPageSwipe!!.invoke(1)
        assertEquals(0,ink().length())
        dot(200f)
        val second=ink().getJSONObject(0).getString("id")
        paper.onPageSwipe!!.invoke(-1)
        assertEquals(first,ink().getJSONObject(0).getString("id"))
        paper.onPageSwipe!!.invoke(1)
        assertEquals(second,ink().getJSONObject(0).getString("id"))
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
        assertTrue(copy.redo())
        assertEquals(1,JSONObject(copy.toJson()).getJSONArray("strokes").length())
    }
}
