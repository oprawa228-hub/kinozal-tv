package ru.oprawa.kinozal

import android.content.Context
import android.content.pm.FeatureInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipFile

internal class UpdateRejected(message: String) : Exception(message)

internal data class CheckedUpdate(val apk: File, val code: Long, val name: String, val size: Long, val digest: String)

internal const val MAX_APK = 512L * 1024L * 1024L

internal fun verifyUpdateSize(size: Long, free: Long) {
    if (size > MAX_APK) throw UpdateRejected("APK больше 512 МБ")
    verifySpace(size, free, 1)
}

internal fun updateStorageError(error: Throwable): Boolean =
    generateSequence(error) { it.cause }.take(12).any { cause ->
        val reason = cause.message.orEmpty()
        reason.contains("ENOSPC", true) || reason.contains("EDQUOT", true) ||
            reason.contains("No space left on device", true) ||
            reason.contains("not enough free space", true)
    }

internal fun verifyIdentity(
    installed: String, candidate: String, current: Long, target: Long,
    trusted: Set<String>, signers: Set<String>, sdk: Int, minimum: Int
) {
    if (installed != candidate) throw UpdateRejected("Это APK другого приложения")
    if (trusted.isEmpty() || trusted != signers) throw UpdateRejected("Подпись APK отличается от установленного OprawaTube")
    if (target <= current) throw UpdateRejected(if (target == current) "Эта версия уже установлена" else "Выбрана более старая версия")
    if (minimum > sdk) throw UpdateRejected("Нужно устройство с Android API $minimum или новее")
}

internal fun verifySpace(bytes: Long, free: Long, copies: Int) {
    require(copies > 0)
    if (bytes <= 0) throw UpdateRejected("Файл пуст")
    if (bytes > free / copies) throw UpdateRejected("Недостаточно места для обновления")
}

private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

internal suspend fun copyUpdate(
    input: InputStream, output: OutputStream?, expected: Long, limit: Long, progress: (Long) -> Unit = {}
): Pair<Long, String> {
    if (expected >= 0) verifyUpdateSize(expected, limit)
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(128 * 1024)
    var total = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = input.read(buffer)
        currentCoroutineContext().ensureActive()
        if (count < 0) break
        if (count == 0) throw UpdateRejected("Чтение APK прервано")
        total += count
        if (expected >= 0 && total > expected) throw UpdateRejected("Размер APK изменился")
        verifyUpdateSize(total, limit)
        output?.write(buffer, 0, count)
        currentCoroutineContext().ensureActive()
        digest.update(buffer, 0, count)
        progress(total)
    }
    if (expected >= 0 && total != expected) throw UpdateRejected("APK получен не полностью")
    verifySpace(total, limit, 1)
    return total to digest.digest().hex()
}

internal suspend fun verifyArchive(file: File, supported: Set<String>) {
    ZipFile(file).use { zip ->
        val seen = hashSetOf<String>()
        val abis = hashSetOf<String>()
        val buffer = ByteArray(128 * 1024)
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            if (!seen.add(entry.name)) throw UpdateRejected("В APK повторяются файлы")
            if (entry.isDirectory) continue
            if (entry.name.startsWith("lib/") && entry.name.endsWith(".so")) {
                abis.add(entry.name.removePrefix("lib/").substringBefore('/'))
            }
            val crc = CRC32()
            var size = 0L
            zip.getInputStream(entry).use { source ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = source.read(buffer)
                    if (count == -1) break
                    size += count
                    if (count == 0 || size > entry.size) throw UpdateRejected("Повреждён файл внутри APK")
                    crc.update(buffer, 0, count)
                }
            }
            if (size != entry.size || crc.value != entry.crc) throw UpdateRejected("APK повреждён")
        }
        if ("AndroidManifest.xml" !in seen || "classes.dex" !in seen) throw UpdateRejected("Нужен полный APK OprawaTube")
        if (abis.isNotEmpty() && abis.none { it in supported }) throw UpdateRejected("APK для другого процессора")
    }
}

@Suppress("DEPRECATION")
internal fun PackageInfo.code() = if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()

@Suppress("DEPRECATION")
private fun PackageInfo.signerHashes(): Set<String> {
    val current = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures
    return current.orEmpty().map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).hex() }.toSet()
}

@Suppress("DEPRECATION")
internal suspend fun inspectUpdate(context: Context, file: File, size: Long, digest: String): CheckedUpdate {
    val pm = context.packageManager
    val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
    val installed = pm.getPackageInfo(context.packageName, flags)
    val apk = pm.getPackageArchiveInfo(file.absolutePath, flags or PackageManager.GET_CONFIGURATIONS)
        ?: throw UpdateRejected("Android не смог проверить APK и его подпись")
    val app = apk.applicationInfo ?: throw UpdateRejected("В APK нет сведений о приложении")
    verifyIdentity(installed.packageName, apk.packageName, installed.code(), apk.code(),
        installed.signerHashes(), apk.signerHashes(), Build.VERSION.SDK_INT, app.minSdkVersion)
    if (!apk.splitNames.isNullOrEmpty()) throw UpdateRejected("Нужен единый APK без дополнительных частей")
    for (feature in apk.reqFeatures.orEmpty()) {
        val name = feature.name ?: continue
        if (feature.flags and FeatureInfo.FLAG_REQUIRED != 0 && !pm.hasSystemFeature(name, feature.version))
            throw UpdateRejected("На устройстве нет обязательной функции $name")
    }
    verifyArchive(file, Build.SUPPORTED_ABIS.toSet())
    verifySpace(size, context.cacheDir.usableSpace, 1)
    return CheckedUpdate(file, apk.code(), apk.versionName.orEmpty().take(40), size, digest)
}

internal suspend fun readUpdate(context: Context, uri: Uri?, target: File, progress: (Long, Long) -> Unit): CheckedUpdate {
    val limit = context.cacheDir.usableSpace / 2
    suspend fun copy(input: InputStream, expected: Long): Pair<Long, String> {
        if (expected >= 0) verifyUpdateSize(expected, limit)
        return target.outputStream().use { output ->
            copyUpdate(input, output, expected, limit) { progress(it, expected) }.also { output.fd.sync() }
        }
    }
    val (size, digest) = if (uri == null) {
        val folder = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: throw UpdateRejected("Папка загрузок приложения недоступна")
        val source = File(folder, "OprawaTube.apk").takeIf { it.isFile } ?: File(folder, "KinozalTV.apk")
        if (source.canonicalFile.parentFile != folder.canonicalFile || !source.isFile)
            throw UpdateRejected("В папке загрузок приложения нет OprawaTube.apk")
        source.inputStream().use { copy(it, source.length()) }
    } else {
        if (uri.scheme != "content") throw UpdateRejected("Не удалось получить доступ к документу")
        val descriptor = context.contentResolver.openAssetFileDescriptor(uri, "r")
            ?: throw UpdateRejected("Не удалось открыть выбранный документ")
        descriptor.use { it.createInputStream().use { stream -> copy(stream, descriptor.length) } }
    }
    progress(size, 0)
    if (target.length() != size) throw UpdateRejected("APK скопирован не полностью")
    val checked = inspectUpdate(context, target, size, digest)
    report("Update verified code=${checked.code} bytes=$size sha256=$digest")
    return checked
}
