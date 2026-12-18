package app.olauncher

import android.content.Context
import app.olauncher.data.PageWidget
import app.olauncher.data.Prefs
import app.olauncher.data.WidgetPage
import app.olauncher.data.WidgetPages
import app.olauncher.helper.WidgetPageGeometry

fun runWidgetPagesRegression(context: Context) {
    val prefs = Prefs(context)
    val previous = prefs.widgetPages
    try {
        // Storage: survives a round trip, rejects junk, and always yields one page to show.
        check(WidgetPages.normalized(prefs.apply { widgetPages = emptyList() }.widgetPages) == listOf(WidgetPage()))
        val stored = listOf(WidgetPage(listOf(PageWidget(7, 1, 2), PageWidget(8))), WidgetPage())
        prefs.widgetPages = stored
        check(prefs.widgetPages == stored) { "Widget pages did not survive storage: ${prefs.widgetPages}" }
        check(WidgetPage.listFromJson("not json").isEmpty())
        check(WidgetPage.listFromJson("""[[{"id":3,"columns":9,"rows":0}]]""").single().widgets.single() == PageWidget(3, 2, 1))

        // Editing
        var pages = WidgetPages.add(emptyList(), 0, PageWidget(1, 1, 1))
        pages = WidgetPages.add(pages, 0, PageWidget(2, 2, 1))
        pages = WidgetPages.add(pages, 5, PageWidget(3, 1, 2))
        check(pages.single().widgets.map { it.id } == listOf(1, 2, 3)) { "Adding past the last page must land on it: $pages" }
        pages = WidgetPages.move(pages, 3, -1)
        check(pages.single().widgets.map { it.id } == listOf(1, 3, 2))
        check(WidgetPages.move(pages, 1, -1) == pages) { "The first widget cannot move earlier" }
        pages = WidgetPages.resize(pages, 1, 2, 2)
        check(pages.single().widgets.first() == PageWidget(1, 2, 2))
        pages = WidgetPages.addPage(pages)
        pages = WidgetPages.moveToPage(pages, 3, 1)
        check(pages.map { page -> page.widgets.map { it.id } } == listOf(listOf(1, 2), listOf(3)))
        check(WidgetPages.pageOf(pages, 3) == 1 && WidgetPages.pageOf(pages, 99) == -1)
        check(WidgetPages.deletePage(pages, 1) == pages) { "A page with widgets must not be deleted" }
        pages = WidgetPages.deletePage(WidgetPages.remove(pages, 3), 1)
        check(pages.size == 1 && WidgetPages.deletePage(pages, 0) == pages) { "The last page must stay" }

        // Geometry: two columns, a full-width widget starts below both, a half one fills the shorter column.
        val width = 400
        val gap = 8
        val column = WidgetPageGeometry.columnWidth(width, gap)
        val unit = WidgetPageGeometry.unitHeight(column)
        check(column == 196 && unit == 223) { "Unexpected cell: $column × $unit" }
        val rects = WidgetPageGeometry.place(
            listOf(PageWidget(1, 1, 2), PageWidget(2, 1, 1), PageWidget(3, 1, 1), PageWidget(4, 2, 1)),
            width, gap,
        ).map { it.toList() }
        val tall = 2 * unit + gap
        check(rects == listOf(
            listOf(0, 0, column, tall),
            listOf(column + gap, 0, column, unit),
            listOf(column + gap, unit + gap, column, unit),
            listOf(0, tall + gap, width, unit),
        )) { "Unexpected placement: $rects" }
        check(WidgetPageGeometry.height(WidgetPageGeometry.place(listOf(PageWidget(1, 2, 1)), width, gap)) == unit)
        check(WidgetPageGeometry.height(emptyList()) == 0)
    } finally {
        prefs.widgetPages = previous
    }
}
