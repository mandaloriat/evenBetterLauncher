package app.olauncher.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * One widget on a widget page. [columns] is 1 (half the width) or 2 (the whole width),
 * [rows] is 1 or 2 units high. Small, wide, tall and large are the four combinations.
 */
data class PageWidget(val id: Int, val columns: Int = 2, val rows: Int = 1)

/** A page of widgets to the left of Home, laid out in two columns in order. */
data class WidgetPage(val widgets: List<PageWidget> = emptyList()) {
    companion object {
        fun listToJson(pages: List<WidgetPage>): String = JSONArray().apply {
            pages.forEach { page ->
                put(JSONArray().apply {
                    page.widgets.forEach { put(JSONObject().put("id", it.id).put("columns", it.columns).put("rows", it.rows)) }
                })
            }
        }.toString()

        fun listFromJson(json: String?): List<WidgetPage> {
            if (json.isNullOrBlank()) return emptyList()
            return runCatching {
                val pages = JSONArray(json)
                List(pages.length()) { p ->
                    val widgets = pages.getJSONArray(p)
                    WidgetPage(List(widgets.length()) { w ->
                        val item = widgets.getJSONObject(w)
                        PageWidget(
                            item.getInt("id"),
                            item.optInt("columns", 2).coerceIn(1, 2),
                            item.optInt("rows", 1).coerceIn(1, 2),
                        )
                    })
                }
            }.getOrDefault(emptyList())
        }
    }
}

/** Edits on the page list. Each returns a new list; there is always at least one page. */
object WidgetPages {
    fun normalized(pages: List<WidgetPage>): List<WidgetPage> = pages.ifEmpty { listOf(WidgetPage()) }

    fun pageOf(pages: List<WidgetPage>, id: Int): Int = pages.indexOfFirst { page -> page.widgets.any { it.id == id } }

    fun add(pages: List<WidgetPage>, pageIndex: Int, widget: PageWidget): List<WidgetPage> {
        val list = normalized(pages).toMutableList()
        val index = pageIndex.coerceIn(0, list.lastIndex)
        list[index] = WidgetPage(list[index].widgets + widget)
        return list
    }

    fun remove(pages: List<WidgetPage>, id: Int): List<WidgetPage> =
        normalized(pages).map { page -> WidgetPage(page.widgets.filterNot { it.id == id }) }

    fun resize(pages: List<WidgetPage>, id: Int, columns: Int, rows: Int): List<WidgetPage> =
        normalized(pages).map { page ->
            WidgetPage(page.widgets.map { if (it.id == id) it.copy(columns = columns, rows = rows) else it })
        }

    /** Moves a widget one place earlier (offset -1) or later (+1) on its page. */
    fun move(pages: List<WidgetPage>, id: Int, offset: Int): List<WidgetPage> =
        normalized(pages).map { page ->
            val from = page.widgets.indexOfFirst { it.id == id }
            val to = from + offset
            if (from < 0 || to !in page.widgets.indices) page
            else WidgetPage(page.widgets.toMutableList().apply { add(to, removeAt(from)) })
        }

    /** Moves a widget to the end of another page. */
    fun moveToPage(pages: List<WidgetPage>, id: Int, target: Int): List<WidgetPage> {
        val list = normalized(pages)
        val widget = list.flatMap { it.widgets }.firstOrNull { it.id == id } ?: return list
        if (target !in list.indices || pageOf(list, id) == target) return list
        return add(remove(list, id), target, widget)
    }

    fun addPage(pages: List<WidgetPage>): List<WidgetPage> = normalized(pages) + WidgetPage()

    /** Deletes an empty page; the last page always stays. */
    fun deletePage(pages: List<WidgetPage>, index: Int): List<WidgetPage> {
        val list = normalized(pages)
        if (list.size < 2 || index !in list.indices || list[index].widgets.isNotEmpty()) return list
        return list.filterIndexed { i, _ -> i != index }
    }
}
