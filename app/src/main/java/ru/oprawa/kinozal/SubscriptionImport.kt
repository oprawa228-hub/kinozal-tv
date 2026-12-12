package ru.oprawa.kinozal

import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.net.Inet4Address
import kotlinx.coroutines.*

private const val TAKEOUT = "https://takeout.google.com/settings/takeout/custom/youtube"

private fun homeAddress(context: Context): Inet4Address? {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
    val network = cm.activeNetwork ?: return null
    val caps = cm.getNetworkCapabilities(network) ?: return null
    if(!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
        !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return null
    if(caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return null
    return cm.getLinkProperties(network)?.linkAddresses?.map { it.address }
        ?.filterIsInstance<Inet4Address>()?.firstOrNull { it.isSiteLocalAddress }
}

@Composable
private fun LocalCode(link: String, description: String) {
    val code = remember(link) {
        val matrix = QRCodeWriter().encode(link,BarcodeFormat.QR_CODE,0,0)
        val n = matrix.width
        val pixels = IntArray(n*n) { if(matrix[it%n,it/n]) android.graphics.Color.BLACK else android.graphics.Color.WHITE }
        Bitmap.createBitmap(pixels,n,n,Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    Image(code,description,Modifier.size(202.dp),filterQuality=FilterQuality.None)
}

@Composable
internal fun SubscriptionImport(library: Library, back: (Int) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hasPicker = remember(context) {
        val intent = ActivityResultContracts.OpenDocument().createIntent(context,arrayOf("*/*"))
        val chosen = intent.resolveActivity(context.packageManager)
        chosen != null && !chosen.packageName.contains("packagestubs",true) &&
            !chosen.className.contains("DocumentsStub",true) && !chosen.className.contains("NoActivity")
    }
    var cursor by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var incoming by remember { mutableStateOf(emptyList<Film>()) }
    var phone by remember { mutableStateOf(false) }
    var link by remember { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }
    val confirm = incoming.isNotEmpty()
    val fresh = remember(incoming,library.revision) {
        val have = library.list("subscriptions").mapTo(hashSetOf()) { it.id }
        incoming.filterNot { it.id in have }
    }
    fun preview(items: List<Film>) {
        phone = false
        link = ""
        cursor = 0
        message = ""
        incoming = items
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri != null) {
            busy = true
            job = scope.launch {
                try {
                    val items = runInterruptible(Dispatchers.IO) {
                        check(uri.scheme == "content")
                        checkNotNull(context.contentResolver.openInputStream(uri)).use(::readTakeout)
                    }
                    preview(items)
                } catch(e: CancellationException) { throw e }
                catch(e: IllegalArgumentException) { message = errorForImport(e) }
                catch(_: Exception) { message = "Не удалось открыть файл. Попробуйте передачу с телефона." }
                finally { busy = false }
            }
        }
    }

    fun stopPhone() {
        job?.cancel()
        phone = false
        link = ""
    }
    fun startPhone() {
        phone = true
        message = ""
        job = scope.launch {
            try {
                val items = withContext(Dispatchers.IO) {
                    val ip = homeAddress(context) ?: error("LAN")
                    val page = context.assets.open("transfer.html").use { it.readBytes() }
                    TransferServer(ip,page).use { server ->
                        withContext(Dispatchers.Main) { link = server.url }
                        suspendCancellableCoroutine<List<Film>?> { continuation ->
                            continuation.invokeOnCancellation { server.close() }
                            continuation.resumeWith(runCatching { server.receive() })
                        }
                    }
                }
                if(items == null) message = "Время передачи истекло. Попробуйте ещё раз."
                else preview(items)
            } catch(e: CancellationException) { throw e }
            catch(_: Exception) { message = "Нужна домашняя сеть Wi-Fi или Ethernet без VPN. Можно открыть файл на ТВ." }
            finally {
                if(isActive) {
                    phone = false
                    link = ""
                }
            }
        }
    }
    fun save() {
        if(fresh.isEmpty()) { back(0); return }
        busy = true
        scope.launch {
            try { back(library.addSubscriptions(fresh)) }
            catch(e: CancellationException) { throw e }
            catch(_: Exception) { message = "Не удалось сохранить подписки. Проверьте свободное место." }
            finally { busy = false }
        }
    }
    RemoteHandler(pause = { if(phone) stopPhone() }) { key ->
        if(!busy) when(key) {
            Remote.BACK, Remote.LEFT -> when {
                phone -> stopPhone()
                confirm -> preview(emptyList())
                else -> back(0)
            }
            Remote.UP -> cursor = 0
            Remote.DOWN -> if(!phone && (if(confirm) fresh.isNotEmpty() else hasPicker)) cursor = 1
            Remote.OK, Remote.RIGHT -> when {
                phone -> if(key == Remote.OK) stopPhone()
                confirm -> if(key == Remote.OK) { if(cursor == 0) save() else preview(emptyList()) }
                cursor == 0 -> startPhone()
                else -> {
                    message = ""
                    try { picker.launch(arrayOf("*/*")) }
                    catch(_: Exception) { message = "На ТВ нет выбора файлов. Передайте CSV с телефона." }
                }
            }
            else -> Unit
        }
    }
    Row(Modifier.fillMaxSize().background(Base).padding(56.dp,38.dp),
        horizontalArrangement=Arrangement.spacedBy(46.dp),verticalAlignment=Alignment.CenterVertically) {
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                Box(Modifier.size(6.dp,17.dp).background(Red,Corner))
                Label("Подписки YouTube",16,Muted,true)
            }
            Label(when {
                confirm -> if(fresh.isEmpty()) "Все каналы уже есть" else "Добавить каналы?"
                phone -> "Передача с телефона"
                else -> "Ваши каналы"
            },30,bold=true,lines=2)
            Label(when {
                confirm -> "В списке · ${incoming.size}     Новых · ${fresh.size}\nПрежние подписки сохранятся."
                phone -> "Подключите телефон к той же сети, отсканируйте код и выберите CSV подписок. Затем подтвердите на ТВ."
                else -> "Откройте Google Takeout по коду справа. Войдите в Google и выберите в данных YouTube только «Подписки». Скачайте архив."
            },17,Muted,lines=5)
            if(!confirm) Label(if(phone)
                "Передача по HTTP без шифрования. Используйте только доверенную домашнюю сеть."
            else if(hasPicker) "С телефона передаётся извлечённый CSV. На ТВ можно открыть и ZIP. Список обновляется вручную."
            else "Извлеките из архива CSV со списком подписок и передайте его с телефона. Список обновляется вручную.",
                14,Muted,lines=4)
            Spacer(Modifier.height(6.dp))
            if(busy) Label(if(confirm) "Сохраняем…" else "Читаем файл…",16)
            else if(phone) Option("Завершить передачу",true)
            else if(confirm) {
                Option(if(fresh.isEmpty()) "Готово" else "Добавить · ${fresh.size}",cursor==0)
                if(fresh.isNotEmpty()) Option("Отмена",cursor==1)
            } else {
                Option("Передать с телефона",cursor==0)
                if(hasPicker) Option("Открыть файл на ТВ",cursor==1)
            }
            if(message.isNotEmpty()) Label(message,14,lines=3)
        }
        Column(Modifier.width(327.dp).background(Color(0xff191b1f),Corner).padding(25.dp),
            horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(12.dp)) {
            if(confirm) {
                val items = fresh.ifEmpty { incoming }
                Label(if(fresh.isEmpty()) "Уже в подписках" else "Новые каналы",19,bold=true)
                items.take(6).forEach { Label(it.title,16,modifier=Modifier.fillMaxWidth()) }
                if(items.size>6) Label("И ещё ${items.size-6}",14,Muted)
            } else {
                Label(if(phone) "Отправить на ТВ" else "Google Takeout",20,bold=true)
                if(phone && link.isEmpty()) Label("Получаем адрес…",15,Muted)
                else LocalCode(if(phone) link else TAKEOUT,if(phone) "Код для отправки CSV" else "Открыть Google Takeout")
                Label(if(phone) "Одноразовый код · 5 минут" else "takeout.google.com",14,Muted)
            }
        }
    }
}
