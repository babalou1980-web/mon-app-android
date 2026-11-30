package com.example.monapp

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.hypot

data class StrokePoint(
    val x: Float,
    val y: Float,
    val pressure: Float
)

data class Stroke(
    val points: MutableList<StrokePoint> = mutableListOf(),
    val baseWidth: Float = 5f,
    val color: Int = Color.parseColor("#111111")
)

class HandwritingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class Tool {
        PEN,
        ERASER
    }

    var currentTool: Tool = Tool.PEN
        set(value) {
            field = value
            activeStroke = null
            invalidate()
        }

    var onContentChanged: (() -> Unit)? = null

    private val strokes = mutableListOf<Stroke>()
    private var activeStroke: Stroke? = null
    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var stylusActiveInStroke: Boolean = false

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val eraserIndicatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#D32F2F")
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }

    private var eraserCursorX: Float? = null
    private var eraserCursorY: Float? = null
    private val eraserRadius = 28f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.WHITE)

        for (stroke in strokes) {
            drawStroke(canvas, stroke)
        }
        activeStroke?.let {
            drawStroke(canvas, it)
        }

        if (currentTool == Tool.ERASER && eraserCursorX != null && eraserCursorY != null) {
            canvas.drawCircle(eraserCursorX!!, eraserCursorY!!, eraserRadius, eraserIndicatorPaint)
        }
    }

    private fun drawStroke(canvas: Canvas, stroke: Stroke) {
        val pts = stroke.points
        if (pts.isEmpty()) return

        paint.color = stroke.color

        if (pts.size == 1) {
            paint.style = Paint.Style.FILL
            val r = (stroke.baseWidth * (0.75f + pts[0].pressure * 0.5f)) / 2f
            canvas.drawCircle(pts[0].x, pts[0].y, r, paint)
            paint.style = Paint.Style.STROKE
            return
        }

        for (i in 1 until pts.size) {
            val p0 = pts[i - 1]
            val p1 = pts[i]
            val avgPressure = ((p0.pressure + p1.pressure) * 0.5f).coerceIn(0.25f, 1.5f)
            paint.strokeWidth = stroke.baseWidth * (0.65f + avgPressure * 0.65f)

            val path = Path().apply {
                moveTo(p0.x, p0.y)
                val midX = (p0.x + p1.x) * 0.5f
                val midY = (p0.y + p1.y) * 0.5f
                quadTo(p0.x, p0.y, midX, midY)
            }
            canvas.drawPath(path, paint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val actionIndex = event.actionIndex
        val toolType = event.getToolType(actionIndex)
        val isStylus = toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val pointerId = event.getPointerId(actionIndex)
                val x = event.getX(actionIndex)
                val y = event.getY(actionIndex)

                // Si un stylet est déjà actif et qu'un contact non-stylet (paume) arrive, on l'ignore
                if (stylusActiveInStroke && !isStylus) {
                    return true
                }

                // Si un contact doigt était en cours et qu'un stylet arrive, le stylet prend la main
                if (!stylusActiveInStroke && isStylus && activePointerId != MotionEvent.INVALID_POINTER_ID) {
                    strokes.remove(activeStroke)
                    activeStroke = null
                }

                activePointerId = pointerId
                stylusActiveInStroke = isStylus

                val effectiveTool = if (toolType == MotionEvent.TOOL_TYPE_ERASER) Tool.ERASER else currentTool
                val pressure = if (isStylus) event.getPressure(actionIndex).coerceIn(0.1f, 1.5f) else 0.7f
                val baseW = if (isStylus) 4.5f else 6.5f

                if (effectiveTool == Tool.PEN) {
                    val stroke = Stroke(baseWidth = baseW)
                    stroke.points.add(StrokePoint(x, y, pressure))
                    activeStroke = stroke
                    invalidate()
                } else {
                    eraserCursorX = x
                    eraserCursorY = y
                    eraseAt(x, y)
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (activePointerId == MotionEvent.INVALID_POINTER_ID) return false
                val pointerIndex = event.findPointerIndex(activePointerId)
                if (pointerIndex == -1) return false

                val pToolType = event.getToolType(pointerIndex)
                val pIsStylus = pToolType == MotionEvent.TOOL_TYPE_STYLUS || pToolType == MotionEvent.TOOL_TYPE_ERASER
                val effectiveTool = if (pToolType == MotionEvent.TOOL_TYPE_ERASER) Tool.ERASER else currentTool

                // Traiter les points historiques pour un tracé fluide sur stylet/doigt
                val historySize = event.historySize
                for (h in 0 until historySize) {
                    val hx = event.getHistoricalX(pointerIndex, h)
                    val hy = event.getHistoricalY(pointerIndex, h)
                    val hp = if (pIsStylus) event.getHistoricalPressure(pointerIndex, h).coerceIn(0.1f, 1.5f) else 0.7f

                    if (effectiveTool == Tool.PEN) {
                        activeStroke?.points?.add(StrokePoint(hx, hy, hp))
                    } else {
                        eraseAt(hx, hy)
                    }
                }

                val x = event.getX(pointerIndex)
                val y = event.getY(pointerIndex)
                val pressure = if (pIsStylus) event.getPressure(pointerIndex).coerceIn(0.1f, 1.5f) else 0.7f

                if (effectiveTool == Tool.PEN) {
                    activeStroke?.points?.add(StrokePoint(x, y, pressure))
                } else {
                    eraserCursorX = x
                    eraserCursorY = y
                    eraseAt(x, y)
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val pointerId = event.getPointerId(actionIndex)
                if (pointerId == activePointerId) {
                    finishCurrentStroke()
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                finishCurrentStroke()
                eraserCursorX = null
                eraserCursorY = null
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun finishCurrentStroke() {
        val current = activeStroke
        if (current != null && current.points.isNotEmpty()) {
            strokes.add(current)
            onContentChanged?.invoke()
        }
        activeStroke = null
        activePointerId = MotionEvent.INVALID_POINTER_ID
        stylusActiveInStroke = false
    }

    private fun eraseAt(x: Float, y: Float) {
        val iterator = strokes.iterator()
        var removedAny = false
        while (iterator.hasNext()) {
            val stroke = iterator.next()
            val hit = stroke.points.any { pt ->
                hypot(pt.x - x, pt.y - y) <= (eraserRadius + stroke.baseWidth)
            }
            if (hit) {
                iterator.remove()
                removedAny = true
            }
        }
        if (removedAny) {
            onContentChanged?.invoke()
        }
    }

    fun undo(): Boolean {
        if (activeStroke != null) {
            activeStroke = null
            invalidate()
            return true
        }
        if (strokes.isNotEmpty()) {
            strokes.removeAt(strokes.lastIndex)
            invalidate()
            onContentChanged?.invoke()
            return true
        }
        return false
    }

    fun toJson(): String {
        val root = JSONObject()
        val strokesArray = JSONArray()
        for (stroke in strokes) {
            val sObj = JSONObject()
            sObj.put("baseWidth", stroke.baseWidth)
            sObj.put("color", stroke.color)
            val ptsArray = JSONArray()
            for (pt in stroke.points) {
                val pObj = JSONObject()
                pObj.put("x", pt.x.toDouble())
                pObj.put("y", pt.y.toDouble())
                pObj.put("pressure", pt.pressure.toDouble())
                ptsArray.put(pObj)
            }
            sObj.put("points", ptsArray)
            strokesArray.put(sObj)
        }
        root.put("strokes", strokesArray)
        return root.toString()
    }

    fun loadFromJson(jsonStr: String?) {
        strokes.clear()
        activeStroke = null
        if (!jsonStr.isNullOrBlank()) {
            try {
                val root = JSONObject(jsonStr)
                val strokesArray = root.optJSONArray("strokes") ?: JSONArray()
                for (i in 0 until strokesArray.length()) {
                    val sObj = strokesArray.optJSONObject(i) ?: continue
                    val baseWidth = sObj.optDouble("baseWidth", 5.0).toFloat()
                    val color = sObj.optInt("color", Color.parseColor("#111111"))
                    val ptsArray = sObj.optJSONArray("points") ?: JSONArray()
                    val pts = mutableListOf<StrokePoint>()
                    for (j in 0 until ptsArray.length()) {
                        val pObj = ptsArray.optJSONObject(j) ?: continue
                        val x = pObj.optDouble("x", 0.0).toFloat()
                        val y = pObj.optDouble("y", 0.0).toFloat()
                        val pressure = pObj.optDouble("pressure", 0.7).toFloat()
                        pts.add(StrokePoint(x, y, pressure))
                    }
                    if (pts.isNotEmpty()) {
                        strokes.add(Stroke(pts, baseWidth, color))
                    }
                }
            } catch (_: Exception) {
                // Ignore les fichiers corrompus ou vides
            }
        }
        invalidate()
    }
}
