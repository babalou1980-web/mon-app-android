package com.example.monapp

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Color
import android.provider.CalendarContract
import java.util.Calendar
import java.util.TimeZone

data class CalendarInfo(
    val id: Long,
    val displayName: String,
    val accountName: String,
    val color: Int,
    val isPrimary: Boolean,
    val canModify: Boolean
)

data class CalendarEventItem(
    val instanceId: Long,
    val eventId: Long,
    val calendarId: Long,
    val title: String,
    val location: String,
    val description: String,
    val beginMillis: Long,
    val endMillis: Long,
    val allDay: Boolean,
    val color: Int,
    val rrule: String?,
    val canModify: Boolean
)

class CalendarRepository(private val context: Context) {

    fun getCalendars(): List<CalendarInfo> {
        val result = mutableListOf<CalendarInfo>()
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.CALENDAR_COLOR,
            CalendarContract.Calendars.IS_PRIMARY,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL
        )

        context.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            projection,
            null,
            null,
            "${CalendarContract.Calendars.CALENDAR_DISPLAY_NAME} ASC"
        )?.use { cursor ->
            val idxId = cursor.getColumnIndex(CalendarContract.Calendars._ID)
            val idxName = cursor.getColumnIndex(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME)
            val idxAccount = cursor.getColumnIndex(CalendarContract.Calendars.ACCOUNT_NAME)
            val idxColor = cursor.getColumnIndex(CalendarContract.Calendars.CALENDAR_COLOR)
            val idxPrimary = cursor.getColumnIndex(CalendarContract.Calendars.IS_PRIMARY)
            val idxAccess = cursor.getColumnIndex(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL)

            while (cursor.moveToNext()) {
                val id = if (idxId >= 0) cursor.getLong(idxId) else continue
                val name = if (idxName >= 0) cursor.getString(idxName).orEmpty() else "Calendrier"
                val account = if (idxAccount >= 0) cursor.getString(idxAccount).orEmpty() else ""
                val rawColor = if (idxColor >= 0 && !cursor.isNull(idxColor)) cursor.getInt(idxColor) else Color.parseColor("#1976D2")
                val color = if (Color.alpha(rawColor) == 0) Color.rgb(Color.red(rawColor), Color.green(rawColor), Color.blue(rawColor)) else rawColor
                val isPrimary = if (idxPrimary >= 0) cursor.getInt(idxPrimary) == 1 else false
                val accessLevel = if (idxAccess >= 0) cursor.getInt(idxAccess) else 0
                val canModify = accessLevel >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR

                result.add(
                    CalendarInfo(
                        id = id,
                        displayName = if (name.isBlank()) account.ifBlank { "Calendrier #$id" } else name,
                        accountName = account,
                        color = color,
                        isPrimary = isPrimary,
                        canModify = canModify
                    )
                )
            }
        }
        return result
    }

    fun getEventsForRange(
        startMillis: Long,
        endMillis: Long,
        selectedCalendarIds: Set<Long>
    ): List<CalendarEventItem> {
        if (selectedCalendarIds.isEmpty()) return emptyList()

        val calendarColors = mutableMapOf<Long, Int>()
        val calendarModifiable = mutableMapOf<Long, Boolean>()
        for (cal in getCalendars()) {
            calendarColors[cal.id] = cal.color
            calendarModifiable[cal.id] = cal.canModify
        }

        val projection = arrayOf(
            CalendarContract.Instances._ID,
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.CALENDAR_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.DISPLAY_COLOR,
            CalendarContract.Instances.RRULE
        )

        val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(builder, startMillis)
        ContentUris.appendId(builder, endMillis)

        val seenKeys = HashSet<String>()
        val events = mutableListOf<CalendarEventItem>()

        context.contentResolver.query(
            builder.build(),
            projection,
            null,
            null,
            "${CalendarContract.Instances.BEGIN} ASC"
        )?.use { cursor ->
            val idxInstId = cursor.getColumnIndex(CalendarContract.Instances._ID)
            val idxEventId = cursor.getColumnIndex(CalendarContract.Instances.EVENT_ID)
            val idxCalId = cursor.getColumnIndex(CalendarContract.Instances.CALENDAR_ID)
            val idxTitle = cursor.getColumnIndex(CalendarContract.Instances.TITLE)
            val idxLoc = cursor.getColumnIndex(CalendarContract.Instances.EVENT_LOCATION)
            val idxDesc = cursor.getColumnIndex(CalendarContract.Instances.DESCRIPTION)
            val idxBegin = cursor.getColumnIndex(CalendarContract.Instances.BEGIN)
            val idxEnd = cursor.getColumnIndex(CalendarContract.Instances.END)
            val idxAllDay = cursor.getColumnIndex(CalendarContract.Instances.ALL_DAY)
            val idxColor = cursor.getColumnIndex(CalendarContract.Instances.DISPLAY_COLOR)
            val idxRrule = cursor.getColumnIndex(CalendarContract.Instances.RRULE)

            while (cursor.moveToNext()) {
                val calId = if (idxCalId >= 0) cursor.getLong(idxCalId) else continue
                if (calId !in selectedCalendarIds) continue

                val instId = if (idxInstId >= 0) cursor.getLong(idxInstId) else 0L
                val eventId = if (idxEventId >= 0) cursor.getLong(idxEventId) else continue
                val begin = if (idxBegin >= 0) cursor.getLong(idxBegin) else continue
                val end = if (idxEnd >= 0) cursor.getLong(idxEnd) else begin

                val dedupKey = "$eventId|$begin|$end"
                if (!seenKeys.add(dedupKey)) continue

                val title = if (idxTitle >= 0) cursor.getString(idxTitle).orEmpty().ifBlank { "(Sans titre)" } else "(Sans titre)"
                val location = if (idxLoc >= 0) cursor.getString(idxLoc).orEmpty() else ""
                val description = if (idxDesc >= 0) cursor.getString(idxDesc).orEmpty() else ""
                val allDay = if (idxAllDay >= 0) cursor.getInt(idxAllDay) == 1 else false
                val rrule = if (idxRrule >= 0) cursor.getString(idxRrule) else null

                val rawColor = when {
                    idxColor >= 0 && !cursor.isNull(idxColor) -> cursor.getInt(idxColor)
                    calendarColors.containsKey(calId) -> calendarColors[calId]!!
                    else -> Color.parseColor("#1976D2")
                }
                val color = if (Color.alpha(rawColor) == 0) {
                    Color.rgb(Color.red(rawColor), Color.green(rawColor), Color.blue(rawColor))
                } else {
                    rawColor
                }

                events.add(
                    CalendarEventItem(
                        instanceId = instId,
                        eventId = eventId,
                        calendarId = calId,
                        title = title,
                        location = location,
                        description = description,
                        beginMillis = begin,
                        endMillis = end,
                        allDay = allDay,
                        color = color,
                        rrule = rrule,
                        canModify = calendarModifiable[calId] ?: true
                    )
                )
            }
        }

        return events
    }

    fun createEvent(
        calendarId: Long,
        title: String,
        location: String,
        description: String,
        beginMillis: Long,
        endMillis: Long,
        allDay: Boolean = false
    ): Boolean {
        val values = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calendarId)
            put(CalendarContract.Events.TITLE, title)
            put(CalendarContract.Events.EVENT_LOCATION, location)
            put(CalendarContract.Events.DESCRIPTION, description)
            put(CalendarContract.Events.DTSTART, beginMillis)
            put(CalendarContract.Events.DTEND, endMillis)
            put(CalendarContract.Events.ALL_DAY, if (allDay) 1 else 0)
            put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
        }
        return try {
            context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values) != null
        } catch (_: Exception) {
            false
        }
    }

    fun updateEvent(
        eventId: Long,
        title: String,
        location: String,
        description: String,
        beginMillis: Long,
        endMillis: Long,
        allDay: Boolean = false
    ): Boolean {
        val values = ContentValues().apply {
            put(CalendarContract.Events.TITLE, title)
            put(CalendarContract.Events.EVENT_LOCATION, location)
            put(CalendarContract.Events.DESCRIPTION, description)
            put(CalendarContract.Events.DTSTART, beginMillis)
            put(CalendarContract.Events.DTEND, endMillis)
            put(CalendarContract.Events.ALL_DAY, if (allDay) 1 else 0)
            put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
        }
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
        return try {
            context.contentResolver.update(uri, values, null, null) > 0
        } catch (_: Exception) {
            false
        }
    }

    fun deleteEvent(eventId: Long): Boolean {
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
        return try {
            context.contentResolver.delete(uri, null, null) > 0
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        fun dayBoundsMillis(year: Int, monthZeroBased: Int, dayOfMonth: Int): Pair<Long, Long> {
            val start = Calendar.getInstance().apply {
                set(Calendar.YEAR, year)
                set(Calendar.MONTH, monthZeroBased)
                set(Calendar.DAY_OF_MONTH, dayOfMonth)
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val end = (start.clone() as Calendar).apply {
                set(Calendar.HOUR_OF_DAY, 23)
                set(Calendar.MINUTE, 59)
                set(Calendar.SECOND, 59)
                set(Calendar.MILLISECOND, 999)
            }
            return start.timeInMillis to end.timeInMillis
        }
    }
}
