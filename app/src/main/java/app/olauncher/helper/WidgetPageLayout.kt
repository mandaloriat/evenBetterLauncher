package app.olauncher.helper

import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import app.olauncher.data.PageWidget
import kotlin.math.roundToInt

/** Geometry of a widget page: two columns, units a little taller than wide, as Claude's widgets expect. */
internal object WidgetPageGeometry {
    // A Claude widget cell is about 179 × 204 dp.
    private const val UNIT_RATIO = 1.14f

    fun columnWidth(width: Int, gap: Int): Int = ((width - gap) / 2).coerceAtLeast(0)

    fun unitHeight(columnWidth: Int): Int = (columnWidth * UNIT_RATIO).roundToInt()

    /**
     * Places widgets in order. A full-width widget starts below both columns; a half-width one
     * goes to the shorter column (the first on a tie). Returns left, top, width and height of each.
     */
    fun place(widgets: List<PageWidget>, width: Int, gap: Int): List<IntArray> {
        val column = columnWidth(width, gap)
        val unit = unitHeight(column)
        val bottoms = intArrayOf(0, 0)
        return widgets.map { widget ->
            val height = widget.rows * unit + (widget.rows - 1) * gap
            if (widget.columns >= 2) {
                val top = maxOf(bottoms[0], bottoms[1])
                bottoms[0] = top + height + gap
                bottoms[1] = bottoms[0]
                intArrayOf(0, top, width, height)
            } else {
                val side = if (bottoms[1] < bottoms[0]) 1 else 0
                val top = bottoms[side]
                bottoms[side] = top + height + gap
                intArrayOf(side * (column + gap), top, column, height)
            }
        }
    }

    fun height(rects: List<IntArray>): Int = rects.maxOfOrNull { it[1] + it[3] } ?: 0

    /** The size a widget asks for: from its target cells on Android 12+, else from its minimum size. */
    fun defaultSpan(info: AppWidgetProviderInfo, columnWidthPx: Int): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= 31 && info.targetCellWidth > 0 && info.targetCellHeight > 0) {
            return (if (info.targetCellWidth >= 3) 2 else 1) to (if (info.targetCellHeight >= 3) 2 else 1)
        }
        val columns = if (info.minWidth > columnWidthPx) 2 else 1
        val rows = if (info.minHeight > unitHeight(columnWidthPx)) 2 else 1
        return columns to rows
    }
}

/** Lays out widget host views by [WidgetPageGeometry]; each child carries its [PageWidget] as its tag. */
internal class WidgetFlowLayout(context: Context) : ViewGroup(context) {
    var gap: Int = 0
    private var rects: List<IntArray> = emptyList()
    private val reported = HashMap<Int, Long>()

    private fun spans(): List<PageWidget> = (0 until childCount).map { getChildAt(it).tag as? PageWidget ?: PageWidget(0) }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val inner = width - paddingLeft - paddingRight
        rects = WidgetPageGeometry.place(spans(), inner, gap)
        rects.forEachIndexed { i, r ->
            getChildAt(i).measure(
                MeasureSpec.makeMeasureSpec(r[2], MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(r[3], MeasureSpec.EXACTLY),
            )
        }
        setMeasuredDimension(width, WidgetPageGeometry.height(rects) + paddingTop + paddingBottom)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        val inner = width - paddingLeft - paddingRight
        rects.forEachIndexed { i, rect ->
            val child = getChildAt(i) ?: return@forEachIndexed
            val left = paddingLeft + if (rtl) inner - rect[0] - rect[2] else rect[0]
            val top = paddingTop + rect[1]
            child.layout(left, top, left + rect[2], top + rect[3])
            reportSize(child, rect[2], rect[3])
        }
    }

    // Tells the widget its size in dp, so it picks the matching design.
    private fun reportSize(child: View, width: Int, height: Int) {
        val host = child as? AppWidgetHostView ?: return
        val key = width.toLong() shl 32 or height.toLong()
        if (reported[host.appWidgetId] == key) return
        reported[host.appWidgetId] = key
        val density = resources.displayMetrics.density
        val widthDp = (width / density).roundToInt()
        val heightDp = (height / density).roundToInt()
        host.post {
            try {
                @Suppress("DEPRECATION")
                host.updateAppWidgetSize(Bundle(), widthDp, heightDp, widthDp, heightDp)
            } catch (e: RuntimeException) {
                Log.w("BLWidget", "Could not update size of page widget ${host.appWidgetId}", e)
            }
        }
    }
}
