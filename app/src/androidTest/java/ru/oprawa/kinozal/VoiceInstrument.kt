package ru.oprawa.kinozal

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.SystemClock
import android.speech.RecognizerIntent
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.tv.material3.MaterialTheme
import java.util.concurrent.atomic.AtomicInteger


/** Exercises the running TV UI. Only the speech activity's result is synthetic. */
class VoiceInstrument : Instrumentation() {
    private var stage = "guest session"
    private var pauseMs = 0L
    private var scenario: String? = null

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        pauseMs = arguments?.getString("pauseMs")?.toLongOrNull()?.coerceIn(0, 5000) ?: 0L
        scenario = arguments?.getString("screen")
        start()
    }

    override fun onStart() {
        try {
            val app = targetContext
            check(app.packageName == "ru.oprawa.kinozal")
            check(listOf("session.bin", "session.bin.bak").none { File(app.noBackupFilesDir, it).exists() })
            if(scenario == "privacy") {
                stage = "isolated guest storage"
                checkPrivacy()
                finish(Activity.RESULT_OK,output("PASS privacy with isolated test preferences"))
                return
            }
            stage = "launch"
            val automation = requireNotNull(uiAutomation)
            automation.serviceInfo = requireNotNull(automation.serviceInfo).apply {
                flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
            val activity = startActivitySync(Intent(Intent.ACTION_MAIN)
                .setClassName(app, app.packageName + ".MainActivity")
                .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            await("home") { node { it.text?.toString() in setOf("Главная", "Для вас") } != null }
            if(scenario == "archive") {
                archiveScreen(activity as MainActivity)
                finish(Activity.RESULT_OK, output("PASS real recording from stale live card"))
                return
            }
            if(scenario == "sync") {
                accountScreen(activity as MainActivity)
                finish(Activity.RESULT_OK, output("PASS account UI with simulated feed statuses"))
                return
            }
            key(KeyEvent.KEYCODE_DPAD_LEFT)
            key(KeyEvent.KEYCODE_DPAD_UP)
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("microphone focused") { microphone() }

            val spoken = "Сливки шоу"
            speech(Activity.RESULT_OK, spoken)
            await("Cyrillic text") { phrase(spoken, false) != null }
            await("automatic search", 35000) {
                node { it.text?.toString() in setOf("Каналы", "Видео", "Плейлисты") } != null
            }
            // Android can replace the host while the external recognizer owns focus.
            // Keep the phrase and results in memory and do not send a second request.
            if(scenario == "recreate") {
                runOnMainSync { activity.recreate() }
                await("previous activity destroyed") { activity.isDestroyed }
                await("search restored on recreation") {
                    phrase(spoken,false) != null && node { it.text?.toString() == "Видео" } != null
                }
            }
            // Some searches have an extra row of result categories above the first card.
            val hasTabs = node { it.text?.toString() == "Каналы" || it.text?.toString() == "Плейлисты" } != null
            key(KeyEvent.KEYCODE_DPAD_UP)
            if (hasTabs) key(KeyEvent.KEYCODE_DPAD_UP)
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("editable speech result") { phrase(spoken, true) != null }
            val edited = "$spoken кот"
            stage = "correct phrase"
            val edit = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, edited)
            }
            check(phrase(spoken, true)?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, edit) == true)
            await("changed text") { phrase(edited, true) != null }
            SystemClock.sleep(650)
            key(KeyEvent.KEYCODE_BACK)
            await("keyboard dismissed") { phrase(edited, false) != null }
            key(KeyEvent.KEYCODE_DPAD_LEFT)
            await("return to microphone") { microphone() }
            speech(Activity.RESULT_CANCELED, "Игнорировать ответ")
            await("cancel preserves edited text and focus") { microphone() && phrase(edited, false) != null }
            // A stale pending request can leave the old text intact while swallowing the next OK.
            speech(RecognizerIntent.RESULT_NO_MATCH, "")
            await("voice retry after no match") {
                microphone() && phrase(edited, false) != null &&
                    node { it.text?.toString()?.contains("разобрать речь") == true } != null
            }
            speech(RecognizerIntent.RESULT_AUDIO_ERROR, "")
            await("audio error offers keyboard") {
                node { it.text?.toString()?.contains("Микрофон недоступен") == true } != null
            }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("editable after audio error") { phrase(edited, true) != null }
            finish(Activity.RESULT_OK, output("PASS voice UI with synthetic recognition results"))
        } catch (failure: Throwable) {
            val line = failure.stackTrace.firstOrNull { it.fileName == "VoiceInstrument.kt" }?.lineNumber
            val where = failure.stackTrace.firstOrNull { it.fileName == "PrivacyChecks.kt" }?.lineNumber ?: line
            finish(Activity.RESULT_CANCELED, output("FAIL $stage (${failure.javaClass.simpleName}, line $where)"))
        }
    }

    // Test-only content, without credentials, network writes or any real account.
    private fun accountScreen(activity: MainActivity) {
        val passes = AtomicInteger()
        val user = AccountIdentity("Проверка интерфейса", "@preview", "")
        runOnMainSync {
            activity.setContent {
                val density = LocalDensity.current
                val home = remember {
                    HomeState(Library(activity,signedIn = true)).apply {
                        identity = user
                        lib.searchSession.submitted("тест")
                    }
                }
                val tv = remember { TvAccount(activity) }
                DisposableEffect(tv) { onDispose { tv.close() } }
                var report by remember { mutableStateOf(true) }
                MaterialTheme {
                    CompositionLocalProvider(LocalDensity provides Density(density.density,1.15f),
                        LocalLibrary provides home.lib, LocalTvAccount provides tv) {
                        if(report) SyncReport(user, { report = false }) { emit ->
                            checkSync({ area ->
                                when(area) {
                                    SyncArea.SEARCH -> SyncResult.UNKNOWN
                                    SyncArea.LATER -> SyncResult.TIMEOUT
                                    SyncArea.LISTS -> SyncResult.EMPTY
                                    else -> SyncResult.FOUND
                                }
                            }, report = emit)
                            passes.incrementAndGet()
                        } else ChannelSettings(home,tv) {}
                    }
                }
            }
        }
        fun label(text: String) = node { it.text?.toString() == text } != null
        await("mixed account results at 115%") {
            passes.get() == 1 && label("Синхронизация") && label("Ответ задерживается") && label("Список пуст")
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("repeat sync check") { passes.get() == 2 }
        key(KeyEvent.KEYCODE_DPAD_LEFT)
        await("account settings at 115%") { label("Очистить запросы сеанса") }
        repeat(2) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
        await("check row") { label("Проверить синхронизацию") }
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("cleared session without signing out") {
            !label("Очистить запросы сеанса") && label("Проверить синхронизацию") && label("Отключить YouTube")
        }
    }

    // The card is deliberately out of date. Resolving its ID and playing the archive
    // use the ordinary YouTube and Media3 paths, with no supplied playback URL.
    private fun archiveScreen(activity: MainActivity) {
        val started = AtomicInteger()
        val exited = AtomicInteger()
        val card = nasa.copy(id = "sdqmf-ZuWJ4", title = "NASA", live = true, scheduledAt = 0, replay = false)
        runOnMainSync {
            activity.setContent {
                val library = remember { Library(activity) }
                val tv = remember { TvAccount(activity) }
                DisposableEffect(tv) { onDispose { tv.close() } }
                MaterialTheme {
                    CompositionLocalProvider(LocalLibrary provides library,LocalTvAccount provides tv) {
                        // This standalone scene replaces MainActivity's usual setContent.
                        androidx.activity.compose.BackHandler {
                            (activity.upperLayer ?: activity.inputs.lastOrNull()?.handle)?.invoke(Remote.BACK)
                        }
                        TubePlayer(card,library,close = { exited.incrementAndGet() },guide = {},
                            recommendationsVisible = false,openChannel = {},onPlaying = { started.incrementAndGet() },
                            switchShort = { false })
                    }
                }
            }
        }
        await("archive offer",35_000) {
            node { it.text?.toString() == "Смотреть запись" } != null
        }
        SystemClock.sleep(900)
        check(started.get() == 0)
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("recording playing",42_000) { started.get() == 1 }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("recording controls") { node { it.text?.toString()?.contains("ЗАПИСЬ") == true } != null }
        key(KeyEvent.KEYCODE_BACK)
        if(exited.get() == 0) key(KeyEvent.KEYCODE_BACK)
        await("closed recording") { exited.get() == 1 }
    }

    private fun speech(code: Int, phrase: String) {
        val result = Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, arrayListOf(phrase))
        val monitor = addMonitor(IntentFilter(RecognizerIntent.ACTION_RECOGNIZE_SPEECH),
            Instrumentation.ActivityResult(code, result), true)
        try {
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("speech activity intercepted (code $code)") { monitor.hits == 1 }
            SystemClock.sleep(450)
            check(monitor.hits == 1)
        } finally {
            removeMonitor(monitor)
        }
    }

    private fun key(code: Int) {
        sendKeyDownUpSync(code)
        SystemClock.sleep(250)
    }

    private fun phrase(value: String, editable: Boolean) =
        node { it.isEditable == editable && it.text?.toString() == value }

    private fun microphone() =
        node { it.isFocused && it.contentDescription?.toString() == "Голосовой поиск" } != null

    private fun node(matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        fun find(current: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (matches(current)) return current
            for (i in 0 until current.childCount) {
                find(current.getChild(i) ?: continue)?.let { return it }
            }
            return null
        }
        val service = requireNotNull(uiAutomation)
        if (android.os.Build.VERSION.SDK_INT >= 33) service.clearCache()
        for (window in service.windows) {
            val root = window.root ?: continue
            if (root.packageName == targetContext.packageName) find(root)?.let { return it }
        }
        return null
    }

    private fun await(label: String, timeout: Long = 8000, ready: () -> Boolean) {
        stage = label
        val until = SystemClock.uptimeMillis() + timeout
        while (!ready()) {
            check(SystemClock.uptimeMillis() < until)
            SystemClock.sleep(100)
        }
        sendStatus(0, output("PASS $label"))
        if (pauseMs > 0) SystemClock.sleep(pauseMs)
    }

    private fun output(message: String) = Bundle().apply { putString("stream", "\n$message\n") }
}
