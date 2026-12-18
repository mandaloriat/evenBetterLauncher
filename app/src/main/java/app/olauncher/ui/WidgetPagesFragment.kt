package app.olauncher.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.GestureDetector
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatButton
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.ViewCompat
import androidx.core.view.isEmpty
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.setPadding
import androidx.core.view.updatePadding
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import app.olauncher.R
import app.olauncher.data.Constants
import app.olauncher.data.PageWidget
import app.olauncher.data.Prefs
import app.olauncher.data.WidgetPage
import app.olauncher.data.WidgetPages
import app.olauncher.databinding.DialogListPickerBinding
import app.olauncher.databinding.FragmentWidgetPagesBinding
import app.olauncher.helper.FontHelper
import app.olauncher.helper.ResizableWidgetHostView
import app.olauncher.helper.WidgetFlowLayout
import app.olauncher.helper.WidgetPageGeometry
import app.olauncher.helper.dpToPx
import app.olauncher.helper.getColorFromAttr
import app.olauncher.helper.showToast
import kotlin.math.abs

/** Pages of widgets to the left of Home. A swipe to the right on Home opens them; page 1 comes first. */
class WidgetPagesFragment : Fragment() {
    private var _binding: FragmentWidgetPagesBinding? = null
    private val binding get() = _binding!!
    private lateinit var prefs: Prefs
    private lateinit var manager: AppWidgetManager
    private lateinit var host: AppWidgetHost
    private val hostViews = HashMap<Int, AppWidgetHostView>()
    private var pages: List<WidgetPage> = WidgetPages.normalized(emptyList())
    private val adapter = PagesAdapter()
    private val snap = PagerSnapHelper()
    private var currentPage = 0
    private var pendingId = AppWidgetManager.INVALID_APPWIDGET_ID
    private var pendingPage = 0
    private var dialog: AlertDialog? = null

