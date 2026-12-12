package ru.oprawa.kinozal

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

private const val CALLBACK = "ru.oprawa.kinozal.UPDATE_RESULT"
internal fun Context.updatePrefs() = getSharedPreferences("apk_update", Context.MODE_PRIVATE)
internal data class UpdateEvent(val session: Int, val text: String, val prompt: Intent? = null)
internal val updateEvent = MutableStateFlow<UpdateEvent?>(null)

// Resolve to a specific system component before launching. Never forward a nested intent.
internal fun systemScreen(context: Context, intent: Intent): Intent? {
    val result = context.packageManager.resolveActivity(intent,
        PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_SYSTEM_ONLY)?.activityInfo ?: return null
    if (!result.exported || result.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM == 0 ||
        result.packageName.contains("packagestubs", true) || result.name.contains("DocumentsStub")) return null
    if (intent.`package` != null && result.packageName != intent.`package`) return null
    return intent.setComponent(ComponentName(result.packageName, result.name))
}

internal fun permissionScreen(context: Context) = systemScreen(context,
    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", context.packageName, null)))

@Suppress("DEPRECATION")
private fun confirmation(context: Context, result: Intent, id: Int): Intent? {
    val inner = if (Build.VERSION.SDK_INT >= 33) result.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        else result.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
    if (inner == null) return null
    if (inner.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) != id) return null
    return confirmation(context, inner.action, inner.component?.packageName ?: inner.`package`, id)
}

private fun owns(context: Context, id: Int): Boolean {
    val info = context.packageManager.packageInstaller.getSessionInfo(id) ?: return false
    return ownsInstallSession(context.packageName, info.installerPackageName, info.appPackageName)
}

internal fun confirmation(context: Context, action: String?, pkg: String?, id: Int): Intent? {
    if (pkg.isNullOrBlank() || action !in setOf("android.content.pm.action.CONFIRM_INSTALL",
            "android.content.pm.action.CONFIRM_PERMISSIONS") || !owns(context, id)) return null
    return systemScreen(context, Intent(action).setPackage(pkg).putExtra(PackageInstaller.EXTRA_SESSION_ID, id))
}

internal fun cancelInstallSession(context: Context, id: Int): Boolean {
    val prefs = context.updatePrefs()
    if (id < 0 || prefs.getInt("session", -1) != id) return false
    val ours = owns(context, id)
    if (ours) context.packageManager.packageInstaller.abandonSession(id)
    if (prefs.getInt("session", -1) == id) {
        prefs.edit().clear().apply()
        if (updateEvent.value?.session == id) updateEvent.value = null
    }
    return ours
}

internal fun updateResult(status: Int) = when (status) {
    PackageInstaller.STATUS_PENDING_USER_ACTION -> "Android запрашивает подтверждение"
    PackageInstaller.STATUS_SUCCESS -> "Android ответил. Сверим установленный APK после перезапуска"
    PackageInstaller.STATUS_FAILURE_ABORTED -> "Установка отменена"
    PackageInstaller.STATUS_FAILURE_BLOCKED -> "Android заблокировал установку"
    PackageInstaller.STATUS_FAILURE_CONFLICT -> "Конфликт пакета или подписи"
    PackageInstaller.STATUS_FAILURE_STORAGE -> "Для установки недостаточно места"
    PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "Обновление несовместимо с устройством"
    PackageInstaller.STATUS_FAILURE_INVALID -> "Android отклонил APK"
    else -> "Android не смог установить обновление"
}

class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != CALLBACK) return
        val id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val prefs = context.updatePrefs()
        if (id < 0 || id != prefs.getInt("session", -1)) return
        if (intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME)?.let { it != context.packageName } == true) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val pending = status == PackageInstaller.STATUS_PENDING_USER_ACTION
        val prompt = if (pending) runCatching { confirmation(context, intent, id) }.getOrNull() else null
        val text = if (pending && prompt == null) {
            runCatching { if (owns(context,id)) context.packageManager.packageInstaller.abandonSession(id) }
            "Не удалось проверить системное окно подтверждения"
        } else updateResult(status)
        report("Update session=$id status=$status confirmation=${prompt != null}")
        prefs.edit().putString("result", text).apply {
            if (prompt == null) {
                remove("session").remove("action").remove("package")
                if (status != PackageInstaller.STATUS_SUCCESS) remove("target").remove("hash")
            } else {
                putString("action", prompt.action).putString("package", prompt.component?.packageName)
            }
        }.apply()
        updateEvent.value = UpdateEvent(id, text, prompt)
    }
}

