package app.olauncher

import android.content.Context
import android.os.Process
import app.olauncher.data.Prefs
import app.olauncher.helper.AiActions
import app.olauncher.helper.AiActions.Action

fun runAiActionsRegression(context: Context) {
    // Shortcut labels pick the target of each action; dictation never counts as a voice conversation.
    val claudeLike = listOf("chat" to "New chat", "dictation" to "Voice dictation", "mode" to "Voice mode")
    check(AiActions.match(Action.WRITE, claudeLike) == "chat")
    check(AiActions.match(Action.DICTATE, claudeLike) == "dictation")
    check(AiActions.match(Action.VOICE, claudeLike) == "mode") { "Voice matched ${AiActions.match(Action.VOICE, claudeLike)}" }
    val dictationOnly = listOf("d" to "Start dictation")
    check(AiActions.match(Action.VOICE, dictationOnly) == null) { "Dictation was taken for a voice conversation" }
    check(AiActions.match(Action.DICTATE, dictationOnly) == "d")
    val italian = listOf("a" to "Nuova chat", "b" to "Modalità vocale")
    check(AiActions.match(Action.WRITE, italian) == "a" && AiActions.match(Action.VOICE, italian) == "b")
    check(AiActions.match(Action.DICTATE, italian) == null)
    check(AiActions.match(Action.WRITE, emptyList()) == null)

    // The icon slot stores the action as its class name.
    Action.entries.forEach { check(AiActions.actionOf(AiActions.className(it)) == it) }
    check(AiActions.actionOf("app.olauncher.MainActivity") == null && AiActions.actionOf(null) == null)

    // The app chosen in Settings wins over the default assistant, and targets are stored per action.
    val prefs = Prefs(context)
    val saved = listOf(prefs.aiAppPackage, prefs.aiAppUser, prefs.aiAppLabel, prefs.aiTargetWrite, prefs.aiTargetDictate, prefs.aiTargetVoice)
    try {
        prefs.aiAppPackage = context.packageName
        prefs.aiAppUser = Process.myUserHandle().toString()
        prefs.aiAppLabel = "Chosen"
        val app = AiActions.app(context, prefs)
        check(app != null && app.pkg == context.packageName && app.label == "Chosen" && !app.isDefaultAssistant) { "Chosen app: $app" }
        AiActions.storeTarget(prefs, Action.VOICE, AiActions.TARGET_APP)
        AiActions.storeTarget(prefs, Action.DICTATE, "dictation")
        check(AiActions.storedTarget(prefs, Action.VOICE) == AiActions.TARGET_APP)
        check(AiActions.storedTarget(prefs, Action.DICTATE) == "dictation" && AiActions.storedTarget(prefs, Action.WRITE) == "")
        // A stored shortcut the app no longer offers falls back to the automatic choice.
        check(AiActions.target(context, prefs, app!!, Action.DICTATE, emptyList()) == AiActions.Target.OpenApp)
        check(AiActions.target(context, prefs, app, Action.VOICE, emptyList()) == AiActions.Target.OpenApp)
    } finally {
        prefs.aiAppPackage = saved[0]; prefs.aiAppUser = saved[1]; prefs.aiAppLabel = saved[2]
        prefs.aiTargetWrite = saved[3]; prefs.aiTargetDictate = saved[4]; prefs.aiTargetVoice = saved[5]
    }
}
