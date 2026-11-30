package com.example.monapp

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.view.MotionEvent
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Calendar
import java.util.TimeZone
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class EventNotebookDeviceTest {
    @Test fun twoEventsOnOneDayKeepSeparateInkAndNotesFollowAMove() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        for (permission in listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)) {
            inst.uiAutomation.grantRuntimePermission(context.packageName, permission)
        }
        val account = UUID.randomUUID().toString()
        fun adapter(uri: android.net.Uri) = uri.buildUpon()
            .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
            .appendQueryParameter(Calendars.ACCOUNT_NAME, account)
            .appendQueryParameter(Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL).build()
        val resolver = context.contentResolver
        val calendarUri = requireNotNull(resolver.insert(adapter(Calendars.CONTENT_URI), ContentValues().apply {
            put(Calendars.ACCOUNT_NAME, account)
            put(Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
            put(Calendars.NAME, account)
            put(Calendars.CALENDAR_DISPLAY_NAME, "Agenda simulé")
            put(Calendars.OWNER_ACCOUNT, account)
            put(Calendars.CALENDAR_ACCESS_LEVEL, Calendars.CAL_ACCESS_OWNER)
            put(Calendars.VISIBLE, 1)
            put(Calendars.SYNC_EVENTS, 1)
        }))
        val now = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 10); set(Calendar.MINUTE, 0) }
        try {
            val ids = listOf("Audience A", "Audience B").map { title ->
                requireNotNull(resolver.insert(adapter(Events.CONTENT_URI), ContentValues().apply {
                    put(Events.CALENDAR_ID, ContentUris.parseId(calendarUri))
                    put(Events._SYNC_ID, UUID.randomUUID().toString())
                    put(Events.TITLE, title)
                    put(Events.DTSTART, now.timeInMillis)
                    put(Events.DTEND, now.timeInMillis + 600000L)
                    put(Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
                }))
            }
            fun select(activity: MainActivity, label: String) {
                val events = activity.findViewById<LinearLayout>(R.id.dayEventsContainer)
                val row = (0 until events.childCount).map { events.getChildAt(it) }.filterIsInstance<LinearLayout>()
                    .first { (it.getChildAt(1) as TextView).text.contains(label) }
                row.performClick()
                assertTrue(activity.findViewById<TextView>(R.id.tvSelectedDate).text.contains(label))
            }
            fun ink(activity: MainActivity) = activity.findViewById<HandwritingView>(R.id.handwritingView)
            fun count(activity: MainActivity) = JSONObject(ink(activity).toJson()).getJSONArray("strokes").length()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { select(it, "Audience A") }
                inst.waitForIdleSync()
                scenario.onActivity { a ->
                    val view = ink(a)
                    view.allowFingerInk = true
                    for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                        val event = MotionEvent.obtain(1, 2, action, view.width / 2f, view.height / 2f, 0)
                        view.onTouchEvent(event)
                        event.recycle()
                    }
                    assertEquals(1, count(a))
                    select(a, "Audience B")
                    assertEquals(0, count(a))
                }
            }
            resolver.update(adapter(ids.first()), ContentValues().apply {
                put(Events.DTSTART, now.timeInMillis + 3600000L)
                put(Events.DTEND, now.timeInMillis + 4200000L)
            }, null, null)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity {
                    select(it, "Audience A")
                    assertEquals(1, count(it))
                }
            }
        } finally { resolver.delete(adapter(calendarUri), null, null) }
    }
}
