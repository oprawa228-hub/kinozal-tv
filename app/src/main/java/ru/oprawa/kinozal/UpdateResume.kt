package ru.oprawa.kinozal

import android.content.Context
import java.io.File

internal const val WAITING_INSTALL = "Ожидаем подтверждение установки от Android"
internal const val UNKNOWN_INSTALL = "Установку не удалось подтвердить. Проверьте обновления заново"

internal fun ownsInstallSession(app: String, installer: String?, target: String?): Boolean =
    app == installer && app == target

// A callback is only a hint. Never declare success from a status or a version code alone.
internal fun installedUpdateResult(target: Long, installed: Long, expected: String?, actual: String?): String =
    when {
        target <= 0 || target != installed || expected == null || actual == null -> UNKNOWN_INSTALL
        expected != actual -> "Установленный APK отличается от выбранного"
        else -> "Установленная версия совпадает с проверенным APK"
    }

// Persist only the identity of our private, already verified copy when leaving for
// Android's installer permission UI. Never store a picked URI, download URL or Intent.
internal data class StagedApk(val name: String, val size: Long, val code: Long, val digest: String) {
    fun source(directory: File): File {
        if (!name.matches(Regex("kinozal-update-[A-Za-z0-9_-]+[.]apk")) ||
            !digest.matches(Regex("[a-f0-9]{64}")) || code <= 0L || size !in 1..MAX_APK)
            throw UpdateRejected("Проверьте APK заново")
        val file = File(directory.canonicalFile, name)
        if (file.canonicalFile != file || !file.isFile || file.length() != size)
            throw UpdateRejected("Сохранённый APK недоступен. Проверьте обновления заново")
        return file
    }

    suspend fun recheck(directory: File): File {
        val file = source(directory)
        val hash = file.inputStream().use { copyUpdate(it, null, size, size).second }
        if (hash != digest) throw UpdateRejected("APK изменился. Проверьте файл заново")
        return file
    }
}

private fun Context.stagedPrefs() = getSharedPreferences("apk_permission", Context.MODE_PRIVATE)

internal fun Context.stagedApk(): StagedApk? {
    val prefs = stagedPrefs()
    val name = prefs.getString("file", null) ?: return null
    return StagedApk(name, prefs.getLong("size", -1), prefs.getLong("code", -1), prefs.getString("sha", null).orEmpty())
}

internal fun Context.keepForPermission(apk: CheckedUpdate) {
    if (!stagedPrefs().edit().clear().putString("file", apk.apk.name).putLong("size", apk.size)
            .putLong("code", apk.code).putString("sha", apk.digest).commit())
        throw UpdateRejected("Не удалось сохранить данные APK для возврата из настроек")
}

internal fun Context.forgetStaged() = stagedPrefs().edit().clear().apply()

internal suspend fun Context.recheckStaged(cached: StagedApk): CheckedUpdate {
    val file = cached.recheck(cacheDir)
    val result = inspectUpdate(this, file, cached.size, cached.digest)
    if (result.code != cached.code) throw UpdateRejected("Версия APK изменилась")
    return result
}
