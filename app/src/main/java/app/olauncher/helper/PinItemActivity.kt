package app.olauncher.helper

import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Intent
import android.content.pm.LauncherApps
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import app.olauncher.R
import app.olauncher.data.Constants
import app.olauncher.data.PageWidget
import app.olauncher.data.Prefs
import app.olauncher.data.WidgetPages

/**
 * Receives "add to Home screen" requests from other apps: pinned shortcuts and pinned widgets.
 *
 * A pinned widget goes to the end of the last widget page when the right swipe opens the widget
 * pages. Otherwise it takes the single Home widget slot, and when a widget is already on Home the
 * person is asked before it is replaced. As in Launcher3's PinWidgetFlowHandler, no configuration
 * activity is shown: the app that asked for the pin configures its own widget.
 */
class PinItemActivity : AppCompatActivity() {

    private var pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private var toPages = false
    private var replaceDialog: AlertDialog? = null

    private val bindWidgetLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val id = pendingWidgetId
            Log.d(WIDGET_TAG, "pin bind-permission result: code=${result.resultCode} id=$id")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && result.resultCode == Activity.RESULT_OK &&
                id != AppWidgetManager.INVALID_APPWIDGET_ID
            ) {
                acceptPinnedWidget(id)
            } else {
                discardWidget(id)
                finish()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            finish()
            return
        }

        val launcherApps = getSystemService(LauncherApps::class.java)
        val request = launcherApps?.getPinItemRequest(intent)
        if (request == null) {
            showToast(getString(R.string.invalid_pin_request))
            finish()
            return
        }
        pendingWidgetId = savedInstanceState?.getInt(KEY_PENDING_WIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        toPages = savedInstanceState?.getBoolean(KEY_TO_PAGES) ?: false

        when (request.requestType) {
            LauncherApps.PinItemRequest.REQUEST_TYPE_SHORTCUT -> {
                handleShortcutRequest(request)
                finish()
            }

            LauncherApps.PinItemRequest.REQUEST_TYPE_APPWIDGET ->
                // After a configuration change the bind result is still on its way: wait for it.
                if (pendingWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) handleWidgetRequest(request)

            else -> {
                showToast(getString(R.string.unknown_action_not_supported))
                finish()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_PENDING_WIDGET_ID, pendingWidgetId)
        outState.putBoolean(KEY_TO_PAGES, toPages)
    }

    override fun onDestroy() {
        replaceDialog?.setOnDismissListener(null)
        replaceDialog?.dismiss()
        replaceDialog = null
        super.onDestroy()
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun handleShortcutRequest(pinItemRequest: LauncherApps.PinItemRequest) {
        val shortcutInfo = pinItemRequest.shortcutInfo
        if (shortcutInfo != null) {
            val success = pinItemRequest.accept()
            val message = when (success) {
                true -> getString(R.string.shortcut_pinned_successfully)
                false -> getString(R.string.failed_to_pin_shortcut)
            }
            showToast(message)
        } else {
            showToast(getString(R.string.invalid_shortcut_info))
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun handleWidgetRequest(request: LauncherApps.PinItemRequest) {
        val info = request.getAppWidgetProviderInfo(this)
        if (info == null || !request.isValid) {
            showToast(getString(R.string.invalid_pin_request))
            finish()
            return
        }
        val prefs = Prefs(this)
        toPages = prefs.widgetPagesEnabled && prefs.swipeRightEnabled
        if (toPages) {
            bindPinnedWidget(info)
            return
        }
        val manager = AppWidgetManager.getInstance(this)
        val current = prefs.widgetId.takeIf { it != AppWidgetManager.INVALID_APPWIDGET_ID }
            ?.let { id -> runCatching { manager.getAppWidgetInfo(id) }.getOrNull() }
        if (!prefs.widgetEnabled || current == null) {
            bindPinnedWidget(info)
            return
        }

        var replacing = false
        replaceDialog = AlertDialog.Builder(this)
            .setTitle(R.string.widget)
            .setMessage(getString(R.string.widget_replace_confirm, current.loadLabel(packageManager), info.loadLabel(packageManager)))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                replacing = true
                bindPinnedWidget(info)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { if (!replacing) finish() }
            .show()
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun bindPinnedWidget(info: AppWidgetProviderInfo) {
        val id = try {
            AppWidgetHost(applicationContext, hostId()).allocateAppWidgetId()
        } catch (e: RuntimeException) {
            Log.w(WIDGET_TAG, "pin: could not allocate widget ID", e)
            showToast(getString(R.string.widget_bind_failed))
            finish()
            return
        }
        pendingWidgetId = id

        val allowed = try {
            AppWidgetManager.getInstance(this).bindAppWidgetIdIfAllowed(id, info.profile, info.provider, null)
        } catch (e: Exception) {
            false
        }
        Log.d(WIDGET_TAG, "pin: provider=${info.provider} id=$id allowed=$allowed")
        if (allowed) {
            acceptPinnedWidget(id)
            return
        }
        try {
            bindWidgetLauncher.launch(Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, info.profile)
            })
        } catch (e: Exception) {
            Log.w(WIDGET_TAG, "pin: could not ask for the bind permission", e)
            discardWidget(id)
            showToast(getString(R.string.widget_bind_failed))
            finish()
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun acceptPinnedWidget(id: Int) {
        // Read again from the intent: it survives a configuration change during the bind dialog.
        val request = getSystemService(LauncherApps::class.java)?.getPinItemRequest(intent)
        val accepted = request != null && try {
            request.isValid && request.accept(Bundle().apply { putInt(AppWidgetManager.EXTRA_APPWIDGET_ID, id) })
        } catch (e: Exception) {
            Log.w(WIDGET_TAG, "pin: accept failed for id=$id", e)
            false
        }
        val info = if (accepted) AppWidgetManager.getInstance(this).getAppWidgetInfo(id) else null
        if (info == null) {
            discardWidget(id)
            showToast(getString(R.string.widget_bind_failed))
            finish()
            return
        }

        val prefs = Prefs(this)
        pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        if (toPages) {
            val pages = WidgetPages.normalized(prefs.widgetPages)
            val gap = 8.dpToPx()
            val column = WidgetPageGeometry.columnWidth(resources.displayMetrics.widthPixels - 24.dpToPx(), gap)
            val (columns, rows) = WidgetPageGeometry.defaultSpan(info, column)
            prefs.widgetPages = WidgetPages.add(pages, pages.lastIndex, PageWidget(id, columns, rows))
            Log.d(WIDGET_TAG, "pin: placed widget id=$id on page ${pages.size}")
            showToast(getString(R.string.widget_added_to_page, pages.size))
            finish()
            return
        }

        // Same bookkeeping as choosing a widget in Settings: Home renders it on its next resume.
        val old = prefs.widgetId
        if (old != AppWidgetManager.INVALID_APPWIDGET_ID && old != id) {
            try {
                AppWidgetHost(applicationContext, Constants.WIDGET_HOST_ID).deleteAppWidgetId(old)
            } catch (e: Exception) {
                Log.w(WIDGET_TAG, "pin: could not delete old widget id=$old", e)
            }
        }
        prefs.widgetId = id
        prefs.adoptRestoredWidgetSize(id)
        prefs.widgetProviderPackage = info.provider.packageName
        prefs.widgetProviderClass = info.provider.className
        prefs.widgetEnabled = true
        Log.d(WIDGET_TAG, "pin: placed widget id=$id provider=${info.provider}")
        showToast(getString(R.string.widget_added))
        finish()
    }

    private fun hostId() = if (toPages) Constants.WIDGET_PAGES_HOST_ID else Constants.WIDGET_HOST_ID

    private fun discardWidget(id: Int) {
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return
        try {
            AppWidgetHost(applicationContext, hostId()).deleteAppWidgetId(id)
        } catch (e: Exception) {
            Log.w(WIDGET_TAG, "pin: could not discard widget id=$id", e)
        }
        if (pendingWidgetId == id) pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    }

    private companion object {
        const val WIDGET_TAG = "BLWidget"
        const val KEY_PENDING_WIDGET_ID = "pin_pending_widget_id"
        const val KEY_TO_PAGES = "pin_to_widget_pages"
    }
}
