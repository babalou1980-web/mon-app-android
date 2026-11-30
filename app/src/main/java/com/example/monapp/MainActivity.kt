package com.example.monapp

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.GridLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var topHeaderBar: View
    private lateinit var calendarSection: View
    private lateinit var tvMonthTitle: TextView
    private lateinit var calendarGrid: GridLayout
    private lateinit var tvSelectedDate: TextView
    private lateinit var btnPen: Button
    private lateinit var btnEraser: Button
    private lateinit var btnUndo: Button
    private lateinit var btnFullscreen: ImageButton
    private lateinit var handwritingView: HandwritingView

    private val frenchLocale = Locale.FRENCH
    private val keyFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private val monthTitleFormat = SimpleDateFormat("MMMM yyyy", frenchLocale)
    private val selectedDateFormat = SimpleDateFormat("EEEE d MMMM yyyy", frenchLocale)

    private lateinit var displayedMonth: Calendar
    private lateinit var selectedDate: Calendar
    private lateinit var todayDate: Calendar

    private var isFullscreen = false
    private lateinit var notesDir: File

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        notesDir = File(filesDir, "leo_agenda_notes").apply {
            if (!exists()) mkdirs()
        }

        todayDate = Calendar.getInstance().apply { normalizeDay() }
        selectedDate = (todayDate.clone() as Calendar)
        displayedMonth = (todayDate.clone() as Calendar).apply {
            set(Calendar.DAY_OF_MONTH, 1)
            normalizeDay()
        }

        topHeaderBar = findViewById(R.id.topHeaderBar)
        calendarSection = findViewById(R.id.calendarSection)
        tvMonthTitle = findViewById(R.id.tvMonthTitle)
        calendarGrid = findViewById(R.id.calendarGrid)
        tvSelectedDate = findViewById(R.id.tvSelectedDate)
        btnPen = findViewById(R.id.btnPen)
        btnEraser = findViewById(R.id.btnEraser)
        btnUndo = findViewById(R.id.btnUndo)
        btnFullscreen = findViewById(R.id.btnFullscreen)
        handwritingView = findViewById(R.id.handwritingView)

        handwritingView.onContentChanged = {
            saveNoteForDate(selectedDate)
            refreshCalendarIndicators()
        }

        findViewById<ImageButton>(R.id.btnPrevMonth).setOnClickListener {
            saveNoteForDate(selectedDate)
            displayedMonth.add(Calendar.MONTH, -1)
            renderCalendar()
        }

        findViewById<ImageButton>(R.id.btnNextMonth).setOnClickListener {
            saveNoteForDate(selectedDate)
            displayedMonth.add(Calendar.MONTH, 1)
            renderCalendar()
        }

        btnPen.setOnClickListener {
            handwritingView.currentTool = HandwritingView.Tool.PEN
            updateToolButtons()
        }

        btnEraser.setOnClickListener {
            handwritingView.currentTool = HandwritingView.Tool.ERASER
            updateToolButtons()
        }

        btnUndo.setOnClickListener {
            if (handwritingView.undo()) {
                saveNoteForDate(selectedDate)
                refreshCalendarIndicators()
            }
        }

        btnFullscreen.setOnClickListener {
            toggleFullscreen()
        }

        updateToolButtons()
        loadNoteForDate(selectedDate)
        renderCalendar()
    }

    private fun toggleFullscreen() {
        saveNoteForDate(selectedDate)
        isFullscreen = !isFullscreen
        val visibility = if (isFullscreen) View.GONE else View.VISIBLE
        topHeaderBar.visibility = visibility
        calendarSection.visibility = visibility
    }

    private fun updateToolButtons() {
        val isPen = handwritingView.currentTool == HandwritingView.Tool.PEN
        btnPen.alpha = if (isPen) 1.0f else 0.55f
        btnEraser.alpha = if (!isPen) 1.0f else 0.55f
        btnPen.setTypeface(null, if (isPen) Typeface.BOLD else Typeface.NORMAL)
        btnEraser.setTypeface(null, if (!isPen) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun renderCalendar() {
        val rawMonth = monthTitleFormat.format(displayedMonth.time)
        tvMonthTitle.text = rawMonth.replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(frenchLocale) else it.toString()
        }

        val rawSelected = selectedDateFormat.format(selectedDate.time)
        tvSelectedDate.text = rawSelected.replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(frenchLocale) else it.toString()
        }

        calendarGrid.removeAllViews()

        val firstOfMonth = (displayedMonth.clone() as Calendar).apply {
            set(Calendar.DAY_OF_MONTH, 1)
        }
        val dayOfWeek = firstOfMonth.get(Calendar.DAY_OF_WEEK)
        // Lundi = 0 ... Dimanche = 6
        val leadingEmptyCells = when (dayOfWeek) {
            Calendar.MONDAY -> 0
            Calendar.TUESDAY -> 1
            Calendar.WEDNESDAY -> 2
            Calendar.THURSDAY -> 3
            Calendar.FRIDAY -> 4
            Calendar.SATURDAY -> 5
            else -> 6
        }

        val maxDaysInMonth = displayedMonth.getActualMaximum(Calendar.DAY_OF_MONTH)
        val cellHeightPx = (42 * resources.displayMetrics.density).toInt()

        for (i in 0 until leadingEmptyCells) {
            val emptyView = View(this).apply {
                layoutParams = GridLayout.LayoutParams().apply {
                    width = 0
                    height = cellHeightPx
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    setMargins(2, 2, 2, 2)
                }
            }
            calendarGrid.addView(emptyView)
        }

        for (day in 1..maxDaysInMonth) {
            val cellCal = (displayedMonth.clone() as Calendar).apply {
                set(Calendar.DAY_OF_MONTH, day)
                normalizeDay()
            }
            val isSelected = isSameDay(cellCal, selectedDate)
            val isToday = isSameDay(cellCal, todayDate)
            val hasNote = hasSavedNote(cellCal)

            val cellContainer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = GridLayout.LayoutParams().apply {
                    width = 0
                    height = cellHeightPx
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    setMargins(2, 2, 2, 2)
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 10f * resources.displayMetrics.density
                    when {
                        isSelected -> {
                            setColor(Color.parseColor("#1976D2"))
                        }
                        isToday -> {
                            setColor(Color.parseColor("#E3F2FD"))
                            setStroke((1.5f * resources.displayMetrics.density).toInt(), Color.parseColor("#1976D2"))
                        }
                        else -> {
                            setColor(Color.parseColor("#FAFAFA"))
                        }
                    }
                }
                setOnClickListener {
                    saveNoteForDate(selectedDate)
                    selectedDate = cellCal.clone() as Calendar
                    loadNoteForDate(selectedDate)
                    renderCalendar()
                }
            }

            val tvDay = TextView(this).apply {
                text = day.toString()
                textSize = 14f
                setTypeface(null, if (isSelected || isToday) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(
                    when {
                        isSelected -> Color.WHITE
                        isToday -> Color.parseColor("#0D47A1")
                        else -> Color.parseColor("#222222")
                    }
                )
            }

            val dotSizePx = (5 * resources.displayMetrics.density).toInt()
            val noteDot = View(this).apply {
                visibility = if (hasNote) View.VISIBLE else View.INVISIBLE
                layoutParams = LinearLayout.LayoutParams(dotSizePx, dotSizePx).apply {
                    topMargin = (2 * resources.displayMetrics.density).toInt()
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (isSelected) Color.WHITE else Color.parseColor("#1976D2"))
                }
            }

            cellContainer.addView(tvDay)
            cellContainer.addView(noteDot)
            calendarGrid.addView(cellContainer)
        }
    }

    private fun refreshCalendarIndicators() {
        renderCalendar()
    }

    private fun noteFileFor(cal: Calendar): File {
        val dateKey = keyFormat.format(cal.time)
        return File(notesDir, "$dateKey.json")
    }

    private fun hasSavedNote(cal: Calendar): Boolean {
        val file = noteFileFor(cal)
        if (!file.exists()) return false
        val content = try {
            file.readText()
        } catch (_: Exception) {
            ""
        }
        return content.contains("\"points\":") && !content.contains("\"strokes\":[]")
    }

    private fun saveNoteForDate(cal: Calendar) {
        val json = handwritingView.toJson()
        val file = noteFileFor(cal)
        try {
            if (json.contains("\"strokes\":[]")) {
                if (file.exists()) file.delete()
            } else {
                file.writeText(json)
            }
        } catch (_: Exception) {
            // Ignore les erreurs d'écriture ponctuelles
        }
    }

    private fun loadNoteForDate(cal: Calendar) {
        val file = noteFileFor(cal)
        if (file.exists()) {
            val content = try {
                file.readText()
            } catch (_: Exception) {
                null
            }
            handwritingView.loadFromJson(content)
        } else {
            handwritingView.loadFromJson(null)
        }
    }

    override fun onPause() {
        super.onPause()
        saveNoteForDate(selectedDate)
    }

    private fun Calendar.normalizeDay() {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }

    private fun isSameDay(a: Calendar, b: Calendar): Boolean {
        return a.get(Calendar.YEAR) == b.get(Calendar.YEAR) &&
            a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
    }
}