    private val bindLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) afterBound() else discardPending()
    }

    private val configureLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) placePending() else discardPending()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(requireContext())
        manager = AppWidgetManager.getInstance(requireContext().applicationContext)
        host = object : AppWidgetHost(requireContext().applicationContext, Constants.WIDGET_PAGES_HOST_ID) {
            override fun onCreateView(context: Context, appWidgetId: Int, info: AppWidgetProviderInfo) =
                ResizableWidgetHostView(context)
        }
        savedInstanceState?.let {
            pendingId = it.getInt(KEY_PENDING_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            pendingPage = it.getInt(KEY_PENDING_PAGE, 0)
            currentPage = it.getInt(KEY_PAGE, 0)
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentWidgetPagesBinding.inflate(inflater, container, false)
        val list = binding.widgetPagesList
        // Reversed: page 1 sits at the right, next to Home, and the deeper pages follow to the left.
        list.layoutManager = LinearLayoutManager(requireContext(), RecyclerView.HORIZONTAL, true)
        list.adapter = adapter
        list.setItemViewCacheSize(MAX_CACHED_PAGES)
        snap.attachToRecyclerView(list)
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState != RecyclerView.SCROLL_STATE_IDLE) return
                val view = snap.findSnapView(recyclerView.layoutManager ?: return) ?: return
                currentPage = recyclerView.getChildAdapterPosition(view).coerceAtLeast(0)
                renderDots()
            }
        })
        list.addOnItemTouchListener(backToHomeGesture(requireContext()))
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, windowInsets ->
            val bars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            list.updatePadding(top = bars.top, bottom = bars.bottom)
            binding.widgetPageDots.updatePadding(bottom = bars.bottom + 12.dpToPx())
            windowInsets
        }
        return binding.root
    }

    // There are a few pages, and any edit can change every page's footer.
    @SuppressLint("NotifyDataSetChanged")
    override fun onStart() {
        super.onStart()
        try {
            host.startListening()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not start listening for page widgets", e)
        }
        pages = WidgetPages.normalized(prefs.widgetPages)
        currentPage = currentPage.coerceIn(0, pages.lastIndex)
        adapter.notifyDataSetChanged()
        binding.widgetPagesList.scrollToPosition(currentPage)
        renderDots()
    }

    override fun onStop() {
        super.onStop()
        try {
            host.stopListening()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not stop listening for page widgets", e)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_PENDING_ID, pendingId)
        outState.putInt(KEY_PENDING_PAGE, pendingPage)
        outState.putInt(KEY_PAGE, currentPage)
    }

    override fun onDestroyView() {
        dialog?.dismiss()
        dialog = null
        hostViews.values.forEach { (it.parent as? ViewGroup)?.removeView(it) }
        hostViews.clear()
        binding.widgetPagesList.adapter = null
        _binding = null
        super.onDestroyView()
    }

    // On page 1 a fling back toward Home closes the pages.
    private fun backToHomeGesture(context: Context): RecyclerView.OnItemTouchListener {
        var armed = false
        val minimumVelocity = MIN_FLING_DP * context.resources.displayMetrics.density
        val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                if (!armed || velocityX > -minimumVelocity || abs(velocityX) < abs(velocityY) * 1.5f) return false
                armed = false
                goHome()
                return true
            }
        })
        return object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                if (e.actionMasked == MotionEvent.ACTION_DOWN) armed = !rv.canScrollHorizontally(1)
                detector.onTouchEvent(e)
                return false
            }
        }
    }

    private fun goHome() {
        val nav = findNavController()
        if (nav.currentDestination?.id == R.id.widgetPagesFragment) nav.popBackStack()
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun save(updated: List<WidgetPage>) {
        prefs.widgetPages = updated
        pages = WidgetPages.normalized(updated)
        currentPage = currentPage.coerceIn(0, pages.lastIndex)
        if (_binding == null) return
        adapter.notifyDataSetChanged()
        renderDots()
    }

    private fun renderDots() {
        val dots = _binding?.widgetPageDots ?: return
        dots.removeAllViews()
        dots.isVisible = pages.size > 1
        val color = requireContext().getColorFromAttr(R.attr.primaryColor)
        pages.indices.forEach { index ->
            val dot = View(requireContext()).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(color)
                }
                alpha = if (index == currentPage) 1f else 0.35f
            }
            val size = 6.dpToPx()
            dots.addView(dot, LinearLayout.LayoutParams(size, size).apply { marginStart = 4.dpToPx(); marginEnd = 4.dpToPx() })
        }
    }

    private fun hostView(id: Int): AppWidgetHostView? {
        hostViews[id]?.let { return it }
        // A widget whose app is gone, or whose work profile is paused, stays saved but is not shown.
        val info = manager.getAppWidgetInfo(id) ?: return null
        // The application context, as on Home: the activity's inflater swaps framework views for
        // AppCompat ones, which RemoteViews refuses ("Couldn't add widget").
        val view = try {
            host.createView(requireContext().applicationContext, id, info)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not create page widget $id", e)
            return null
        }
        view.setOnLongClickListener {
            showWidgetMenu(id)
            true
        }
        hostViews[id] = view
        return view
    }

    private fun columnWidth(): Int {
        val width = _binding?.widgetPagesList?.width?.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        return WidgetPageGeometry.columnWidth(width - 2 * PAGE_PADDING_DP.dpToPx(), GAP_DP.dpToPx())
    }

    // ---- Editing ----

    private fun showWidgetMenu(id: Int) {
        val page = WidgetPages.pageOf(pages, id)
        if (page < 0) return
        val widgets = pages[page].widgets
        val index = widgets.indexOfFirst { it.id == id }
        val widget = widgets[index]
        val label = manager.getAppWidgetInfo(id)?.loadLabel(requireContext().packageManager) ?: getString(R.string.widget)
        showOptions(label) { list, dialog ->
            fun action(text: String, icon: Int = 0, reserveIcon: Boolean = false, block: () -> Unit) =
                addAction(list, text, icon, reserveIcon) {
                    dialog.dismiss()
                    block()
                }
            for ((res, span) in SIZES) {
                val current = widget.columns == span.first && widget.rows == span.second
                action(getString(res), if (current) R.drawable.ic_check else 0, reserveIcon = true) {
                    save(WidgetPages.resize(pages, id, span.first, span.second))
                }
            }
            if (index > 0) action(getString(R.string.widget_move_earlier)) { save(WidgetPages.move(pages, id, -1)) }
            if (index < widgets.lastIndex) action(getString(R.string.widget_move_later)) { save(WidgetPages.move(pages, id, 1)) }
            pages.indices.filter { it != page }.forEach { target ->
                action(getString(R.string.widget_move_to_page, target + 1)) { save(WidgetPages.moveToPage(pages, id, target)) }
            }
            action(getString(R.string.widget_remove), R.drawable.ic_delete) { removeWidget(id) }
        }
    }

    private fun removeWidget(id: Int) {
        save(WidgetPages.remove(pages, id))
        deleteWidgetId(id)
        requireContext().showToast(R.string.widget_removed)
    }

    private fun deleteWidgetId(id: Int) {
        hostViews.remove(id)?.let { (it.parent as? ViewGroup)?.removeView(it) }
        try {
            host.deleteAppWidgetId(id)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not delete page widget $id", e)
        }
    }

    private fun addPage() {
        save(WidgetPages.addPage(pages))
        currentPage = pages.lastIndex
        renderDots()
        binding.widgetPagesList.smoothScrollToPosition(currentPage)
    }

    // A page that looks empty may still hold widgets that cannot show; deleting it deletes them too.
    private fun deletePage(index: Int) {
        val hidden = pages.getOrNull(index)?.widgets.orEmpty()
        var updated = pages
        hidden.forEach {
            updated = WidgetPages.remove(updated, it.id)
            deleteWidgetId(it.id)
        }
        save(WidgetPages.deletePage(updated, index))
    }

    // ---- Adding a widget: pick, bind, configure, place ----

    private fun pickWidget(page: Int) {
        if (dialog?.isShowing == true) return
        // The picker state is shared with Settings, so its preview cache exists once.
        val state = ViewModelProvider(requireActivity())[WidgetPickerState::class.java]
        dialog = showWidgetPicker(layoutInflater, manager, state, prefs, onDismiss = {}, space = null) { info ->
            val id = try {
                host.allocateAppWidgetId()
            } catch (e: RuntimeException) {
                Log.w(TAG, "Could not allocate a page widget id", e)
                requireContext().showToast(R.string.widget_bind_failed)
                return@showWidgetPicker
            }
            pendingId = id
            pendingPage = page
            val allowed = try {
                manager.bindAppWidgetIdIfAllowed(id, info.profile, info.provider, null)
            } catch (e: RuntimeException) {
                false
            }
            if (allowed) {
                afterBound()
                return@showWidgetPicker
            }
            try {
                bindLauncher.launch(Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).apply {
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, info.profile)
                })
            } catch (e: RuntimeException) {
                Log.w(TAG, "Could not ask for the bind permission", e)
                discardPending()
                requireContext().showToast(R.string.widget_bind_failed)
            }
        }
    }

    private fun afterBound() {
        val info = manager.getAppWidgetInfo(pendingId) ?: return discardPending()
        val configure = info.configure ?: return placePending()
        // A widget that marks its setup optional and reconfigurable can be placed straight away.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val optional = AppWidgetProviderInfo.WIDGET_FEATURE_CONFIGURATION_OPTIONAL or
                AppWidgetProviderInfo.WIDGET_FEATURE_RECONFIGURABLE
            if (info.widgetFeatures and optional == optional) return placePending()
        }
        try {
            configureLauncher.launch(Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE).apply {
                component = configure
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, pendingId)
            })
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not open the widget's configuration", e)
            placePending()
        }
    }

    private fun placePending() {
        val id = pendingId
        val info = manager.getAppWidgetInfo(id)
        if (info == null) {
            discardPending()
            requireContext().showToast(R.string.widget_bind_failed)
            return
        }
        val (columns, rows) = WidgetPageGeometry.defaultSpan(info, columnWidth())
        pendingId = AppWidgetManager.INVALID_APPWIDGET_ID
        save(WidgetPages.add(pages, pendingPage, PageWidget(id, columns, rows)))
        requireContext().showToast(R.string.widget_added)
    }

    private fun discardPending() {
        val id = pendingId
        pendingId = AppWidgetManager.INVALID_APPWIDGET_ID
        if (id != AppWidgetManager.INVALID_APPWIDGET_ID) deleteWidgetId(id)
    }

    // ---- Views ----

    private inner class PagesAdapter : RecyclerView.Adapter<PageHolder>() {
        override fun getItemCount() = pages.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = PageHolder(parent.context)
        override fun onBindViewHolder(holder: PageHolder, position: Int) = holder.bind(position)
    }

    private inner class PageHolder(context: Context) : RecyclerView.ViewHolder(NestedScrollView(context)) {
        private val flow = WidgetFlowLayout(context).apply { gap = GAP_DP.dpToPx() }
        private val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        init {
            val scroll = itemView as NestedScrollView
            scroll.layoutParams = RecyclerView.LayoutParams(RecyclerView.LayoutParams.MATCH_PARENT, RecyclerView.LayoutParams.MATCH_PARENT)
            scroll.isVerticalScrollBarEnabled = false
            scroll.isFillViewport = true
            val column = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutDirection = context.resources.configuration.layoutDirection
                val padding = PAGE_PADDING_DP.dpToPx()
                setPadding(padding, padding, padding, BOTTOM_ROOM_DP.dpToPx())
            }
            column.addView(flow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            column.addView(footer, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = GAP_DP.dpToPx()
            })
            scroll.addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        fun bind(index: Int) {
            val page = pages.getOrNull(index) ?: return
            flow.removeAllViews()
            for (widget in page.widgets) {
                val view = hostView(widget.id) ?: continue
                (view.parent as? ViewGroup)?.removeView(view)
                view.tag = widget
                flow.addView(view)
            }
            footer.removeAllViews()
            addFooterAction(getString(R.string.widget_choose)) { pickWidget(index) }
            addFooterAction(getString(R.string.widget_page_new)) { addPage() }
            if (flow.isEmpty() && pages.size > 1) addFooterAction(getString(R.string.widget_page_delete)) { deletePage(index) }
        }

        private fun addFooterAction(label: String, onClick: () -> Unit) {
            val action = AppCompatTextView(footer.context).apply {
                text = label
                textSize = 15f
                FontHelper.applyTo(this)
                gravity = Gravity.CENTER
                maxLines = 2
                minHeight = 48.dpToPx()
                setPadding(8.dpToPx())
                setTextColor(context.getColorFromAttr(R.attr.primaryColorTrans80))
                setOnClickListener { onClick() }
            }
            footer.addView(action, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    private fun showOptions(title: CharSequence, populate: (LinearLayout, AlertDialog) -> Unit) {
        val picker = DialogListPickerBinding.inflate(layoutInflater)
        picker.pickerTitle.text = title
        picker.pickerTitle.isVisible = true
        ViewCompat.setAccessibilityHeading(picker.pickerTitle, true)
        val options = AlertDialog.Builder(requireContext()).setView(picker.root).create()
        options.window?.setBackgroundDrawableResource(android.R.color.transparent)
        populate(picker.pickerList, options)
        dialog?.dismiss()
        dialog = options
        options.show()
    }

    private fun addAction(list: LinearLayout, label: String, icon: Int, reserveIcon: Boolean, onClick: () -> Unit) {
        val row = AppCompatButton(list.context, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
            text = label
            textSize = 16f
            FontHelper.applyTo(this)
            isAllCaps = false
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            minimumHeight = 52.dpToPx()
            setPaddingRelative(10.dpToPx(), 8.dpToPx(), 10.dpToPx(), 8.dpToPx())
            val color = context.getColorFromAttr(R.attr.primaryColor)
            setTextColor(color)
            val drawable = when {
                icon != 0 -> ContextCompat.getDrawable(context, icon)?.mutate()?.apply { setTint(color) }
                reserveIcon -> Color.TRANSPARENT.toDrawable()
                else -> null
            }
            if (drawable != null) {
                drawable.setBounds(0, 0, 20.dpToPx(), 20.dpToPx())
                setCompoundDrawablesRelative(drawable, null, null, null)
                compoundDrawablePadding = 14.dpToPx()
            }
            setOnClickListener { onClick() }
        }
        list.addView(row, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private companion object {
        const val TAG = "BLWidget"
        const val KEY_PENDING_ID = "widget_pages_pending_id"
        const val KEY_PENDING_PAGE = "widget_pages_pending_page"
        const val KEY_PAGE = "widget_pages_page"
        const val PAGE_PADDING_DP = 12
        const val GAP_DP = 8
        const val BOTTOM_ROOM_DP = 40
        const val MIN_FLING_DP = 400f
        const val MAX_CACHED_PAGES = 8
        val SIZES = listOf(
            R.string.widget_size_small to (1 to 1),
            R.string.widget_size_wide to (2 to 1),
            R.string.widget_size_tall to (1 to 2),
            R.string.widget_size_large to (2 to 2),
        )
    }
}
