package ru.oprawa.kinozal

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.*
import java.io.File
import java.net.SocketTimeoutException
import java.util.zip.ZipException

internal fun updateError(error: Exception, online: Boolean): String = when {
    error is UpdateRejected -> error.message.orEmpty()
    error is SecurityException -> "Android отказал в доступе"
    error is ZipException -> "Повреждён архив APK"
    updateStorageError(error) -> "Недостаточно места для обновления"
    online && error is SocketTimeoutException -> "GitHub не ответил вовремя. Повторите позже"
    online -> "Не удалось получить обновление с GitHub. Проверьте соединение"
    else -> "Не удалось прочитать или подготовить APK"
}

@Composable
fun UpdateScreen(back: () -> Unit) {
    val host = LocalActivity.current as MainActivity
    val context = host.applicationContext
    val scope = rememberCoroutineScope()
    val openDocument = remember {
        systemScreen(context, Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            type = "application/vnd.android.package-archive"
            addCategory(Intent.CATEGORY_OPENABLE)
        })
    }
    var cursor by remember { mutableIntStateOf(0) }
    var job by remember { mutableStateOf<Job?>(null) }
    var status by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf<MutableIntState?>(null) }
    var submitting by remember { mutableStateOf(false) }
    var available by remember { mutableStateOf<GitHubUpdate?>(null) }
    var update by remember { mutableStateOf<CheckedUpdate?>(null) }
    var allowed by remember { mutableStateOf(context.packageManager.canRequestPackageInstalls()) }
    var session by remember { mutableIntStateOf(context.updatePrefs().getInt("session", -1)) }
    var prompt by remember { mutableStateOf<Intent?>(null) }
    val event by updateEvent.collectAsState()
    val temp = remember { mutableStateOf<File?>(null) }
    var returning by remember { mutableStateOf(false) }
    var resumed by remember { mutableStateOf(false) }
    fun discard() {
        context.forgetStaged()
        returning = false
        temp.value?.delete()
        temp.value = null
        available = null
        update = null
        prompt = null
        cursor = 0
    }
    DisposableEffect(host) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumed = true
            if (event == Lifecycle.Event.ON_PAUSE) resumed = false
        }
        host.lifecycle.addObserver(observer)
        onDispose {
            host.lifecycle.removeObserver(observer)
            if (!returning) temp.value?.delete()
        }
    }
    LaunchedEffect(session, event) {
        val result = event
        if (result != null && result.session == session) {
            status = result.text
            prompt = result.prompt
            cursor = 0
            if (prompt == null) session = -1
        }
    }

    fun start(online: Boolean = false, install: Boolean = false,
              task: suspend ((Long,Long) -> Unit) -> Unit) {
        if (job != null) return
        cursor = 0
        submitting = install
        // A cancelled socket read may return late. Its progress must never belong
        // to the next download or become visible over a verification result.
        val meter = mutableIntStateOf(-1)
        progress = meter
        val work = scope.launch(start = CoroutineStart.LAZY) {
            try {
                task { bytes, total ->
                    meter.intValue = when {
                        total == 0L -> -2
                        total > 0L -> (bytes * 100 / total).toInt()
                        else -> -1
                    }
                }
            } catch (e: CancellationException) {
                if (progress === meter && !returning) {
                    session = context.updatePrefs().getInt("session", -1)
                    status = if (session >= 0) WAITING_INSTALL else "Действие отменено"
                    discard()
                }
                throw e
            } catch (e: Exception) {
                if (progress !== meter) return@launch
                status = updateError(e, online)
                report("Update rejected ${e.javaClass.simpleName} $status")
                discard()
            } finally {
                if (progress === meter) {
                    job = null
                    progress = null
                    submitting = false
                }
            }
        }
        job = work
        work.start()
    }

    LaunchedEffect(resumed) {
        if (!resumed) return@LaunchedEffect
        allowed = context.packageManager.canRequestPackageInstalls()
        if (job != null || available != null) return@LaunchedEffect
        val staged = context.stagedApk()
        if (staged != null && session < 0) {
            returning = false
            update = null
            status = "Повторно проверяем APK"
            start { meter ->
                val checked = withContext(Dispatchers.IO) {
                    meter(0,0)
                    context.recheckStaged(staged)
                }
                temp.value = checked.apk
                context.forgetStaged()
                update = checked
                status = if (allowed) "Обновление проверено. Подтвердите установку"
                    else "Установка приложений не разрешена"
            }
        } else if (update == null && (status.isEmpty() || session >= 0)) {
            val saved = session
            val oldEvent = updateEvent.value
            val previous = try { withContext(Dispatchers.IO) { lastUpdate(context) } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { UpdateEvent(saved, UNKNOWN_INSTALL) }
            if (previous != null && job == null && session == saved && oldEvent === updateEvent.value &&
                available == null && update == null) {
                session = previous.session
                status = previous.text
                prompt = previous.prompt
                cursor = 0
            }
        }
    }

    fun checkOnline() {
        discard()
        status = "Проверяем обновления на GitHub"
        start(online = true) {
            available = withContext(Dispatchers.IO) { findGitHubUpdate(BuildConfig.VERSION_CODE.toLong()) }
            status = if (available == null) "Новых версий нет" else "Доступно обновление"
        }
    }

    fun check(uri: Uri?, release: GitHubUpdate? = null) {
        discard()
        session = -1
        status = if (release == null) "Копируем APK" else "Скачиваем APK с GitHub"
        start(online = release != null) { meter ->
            val file = File.createTempFile("kinozal-update-", ".apk", context.cacheDir)
            temp.value = file
            update = withContext(Dispatchers.IO) {
                if (release == null) readUpdate(context, uri, file, meter)
                else downloadGitHubUpdate(context, release, file, meter)
            }
            allowed = context.packageManager.canRequestPackageInstalls()
            status = if (allowed) "Обновление проверено" else "Для установки нужно разрешение Android"
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val uri = it.data?.data
        if (it.resultCode == Activity.RESULT_OK && uri != null) check(uri) else status = "Выбор файла отменён"
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        allowed = context.packageManager.canRequestPackageInstalls()
        status = if (allowed) "Разрешение получено. Установка ещё не началась" else "Установка приложений не разрешена"
    }

    fun submit(apk: CheckedUpdate) {
        status = "Передаём APK в Android"
        start(install = true) { meter ->
            val id = withContext(Dispatchers.IO) {
                requestUpdate(context, apk) { meter(it, apk.size) }
            }
            discard()
            status = "Ожидаем ответ Android"
            session = id
        }
    }

    fun cancel() {
        if (job != null) {
            job?.cancel()
            if (!submitting) {
                progress = null
                job = null
                discard()
                status = "Действие отменено"
            } else status = "Проверяем состояние запроса"
            return
        }
        if (session >= 0) {
            val id = session
            runCatching { cancelInstallSession(context, id) }
                .onSuccess { sent ->
                    status = if (sent) "Запрос на отмену передан Android" else UNKNOWN_INSTALL
                }.onFailure {
                    status = "Android не подтвердил отмену установки"
                    return
                }
            session = -1
        } else status = if (available != null) "Загрузка отменена" else "Установка отменена"
        discard()
    }
    val actions = linkedMapOf<String, () -> Unit>()
    val release = available
    val checked = update
    val pending = prompt
    val permissionIntent = remember(checked, allowed) {
        if (checked != null && !allowed) permissionScreen(context) else null
    }
    when {
        job != null -> actions["Отменить"] = ::cancel
        session >= 0 -> {
            if (pending != null) actions["Подтвердить в Android"] = {
                val screen = confirmation(context, pending.action, pending.component?.packageName, session)
                if (screen != null && context.updatePrefs().getInt("session",-1) == session) {
                    host.startActivity(screen)
                    prompt = null
                    status = "Ожидаем результат установки"
                } else status = "Системное окно недоступно"
            }
            actions["Отменить запрос"] = ::cancel
        }
        checked != null -> {
            if (allowed) actions["Установить обновление"] = { submit(checked) }
            else permissionIntent?.let { screen ->
                actions["Разрешение Android"] = {
                    start(install = true) {
                        withContext(Dispatchers.IO) { context.keepForPermission(checked) }
                        returning = true
                        try { permission.launch(screen) }
                        catch (_: RuntimeException) {
                            returning = false
                            context.forgetStaged()
                            status = "Системное окно недоступно"
                        }
                    }
                }
            }
            actions["Отмена"] = ::cancel
        }
        release != null -> {
            actions["Скачать обновление"] = { check(null, release) }
            actions["Отмена"] = ::cancel
        }
        else -> {
            actions["Проверить обновления"] = ::checkOnline
            actions["Локальный APK"] = { check(null) }
            if (openDocument != null) actions["Выбрать APK"] = { picker.launch(openDocument) }
        }
    }
    RemoteHandler { key ->
        when (key) {
            Remote.BACK, Remote.LEFT -> if (job != null || checked != null || release != null) cancel() else back()
            Remote.UP -> cursor = (cursor - 1).coerceAtLeast(0)
            Remote.DOWN -> cursor = (cursor + 1).coerceAtMost(actions.size - 1)
            Remote.OK -> try {
                actions.values.elementAtOrNull(cursor)?.invoke()
            } catch (_: Exception) {
                status = "Системное окно недоступно"
            }
            else -> Unit
        }
    }
    Column(Modifier.fillMaxSize().background(Base).padding(38.dp, 32.dp)) {
        Label("Обновление приложения", 25, bold = true)
        Spacer(Modifier.height(26.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(37.dp)) {
            Column(Modifier.width(322.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                actions.keys.forEachIndexed { index, label -> Option(label, index == cursor) }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Label("OprawaTube  ·  ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", 18, bold = true)
                val percent = progress?.intValue ?: -1
                if (percent == -2) Label("Проверяем содержимое и подпись",17)
                else if (status.isNotEmpty()) Label(status, 17, lines = 3)
                if (percent >= 0) {
                    Meter(percent / 100f, Modifier.fillMaxWidth().height(4.dp))
                    Label("$percent %", 14)
                }
                if (checked != null) {
                    Label("Новая версия  ·  ${checked.name} (${checked.code})", 17, bold = true)
                    Label(if (!allowed && permissionIntent == null)
                        "Разрешите установку для OprawaTube в системных настройках телевизора, затем повторите проверку."
                        else "Подпись совпадает с установленной версией. Установку нужно подтвердить в Android.",
                        15, Muted, lines = 3)
                    Label("SHA-256\n" + checked.digest.chunked(32).joinToString("\n"), 14, Muted, lines = 3)
                } else if (release != null) {
                    val mb = "%.1f".format(release.size / 1048576.0)
                    Label("${release.name} (${release.code})  ·  $mb МБ", 17, bold = true)
                    Label("GitHub Releases  ·  oprawa228-hub/kinozal-tv", 15, Muted)
                    Label("После загрузки проверим размер файла, SHA-256 и подпись приложения. Установку нужно подтвердить отдельно.",
                        16, Muted, lines = 4)
                } else if (job == null && session < 0) {
                    when (cursor) {
                        0 -> {
                            Label("Канал Preview  ·  GitHub Releases", 17, bold = true)
                            Label("Нажмите OK для проверки. Скачивание и установка запускаются отдельно.", 16, Muted, lines = 3)
                        }
                        1 -> {
                            Label("Проверить OprawaTube.apk в папке загрузок приложения.", 16, Muted, lines = 3)
                            Label("Android/data/${context.packageName}/files/Download/OprawaTube.apk", 14, Muted, lines = 3)
                        }
                        else -> Label("Выберите APK в системном окне Android.", 16, Muted, lines = 2)
                    }
                }
            }
        }
    }
}
