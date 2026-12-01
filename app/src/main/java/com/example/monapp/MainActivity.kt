package com.example.monapp

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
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
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var topHeaderBar: View
    private lateinit var calendarSection: View
    private lateinit var tvMonthTitle: TextView
    private lateinit var calendarGrid: GridLayout
    private lateinit var dayEventsContainer: LinearLayout
    private lateinit var tvSyncStatus: TextView
    private lateinit var tvSyncError: TextView
    private lateinit var tvSelectedDate: TextView
    private lateinit var btnPen: Button
    private lateinit var btnEraser: Button
    private lateinit var btnUndo: Button
    private lateinit var btnFullscreen: ImageButton
    private lateinit var handwritingView: HandwritingView

    private lateinit var calendarRepository: CalendarRepository
    private lateinit var cryptoManager: CryptoNoteManager
    private lateinit var driveSyncManager: DriveSyncManager
    private lateinit var googleSignInClient: GoogleSignInClient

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

    private var eventBook: String? = null
    private var bookTitle = ""
    private var bookDate = ""
    private var page = 1
    private var dirty = false
    private var daily = false
    private val pixelLayout get() = android.os.Build.MODEL.contains("Pixel 10 Pro Fold", true)
    private val foldWide get() = pixelLayout && resources.configuration.screenWidthDp >= 600
    private var foldRight: LinearLayout? = null
    private var foldBody: LinearLayout? = null
    private var foldPaper: LinearLayout? = null
    private var foldDay: LinearLayout? = null
    private var foldDayTitle: TextView? = null
    private var monthOnly = true
    private var notesVisible = false
    private var notesButton: Button? = null
    private var silentAuthPending = false
    private var fullHandle: View? = null
    private val noteColor = Color.rgb(72, 74, 79)
    private fun hasInk(key: String) = pages(key).any { f -> runCatching { org.json.JSONObject(f.readText()).optJSONArray("strokes")?.length() ?: 0 }.getOrDefault(0) > 0 }
    private val boox get() = listOf(android.os.Build.BRAND, android.os.Build.MANUFACTURER, android.os.Build.MODEL)
        .any { it.contains("onyx", true) || it.contains("boox", true) || it.equals("TabX", true) }
    private lateinit var calendarPane: LinearLayout
    private var pdfFiles = arrayListOf<String>()
    private val pdfPicker = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) runCatching {
            requireNotNull(contentResolver.openOutputStream(uri)).use { writeNotebookPdf(this, notesDir, pdfFiles, it) }
        }.onFailure { Toast.makeText(this, "Échec de l’export PDF : " + it.localizedMessage, Toast.LENGTH_LONG).show() }
    }
    private fun book(cal: Calendar = selectedDate) = eventBook ?: keyFormat.format(cal.time)
    private fun pageKey(cal: Calendar = selectedDate) = book(cal) + if (page == 1) "" else "_p$page"
    private fun pageNumber(file: File) = file.nameWithoutExtension.substringAfter("_p", "1").toInt()
    private fun pages(key: String) = notesDir.listFiles().orEmpty().filter {
        it.extension == "json" && it.nameWithoutExtension.substringBefore("_p") == key
    }.sortedBy { pageNumber(it) }
    private fun cases(title: String) = Regex("""500[ -]?01[ -]?[0-9]{3}[ -]?[0-9]{3}[ -]?[0-9]{3}""")
        .findAll(title).map { hit -> hit.value.filter { it.isDigit() } }.toSet()
    private fun archives() = notesDir.listFiles().orEmpty().filter { it.extension == "json" }.mapNotNull { f ->
        runCatching { org.json.JSONObject(f.readText()).optJSONObject("context")?.let { f to it } }.getOrNull()
    }.sortedWith(compareBy({ it.second.optString("date") }, { it.first.nameWithoutExtension.substringBefore("_p") }, { pageNumber(it.first) }))
    private fun eventKey(ev: CalendarEventItem): String? {
        val uri = android.content.ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, ev.eventId)
        return contentResolver.query(uri, arrayOf(CalendarContract.Events._SYNC_ID, CalendarContract.Events.UID_2445,
            CalendarContract.Events.ORIGINAL_SYNC_ID, CalendarContract.Events.ORIGINAL_INSTANCE_TIME,
            CalendarContract.Events.RDATE, CalendarContract.Events.OWNER_ACCOUNT), null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            val uid = c.getString(2) ?: c.getString(0) ?: c.getString(1) ?: return@use null
            val occurrence = if (!c.isNull(3)) c.getLong(3) else if (!ev.rrule.isNullOrEmpty() || !c.getString(4).isNullOrEmpty()) ev.beginMillis else 0L
            val raw = listOf(c.getString(5).orEmpty(), uid, occurrence.toString()).joinToString("\u0000")
            "ev-" + java.security.MessageDigest.getInstance("SHA-256").digest(raw.toByteArray()).joinToString("") { "%02x".format(it) }
        }
    }
    private fun chooseDay(cal: Calendar) {
        if (pixelLayout) monthOnly = false
        saveNoteForDate(selectedDate, recordBackup = true)
        selectedDate = cal.clone() as Calendar
        displayedMonth = (cal.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, 1) }
        reloadMonthEvents()
        openBook(null, "", keyFormat.format(cal.time))
    }
    private fun openBook(key: String?, title: String, date: String) {
        saveNoteForDate(selectedDate, recordBackup = false)
        eventBook = key
        bookTitle = title
        bookDate = date
        page = 1
        daily = true
        loadNoteForDate(selectedDate)
        renderAll()
    }
    private fun notebookMenu() {
        saveNoteForDate(selectedDate, recordBackup = false)
        val records = archives()
        val related = records.filter { (_, info) -> cases(info.optString("title")).intersect(cases(bookTitle)).isNotEmpty() }
        val day = keyFormat.format(selectedDate.time)
        val actions = linkedMapOf<String, () -> Unit>()
        actions["Notes de la journée"] = { openBook(null, "", day) }
        actions["Exporter cette page en PDF"] = { export(listOf(noteFileFor(selectedDate))) }
        actions["Exporter ce carnet en PDF"] = { export(pages(book())) }
        actions["Exporter la journée en PDF"] = { export((pages(day) + records.filter { it.second.optString("date") == day }.map { it.first }).distinct()) }
        if (related.isNotEmpty()) actions["Exporter le dossier en PDF"] = { export(related.map { it.first }) }
        val currentBook = eventBook
        if (currentBook != null) {
            val first = File(notesDir, currentBook + ".json")
            val stored = records.firstOrNull { it.first == first }?.second
            val previousKey = stored?.optString("previous").orEmpty()
            val previous = records.firstOrNull { it.first.nameWithoutExtension.substringBefore("_p") == previousKey }
            if (previous != null) actions["Ouvrir l’audience liée"] = {
                openBook(previousKey, previous.second.optString("title"), previous.second.optString("date"))
            }
            val candidates = (if (related.isEmpty()) records else related)
                .filter { it.first.nameWithoutExtension.substringBefore("_p") != currentBook }
                .distinctBy { it.first.nameWithoutExtension.substringBefore("_p") }
            if (candidates.isNotEmpty()) actions["Lier une audience précédente…"] = {
                AlertDialog.Builder(this).setTitle("Choisir le carnet à lier").setItems(candidates.map {
                    it.second.optString("date") + "  " + it.second.optString("title")
                }.toTypedArray()) { _, position ->
                    val target = candidates[position].first.nameWithoutExtension.substringBefore("_p")
                    synchronized(notesDir) {
                        val obj = if (first.exists()) org.json.JSONObject(first.readText()) else org.json.JSONObject()
                        val now = System.currentTimeMillis()
                        obj.put("context", org.json.JSONObject().put("title", bookTitle).put("date", bookDate)
                            .put("previous", target).put("ts", now))
                        obj.put("updatedAt", now)
                        writePage(first, obj.toString())
                    }
                    driveSyncManager.markDatePending(currentBook)
                    scheduleDebouncedDriveSync()
                    Toast.makeText(this, "Audience liée.", Toast.LENGTH_SHORT).show()
                }.show()
            }
        }
        val history = if (related.isEmpty()) records else related
        if (history.isNotEmpty()) actions[if (related.isEmpty()) "Carnets enregistrés" else "Historique du dossier"] = {
            val books = history.distinctBy { it.first.nameWithoutExtension.substringBefore("_p") }
            AlertDialog.Builder(this).setTitle("Audiences").setItems(books.map {
                it.second.optString("date") + "  " + it.second.optString("title")
            }.toTypedArray()) { _, index ->
                val (file, info) = books[index]
                openBook(file.nameWithoutExtension.substringBefore("_p"), info.optString("title"), info.optString("date"))
            }.show()
        }
        AlertDialog.Builder(this).setTitle("Notes").setItems(actions.keys.toTypedArray()) { _, index -> actions.values.elementAt(index)() }.show()
    }
    private fun export(files: List<File>) {
        if (files.isEmpty()) { Toast.makeText(this, "Aucune page à exporter.", Toast.LENGTH_SHORT).show(); return }
        pdfFiles = ArrayList(files.map { it.name })
        pdfPicker.launch("Agenda-" + keyFormat.format(selectedDate.time) + ".pdf")
    }
    private fun setupNotebookLayout() {
        val root = findViewById<LinearLayout>(R.id.rootLayout)
        val toolbar = findViewById<View>(R.id.toolbarSection)
        val canvas = findViewById<View>(R.id.canvasContainer)
        val wide = boox && resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        root.removeAllViews()
        root.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        calendarPane = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val paper = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(calendarPane, if (wide) LinearLayout.LayoutParams(0, -1, 0.37f) else LinearLayout.LayoutParams(-1, 0, 0.49f))
        root.addView(paper, if (wide) LinearLayout.LayoutParams(0, -1, 0.63f) else LinearLayout.LayoutParams(-1, 0, 0.51f))
        tvMonthTitle.minWidth = (118 * resources.displayMetrics.density).toInt()
        tvMonthTitle.layoutParams = LinearLayout.LayoutParams(-2, -2, 1f)
        val headerScroll = android.widget.HorizontalScrollView(this).apply { isFillViewport = true; isHorizontalScrollBarEnabled = false }
        if (pixelLayout) {
            notesButton = Button(this).apply {
                text = "Notes"
                minWidth = 0
                textSize = 11f
                setOnClickListener {
                    saveNoteForDate(selectedDate, recordBackup = true)
                    monthOnly = false
                    notesVisible = !notesVisible
                    if (!notesVisible && isFullscreen) toggleFullscreen()
                    renderAll()
                }
            }
            val header = topHeaderBar as LinearLayout
            fun shortcut(label: String, desc: String, action: () -> Unit) {
                header.addView(Button(this).apply { text = label; contentDescription = desc; minWidth = 0; minimumWidth = 0; setPadding(8,0,8,0); setOnClickListener { action() } }, LinearLayout.LayoutParams(-2,-2))
            }
            shortcut("▣", "Aujourd’hui") { chooseDay(Calendar.getInstance().apply { normalizeDay() }) }
            shortcut("⌕", "Rechercher") { searchPixelEvents() }
            header.addView(notesButton, LinearLayout.LayoutParams(-2, -2))
            val dp = resources.displayMetrics.density
            val size = (36 * dp).toInt()
            fun compact(button: Button, symbol: String, desc: String) {
                button.text = symbol
                button.contentDescription = desc
                button.minWidth = 0; button.minimumWidth = 0
                button.minHeight = 0; button.minimumHeight = 0
                button.setPadding(0,0,0,0)
                button.textSize = 20f
                button.setTextColor(Color.WHITE)
                button.backgroundTintList = null
                val ripple = android.util.TypedValue()
                theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)
                if (ripple.resourceId != 0) button.setBackgroundResource(ripple.resourceId) else button.setBackgroundColor(Color.TRANSPARENT)
                button.layoutParams = LinearLayout.LayoutParams(size,size)
            }
            compact(header.findViewById<Button>(R.id.btnSelectCalendars), "☰", "Calendriers")
            compact(header.findViewById<Button>(R.id.btnAddEvent), "+", "Ajouter un événement")
            compact(header.findViewById<Button>(R.id.btnSyncDrive), "↻", "Synchroniser Drive")
            for (i in 0 until header.childCount) {
                val child = header.getChildAt(i)
                if (child is Button && child.id == View.NO_ID) compact(child, child.text.toString(), child.contentDescription?.toString() ?: "Notes")
                if (child is ImageButton) child.layoutParams = LinearLayout.LayoutParams(size,size)
            }
            notesButton?.let { compact(it, "✎", "Notes") }
            tvMonthTitle.minWidth = (100 * dp).toInt()
            header.setPadding(0,0,0,0)
        }
        headerScroll.addView(topHeaderBar)
        calendarPane.addView(headerScroll, -1, -2)
        val scroll = android.widget.ScrollView(this)
        scroll.addView(calendarSection)
        calendarPane.addView(scroll, -1, -1)
        if (pixelLayout) {
            fullHandle = TextView(this).apply {
                text = "━━━━"; gravity = Gravity.CENTER; setTextColor(Color.GRAY)
                contentDescription = "Réduire les notes"; visibility = View.GONE
                setOnClickListener { if (isFullscreen) toggleFullscreen() }
                var down = 0f
                setOnTouchListener { view, e ->
                    when (e.actionMasked) {
                        android.view.MotionEvent.ACTION_DOWN -> { down = e.rawY; true }
                        android.view.MotionEvent.ACTION_UP -> { if (e.rawY - down > 24 * resources.displayMetrics.density) { if (isFullscreen) toggleFullscreen() } else view.performClick(); true }
                        else -> true
                    }
                }
            }
            paper.addView(fullHandle, LinearLayout.LayoutParams(-1, (28 * resources.displayMetrics.density).toInt()))
        }
        paper.addView(toolbar)
        paper.addView(canvas)
        findViewById<View>(R.id.btnPrevMonth).visibility = View.GONE
        findViewById<View>(R.id.btnNextMonth).visibility = View.GONE
        val bg = if (boox) Color.WHITE else Color.rgb(30,31,33)
        val fg = if (boox) Color.BLACK else Color.WHITE
        fun colors(v: View) {
            if (v is TextView && v !is Button) v.setTextColor(fg)
            if (v is ImageButton) v.setColorFilter(fg)
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) colors(v.getChildAt(i))
        }
        listOf(root, topHeaderBar, calendarSection, toolbar, calendarPane).forEach { it.setBackgroundColor(bg) }
        colors(root)
        if (boox) {
            findViewById<Button>(R.id.btnSelectCalendars).text="Lier l’agenda"
            handwritingView.booxPaper=true
            handwritingView.ruleSpacing=getPreferences(0).getFloat("ruling",22f)
            buildBooxAgenda(scroll)
        } else if (foldWide) {
            val body = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val day = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(8,8,8,8) }
            val dayTitle = TextView(this).apply { setTextColor(Color.WHITE); textSize = 15f; setTypeface(null, Typeface.BOLD); setPadding(4,8,4,8) }
            val dayScroll = findViewById<View>(R.id.dayEventsScroll)
            (dayScroll.parent as android.view.ViewGroup).removeView(dayScroll)
            day.addView(dayTitle, LinearLayout.LayoutParams(-1,-2))
            day.addView(dayScroll, LinearLayout.LayoutParams(-1,0,1f))
            calendarPane.removeView(headerScroll)
            root.removeAllViews()
            root.orientation = LinearLayout.VERTICAL
            root.addView(headerScroll, LinearLayout.LayoutParams(-1,-2))
            root.addView(body, LinearLayout.LayoutParams(-1,0,1f))
            body.addView(calendarPane, LinearLayout.LayoutParams(0,-1,1f))
            body.addView(right, LinearLayout.LayoutParams(0,-1,1f))
            foldRight = right; foldBody = body; foldPaper = paper; foldDay = day; foldDayTitle = dayTitle
            val toolScroll = android.widget.HorizontalScrollView(this).apply { isFillViewport = true; isHorizontalScrollBarEnabled = false }
            paper.removeView(toolbar)
            toolScroll.addView(toolbar)
            paper.addView(toolScroll, 1, LinearLayout.LayoutParams(-1,-2))
            applyFoldLayout()
        } else if (!wide) {
            val handle = View(this).apply { setBackgroundColor(if (boox) Color.GRAY else Color.DKGRAY); contentDescription = "Ajuster la hauteur de l’agenda" }
            root.addView(handle, 1, LinearLayout.LayoutParams(-1, (10 * resources.displayMetrics.density).toInt()))
            handle.setOnTouchListener { _, e ->
                if (e.action == android.view.MotionEvent.ACTION_MOVE) {
                    val location = IntArray(2)
                    root.getLocationOnScreen(location)
                    val fraction = ((e.rawY - location[1]) / root.height).coerceIn(0.18f, 0.8f)
                    calendarPane.layoutParams = LinearLayout.LayoutParams(-1, 0, fraction)
                    paper.layoutParams = LinearLayout.LayoutParams(-1, 0, 1f - fraction)
                }
                true
            }
        }
    }
    private fun applyFoldLayout() {
        val right = foldRight ?: return
        val paper = foldPaper ?: return
        val day = foldDay ?: return
        val section = calendarSection as LinearLayout
        fun detach(view: View) { (view.parent as? android.view.ViewGroup)?.removeView(view) }
        val expanded = isFullscreen && !agendaFullscreen
        val showNotes = (notesVisible || expanded) && !agendaFullscreen
        if ((day.parent == section) != expanded || paper.parent != right) {
            detach(day); detach(paper)
            if (expanded) section.addView(day, LinearLayout.LayoutParams(-1, (240 * resources.displayMetrics.density).toInt()))
            else right.addView(day, LinearLayout.LayoutParams(-1,0,1f))
            right.addView(paper, LinearLayout.LayoutParams(-1,0,1f))
        }
        right.visibility = if (monthOnly) View.GONE else View.VISIBLE
        day.visibility = if (monthOnly) View.GONE else View.VISIBLE
        paper.visibility = if (showNotes && !monthOnly) View.VISIBLE else View.GONE
        fullHandle?.visibility = if (expanded) View.VISIBLE else View.GONE
        foldDayTitle?.text = selectedDateFormat.format(selectedDate.time)
        calendarPane.visibility = View.VISIBLE
        calendarSection.visibility = View.VISIBLE
        topHeaderBar.visibility = View.VISIBLE
    }

    private var startX = 0f
    private var startY = 0f
    private var onMonthGrid = false
    private var onCalendar = false
    override fun dispatchTouchEvent(e: android.view.MotionEvent): Boolean {
        if (::calendarPane.isInitialized && e.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
            val rect = android.graphics.Rect()
            onCalendar = (calendarPane.getGlobalVisibleRect(rect) && rect.contains(e.rawX.toInt(), e.rawY.toInt())) || (foldDay?.let { it.getGlobalVisibleRect(rect) && rect.contains(e.rawX.toInt(), e.rawY.toInt()) } == true)
            onMonthGrid = calendarGrid.getGlobalVisibleRect(rect) && rect.contains(e.rawX.toInt(), e.rawY.toInt())
            startX = e.rawX
            startY = e.rawY
        }
        if (onCalendar && e.actionMasked == android.view.MotionEvent.ACTION_UP) {
            val dx = e.rawX - startX
            val dy = e.rawY - startY
            if (pixelLayout && !monthOnly && !agendaFullscreen && kotlin.math.abs(dy) > 70 * resources.displayMetrics.density && kotlin.math.abs(dy) > 1.5f * kotlin.math.abs(dx)) {
                val cancel = android.view.MotionEvent.obtain(e)
                cancel.action = android.view.MotionEvent.ACTION_CANCEL
                super.dispatchTouchEvent(cancel); cancel.recycle()
                saveNoteForDate(selectedDate, recordBackup = true)
                if (dy < 0) { if (notesVisible && !isFullscreen) toggleFullscreen() else notesVisible = true }
                else if (isFullscreen) toggleFullscreen() else notesVisible = false
                renderAll()
                return true
            }
            if (kotlin.math.abs(dx) > 42 * resources.displayMetrics.density && kotlin.math.abs(dx) > 1.5f * kotlin.math.abs(e.rawY - startY)) {
                val cancel = android.view.MotionEvent.obtain(e)
                cancel.action = android.view.MotionEvent.ACTION_CANCEL
                super.dispatchTouchEvent(cancel)
                cancel.recycle()
                val step = if (dx < 0) 1 else -1
                if ((!pixelLayout && !boox && daily) || !onMonthGrid) chooseDay((selectedDate.clone() as Calendar).apply { add(Calendar.DATE, step) })
                else { displayedMonth.add(Calendar.MONTH, step); reloadMonthEvents(); renderAll() }
                return true
            }
        }
        return super.dispatchTouchEvent(e)
    }
    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        state.putLong("selected", selectedDate.timeInMillis)
        state.putLong("month", displayedMonth.timeInMillis)
        state.putString("book", eventBook)
        state.putString("title", bookTitle)
        state.putString("bookDate", bookDate)
        state.putBoolean("daily", daily)
        state.putBoolean("monthOnly", monthOnly)
        state.putBoolean("notesVisible", notesVisible)
        state.putBoolean("agendaExpanded",agendaFullscreen)
        state.putBoolean("notesExpanded", isFullscreen)
        state.putInt("page", page)
        state.putStringArrayList("pdf", pdfFiles)
    }
    private var isFullscreen = false
    private var agendaFullscreen = false
    private var isSyncingNow = false
    private lateinit var notesDir: File

    private val mainHandler = Handler(Looper.getMainLooper())
    private val bgExecutor = Executors.newSingleThreadExecutor()
    private var pendingActionAfterPermission: (() -> Unit)? = null
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallbackRegistered = false

    private val calendarObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            super.onChange(selfChange)
            mainHandler.removeCallbacks(refreshCalendarRunnable)
            mainHandler.postDelayed(refreshCalendarRunnable, 350L)
        }
    }

    private val refreshCalendarRunnable = Runnable {
        if (hasCalendarPermissions()) {
            reloadCalendarsAndEvents(keepExistingSelection = true)
            renderAll()
        }
    }

    private val debouncedNoteSyncRunnable = Runnable {
        triggerDriveSync(interactiveAuth = false, showToast = false)
    }

    private val finishInk = object : Runnable {
        override fun run() {
            if (!dirty) return
            if (handwritingView.isDrawing) {
                mainHandler.postDelayed(this, 700L)
                return
            }
            saveNoteForDate(selectedDate, recordBackup = false)
            if (!isFullscreen) renderCalendarGrid()
        }
    }

    private val periodicSyncRunnable = object : Runnable {
        override fun run() {
            if (!isFinishing && !isDestroyed && !isSyncingNow) {
                val account = GoogleSignIn.getLastSignedInAccount(this@MainActivity)
                if (account != null && cryptoManager.hasPassphraseConfigured() && driveSyncManager.isNetworkAvailable()) {
                    triggerDriveSync(interactiveAuth = false, showToast = false)
                }
            }
            mainHandler.postDelayed(this, 12_000L)
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            mainHandler.post {
                if (!isFinishing && !isDestroyed) {
                    updateSyncStatusUi()
                    triggerDriveSync(interactiveAuth = false, showToast = false)
                }
            }
        }

        override fun onLost(network: Network) {
            mainHandler.post {
                if (!isFinishing && !isDestroyed) {
                    updateSyncStatusUi()
                }
            }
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

    private val voice = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val spoken=result.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if(result.resultCode==RESULT_OK && !spoken.isNullOrBlank()){
            val text=listOf(handwritingView.latestTypedText(),spoken).filter { it.isNotBlank() }.joinToString(" ")
            if(!handwritingView.replaceTypedText(text)) Toast.makeText(this,"Cette page est pleine.",Toast.LENGTH_SHORT).show()
        }
    }
    private fun penSettings(){
        val box=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(24,12,24,12) }
        fun slider(label:String,maximum:Int,initial:Int):android.widget.SeekBar {
            box.addView(TextView(this).apply { text=label })
            return android.widget.SeekBar(this).apply {max=maximum;progress=initial;box.addView(this)}
        }
        val width=slider("Épaisseur",14,handwritingView.penWidth.toInt()-1)
        val pressure=slider("Sensibilité",20,(handwritingView.sensitivity*10).toInt())
        val ruling=slider("Espacement des lignes",24,handwritingView.ruleSpacing.toInt()-16)
        AlertDialog.Builder(this).setTitle("Stylo et papier").setView(box).setPositiveButton("Appliquer"){_,_->
            handwritingView.penWidth=1f+width.progress; handwritingView.sensitivity=pressure.progress/10f
            handwritingView.ruleSpacing=16f+ruling.progress
            getPreferences(0).edit().putFloat("nibWidth$selectedNib",handwritingView.penWidth).putFloat("sensitivity$selectedNib",handwritingView.sensitivity).putFloat("ruling",handwritingView.ruleSpacing).apply()
            handwritingView.invalidate();updateToolButtons()
        }.setNegativeButton("Annuler",null).show()
    }

    private var selectedNib=0
    private val nibLabels=mutableListOf<TextView>()
    private val markers=mutableListOf<TextView>()
    private lateinit var noteExpand:ImageButton
    private lateinit var pageCount:TextView
    private lateinit var booxBody:LinearLayout
    private lateinit var monthScroll:View
    private lateinit var dayPane:LinearLayout
    private lateinit var dayCaption:TextView
    private fun dp(value:Int)=(value*resources.displayMetrics.density+.5f).toInt()
    private fun glyph(icon:Int, label:String, click:()->Unit)=ImageButton(this).apply {
        setImageResource(icon);contentDescription=label;setBackgroundColor(Color.TRANSPARENT)
        setPadding(dp(9),dp(9),dp(9),dp(9));setOnClickListener { click() }
    }
    private fun selectNib(index:Int, edit:Boolean){
        val same=selectedNib==index && handwritingView.currentTool==HandwritingView.Tool.PEN
        selectedNib=index
        val prefs=getPreferences(0)
        prefs.edit().putInt("selectedNib",index).apply()
        handwritingView.currentTool=HandwritingView.Tool.PEN
        handwritingView.penWidth=prefs.getFloat("nibWidth$index",if(index==0) prefs.getFloat("penWidth",5f) else 9f)
        handwritingView.sensitivity=prefs.getFloat("sensitivity$index",prefs.getFloat("pressure",1f))
        updateToolButtons()
        if(edit && same) penSettings()
    }
    private fun agendaOptions(anchor:View){
        val options=linkedMapOf<String,()->Unit>(
            "Aujourd’hui" to {chooseDay(Calendar.getInstance().apply {normalizeDay()})},
            "Ajouter un événement" to {findViewById<View>(R.id.btnAddEvent).performClick();Unit},
            "Lier l’agenda" to {findViewById<View>(R.id.btnSelectCalendars).performClick();Unit},
            "Synchroniser" to {triggerDriveSync(true,true)},
            "Compte et chiffrement" to {showSyncAndSecurityDialog()}
        )
        android.widget.PopupMenu(this,anchor).apply {
            options.keys.forEach {menu.add(it)}
            menu.add("Drive · "+driveSyncManager.getLastSyncFormatted()).isEnabled=false
            setOnMenuItemClickListener {options[it.title.toString()]?.invoke();true}
        }.show()
    }
    private fun buildBooxAgenda(scroll:View){
        val head=topHeaderBar as LinearLayout
        for(i in 0 until head.childCount)head.getChildAt(i).visibility=View.GONE
        tvMonthTitle.visibility=View.VISIBLE
        head.layoutParams=android.widget.FrameLayout.LayoutParams(-1,-2)
        val expand=findViewById<ImageButton>(R.id.btnAgendaFullscreen)
        head.removeView(expand);head.addView(expand,LinearLayout.LayoutParams(dp(44),dp(44)))
        expand.visibility=View.VISIBLE;expand.setImageResource(R.drawable.boox_expand)
        val menu=glyph(R.drawable.boox_more,"Options de l’agenda"){}
        menu.setOnClickListener {agendaOptions(menu)};head.addView(menu,dp(44),dp(44))
        val events=findViewById<View>(R.id.dayEventsScroll)
        (events.parent as android.view.ViewGroup).removeView(events)
        dayPane=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL}
        dayCaption=TextView(this).apply {setTextColor(Color.BLACK);setPadding(dp(6),dp(4),0,dp(4));setTypeface(null,Typeface.BOLD)}
        dayPane.addView(dayCaption);dayPane.addView(events,LinearLayout.LayoutParams(-1,0,1f))
        monthScroll=scroll;calendarPane.removeView(scroll);booxBody=LinearLayout(this)
        booxBody.addView(scroll);booxBody.addView(dayPane)
        calendarPane.addView(booxBody,LinearLayout.LayoutParams(-1,0,1f))
        tvSyncStatus.visibility=View.GONE
    }
    private fun applyBooxLayout(){
        val landscape=resources.configuration.orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val stacked=landscape && !agendaFullscreen
        booxBody.orientation=if(stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        monthScroll.layoutParams=if(stacked) LinearLayout.LayoutParams(-1,0,2f) else LinearLayout.LayoutParams(0,-1,2f)
        dayPane.layoutParams=if(stacked) LinearLayout.LayoutParams(-1,0,1f) else LinearLayout.LayoutParams(0,-1,1f)
        val paper=findViewById<View>(R.id.canvasContainer).parent as View
        calendarPane.visibility=if(isFullscreen) View.GONE else View.VISIBLE
        paper.visibility=if(agendaFullscreen) View.GONE else View.VISIBLE
        val icon=findViewById<ImageButton>(R.id.btnAgendaFullscreen)
        icon.setImageResource(if(agendaFullscreen) R.drawable.boox_reduce else R.drawable.boox_expand)
        icon.contentDescription=if(agendaFullscreen) "Réduire l’agenda" else "Agrandir l’agenda"
        if(::noteExpand.isInitialized){
            noteExpand.setImageResource(if(isFullscreen) R.drawable.boox_reduce else R.drawable.boox_expand)
            noteExpand.contentDescription=if(isFullscreen) "Réduire la feuille" else "Agrandir la feuille"
        }
        dayCaption.text=selectedDateFormat.format(selectedDate.time)
    }
    private fun booxNotesMenu(anchor:View){
        android.widget.PopupMenu(this,anchor).apply {
            listOf("Nouvelle page","Carnet et export PDF","Texte","Dictée","Doigt / page","Réglages du stylet").forEach {menu.add(it)}
            setOnMenuItemClickListener {
                when(it.title){
                    "Nouvelle page"->{saveNoteForDate(selectedDate,true);page=(pages(book()).maxOfOrNull { f->pageNumber(f) }?:0)+1;loadNoteForDate(selectedDate);renderCalendarGrid()}
                    "Carnet et export PDF"->notebookMenu()
                    "Texte"->findViewById<View>(R.id.btnTypedText).performClick()
                    "Dictée"->try{voice.launch(Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE,"fr-CA")
                    })}catch(_:android.content.ActivityNotFoundException){Toast.makeText(this@MainActivity,"Dictée indisponible",Toast.LENGTH_SHORT).show()}
                    "Doigt / page"->{handwritingView.allowFingerInk=!handwritingView.allowFingerInk;Toast.makeText(this@MainActivity,if(handwritingView.allowFingerInk) "Écriture au doigt" else "Balayage des pages",Toast.LENGTH_SHORT).show()}
                    else->penSettings()
                };true
            }
        }.show()
    }
    private fun buildBooxPens(){
        val row=findViewById<LinearLayout>(R.id.toolbarSection)
        for(i in 0 until row.childCount)row.getChildAt(i).visibility=View.GONE
        row.elevation=0f;row.setPadding(dp(4),0,dp(4),0)
        tvSelectedDate.visibility=View.VISIBLE;tvSelectedDate.isSingleLine=true
        tvSelectedDate.ellipsize=android.text.TextUtils.TruncateAt.END
        tvSelectedDate.layoutParams=LinearLayout.LayoutParams(0,-2,1f)
        tvSelectedDate.setOnClickListener {booxNotesMenu(it)}
        val icons=listOf(R.drawable.boox_nib,R.drawable.boox_broad,R.drawable.boox_erase,R.drawable.boox_lasso)
        val names=listOf("Plume fine","Plume épaisse","Gomme","Gomme lasso")
        val prefs=getPreferences(0)
        for(index in icons.indices){
            val col=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER;contentDescription=names[index];isFocusable=true}
            if(index<2){
                val width=TextView(this).apply {textSize=10f;setTextColor(Color.BLACK);includeFontPadding=false}
                nibLabels.add(width);col.addView(width)
            }
            val symbol=android.widget.ImageView(this).apply {setImageResource(icons[index])};col.addView(symbol,dp(21),dp(21))
            val mark=TextView(this).apply {text="▲";textSize=7f;includeFontPadding=false;setTextColor(Color.BLACK)}
            markers.add(mark);col.addView(mark)
            row.addView(col,dp(44),dp(48))
            col.setOnClickListener {
                if(index<2)selectNib(index,true)
                else {handwritingView.currentTool=if(index==2) HandwritingView.Tool.ERASER else HandwritingView.Tool.LASSO;updateToolButtons()}
            }
        }
        row.addView(View(this).apply {setBackgroundColor(Color.LTGRAY)},dp(1),dp(22))
        row.addView(glyph(R.drawable.boox_undo,"Annuler"){handwritingView.undo()},dp(44),dp(48))
        row.addView(glyph(R.drawable.boox_redo,"Rétablir"){handwritingView.redo()},dp(44),dp(48))
        pageCount=TextView(this).apply {gravity=Gravity.CENTER;setTextColor(Color.DKGRAY);setOnClickListener {booxNotesMenu(it)}}
        row.addView(pageCount,-2,dp(48))
        noteExpand=glyph(R.drawable.boox_expand,"Agrandir la feuille"){toggleFullscreen()};row.addView(noteExpand,dp(44),dp(48))
        selectNib(prefs.getInt("selectedNib",0).coerceIn(0,1),false)
    }

    private var consentOpen=false
    private val consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()){ result->
        consentOpen=false
        val account=GoogleSignIn.getLastSignedInAccount(this)
        if(result.resultCode==RESULT_OK && account!=null)onGoogleAccountReady(account,false)
        else {driveSyncManager.recordError("Autorisation Drive à confirmer.");updateSyncStatusUi()}
    }
    private fun recoverConsent(e:com.google.android.gms.auth.UserRecoverableAuthException,interactive:Boolean){
        val intent=e.intent
        driveSyncManager.recordError("Autorisation Drive requise. Touche Synchroniser pour continuer.")
        updateSyncStatusUi()
        if(interactive && !consentOpen && intent!=null){consentOpen=true;consent.launch(intent)}
    }

    private val signInLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val task = GoogleSignIn.getSignedInAccountFromIntent(result.data)
        try {
            val account = task.getResult(ApiException::class.java)
            if (account != null) {
                onGoogleAccountReady(account)
            } else {
                driveSyncManager.recordError("Connexion Google annulée ou incomplète.")
                updateSyncStatusUi()
            }
        } catch (e: ApiException) {
            driveSyncManager.recordError("Échec connexion Google (code ${e.statusCode}). Vérifiez la config OAuth SHA-1.")
            updateSyncStatusUi()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        notesDir = File(filesDir, "leo_agenda_notes").apply {
            if (!exists()) mkdirs()
        }
        calendarRepository = CalendarRepository(this)
        cryptoManager = CryptoNoteManager(this)
        driveSyncManager = DriveSyncManager(this, notesDir, cryptoManager)

        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestScopes(Scope(DRIVE_FILE_SCOPE))
            .build()
        googleSignInClient = GoogleSignIn.getClient(this, gso)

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
        tvSyncStatus = findViewById(R.id.tvSyncStatus)
        tvSyncError = findViewById(R.id.tvSyncError)
        tvSelectedDate = findViewById(R.id.tvSelectedDate)
        btnPen = findViewById(R.id.btnPen)
        btnEraser = findViewById(R.id.btnEraser)
        btnUndo = findViewById(R.id.btnUndo)
        btnFullscreen = findViewById(R.id.btnFullscreen)
        handwritingView = findViewById(R.id.handwritingView)

        setupNotebookLayout()
        savedInstanceState?.let {
            selectedDate.timeInMillis = it.getLong("selected", selectedDate.timeInMillis)
            displayedMonth.timeInMillis = it.getLong("month", displayedMonth.timeInMillis)
            eventBook = it.getString("book")
            bookTitle = it.getString("title").orEmpty()
            bookDate = it.getString("bookDate").orEmpty()
            daily = it.getBoolean("daily")
            if (pixelLayout) { monthOnly = it.getBoolean("monthOnly", true); notesVisible = it.getBoolean("notesVisible"); isFullscreen = it.getBoolean("notesExpanded") }
            if(boox){isFullscreen=it.getBoolean("notesExpanded");agendaFullscreen=it.getBoolean("agendaExpanded") && !isFullscreen}
            page = it.getInt("page", 1)
            pdfFiles = it.getStringArrayList("pdf") ?: arrayListOf()
        }
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    agendaFullscreen -> { agendaFullscreen = false; renderAll() }
                    isFullscreen -> toggleFullscreen()
                    eventBook != null -> openBook(null, "", keyFormat.format(selectedDate.time))
                    daily && !boox -> { daily = false; renderAll() }
                    else -> { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
                }
            }
        })
        handwritingView.onPageSwipe = { direction ->
            saveNoteForDate(selectedDate, recordBackup = false)
            val last = pages(book()).maxOfOrNull { pageNumber(it) } ?: 0
            page = (page + direction).coerceIn(1, last + 1)
            loadNoteForDate(selectedDate)
            renderCalendarGrid()
        }
        tvSelectedDate.setOnClickListener { notebookMenu() }
        tvMonthTitle.setOnClickListener { daily = !daily; renderAll() }
        findViewById<ImageButton>(R.id.btnAgendaFullscreen).setOnClickListener {
            if (pixelLayout) {
                saveNoteForDate(selectedDate, recordBackup = true)
                monthOnly = true; notesVisible = false; isFullscreen = false; agendaFullscreen = false
            } else agendaFullscreen = !agendaFullscreen
            renderAll()
        }
        handwritingView.allowFingerInk = !boox
        findViewById<Button>(R.id.btnFinger).setOnClickListener { anchor ->
            android.widget.PopupMenu(this, anchor).apply {
                menu.add(0, 1, 0, "Doigt")
                menu.add(0, 2, 1, "Page")
                menu.setGroupCheckable(0, true, true)
                menu.findItem(if (handwritingView.allowFingerInk) 1 else 2).isChecked = true
                setOnMenuItemClickListener { item ->
                    handwritingView.allowFingerInk = item.itemId == 1
                    updateToolButtons()
                    true
                }
                show()
            }
        }
        findViewById<Button>(R.id.btnTypedText).setOnClickListener {
            val editor = EditText(this).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                minLines = 4
                gravity = Gravity.TOP
                setText(handwritingView.latestTypedText())
                setSelection(text.length)
            }
            val dialog = AlertDialog.Builder(this).setTitle("Texte de la page").setView(editor)
                .setNegativeButton("Annuler", null).setPositiveButton("Enregistrer", null).create()
            dialog.setOnShowListener {
                editor.requestFocus()
                dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    if (handwritingView.replaceTypedText(editor.text.toString())) dialog.dismiss()
                    else editor.error = "Le texte ne tient pas sur cette page. Utilisez une nouvelle page."
                }
            }
            dialog.show()
        }
        btnPen.setOnLongClickListener {
            handwritingView.allowFingerInk = !handwritingView.allowFingerInk
            findViewById<Button>(R.id.btnFinger).text = if (handwritingView.allowFingerInk) "✓ Doigt" else "✓ Page"
            updateToolButtons()
            Toast.makeText(this, if (handwritingView.allowFingerInk) "Écriture au doigt" else "Glissement pour tourner la page", Toast.LENGTH_SHORT).show()
            true
        }
        handwritingView.onContentChanged = {
            dirty = true
            if (boox) {
                mainHandler.removeCallbacks(finishInk)
                mainHandler.postDelayed(finishInk, 700L)
            } else {
                saveNoteForDate(selectedDate, recordBackup = false)
                renderCalendarGrid()
            }
            scheduleDebouncedDriveSync()
        }

        findViewById<ImageButton>(R.id.btnPrevMonth).setOnClickListener {
            saveNoteForDate(selectedDate, recordBackup = true)
            displayedMonth.add(Calendar.MONTH, -1)
            reloadMonthEvents()
            renderAll()
        }

        findViewById<ImageButton>(R.id.btnNextMonth).setOnClickListener {
            saveNoteForDate(selectedDate, recordBackup = true)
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

        findViewById<Button>(R.id.btnSyncDrive).setOnClickListener {
            triggerDriveSync(interactiveAuth = true, showToast = true)
        }

        findViewById<ImageButton>(R.id.btnSyncSettings).setOnClickListener {
            showSyncAndSecurityDialog()
        }

        btnEraser.visibility = View.GONE
        btnPen.setOnClickListener { anchor ->
            android.widget.PopupMenu(this, anchor).apply {
                menu.add(0, 1, 0, "Crayon")
                menu.add(0, 2, 1, "Gomme")
                menu.setGroupCheckable(0, true, true)
                menu.findItem(if (handwritingView.currentTool == HandwritingView.Tool.PEN) 1 else 2).isChecked = true
                setOnMenuItemClickListener { item ->
                    handwritingView.currentTool = if (item.itemId == 1) HandwritingView.Tool.PEN else HandwritingView.Tool.ERASER
                    updateToolButtons()
                    true
                }
                show()
            }
        }

        if(boox) buildBooxPens()
        btnUndo.setOnClickListener {
            if (handwritingView.undo()) {
                saveNoteForDate(selectedDate, recordBackup = true)
                driveSyncManager.markDatePending(pageKey())
                renderCalendarGrid()
                scheduleDebouncedDriveSync()
            }
        }

        btnFullscreen.setOnClickListener {
            toggleFullscreen()
        }

        updateToolButtons()
        loadNoteForDate(selectedDate)
        updateSyncStatusUi()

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

        // Synchronisation automatique à l'ouverture si déjà connecté et configuré
        val existingAccount = GoogleSignIn.getLastSignedInAccount(this)
        if (existingAccount != null && cryptoManager.hasPassphraseConfigured()) {
            triggerDriveSync(interactiveAuth = false, showToast = false)
        }
    }

    override fun onResume() {
        super.onResume()
        registerNetworkWatcher()
        if (hasCalendarPermissions()) {
            contentResolver.registerContentObserver(
                CalendarContract.Events.CONTENT_URI,
                true,
                calendarObserver
            )
            reloadCalendarsAndEvents(keepExistingSelection = true)
            renderAll()
        }
        updateSyncStatusUi()
        mainHandler.removeCallbacks(periodicSyncRunnable)
        mainHandler.postDelayed(periodicSyncRunnable, 12_000L)
    }

    override fun onPause() {
        super.onPause()
        mainHandler.removeCallbacks(finishInk)
        mainHandler.removeCallbacks(periodicSyncRunnable)
        mainHandler.removeCallbacks(debouncedNoteSyncRunnable)
        saveNoteForDate(selectedDate, recordBackup = true)
        try {
            contentResolver.unregisterContentObserver(calendarObserver)
        } catch (_: Exception) {
        }
        unregisterNetworkWatcher()
    }

    override fun onDestroy() {
        super.onDestroy()
        bgExecutor.shutdownNow()
    }

    private fun registerNetworkWatcher() {
        if (networkCallbackRegistered) return
        val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        connectivityManager = cm
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        try {
            cm.registerNetworkCallback(req, networkCallback)
            networkCallbackRegistered = true
        } catch (_: Exception) {
        }
    }

    private fun unregisterNetworkWatcher() {
        if (!networkCallbackRegistered) return
        try {
            connectivityManager?.unregisterNetworkCallback(networkCallback)
        } catch (_: Exception) {
        }
        networkCallbackRegistered = false
    }

    private fun scheduleDebouncedDriveSync() {
        mainHandler.removeCallbacks(debouncedNoteSyncRunnable)
        mainHandler.postDelayed(debouncedNoteSyncRunnable, 2_500L)
    }

    private fun onGoogleAccountReady(account: GoogleSignInAccount, interactive:Boolean=true) {
        val acct = account.account ?: return
        bgExecutor.execute {
            try {
                val token = GoogleAuthUtil.getToken(this, acct, "oauth2:$DRIVE_FILE_SCOPE")
                val meta = driveSyncManager.fetchVaultMeta(token)

                runOnUiThread {
                    if (meta.saltB64 != null && meta.verifierBlob != null) {
                        cryptoManager.setSaltBase64IfMissing(meta.saltB64)
                        cryptoManager.setVerifierBlobIfMissing(meta.verifierBlob)
                    }

                    if (!cryptoManager.hasPassphraseConfigured() ||
                        (meta.verifierBlob != null && runCatching { cryptoManager.decryptNotePayload(meta.verifierBlob) }.getOrNull() != "AGENDA_BAB_V03_OK")) {
                        showPassphraseDialog(
                            remoteSalt = meta.saltB64,
                            remoteVerifier = meta.verifierBlob,
                            onSuccess = {
                                triggerDriveSync(interactiveAuth = false, showToast = true)
                            }
                        )
                    } else {
                        triggerDriveSync(interactiveAuth = false, showToast = true)
                    }
                }
            } catch (e: com.google.android.gms.auth.UserRecoverableAuthException) {
                runOnUiThread { recoverConsent(e,interactive) }
            } catch (e: Exception) {
                runOnUiThread {
                    driveSyncManager.recordError("Jeton OAuth Drive indisponible : ${e.message ?: "vérifiez Google Cloud Console"}")
                    updateSyncStatusUi()
                }
            }
        }
    }

    private fun triggerDriveSync(interactiveAuth: Boolean, showToast: Boolean) {
        if (boox && !interactiveAuth && handwritingView.isDrawing) {
            scheduleDebouncedDriveSync()
            return
        }
        saveNoteForDate(selectedDate, recordBackup = false)
        if (isSyncingNow) return

        val account = GoogleSignIn.getLastSignedInAccount(this)
        if (account == null) {
            if (interactiveAuth) {
                if (!pixelLayout) signInLauncher.launch(googleSignInClient.signInIntent)
                else if (!silentAuthPending) {
                    silentAuthPending = true
                    googleSignInClient.silentSignIn().addOnCompleteListener(this) { task ->
                        silentAuthPending = false
                        if (task.isSuccessful && task.result != null) onGoogleAccountReady(task.result)
                        else signInLauncher.launch(googleSignInClient.signInIntent)
                    }
                }
            } else {
                updateSyncStatusUi()
            }
            return
        }

        if (!cryptoManager.hasPassphraseConfigured()) {
            if (interactiveAuth) {
                onGoogleAccountReady(account)
            } else {
                driveSyncManager.recordError("Phrase secrète de chiffrement requise dans les réglages.")
                updateSyncStatusUi()
            }
            return
        }

        if (!driveSyncManager.isNetworkAvailable()) {
            val msg = "Hors ligne : écriture locale active, synchronisation en attente du réseau."
            driveSyncManager.recordError(msg)
            updateSyncStatusUi()
            if (showToast) Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            return
        }

        val acct = account.account ?: return
        isSyncingNow = true
        tvSyncStatus.text = "Drive : Synchronisation en cours..."

        bgExecutor.execute {
            val report = try {
                val token = GoogleAuthUtil.getToken(this, acct, "oauth2:$DRIVE_FILE_SCOPE")
                driveSyncManager.syncNotesBidirectional(token)
            } catch (e: com.google.android.gms.auth.UserRecoverableAuthException) {
                runOnUiThread { recoverConsent(e,interactiveAuth) }
                SyncReport(false,"Autorisation Drive requise.")
            } catch (e: Exception) {
                val err = "Erreur authentification Drive : ${e.message ?: "échec jeton"}"
                driveSyncManager.recordError(err)
                SyncReport(false, err)
            }

            runOnUiThread {
                isSyncingNow = false
                if (report.success && !handwritingView.isDrawing && !dirty) {
                    loadNoteForDate(selectedDate)
                    renderCalendarGrid()
                }
                updateSyncStatusUi()
                if (showToast) {
                    Toast.makeText(this, report.message, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun updateSyncStatusUi() {
        val lastSync = driveSyncManager.getLastSyncFormatted()
        val pendingSuffix = if (driveSyncManager.hasPendingLocalChanges()) " • modifs locales en attente" else ""
        val accountEmail = GoogleSignIn.getLastSignedInAccount(this)?.email
        val acctPart = if (!accountEmail.isNullOrBlank()) " ($accountEmail)" else ""
        tvSyncStatus.text = "Drive$acctPart : $lastSync$pendingSuffix"

        val err = driveSyncManager.getLastError()
        if (!err.isNullOrBlank() && !driveSyncManager.hasPendingLocalChanges() || (!err.isNullOrBlank() && !driveSyncManager.isNetworkAvailable())) {
            tvSyncError.visibility = View.VISIBLE
            tvSyncError.text = err
        } else if (!err.isNullOrBlank() && err.startsWith("Erreur")) {
            tvSyncError.visibility = View.VISIBLE
            tvSyncError.text = err
        } else {
            tvSyncError.visibility = View.GONE
            tvSyncError.text = ""
        }
    }

    private fun showSyncAndSecurityDialog() {
        val account = GoogleSignIn.getLastSignedInAccount(this)
        val hasPass = cryptoManager.hasPassphraseConfigured()
        val dateKey = pageKey()
        val backups = cryptoManager.listBackupsForDate(dateKey)

        val options = arrayOf(
            if (account == null) "1. Connecter un compte Google (Drive)" else "1. Changer / reconnecter le compte Google (${account.email ?: "actif"})",
            if (hasPass) "2. Modifier la phrase secrète de chiffrement AES-256" else "2. Configurer la phrase secrète de chiffrement AES-256",
            "3. Restaurer une version précédente du $dateKey (${backups.size} sauvegarde(s))",
            "4. Synchroniser maintenant"
        )

        AlertDialog.Builder(this)
            .setTitle("Agenda papier — Drive & Chiffrement")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> signInLauncher.launch(googleSignInClient.signInIntent)
                    1 -> {
                        val existingAcct = GoogleSignIn.getLastSignedInAccount(this)
                        if (existingAcct != null && driveSyncManager.isNetworkAvailable()) {
                            onGoogleAccountReady(existingAcct)
                        } else {
                            showPassphraseDialog(
                                remoteSalt = cryptoManager.getSaltBase64(),
                                remoteVerifier = cryptoManager.getVerifierBlob(),
                                onSuccess = {
                                    triggerDriveSync(interactiveAuth = false, showToast = true)
                                }
                            )
                        }
                    }
                    2 -> showRestoreBackupDialog(dateKey, backups)
                    3 -> triggerDriveSync(interactiveAuth = true, showToast = true)
                }
            }
            .setNegativeButton("Fermer", null)
            .show()
    }

    private fun showPassphraseDialog(
        remoteSalt: String?,
        remoteVerifier: String?,
        onSuccess: () -> Unit
    ) {
        val dp = resources.displayMetrics.density
        val pad = (16 * dp).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (8 * dp).toInt(), pad, 0)
        }

        val info = TextView(this).apply {
            text = if (remoteSalt != null && remoteVerifier != null) {
                "Un coffre chiffré existe sur Drive. Entrez la même phrase secrète (min. 6 caractères) que sur l'autre appareil :"
            } else {
                "Définissez une phrase secrète (min. 6 caractères). Elle dérive localement une clé AES-256 sans jamais être stockée en clair sur Drive :"
            }
            textSize = 12f
        }

        val etPass = EditText(this).apply {
            hint = "Phrase secrète partagée"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }

        container.addView(info)
        container.addView(etPass)

        AlertDialog.Builder(this)
            .setTitle("Clé de chiffrement AES-256-GCM")
            .setView(container)
            .setPositiveButton("Valider") { _, _ ->
                val pass = etPass.text.toString()
                if (pass.trim().length < 6) {
                    Toast.makeText(this, "Phrase secrète trop courte (6 caractères minimum).", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }

                if (remoteSalt != null && remoteVerifier != null) {
                    val valid = cryptoManager.verifyPassphraseAgainstVerifier(pass, remoteVerifier, remoteSalt)
                    if (!valid) {
                        Toast.makeText(this, "Phrase secrète incorrecte pour ce coffre Drive.", Toast.LENGTH_LONG).show()
                        return@setPositiveButton
                    }
                }

                val ok = cryptoManager.configurePassphrase(
                    passphrase = pass,
                    existingSaltB64 = remoteSalt,
                    existingVerifier = remoteVerifier
                )
                if (ok) {
                    updateSyncStatusUi()
                    Toast.makeText(this, "Clé AES-256-GCM enregistrée localement.", Toast.LENGTH_SHORT).show()
                    onSuccess()
                } else {
                    Toast.makeText(this, "Impossible d'initialiser la clé.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun showRestoreBackupDialog(dateKey: String, backups: List<BackupSnapshot>) {
        if (backups.isEmpty()) {
            Toast.makeText(this, "Aucune version sauvegardée pour le $dateKey.", Toast.LENGTH_SHORT).show()
            return
        }

        val labels = backups.map { it.label }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Versions du $dateKey")
            .setItems(labels) { _, which ->
                val chosen = backups[which]
                try {
                    val restoredJson = chosen.file.readText()
                    val currentJson = handwritingView.toJson()
                    cryptoManager.saveBackupSnapshot(dateKey, currentJson, "avant_restauration")
                    File(notesDir, "$dateKey.json").writeText(restoredJson)
                    loadNoteForDate(selectedDate)
                    driveSyncManager.markDatePending(dateKey)
                    renderCalendarGrid()
                    scheduleDebouncedDriveSync()
                    Toast.makeText(this, "Version restaurée : ${chosen.label}", Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {
                    Toast.makeText(this, "Erreur lors de la restauration.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Annuler", null)
            .show()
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

    private fun searchPixelEvents() {
        val input = EditText(this).apply { hint = "Nom ou numéro de dossier"; setSingleLine(true) }
        AlertDialog.Builder(this).setTitle("Rechercher").setView(input).setNegativeButton("Annuler", null)
            .setPositiveButton("Rechercher") { _, _ ->
                val q = input.text.toString().trim()
                if (q.isNotEmpty()) {
                    val start = Calendar.getInstance().apply { add(Calendar.YEAR, -5) }.timeInMillis
                    val end = Calendar.getInstance().apply { add(Calendar.YEAR, 5) }.timeInMillis
                    val hits = calendarRepository.getEventsForRange(startMillis = start, endMillis = end, selectedCalendarIds = selectedCalendarIds)
                        .filter { it.title.contains(q, true) }.sortedByDescending { it.beginMillis }
                    if (hits.isEmpty()) Toast.makeText(this, "Aucun résultat", Toast.LENGTH_SHORT).show()
                    else AlertDialog.Builder(this).setTitle("Résultats").setItems(hits.map { keyFormat.format(it.beginMillis) + "  " + it.title }.toTypedArray()) { _, i ->
                        chooseDay(Calendar.getInstance().apply { timeInMillis = hits[i].beginMillis; normalizeDay() })
                    }.show()
                }
            }.show()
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
            if (ev.allDay) {
                val utc = java.util.GregorianCalendar(java.util.TimeZone.getTimeZone("UTC")).apply {
                    clear()
                    set(dayCal.get(Calendar.YEAR), dayCal.get(Calendar.MONTH), dayCal.get(Calendar.DAY_OF_MONTH))
                }.timeInMillis
                ev.beginMillis < utc + 86_400_000L && ev.endMillis > utc
            } else ev.beginMillis <= dayEnd && ev.endMillis > dayStart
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
        saveNoteForDate(selectedDate, recordBackup = true)
        isFullscreen = !isFullscreen
        if(boox){agendaFullscreen=false;applyBooxLayout();return}
        if (pixelLayout && isFullscreen) notesVisible = true
        if (foldWide) { renderAll(); return }
        fullHandle?.visibility = if (isFullscreen) View.VISIBLE else View.GONE
        val visibility = if (isFullscreen) View.GONE else View.VISIBLE
        if (!boox) findViewById<LinearLayout>(R.id.rootLayout).getChildAt(1).visibility = visibility
        calendarPane.visibility = visibility
        topHeaderBar.visibility = visibility
        calendarSection.visibility = visibility
    }

    private fun updateToolButtons() {
        if(boox){
            val active=when(handwritingView.currentTool){HandwritingView.Tool.PEN->selectedNib;HandwritingView.Tool.ERASER->2;HandwritingView.Tool.LASSO->3}
            markers.forEachIndexed {i,m->m.visibility=if(i==active) View.VISIBLE else View.INVISIBLE}
            nibLabels.forEachIndexed {i,label->
                val width=getPreferences(0).getFloat("nibWidth$i",if(i==0)getPreferences(0).getFloat("penWidth",5f) else 9f)
                label.text=String.format(frenchLocale,"%.1f",width/10f)
            }
            return
        }
        val isPen = handwritingView.currentTool == HandwritingView.Tool.PEN
        fun style(button: Button, active: Boolean) {
            button.alpha = 1f
            button.backgroundTintList = android.content.res.ColorStateList.valueOf(if (active) Color.rgb(20, 95, 180) else Color.rgb(225, 228, 232))
            button.setTextColor(if (active) Color.WHITE else Color.BLACK)
            button.isSelected = active
        }
        btnPen.text = if (isPen) "Crayon ▾" else "Gomme ▾"
        findViewById<Button>(R.id.btnFinger).text = if (handwritingView.allowFingerInk) "Doigt ▾" else "Page ▾"
        btnEraser.text = if (!isPen) "✓ Gomme" else "Gomme"
        style(btnPen, true)
        style(btnEraser, !isPen)
        style(findViewById(R.id.btnFinger), true)
        style(findViewById(R.id.btnTypedText), false)
        btnPen.setTypeface(null, if (isPen) Typeface.BOLD else Typeface.NORMAL)
        btnEraser.setTypeface(null, if (!isPen) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun renderAll() {
        if(boox) applyBooxLayout()
        if (foldWide) applyFoldLayout()
        else if (!boox) {
            if (pixelLayout) { calendarPane.visibility = if (isFullscreen) View.GONE else View.VISIBLE; topHeaderBar.visibility = calendarPane.visibility; calendarSection.visibility = calendarPane.visibility; fullHandle?.visibility = if (isFullscreen) View.VISIBLE else View.GONE }
            val paper = findViewById<View>(R.id.canvasContainer).parent as View
            paper.visibility = if (!agendaFullscreen && (if (pixelLayout) notesVisible || isFullscreen else daily || isFullscreen)) View.VISIBLE else View.GONE
            val root = findViewById<LinearLayout>(R.id.rootLayout)
            root.getChildAt(1).visibility = if (!pixelLayout && daily && !isFullscreen && !agendaFullscreen) View.VISIBLE else View.GONE
        }
        if (pixelLayout) {
            if (!foldWide) findViewById<View>(R.id.dayEventsScroll).visibility = if (monthOnly) View.GONE else View.VISIBLE
            findViewById<ImageButton>(R.id.btnAgendaFullscreen).apply {
                setImageResource(android.R.drawable.ic_menu_month)
                visibility = if (monthOnly) View.GONE else View.VISIBLE
            }
            notesButton?.visibility = if (monthOnly) View.GONE else View.VISIBLE
        }
        notesButton?.text = if (notesVisible) "✕" else "✎"
        notesButton?.contentDescription = if (notesVisible) "Fermer les notes" else "Ouvrir les notes"
        findViewById<ImageButton>(R.id.btnAgendaFullscreen).contentDescription = if (pixelLayout) "Retour au mois" else if (agendaFullscreen) "Réduire l’agenda" else "Agrandir l’agenda"
        renderCalendarGrid()
        renderDayEvents()
        updateSyncStatusUi()
    }

    private fun renderCalendarGrid() {
        val rawMonth = monthTitleFormat.format(displayedMonth.time)
        tvMonthTitle.text = (if (daily && !boox && !pixelLayout) selectedDateFormat.format(selectedDate.time) else rawMonth).replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(frenchLocale) else it.toString()
        }

        val rawSelected = selectedDateFormat.format(selectedDate.time)
        tvSelectedDate.text = rawSelected.replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(frenchLocale) else it.toString()
        }

        if(boox && ::pageCount.isInitialized){
            pageCount.text="  $page/${maxOf(page,pages(book()).maxOfOrNull {pageNumber(it)} ?: 1)}  "
            tvSelectedDate.text=bookTitle.ifBlank { "Notes du "+rawSelected }
        }else tvSelectedDate.text = (bookTitle.ifBlank { rawSelected }) + "  ·  p. " + page + "  ⋮"
        calendarGrid.visibility = if (daily && !boox && !pixelLayout) View.GONE else View.VISIBLE
        (calendarGrid.parent as android.view.ViewGroup).getChildAt(0).visibility = calendarGrid.visibility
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
        val cellHeightPx = ((if (foldWide) (if (monthOnly) 110 else if (isFullscreen) 52 else 85) else if (pixelLayout) 110 else if (boox) 68 else if (!daily) 88 else 44) * dp).toInt()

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

        val markedDates = if(boox) archives().filter { (file,_) -> runCatching { org.json.JSONObject(file.readText()).optJSONArray("strokes")?.length() ?: 0 }.getOrDefault(0)>0 }.map { it.second.optString("date") }.toSet() else emptySet()
        for (day in 1..maxDaysInMonth) {
            val cellCal = (displayedMonth.clone() as Calendar).apply {
                set(Calendar.DAY_OF_MONTH, day)
                normalizeDay()
            }
            val isSelected = isSameDay(cellCal, selectedDate)
            val isToday = isSameDay(cellCal, todayDate)
            val hasNote = if(boox) keyFormat.format(cellCal.time) in markedDates || hasInk(keyFormat.format(cellCal.time)) else if (pixelLayout) hasInk(keyFormat.format(cellCal.time)) else hasSavedNote(cellCal)
            val dayEvs = eventsForDay(cellCal)

            val cellContainer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = if (pixelLayout) Gravity.TOP or Gravity.CENTER_HORIZONTAL else Gravity.CENTER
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
                        boox -> { setColor(if(isSelected) Color.BLACK else Color.WHITE); setStroke(if(isToday) 3 else 1, Color.DKGRAY) }
                        pixelLayout && hasNote -> { setColor(noteColor); if (isSelected) setStroke((2 * dp).toInt(), Color.WHITE) }
                        isSelected -> setColor(Color.parseColor("#1976D2"))
                        isToday -> {
                            setColor(Color.parseColor("#E3F2FD"))
                            setStroke((1.5f * dp).toInt(), Color.parseColor("#1976D2"))
                        }
                        else -> setColor(if (boox) Color.WHITE else Color.rgb(42,43,46))
                    }
                }
                setOnClickListener {
                    saveNoteForDate(selectedDate, recordBackup = true)
                    chooseDay(cellCal)
                }
            }

            val tvDay = TextView(this).apply {
                text = if(boox && hasNote) "$day  ✎" else day.toString()
                textSize = 14f
                setTypeface(null, if (isSelected || isToday) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(
                    when {
                        isSelected -> Color.WHITE
                        isToday -> Color.parseColor("#0D47A1")
                        else -> if (boox) Color.BLACK else Color.WHITE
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
            if (!pixelLayout && !boox) cellContainer.addView(indicatorsRow)
            if (boox || pixelLayout || !daily) for (item in dayEvs.take(if (foldWide && isFullscreen) 2 else if (foldWide) 4 else if (pixelLayout) 5 else 2)) {
                val marked = pixelLayout && (runCatching { eventKey(item) }.getOrNull()?.let { hasInk(it) } == true)
                val chipColor = if(boox) Color.WHITE else item.color
                val chip = TextView(this).apply {
                    text = (if (marked) "✎ " else "") + item.title
                    textSize = if (pixelLayout) 10f else 9f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(3, 0, 3, 0)
                    setTextColor(if (Color.luminance(chipColor) > 0.4f) Color.BLACK else Color.WHITE)
                    setBackgroundColor(chipColor)
                }
                cellContainer.addView(chip, LinearLayout.LayoutParams(-1, -2))
            }
            if(boox && dayEvs.size>2) cellContainer.addView(TextView(this).apply { text="+${dayEvs.size-2}";textSize=10f;setTextColor(if(isSelected) Color.WHITE else Color.BLACK) })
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
            val stableKey = runCatching { eventKey(ev) }.getOrNull()
            val annotated = stableKey != null && (if (pixelLayout) hasInk(stableKey) else pages(stableKey).isNotEmpty())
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
                    setColor(if (boox) Color.WHITE else Color.rgb(43,45,49))
                }
                setOnClickListener {
                    val key = stableKey
                    if (key != null) { saveNoteForDate(selectedDate, recordBackup = true); if (pixelLayout) notesVisible = true; openBook(key, ev.title, keyFormat.format(selectedDate.time)) }
                    else Toast.makeText(this@MainActivity, "L’événement attend son identifiant de synchronisation.", Toast.LENGTH_SHORT).show()
                }
                setOnLongClickListener { showEventDetailsDialog(ev); true }
            }

            val bar = View(this).apply {
                layoutParams = LinearLayout.LayoutParams((4 * dp).toInt(), (22 * dp).toInt()).apply {
                    marginEnd = (8 * dp).toInt()
                }
                setBackgroundColor(ev.color)
            }

            val timeLabel = if (ev.allDay) "Jour" else timeFormat.format(ev.beginMillis)
            val tvItem = TextView(this).apply {
                text = (if (annotated) "✎  " else "") + "$timeLabel • ${ev.title}" + if (ev.location.isNotBlank()) " (${ev.location})" else ""
                textSize = 12f
                maxLines = if (pixelLayout) 4 else 1
                setTextColor(if (boox) Color.BLACK else Color.WHITE)
            }

            row.addView(bar)
            row.addView(tvItem)
            dayEventsContainer.addView(row)
        }
    }

    private fun noteFileFor(cal: Calendar): File {
        val dateKey = pageKey(cal)
        return File(notesDir, "$dateKey.json")
    }

    private fun hasSavedNote(cal: Calendar): Boolean {
        val file = File(notesDir, keyFormat.format(cal.time) + ".json")
        if (!file.exists()) return false
        val content = try {
            file.readText()
        } catch (_: Exception) {
            ""
        }
        return content.contains("\"points\":") && !content.contains("\"strokes\":[]")
    }

    private fun saveNoteForDate(cal: Calendar, recordBackup: Boolean) {
        if (!dirty) return
        val key = pageKey(cal)
        val file = noteFileFor(cal)
        val raw = org.json.JSONObject(handwritingView.toJson())
        if (eventBook != null) raw.put("context", org.json.JSONObject().put("title", bookTitle).put("date", bookDate).put("ts", System.currentTimeMillis()))
        synchronized(notesDir) {
            val previous = file.takeIf { it.exists() }?.readText()
            val previousLink = previous?.let { org.json.JSONObject(it).optJSONObject("context")?.optString("previous") }
            if (!previousLink.isNullOrBlank()) raw.optJSONObject("context")?.put("previous", previousLink)
            val merged = cryptoManager.mergeNotes(previous, raw.toString(), key)
            if (previous != null && recordBackup) cryptoManager.saveBackupSnapshot(key, previous, "local")
            writePage(file, merged)
            driveSyncManager.markDatePending(key)
            dirty = false
        }
    }

    private var activePageKey:String?=null
    private fun loadNoteForDate(cal: Calendar) {
        val key=pageKey(cal);if(activePageKey!=key){handwritingView.resetPageHistory();activePageKey=key}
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

    companion object {
        private const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
    }
}
