package com.example.monapp

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.hypot

class HandwritingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class Tool {
        PEN,
        ERASER, LASSO
    }

    data class StrokeData(
        val id: String = UUID.randomUUID().toString(),
        val ts: Long = System.currentTimeMillis(),
        val color: Int = Color.BLACK,
        val width: Float = 5f,
        val points: MutableList<PointF> = mutableListOf(),
        val pressures: MutableList<Float> = mutableListOf()
    )

    var onPageSwipe: ((Int) -> Unit)? = null
    var allowFingerInk = false
    val isDrawing get() = activePointerId != MotionEvent.INVALID_POINTER_ID
    private var fingerX = 0f
    private var fingerY = 0f
    private var fingerGesture = false
    private var pressure = 1f
    var booxPaper = false
    var ruleSpacing = 38f
    var sensitivity = 1f
    private var offset = 0f
    private var initialOffset = 0f
    private val loop = mutableListOf<PointF>()
    private fun pressureOf(p: Float) = (1f + (p - 1f) * sensitivity).coerceIn(0.25f, 1.5f)
    private val zoom get() = if (booxPaper) (minOf(width.toFloat(), if(resources.configuration.orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE) rootView.width*.63f else width.toFloat()) / 1000f).coerceAtLeast(.001f) else minOf(width / 1000f, height / 1400f).coerceAtLeast(0.001f)
    private val leftMargin get() = (width - 1000f * zoom) / 2
    var currentTool: Tool = Tool.PEN
    var penColor: Int = Color.BLACK
    var penWidth: Float = 5f
    var eraserRadius: Float = 28f
    var onContentChanged: (() -> Unit)? = null

    private val strokes = mutableListOf<StrokeData>()
    private val deletedStrokesMap = linkedMapOf<String, Long>()
    private var activeStroke: StrokeData? = null
    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID

    private val rulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(224, 224, 224)
        strokeWidth = resources.displayMetrics.density
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val eraserCursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        color = Color.DKGRAY
    }

    private var eraserCursorPos: PointF? = null
    private var isErasing = false

    // Text is represented by ordinary ink contours so older clients can display it.
    // The first contour ID carries the editable text; all contours share a group ID.
    private fun textGroup(id: String) = id.substringBefore(':').takeIf { it.startsWith("typed-") }
    fun latestTypedText(): String {
        val marker = strokes.lastOrNull { it.id.startsWith("typed-") && it.id.contains(":text:") } ?: return ""
        return try {
            String(android.util.Base64.decode(marker.id.substringAfter(":text:"), android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP), Charsets.UTF_8)
        } catch (_: Exception) { "" }
    }

    fun replaceTypedText(value: String): Boolean {
        val oldGroup = strokes.lastOrNull { it.id.startsWith("typed-") && it.id.contains(":text:") }?.let { textGroup(it.id) }
        val others = strokes.filter { oldGroup == null || textGroup(it.id) != oldGroup }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 32f; typeface = android.graphics.Typeface.DEFAULT }
        val lines = mutableListOf<String>()
        for (paragraph in value.split('\n')) {
            var rest = paragraph
            if (rest.isEmpty()) lines.add("")
            while (rest.isNotEmpty()) {
                var count = paint.breakText(rest, true, 920f, null).coerceAtLeast(1)
                if (count < rest.length && Character.isHighSurrogate(rest[count - 1])) count--
                if (count <= 0) count = minOf(2, rest.length)
                lines.add(rest.substring(0, count))
                rest = rest.substring(count)
            }
        }
        val bottom = others.flatMap { it.points }.maxOfOrNull { it.y } ?: 0f
        val start = maxOf(36f, (kotlin.math.ceil(bottom / 38f) + 1f) * 38f)
        if (value.isNotBlank() && start + (lines.size - 1) * 38f > 1360f) return false
        val group = "typed-" + UUID.randomUUID().toString()
        val encoded = android.util.Base64.encodeToString(value.toByteArray(Charsets.UTF_8), android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP)
        val additions = mutableListOf<StrokeData>()
        if (value.isNotBlank()) for ((index, line) in lines.withIndex()) {
            val path = Path()
            paint.getTextPath(line, 0, line.length, 40f, start + index * 38f, path)
            val measure = android.graphics.PathMeasure(path, false)
            do {
                val length = measure.length
                if (length > 0f) {
                    val points = mutableListOf<PointF>()
                    val pos = FloatArray(2)
                    val steps = kotlin.math.ceil(length / 2f).toInt().coerceAtLeast(1)
                    for (step in 0..steps) {
                        if (measure.getPosTan(length * step / steps, pos, null)) points.add(PointF(pos[0], pos[1]))
                    }
                    if (points.isNotEmpty()) {
                        val id = if (additions.isEmpty()) "$group:text:$encoded" else "$group:${additions.size}"
                        additions.add(StrokeData(id = id, width = 1.8f, points = points, pressures = MutableList(points.size) { 1f }))
                    }
                }
            } while (measure.nextContour())
        }
        if (value.isNotBlank() && additions.isEmpty()) return false
        val now = System.currentTimeMillis()
        invalidateInk()
        val before=strokes.toList()
        if (oldGroup != null) {
            strokes.filter { textGroup(it.id) == oldGroup }.forEach { deletedStrokesMap[it.id] = now }
            strokes.removeAll { textGroup(it.id) == oldGroup }
        }
        strokes.addAll(additions)
        recordChange(before)
        invalidate()
        onContentChanged?.invoke()
        return true
    }

    private data class Change(val added:List<StrokeData>,val removed:List<StrokeData>)
    private val undoStack=java.util.ArrayDeque<Change>()
    private val redoStack=java.util.ArrayDeque<Change>()
    private var beforeGesture:List<StrokeData>?=null
    fun resetPageHistory(){undoStack.clear();redoStack.clear();beforeGesture=null;offset=0f}
    private fun recordChange(before:List<StrokeData>){
        val old=before.mapTo(HashSet()){it.id}
        val current=strokes.mapTo(HashSet()){it.id}
        val edit=Change(strokes.filter { it.id !in old },before.filter { it.id !in current })
        if(edit.added.isEmpty() && edit.removed.isEmpty())return
        if(undoStack.size==64)undoStack.removeFirst()
        undoStack.addLast(edit);redoStack.clear()
    }
    private fun replay(remove:List<StrokeData>,restore:List<StrokeData>){
        invalidateInk()
        val ids=remove.mapTo(HashSet()){it.id}
        strokes.removeAll { stroke->
            if(stroke.id in ids){deletedStrokesMap[stroke.id]=maxOf(System.currentTimeMillis(),stroke.ts+1);true}else false
        }
        restore.forEach { stroke->
            val newer=maxOf(System.currentTimeMillis(),(deletedStrokesMap[stroke.id]?:stroke.ts)+1)
            strokes.add(stroke.copy(ts=newer));deletedStrokesMap.remove(stroke.id)
        }
        invalidate();onContentChanged?.invoke()
    }
    fun undo():Boolean{
        val change=undoStack.pollLast() ?: strokes.lastOrNull()?.let { last->
            val group=textGroup(last.id)
            Change(if(group==null) listOf(last) else strokes.filter{textGroup(it.id)==group},emptyList())
        } ?: return false
        redoStack.addLast(change);replay(change.added,change.removed);return true
    }
    fun redo():Boolean{
        val change=redoStack.pollLast() ?: return false
        undoStack.addLast(change);replay(change.removed,change.added);return true
    }

    fun clearAll() {
        if (strokes.isEmpty()) return
        val now = System.currentTimeMillis()
        for (s in strokes) {
            deletedStrokesMap[s.id] = maxOf(deletedStrokesMap[s.id] ?: 0L, now)
        }
        invalidateInk()
        val before=strokes.toList()
        strokes.clear();recordChange(before)
        invalidate()
        onContentChanged?.invoke()
    }

    fun toJson(): String {
        val strokesArray = JSONArray()
        for (stroke in strokes) {
            val ptsArray = JSONArray()
            for (pt in stroke.points) {
                ptsArray.put(JSONObject().apply {
                    put("x", pt.x.toDouble())
                    put("y", pt.y.toDouble())
                })
            }
            strokesArray.put(JSONObject().apply {
                put("id", stroke.id)
                put("ts", stroke.ts)
                put("color", stroke.color)
                put("width", stroke.width.toDouble())
                put("points", ptsArray)
                put("pressure", JSONArray(stroke.pressures))
            })
        }

        val deletedArray = JSONArray()
        for ((id, ts) in deletedStrokesMap) {
            deletedArray.put(JSONObject().apply {
                put("id", id)
                put("ts", ts)
            })
        }

        return JSONObject().apply {
            put("updatedAt", System.currentTimeMillis())
            put("strokes", strokesArray)
            put("deletedIds", deletedArray)
        }.toString()
    }

    fun loadFromJson(jsonString: String?) {
        invalidateInk()
        val previous=strokes.associateBy { it.id }
        strokes.clear()
        deletedStrokesMap.clear()
        activeStroke = null
        activePointerId = MotionEvent.INVALID_POINTER_ID
        eraserCursorPos = null
        isErasing = false

        if (!jsonString.isNullOrBlank()) {
            try {
                val root = JSONObject(jsonString)
                val defaultTs = root.optLong("updatedAt", System.currentTimeMillis())

                val delArr = root.optJSONArray("deletedIds")
                if (delArr != null) {
                    for (i in 0 until delArr.length()) {
                        val item = delArr.opt(i)
                        if (item is JSONObject) {
                            val id = item.optString("id", "")
                            val ts = item.optLong("ts", defaultTs)
                            if (id.isNotBlank()) deletedStrokesMap[id] = maxOf(deletedStrokesMap[id] ?: 0L, ts)
                        } else if (item is String && item.isNotBlank()) {
                            deletedStrokesMap[item] = maxOf(deletedStrokesMap[item] ?: 0L, defaultTs)
                        }
                    }
                }

                val strokesArray = root.optJSONArray("strokes")
                var legacyExtent = 1f
                if (strokesArray != null) for (i in 0 until strokesArray.length()) {
                    val stroke = strokesArray.optJSONObject(i) ?: continue
                    if (stroke.has("pressure")) continue
                    val points = stroke.optJSONArray("points") ?: continue
                    for (j in 0 until points.length()) {
                        val pt = points.optJSONObject(j) ?: continue
                        legacyExtent = maxOf(legacyExtent, pt.optDouble("x", 0.0).toFloat() / 990f,
                            pt.optDouble("y", 0.0).toFloat() / 1390f)
                    }
                }
                if (strokesArray != null) {
                    for (i in 0 until strokesArray.length()) {
                        val strokeObj = strokesArray.optJSONObject(i) ?: continue
                        val id = strokeObj.optString("id", "").ifBlank { UUID.randomUUID().toString() }
                        val ts = strokeObj.optLong("ts", defaultTs)
                        val color = strokeObj.optInt("color", Color.BLACK)
                        val width = strokeObj.optDouble("width", 5.0).toFloat()
                        val ptsList = mutableListOf<PointF>()
                        val ptsArray = strokeObj.optJSONArray("points")
                        if (ptsArray != null) {
                            for (j in 0 until ptsArray.length()) {
                                val ptObj = ptsArray.optJSONObject(j) ?: continue
                                val x = ptObj.optDouble("x", 0.0).toFloat()
                                val y = ptObj.optDouble("y", 0.0).toFloat()
                                val scale = if (strokeObj.has("pressure")) 1f else legacyExtent
                                ptsList.add(PointF(x / scale, y / scale))
                            }
                        }
                        if (ptsList.isNotEmpty()) {
                            strokes.add(StrokeData(id = id, ts = ts, color = color, width = width, points = ptsList, pressures = MutableList(ptsList.size) { strokeObj.optJSONArray("pressure")?.optDouble(it, 1.0)?.toFloat() ?: 1f }))
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        if(previous!=strokes.associateBy { it.id }){undoStack.clear();redoStack.clear()}
        invalidate()
    }

    // Keep completed ink at screen resolution; vector points remain the saved source.
    private var inkBitmap: android.graphics.Bitmap? = null
    private var inkCanvas: Canvas? = null
    private var inkScale = 0f
    private var cachedStrokes = 0
    private val sheetBounds = android.graphics.RectF(0f, 0f, 1000f, 1400f)
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    private fun invalidateInk() { cachedStrokes = -1 }

    private fun drawCompletedInk(canvas: Canvas) {
        if (!booxPaper || !isAttachedToWindow) {
            strokes.forEach { drawStroke(canvas, it) }
            return
        }
        val scale = zoom.coerceIn(0.5f, 2f)
        if (inkBitmap == null || scale != inkScale) {
            inkBitmap = android.graphics.Bitmap.createBitmap(
                kotlin.math.ceil(1000f * scale).toInt(), kotlin.math.ceil(1400f * scale).toInt(),
                android.graphics.Bitmap.Config.ARGB_8888)
            inkCanvas = Canvas(inkBitmap!!).apply { scale(scale, scale) }
            inkScale = scale
            cachedStrokes = 0
        }
        if (cachedStrokes < 0 || cachedStrokes > strokes.size) {
            inkBitmap!!.eraseColor(Color.TRANSPARENT)
            cachedStrokes = 0
        }
        while (cachedStrokes < strokes.size) drawStroke(inkCanvas!!, strokes[cachedStrokes++])
        canvas.drawBitmap(inkBitmap!!, null, sheetBounds, bitmapPaint)
    }

    override fun onDetachedFromWindow() {
        inkCanvas = null
        inkBitmap = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.WHITE)
        offset = offset.coerceIn(0f, (1400f - height / zoom).coerceAtLeast(0f))
        canvas.translate(leftMargin, -offset * zoom)
        canvas.scale(zoom, zoom)
        canvas.clipRect(0f, 0f, 1000f, 1400f)
        val spacing = ruleSpacing
        var lineY = spacing
        while (lineY < 1400f) {
            canvas.drawLine(0f, lineY, 1000f, lineY, rulePaint)
            lineY += spacing
        }
        drawCompletedInk(canvas)
        activeStroke?.let { drawStroke(canvas, it) }

        if (loop.size > 1) {
            val outline = Path().apply { moveTo(loop.first().x, loop.first().y); for (i in 1 until loop.size) lineTo(loop[i].x,loop[i].y) }
            canvas.drawPath(outline, eraserCursorPaint)
        }
        if (currentTool == Tool.ERASER) {
            eraserCursorPos?.let { pos ->
                canvas.drawCircle(pos.x, pos.y, eraserRadius, eraserCursorPaint)
            }
        }
    }

    private fun drawStroke(canvas: Canvas, stroke: StrokeData) {
        if (stroke.points.isEmpty()) return
        strokePaint.color = stroke.color
        strokePaint.strokeWidth = stroke.width

        if (stroke.points.size == 1) {
            val p = stroke.points[0]
            canvas.drawPoint(p.x, p.y, strokePaint)
            return
        }

        if (stroke.pressures.isNotEmpty()) {
            for (i in 1 until stroke.points.size) {
                val a = stroke.points[i - 1]
                val b = stroke.points[i]
                strokePaint.strokeWidth = stroke.width * stroke.pressures.getOrElse(i) { 1f }.coerceIn(0.25f, 1.5f)
                canvas.drawLine(a.x, a.y, b.x, b.y, strokePaint)
            }
            return
        }
        val path = Path()
        path.moveTo(stroke.points[0].x, stroke.points[0].y)
        for (i in 1 until stroke.points.size) {
            val previous = stroke.points[i - 1]
            val next = stroke.points[i]
            path.quadTo(previous.x, previous.y, (previous.x + next.x) / 2f, (previous.y + next.y) / 2f)
        }
        path.lineTo(stroke.points.last().x, stroke.points.last().y)
        canvas.drawPath(path, strokePaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val actionIndex = event.actionIndex
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            fingerGesture = !allowFingerInk && event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER
            fingerX = event.x
            fingerY = event.y
            initialOffset = offset
        }
        if (fingerGesture && event.actionMasked == MotionEvent.ACTION_POINTER_DOWN &&
            event.getToolType(actionIndex) == MotionEvent.TOOL_TYPE_STYLUS) fingerGesture = false
        if (fingerGesture) {
            if (booxPaper && event.actionMasked == MotionEvent.ACTION_MOVE && kotlin.math.abs(event.y-fingerY)>kotlin.math.abs(event.x-fingerX)) {
                offset = (initialOffset+(fingerY-event.y)/zoom).coerceIn(0f, (1400f-height/zoom).coerceAtLeast(0f))
                invalidate()
            }
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                val dx = event.x - fingerX
                if (kotlin.math.abs(dx) > 42 * resources.displayMetrics.density &&
                    kotlin.math.abs(dx) > kotlin.math.abs(event.y - fingerY) * 1.5f) onPageSwipe?.invoke(if (dx < 0) 1 else -1)
            }
            return true
        }
        pressure = pressureOf(event.getPressure(actionIndex))
        val pointerId = event.getPointerId(actionIndex)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = pointerId
                val x = (event.getX(actionIndex) - leftMargin) / zoom
                val y = (event.getY(actionIndex) / zoom + offset)
                if (x !in 0f..1000f || y !in 0f..1400f) { activePointerId = MotionEvent.INVALID_POINTER_ID; return true }
                handlePointerDown(x, y)
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (activePointerId == MotionEvent.INVALID_POINTER_ID) {
                    activePointerId = pointerId
                    val x = (event.getX(actionIndex) - leftMargin) / zoom
                    val y = (event.getY(actionIndex) / zoom + offset)
                    handlePointerDown(x, y)
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (activePointerId == MotionEvent.INVALID_POINTER_ID) return false
                val idx = event.findPointerIndex(activePointerId)
                if (idx < 0) return false
                for (h in 0 until event.historySize) {
                    pressure = pressureOf(event.getHistoricalPressure(idx, h))
                    handlePointerMove((event.getHistoricalX(idx, h) - leftMargin) / zoom, (event.getHistoricalY(idx, h) / zoom + offset))
                }
                pressure = pressureOf(event.getPressure(idx))
                val x = (event.getX(idx) - leftMargin) / zoom
                val y = (event.getY(idx) / zoom + offset)
                handlePointerMove(x, y)
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (pointerId == activePointerId) {
                    if (event.actionMasked == MotionEvent.ACTION_CANCEL) loop.clear()
                    handlePointerUp()
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (pointerId == activePointerId || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        handlePointerMove((event.getX(actionIndex) - leftMargin) / zoom, (event.getY(actionIndex) / zoom + offset))
                    }
                    if (event.actionMasked == MotionEvent.ACTION_CANCEL) loop.clear()
                    handlePointerUp()
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun handlePointerDown(x: Float, y: Float) {
        beforeGesture=if(currentTool==Tool.PEN) null else strokes.toList()
        when (currentTool) {
            Tool.LASSO -> { loop.clear(); loop.add(PointF(x,y)); invalidate() }
            Tool.PEN -> {
                activeStroke = StrokeData(
                    id = UUID.randomUUID().toString(),
                    ts = System.currentTimeMillis(),
                    color = penColor,
                    width = penWidth,
                    points = mutableListOf(PointF(x, y)), pressures = mutableListOf(pressure)
                )
                invalidate()
            }

            Tool.ERASER -> {
                isErasing = true
                eraserCursorPos = PointF(x, y)
                val changed = eraseAt(x, y)
                if (changed) { invalidateInk(); onContentChanged?.invoke() }
                invalidate()
            }
        }
    }

    private fun handlePointerMove(x: Float, y: Float) {
        when (currentTool) {
            Tool.LASSO -> { loop.add(PointF(x,y)); invalidate() }
            Tool.PEN -> {
                val stroke = activeStroke ?: return
                val last = stroke.points.lastOrNull()
                if (last == null || hypot((x - last.x).toDouble(), (y - last.y).toDouble()) >= 0.5) {
                    stroke.points.add(PointF(x, y))
                    stroke.pressures.add(pressure)
                    postInvalidateOnAnimation()
                }
            }

            Tool.ERASER -> {
                if (!isErasing) return
                eraserCursorPos = PointF(x, y)
                val changed = eraseAt(x, y)
                if (changed) { invalidateInk(); onContentChanged?.invoke() }
                invalidate()
            }
        }
    }

    private fun handlePointerUp() {
        when (currentTool) {
            Tool.LASSO -> { finishLasso() }
            Tool.PEN -> {
                val finished = activeStroke
                activeStroke = null
                if (finished != null && finished.points.isNotEmpty()) {
                    strokes.add(finished)
                    if(undoStack.size==64)undoStack.removeFirst()
                    undoStack.addLast(Change(listOf(finished),emptyList()))
                    redoStack.clear()
                    invalidate()
                    onContentChanged?.invoke()
                }
            }

            Tool.ERASER -> {
                isErasing = false
                eraserCursorPos = null
                invalidate()
            }
        }
        beforeGesture?.let {recordChange(it)};beforeGesture=null
    }

    private fun finishLasso() {
        val changed = loop.size >= 3 && strokes.removeAll { stroke ->
            val hit = stroke.points.any { point ->
                var inside = false
                var prev = loop.last()
                for (next in loop) {
                    if ((next.y > point.y) != (prev.y > point.y) &&
                        point.x < (prev.x-next.x)*(point.y-next.y)/(prev.y-next.y)+next.x) inside = !inside
                    prev = next
                }
                inside
            }
            if (hit) deletedStrokesMap[stroke.id] = maxOf(System.currentTimeMillis(),stroke.ts+1)
            hit
        }
        loop.clear()
        if (changed) { invalidateInk(); onContentChanged?.invoke() }
        invalidate()
    }

    private fun eraseAt(x: Float, y: Float): Boolean {
        val now = System.currentTimeMillis()
        val iterator = strokes.iterator()
        var removedAny = false
        while (iterator.hasNext()) {
            val stroke = iterator.next()
            val hits = stroke.points.any { pt ->
                hypot((pt.x - x).toDouble(), (pt.y - y).toDouble()) <= eraserRadius
            }
            if (hits) {
                deletedStrokesMap[stroke.id] = maxOf(deletedStrokesMap[stroke.id] ?: 0L, now)
                iterator.remove()
                removedAny = true
            }
        }
        return removedAny
    }
}