internal suspend fun lastUpdate(context: Context): UpdateEvent? {
    val prefs = context.updatePrefs()
    val snapshot = prefs.all
    val id = snapshot["session"] as? Int ?: -1
    val expected = snapshot["target"] as? Long ?: -1L
    val current = BuildConfig.VERSION_CODE.toLong()
    val message = snapshot["result"] as? String
    if (expected == current) {
        val installed = File(context.applicationInfo.sourceDir)
        val hash = installed.inputStream().use { copyUpdate(it, null, installed.length(), installed.length()).second }
        val text = installedUpdateResult(expected, current, snapshot["hash"] as? String, hash)
        // Consume this result once so it cannot reappear after an unrelated
        // manual update. No earlier success string is evidence for a new build.
        if (prefs.all == snapshot) prefs.edit().clear().apply()
        return UpdateEvent(-1, text)
    }
    if (expected > current && id >= 0 && owns(context, id)) {
        val action = snapshot["action"] as? String
        val prompt = confirmation(context, action, snapshot["package"] as? String, id)
        val text = if (action != null && prompt == null) "Окно Android недоступно. Отмените запрос и повторите"
            else message ?: WAITING_INSTALL
        return UpdateEvent(id, text, prompt)
    }
    if (expected > 0 || id >= 0) {
        // A reboot or a cancelled system dialog can leave an orphaned request.
        // Do not block a new check and never abandon an unfamiliar session.
        if (prefs.all == snapshot) prefs.edit().remove("session").remove("action").remove("package")
            .putString("result", UNKNOWN_INSTALL).apply()
        return UpdateEvent(-1, UNKNOWN_INSTALL)
    }
    return message?.takeUnless { it == "Установленная версия совпадает с проверенным APK" }
        ?.let { UpdateEvent(-1,it) }
}

internal suspend fun requestUpdate(context: Context, update: CheckedUpdate, progress: (Long) -> Unit): Int {
    val pm = context.packageManager
    if (!pm.canRequestPackageInstalls()) throw UpdateRejected("Нужно разрешение Android на установку приложений")
    verifySpace(update.size, context.cacheDir.usableSpace, 1)
    val installer = pm.packageInstaller
    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
        setAppPackageName(context.packageName)
        setSize(update.size)
        if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
    }
    val sessionId = installer.createSession(params)
    var submitted = false
    try {
        installer.openSession(sessionId).use { session ->
            session.openWrite("base.apk", 0L, update.size).use { sink ->
                val digest = update.apk.inputStream().use { source ->
                    copyUpdate(source, sink, update.size, update.size, progress).second
                }
                if (digest != update.digest) throw UpdateRejected("APK изменился. Проверьте файл заново")
                session.fsync(sink)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val callback = PendingIntent.getBroadcast(context, sessionId,
                Intent(context, UpdateReceiver::class.java).setAction(CALLBACK), flags)
            currentCoroutineContext().ensureActive()
            val stored = context.updatePrefs().edit().clear().putInt("session", sessionId)
                .putLong("target", update.code).putString("hash", update.digest)
                .putString("result", "Запрос передан Android. Установка пока не подтверждена").commit()
            if (!stored) throw UpdateRejected("Не удалось сохранить сведения об обновлении")
            currentCoroutineContext().ensureActive()
            session.commit(callback.intentSender)
            submitted = true
            report("Update submitted session=$sessionId code=${update.code}")
        }
        return sessionId
    } finally {
        if (!submitted) {
            runCatching { installer.abandonSession(sessionId) }
            if (context.updatePrefs().getInt("session", -1) == sessionId) context.updatePrefs().edit().clear().apply()
        }
    }
}
