package com.example.monapp

import android.Manifest
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.GridLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var topHeaderBar: View
    private lateinit var calendarSection: View
    private lateinit var tvMonthTitle: TextView
    private lateinit var calendarGrid: GridLayout
    private lateinit var dayEventsContainer: LinearLayout
    private lateinit var tvSelectedDate: TextView
    private lateinit var btnPen: Button
    private lateinit var btnEraser: Button
    private lateinit var btnUndo: Button
    private lateinit var btnFullscreen: ImageButton
    private lateinit var handwritingView: HandwritingView

    private lateinit var calendarRepository: CalendarRepository
    private var availableCalendars: List<CalendarInfo> = emptyList()
    private val selectedCalendarIds = mutableSetOf<Long>()
    private var monthEvents: List<CalendarEventItem> = emptyList()

    private val frenchLocale = Locale.FRENCH
    private val keyFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private val monthTitleFormat = SimpleDateFormat("MMMM yyyy", frenchLocale)
    private val selectedDateFormat = SimpleDateFormat("EEEE d MMMM yyyy", frenchLocale)
    private val timeFormat = SimpleDateFormat("HH:mm", frenchLocale)

    private lateinit var displayedMonth: Calendar
    private lateinit var selectedDate: Calendar
    private lateinit var todayDate: Calendar

    private var isFullscreen = false
    private lateinit var notesDir: File

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingActionAfterPermission: (() -> Unit)? = null

    private val calendarObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            super.onChange(selfChange)
            mainHandler.removeCallbacks(refreshRunnable)
            mainHandler.postDelayed(refreshRunnable, 350L)
        }
    }

    private val refreshRunnable = Runnable {
        if (hasCalendarPermissions()) {
            reloadCalendarsAndEvents(keepExistingSelection = true)
            renderAll()
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val readGranted = grants[Manifest.permission.READ_CALENDAR] == true
        val writeGranted = grants[Manifest.permission.WRITE_CALENDAR] == true
        if (readGranted) {
            reloadCalendarsAndEvents(keepExistingSelection = false)
            renderAll()
            val action = pendingActionAfterPermission
            pendingActionAfterPermission = null
            if (writeGranted || action == null) {
                action?.invoke()
            } else {
                Toast.makeText(this, "Autorisation d'écriture agenda requise.", Toast.LENGTH_SHORT).show()
            }
        } else {
            pendingActionAfterPermission = null
            Toast.makeText(this, "Autorisation agenda refusée.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        notesDir = File(filesDir, "leo_agenda_notes").apply {
            if (!exists()) mkdirs()
        }
        calendarRepository = CalendarRepository(this)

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
        dayEventsContainer = findViewById(R.id.dayEventsContainer)
        tvSelectedDate = findViewById(R.id.tvSelectedDate)
        btnPen = findViewById(R.id.btnPen)
        btnEraser = findViewById(R.id.btnEraser)
        btnUndo = findViewById(R.id.btnUndo)
        btnFullscreen = findViewById(R.id.btnFullscreen)
        handwritingView = findViewById(R.id.handwritingView)

        handwritingView.onContentChanged = {
            saveNoteForDate(selectedDate)
            renderCalendarGrid()
        }

        findViewById<ImageButton>(R.id.btnPrevMonth).setOnClickListener {
            saveNoteForDate(selectedDate)
            displayedMonth.add(Calendar.MONTH, -1)
            reloadMonthEvents()
            renderAll()
        }

        findViewById<ImageButton>(R.id.btnNextMonth).setOnClickListener {
            saveNoteForDate(selectedDate)
            displayedMonth.add(Calendar.MONTH, 1)
            reloadMonthEvents()
            renderAll()
        }

        findViewById<Button>(R.id.btnSelectCalendars).setOnClickListener {
            ensureCalendarPermissions(requireWrite = false) {
                showCalendarSelectionDialog()
            }
        }

        findViewById<ImageButton>(R.id.btnRefreshEvents).setOnClickListener {
            ensureCalendarPermissions(requireWrite = false) {
                reloadCalendarsAndEvents(keepExistingSelection = true)
                renderAll()
                Toast.makeText(this, "Événements actualisés.", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnAddEvent).setOnClickListener {
            ensureCalendarPermissions(requireWrite = true) {
                showCreateEventDialog()
            }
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
                renderCalendarGrid()
            }
        }

        btnFullscreen.setOnClickListener {
            toggleFullscreen()
        }

        updateToolButtons()
        loadNoteForDate(selectedDate)

        if (hasCalendarPermissions()) {
            reloadCalendarsAndEvents(keepExistingSelection = false)
            renderAll()
        } else {
            ensureCalendarPermissions(requireWrite = false) {
                reloadCalendarsAndEvents(keepExistingSelection = false)
                renderAll()
            }
            renderAll()
        }
    }

    override fun onResume() {
        super.onResume()
        if (hasCalendarPermissions()) {
            contentResolver.registerContentObserver(
                CalendarContract.Events.CONTENT_URI,
                true,
                calendarObserver
            )
            reloadCalendarsAndEvents(keepExistingSelection = true)
            renderAll()
        }
    }

    override fun onPause() {
        super.onPause()
        saveNoteForDate(selectedDate)
        try {
            contentResolver.unregisterContentObserver(calendarObserver)
        } catch (_: Exception) {
        }
    }

    private fun hasCalendarPermissions(): Boolean {
        val readOk = ContextCompat.checkSelfPermission(
            this, Manifest.permission.READ_CALENDAR
        ) == PackageManager.PERMISSION_GRANTED
        val writeOk = ContextCompat.checkSelfPermission(
            this, Manifest.permission.WRITE_CALENDAR
        ) == PackageManager.PERMISSION_GRANTED
        return readOk && writeOk
    }

    private fun ensureCalendarPermissions(requireWrite: Boolean, onGranted: () -> Unit) {
        val readOk = ContextCompat.checkSelfPermission(
            this, Manifest.permission.READ_CALENDAR
        ) == PackageManager.PERMISSION_GRANTED
        val writeOk = ContextCompat.checkSelfPermission(
            this, Manifest.permission.WRITE_CALENDAR
        ) == PackageManager.PERMISSION_GRANTED

        if (readOk && (!requireWrite || writeOk)) {
            onGranted()
            return
        }

        pendingActionAfterPermission = onGranted
        permissionLauncher.launch(
            arrayOf(
                Manifest.permission.READ_CALENDAR,
                Manifest.permission.WRITE_CALENDAR
            )
        )
    }

    private fun reloadCalendarsAndEvents(keepExistingSelection: Boolean) {
        if (!hasCalendarPermissions()) {
            availableCalendars = emptyList()
            monthEvents = emptyList()
            return
        }

        availableCalendars = calendarRepository.getCalendars()
        val prefs = getSharedPreferences("leo_agenda_prefs", MODE_PRIVATE)
        val savedIds = prefs.getStringSet("selected_calendar_ids", null)
            ?.mapNotNull { it.toLongOrNull() }
            ?.toSet()

        if (!keepExistingSelection || selectedCalendarIds.isEmpty()) {
            selectedCalendarIds.clear()
            if (savedIds != null) {
                val validSaved = savedIds.filter { id -> availableCalendars.any { it.id == id } }
                selectedCalendarIds.addAll(validSaved)
            } else {
                selectedCalendarIds.addAll(availableCalendars.map { it.id })
            }
        } else {
            val validIds = availableCalendars.map { it.id }.toSet()
            selectedCalendarIds.retainAll(validIds)
        }

        reloadMonthEvents()
    }

    private fun persistSelectedCalendars() {
        val prefs = getSharedPreferences("leo_agenda_prefs", MODE_PRIVATE)
        prefs.edit()
            .putStringSet("selected_calendar_ids", selectedCalendarIds.map { it.toString() }.toSet())
            .apply()
    }

    private fun reloadMonthEvents() {
        if (!hasCalendarPermissions() || selectedCalendarIds.isEmpty()) {
            monthEvents = emptyList()
            return
        }

        val startCal = (displayedMonth.clone() as Calendar).apply {
            set(Calendar.DAY_OF_MONTH, 1)
            add(Calendar.DAY_OF_MONTH, -7)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }

        val endCal = (displayedMonth.clone() as Calendar).apply {
            set(Calendar.DAY_OF_MONTH, getActualMaximum(Calendar.DAY_OF_MONTH))
            add(Calendar.DAY_OF_MONTH, 7)
            set(Calendar.HOUR_OF_DAY, 23)
            set(Calendar.MINUTE, 59)
            set(Calendar.SECOND, 59)
            set(Calendar.MILLISECOND, 999)
        }

        monthEvents = calendarRepository.getEventsForRange(
            startMillis = startCal.timeInMillis,
            endMillis = endCal.timeInMillis,
            selectedCalendarIds = selectedCalendarIds
        )
    }

    private fun eventsForDay(dayCal: Calendar): List<CalendarEventItem> {
        val (dayStart, dayEnd) = CalendarRepository.dayBoundsMillis(
            dayCal.get(Calendar.YEAR),
            dayCal.get(Calendar.MONTH),
            dayCal.get(Calendar.DAY_OF_MONTH)
        )
        return monthEvents.filter { ev ->
            ev.beginMillis <= dayEnd && ev.endMillis >= dayStart
        }
    }

    private fun showCalendarSelectionDialog() {
        if (availableCalendars.isEmpty()) {
            Toast.makeText(this, "Aucun calendrier trouvé sur l'appareil.", Toast.LENGTH_SHORT).show()
            return
        }

        val labels = availableCalendars.map { cal ->
            if (cal.accountName.isNotBlank()) "${cal.displayName} (${cal.accountName})" else cal.displayName
        }.toTypedArray()
        val checked = availableCalendars.map { it.id in selectedCalendarIds }.toBooleanArray()

        AlertDialog.Builder(this)
            .setTitle("Calendriers à afficher")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                val calId = availableCalendars[which].id
                if (isChecked) selectedCalendarIds.add(calId) else selectedCalendarIds.remove(calId)
            }
            .setPositiveButton("Appliquer") { _, _ ->
                persistSelectedCalendars()
                reloadMonthEvents()
                renderAll()
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun showCreateEventDialog() {
        val writableCalendars = availableCalendars.filter { it.canModify }
        val targetList = if (writableCalendars.isNotEmpty()) writableCalendars else availableCalendars
        if (targetList.isEmpty()) {
            Toast.makeText(this, "Aucun calendrier disponible pour créer un événement.", Toast.LENGTH_SHORT).show()
            return
        }

        val dp = resources.displayMetrics.density
        val pad = (16 * dp).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (8 * dp).toInt(), pad, 0)
        }

        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                targetList.map { it.displayName }
            )
            val preselectedIndex = targetList.indexOfFirst { it.id in selectedCalendarIds }
            if (preselectedIndex >= 0) setSelection(preselectedIndex)
        }

        val etTitle = EditText(this).apply {
            hint = "Titre de l'événement"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }

        val etStartHour = EditText(this).apply {
            hint = "Heure début (ex. 09:30)"
            setText("09:00")
            inputType = InputType.TYPE_CLASS_DATETIME
        }

        val etEndHour = EditText(this).apply {
            hint = "Heure fin (ex. 10:30)"
            setText("10:00")
            inputType = InputType.TYPE_CLASS_DATETIME
        }

        val etLocation = EditText(this).apply {
            hint = "Lieu (optionnel)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }

        val etDescription = EditText(this).apply {
            hint = "Notes / description (optionnel)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }

        container.addView(spinner)
        container.addView(etTitle)
        container.addView(etStartHour)
        container.addView(etEndHour)
        container.addView(etLocation)
        container.addView(etDescription)

        AlertDialog.Builder(this)
            .setTitle("Nouvel événement (${keyFormat.format(selectedDate.time)})")
            .setView(container)
            .setPositiveButton("Créer") { _, _ ->
                val title = etTitle.text.toString().trim()
                if (title.isEmpty()) {
                    Toast.makeText(this, "Le titre est obligatoire.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val calId = targetList[spinner.selectedItemPosition].id
                val (beginMillis, endMillis) = parseDayTimes(
                    selectedDate,
                    etStartHour.text.toString().trim(),
                    etEndHour.text.toString().trim()
                )
                val created = calendarRepository.createEvent(
                    calendarId = calId,
                    title = title,
                    location = etLocation.text.toString().trim(),
                    description = etDescription.text.toString().trim(),
                    beginMillis = beginMillis,
                    endMillis = endMillis
                )
                if (created) {
                    selectedCalendarIds.add(calId)
                    persistSelectedCalendars()
                    reloadMonthEvents()
                    renderAll()
                    Toast.makeText(this, "Événement créé.", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Impossible de créer l'événement.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun showEventDetailsDialog(event: CalendarEventItem) {
        val timeRange = if (event.allDay) {
            "Toute la journée"
        } else {
            "${timeFormat.format(event.beginMillis)} – ${timeFormat.format(event.endMillis)}"
        }

        val infoText = buildString {
            append("Horaire : $timeRange")
            if (event.location.isNotBlank()) append("\nLieu : ${event.location}")
            if (event.description.isNotBlank()) append("\nDescription : ${event.description}")
            if (!event.rrule.isNullOrBlank()) append("\nRécurrence : active")
        }

        val builder = AlertDialog.Builder(this)
            .setTitle(event.title)
            .setMessage(infoText)
            .setPositiveButton("Fermer", null)

        if (event.canModify) {
            builder.setNeutralButton("Modifier") { _, _ ->
                ensureCalendarPermissions(requireWrite = true) {
                    showEditEventDialog(event)
                }
            }
            builder.setNegativeButton("Supprimer") { _, _ ->
                ensureCalendarPermissions(requireWrite = true) {
                    confirmDeleteEvent(event)
                }
            }
        }

        builder.show()
    }

    private fun showEditEventDialog(event: CalendarEventItem) {
        val dp = resources.displayMetrics.density
        val pad = (16 * dp).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (8 * dp).toInt(), pad, 0)
        }

        val etTitle = EditText(this).apply {
            setText(event.title)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }

        val etStartHour = EditText(this).apply {
            setText(timeFormat.format(event.beginMillis))
            inputType = InputType.TYPE_CLASS_DATETIME
        }

        val etEndHour = EditText(this).apply {
            setText(timeFormat.format(event.endMillis))
            inputType = InputType.TYPE_CLASS_DATETIME
        }

        val etLocation = EditText(this).apply {
            setText(event.location)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }

        val etDescription = EditText(this).apply {
            setText(event.description)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }

        container.addView(etTitle)
        container.addView(etStartHour)
        container.addView(etEndHour)
        container.addView(etLocation)
        container.addView(etDescription)

        AlertDialog.Builder(this)
            .setTitle("Modifier l'événement")
            .setView(container)
            .setPositiveButton("Enregistrer") { _, _ ->
                val title = etTitle.text.toString().trim()
                if (title.isEmpty()) {
                    Toast.makeText(this, "Le titre est obligatoire.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val baseDay = Calendar.getInstance().apply { timeInMillis = event.beginMillis }
                val (beginMillis, endMillis) = parseDayTimes(
                    baseDay,
                    etStartHour.text.toString().trim(),
                    etEndHour.text.toString().trim()
                )
                val updated = calendarRepository.updateEvent(
                    eventId = event.eventId,
                    title = title,
                    location = etLocation.text.toString().trim(),
                    description = etDescription.text.toString().trim(),
                    beginMillis = beginMillis,
                    endMillis = endMillis,
                    allDay = event.allDay
                )
                if (updated) {
                    reloadMonthEvents()
                    renderAll()
                    Toast.makeText(this, "Événement mis à jour.", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Impossible de modifier l'événement.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun confirmDeleteEvent(event: CalendarEventItem) {
        AlertDialog.Builder(this)
            .setTitle("Confirmer la suppression")
            .setMessage("Supprimer l'événement « ${event.title} » ?")
            .setPositiveButton("Supprimer") { _, _ ->
                val deleted = calendarRepository.deleteEvent(event.eventId)
                if (deleted) {
                    reloadMonthEvents()
                    renderAll()
                    Toast.makeText(this, "Événement supprimé.", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Impossible de supprimer l'événement.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun parseDayTimes(dayCal: Calendar, startStr: String, endStr: String): Pair<Long, Long> {
        fun toMillis(hhmm: String, defaultHour: Int, defaultMin: Int): Long {
            val parts = hhmm.split(":")
            val h = parts.getOrNull(0)?.toIntOrNull()?.coerceIn(0, 23) ?: defaultHour
            val m = parts.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 59) ?: defaultMin
            return (dayCal.clone() as Calendar).apply {
                set(Calendar.HOUR_OF_DAY, h)
                set(Calendar.MINUTE, m)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        }

        val start = toMillis(startStr, 9, 0)
        var end = toMillis(endStr, 10, 0)
        if (end <= start) {
            end = start + 60L * 60L * 1000L
        }
        return start to end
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

    private fun renderAll() {
        renderCalendarGrid()
        renderDayEvents()
    }

    private fun renderCalendarGrid() {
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
        val dp = resources.displayMetrics.density
        val cellHeightPx = (44 * dp).toInt()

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
            val dayEvs = eventsForDay(cellCal)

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
                    cornerRadius = 10f * dp
                    when {
                        isSelected -> setColor(Color.parseColor("#1976D2"))
                        isToday -> {
                            setColor(Color.parseColor("#E3F2FD"))
                            setStroke((1.5f * dp).toInt(), Color.parseColor("#1976D2"))
                        }
                        else -> setColor(Color.parseColor("#FAFAFA"))
                    }
                }
                setOnClickListener {
                    saveNoteForDate(selectedDate)
                    selectedDate = cellCal.clone() as Calendar
                    loadNoteForDate(selectedDate)
                    renderAll()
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

            val indicatorsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (2 * dp).toInt()
                }
            }

            val dotSizePx = (5 * dp).toInt()
            if (hasNote) {
                val noteDot = View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(dotSizePx, dotSizePx).apply {
                        setMargins((1.5f * dp).toInt(), 0, (1.5f * dp).toInt(), 0)
                    }
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(if (isSelected) Color.WHITE else Color.parseColor("#333333"))
                    }
                }
                indicatorsRow.addView(noteDot)
            }

            val uniqueColors = dayEvs.map { it.color }.distinct().take(3)
            for (evColor in uniqueColors) {
                val evDot = View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(dotSizePx, dotSizePx).apply {
                        setMargins((1.5f * dp).toInt(), 0, (1.5f * dp).toInt(), 0)
                    }
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(if (isSelected) Color.WHITE else evColor)
                    }
                }
                indicatorsRow.addView(evDot)
            }

            cellContainer.addView(tvDay)
            cellContainer.addView(indicatorsRow)
            calendarGrid.addView(cellContainer)
        }
    }

    private fun renderDayEvents() {
        dayEventsContainer.removeAllViews()
        val evs = eventsForDay(selectedDate)
        val dp = resources.displayMetrics.density

        if (!hasCalendarPermissions()) {
            val tv = TextView(this).apply {
                text = "Autorisez l'accès à l'agenda pour voir les événements."
                textSize = 12f
                setTextColor(Color.parseColor("#666666"))
                setPadding((4 * dp).toInt(), (2 * dp).toInt(), (4 * dp).toInt(), (2 * dp).toInt())
            }
            dayEventsContainer.addView(tv)
            return
        }

        if (evs.isEmpty()) {
            val tv = TextView(this).apply {
                text = "Aucun événement ce jour."
                textSize = 12f
                setTextColor(Color.parseColor("#777777"))
                setPadding((4 * dp).toInt(), (2 * dp).toInt(), (4 * dp).toInt(), (2 * dp).toInt())
            }
            dayEventsContainer.addView(tv)
            return
        }

        for (ev in evs) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins(0, (2 * dp).toInt(), 0, (2 * dp).toInt())
                }
                setPadding((6 * dp).toInt(), (4 * dp).toInt(), (6 * dp).toInt(), (4 * dp).toInt())
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 6f * dp
                    setColor(Color.parseColor("#F7F9FC"))
                }
                setOnClickListener {
                    showEventDetailsDialog(ev)
                }
            }

            val bar = View(this).apply {
                layoutParams = LinearLayout.LayoutParams((4 * dp).toInt(), (22 * dp).toInt()).apply {
                    marginEnd = (8 * dp).toInt()
                }
                setBackgroundColor(ev.color)
            }

            val timeLabel = if (ev.allDay) "Jour" else timeFormat.format(ev.beginMillis)
            val tvItem = TextView(this).apply {
                text = "$timeLabel • ${ev.title}" + if (ev.location.isNotBlank()) " (${ev.location})" else ""
                textSize = 12f
                maxLines = 1
                setTextColor(Color.parseColor("#111111"))
            }

            row.addView(bar)
            row.addView(tvItem)
            dayEventsContainer.addView(row)
        }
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
