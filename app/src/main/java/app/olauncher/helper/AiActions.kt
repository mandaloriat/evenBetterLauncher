package app.olauncher.helper

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.os.Build
import android.os.Process
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import app.olauncher.R
import app.olauncher.data.Prefs

/**
 * Home icon actions that reach the AI app chosen in Settings: write, dictate, voice conversation.
 *
 * Each action opens one of the shortcuts the AI app publishes to Android, picked by its label
 * or chosen by the person. Without one, a voice conversation opens the app as an assistant and
 * the other actions open the app.
 */
internal object AiActions {
    // Stored as the icon slot's class name; the slot's package stays empty.
    private const val PREFIX = "garlic.ai."
    const val TARGET_AUTO = ""
    const val TARGET_APP = "app"
    const val TARGET_ASSISTANT = "assistant"
    private const val TAG = "GarlicAi"

    enum class Action(
        val id: String,
        @StringRes val label: Int,
        @DrawableRes val icon: Int,
        // Checked in order against the shortcut's label: the first keyword that matches wins.
        val keywords: List<String>,
        val excluded: List<String> = emptyList(),
    ) {
        WRITE("write", R.string.ai_action_write, R.drawable.ic_sc_chat,
            listOf("new chat", "nuova chat", "new conversation", "nuova conversazione", "chat", "ask", "chiedi")),
        DICTATE("dictate", R.string.ai_action_dictate, R.drawable.ic_sc_microphone,
            listOf("dictat", "dettat", "microphone", "microfono", "speech", "mic")),
        VOICE("voice", R.string.ai_action_voice, R.drawable.ic_sc_headphones,
            listOf("voice mode", "modalità vocale", "voice chat", "conversazione vocale", "live", "talk", "parla", "voice", "vocale"),
            excluded = listOf("dictat", "dettat", "microphone", "microfono")),
    }

    data class App(val pkg: String, val user: UserHandle, val label: String, val isDefaultAssistant: Boolean)

    sealed class Target {
        data class Shortcut(val id: String, val label: String) : Target()
        object Assistant : Target()
        object OpenApp : Target()
    }

    fun className(action: Action) = PREFIX + action.id

    fun actionOf(className: String?): Action? = Action.entries.firstOrNull { className == PREFIX + it.id }

    /** The shortcut id whose label best fits [action], or null. Labels are (id, label) pairs. */
    fun match(action: Action, labels: List<Pair<String, String>>): String? {
        val usable = labels.filter { (_, label) -> action.excluded.none { label.lowercase().contains(it) } }
        for (keyword in action.keywords) {
            usable.firstOrNull { (_, label) -> label.lowercase().contains(keyword) }?.let { return it.first }
        }
        return null
    }

    fun storedTarget(prefs: Prefs, action: Action): String = when (action) {
        Action.WRITE -> prefs.aiTargetWrite
        Action.DICTATE -> prefs.aiTargetDictate
        Action.VOICE -> prefs.aiTargetVoice
    }

    fun storeTarget(prefs: Prefs, action: Action, value: String) {
        when (action) {
            Action.WRITE -> prefs.aiTargetWrite = value
            Action.DICTATE -> prefs.aiTargetDictate = value
            Action.VOICE -> prefs.aiTargetVoice = value
        }
    }

    /** The app chosen in Settings, else the phone's default assistant when Android tells which it is. */
    fun app(context: Context, prefs: Prefs): App? {
        if (prefs.aiAppPackage.isNotEmpty()) {
            val user = getUserHandleFromString(context, prefs.aiAppUser)
            return App(prefs.aiAppPackage, user, prefs.aiAppLabel.ifEmpty { prefs.aiAppPackage }, false)
        }
        val pkg = defaultAssistant(context) ?: return null
        val label = runCatching {
            context.packageManager.getApplicationInfo(pkg, 0).loadLabel(context.packageManager).toString()
        }.getOrDefault(pkg)
        return App(pkg, Process.myUserHandle(), label, true)
    }

    private fun defaultAssistant(context: Context): String? {
        // The assistant chosen in Android settings. Some versions keep it out of reach of apps.
        val chosen = runCatching { Settings.Secure.getString(context.contentResolver, "assistant") }.getOrNull()
        chosen?.let { ComponentName.unflattenFromString(it)?.packageName }?.let { return it }
        val resolved = context.packageManager.resolveActivity(Intent(Intent.ACTION_ASSIST), PackageManager.MATCH_DEFAULT_ONLY)
        val pkg = resolved?.activityInfo?.packageName ?: return null
        // With several assistants and no default, Android answers with its own chooser.
        return pkg.takeIf { it != "android" && context.packageManager.getLaunchIntentForPackage(it) != null }
    }

    /** Shortcuts the AI app publishes; empty unless Garlic is the default launcher. */
    fun shortcuts(context: Context, app: App): List<ShortcutInfo> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) return emptyList()
        val launcher = context.getSystemService(LauncherApps::class.java) ?: return emptyList()
        return try {
            if (!launcher.hasShortcutHostPermission()) return emptyList()
            val query = LauncherApps.ShortcutQuery()
                .setPackage(app.pkg)
                .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC)
            launcher.getShortcuts(query, app.user).orEmpty().filter { it.isEnabled }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not read the shortcuts of ${app.pkg}", e)
            emptyList()
        }
    }

    /** (id, label) of each shortcut, as the person sees it. */
    fun labels(shortcuts: List<ShortcutInfo>): List<Pair<String, String>> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
            shortcuts.map { it.id to (it.longLabel ?: it.shortLabel)?.toString().orEmpty().ifEmpty { it.id } }
        } else emptyList()

    private fun assistantIntent(app: App) = Intent(Intent.ACTION_ASSIST).setPackage(app.pkg)

    fun opensAsAssistant(context: Context, app: App): Boolean =
        app.user == Process.myUserHandle() && context.packageManager.resolveActivity(assistantIntent(app), 0) != null

    /** What [action] opens now: the stored choice if it still exists, else the automatic one. */
    fun target(
        context: Context,
        prefs: Prefs,
        app: App,
        action: Action,
        shortcuts: List<ShortcutInfo> = shortcuts(context, app),
        stored: String = storedTarget(prefs, action),
    ): Target {
        val labels = labels(shortcuts)
        when (stored) {
            TARGET_APP -> return Target.OpenApp
            TARGET_ASSISTANT -> if (opensAsAssistant(context, app)) return Target.Assistant
            TARGET_AUTO -> Unit
            else -> labels.firstOrNull { it.first == stored }?.let { return Target.Shortcut(it.first, it.second) }
        }
        match(action, labels)?.let { id -> return Target.Shortcut(id, labels.first { it.first == id }.second) }
        if (action == Action.VOICE && opensAsAssistant(context, app)) return Target.Assistant
        return Target.OpenApp
    }

    /** Runs [action]. Returns false when no AI app is set or found, so the caller can point to Settings. */
    fun run(context: Context, prefs: Prefs, action: Action): Boolean {
        val app = app(context, prefs) ?: return false
        try {
            when (val target = target(context, prefs, app, action)) {
                is Target.Shortcut -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
                    context.getSystemService(LauncherApps::class.java)
                        ?.startShortcut(app.pkg, target.id, null, null, app.user)
                }
                Target.Assistant -> context.startActivity(assistantIntent(app).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                Target.OpenApp -> openApp(context, app)
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not run ${action.id} in ${app.pkg}", e)
            openApp(context, app)
        }
        return true
    }

    private fun openApp(context: Context, app: App) {
        val launcher = context.getSystemService(LauncherApps::class.java)
        val activity = launcher?.getActivityList(app.pkg, app.user)?.firstOrNull()
        if (activity == null) {
            context.showToast(context.getString(R.string.app_not_found))
            return
        }
        launcher.startMainActivity(activity.componentName, app.user, null, null)
    }
}
