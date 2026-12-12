package ru.oprawa.kinozal

import android.graphics.Bitmap
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.*

internal data class TvCode(val address: String, val code: String, val expiresAtMs: Long) {
    override fun toString() = "TvCode(<redacted>)"
}

internal enum class LoginIssue { EXPIRED, DENIED, NETWORK, UNAVAILABLE, STORAGE, REVOKED, UNKNOWN }
internal class LoginFailure(val issue: LoginIssue) : Exception()

@Composable
internal fun AccountScreen(
    signedIn: Boolean,
    login: suspend ((TvCode) -> Unit) -> Unit,
    logout: suspend () -> Unit,
    done: (Boolean) -> Unit,
    identity: AccountIdentity?,
    back: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val onDone by rememberUpdatedState(done)
    var request by remember { mutableStateOf<Job?>(null) }
    var challenge by remember { mutableStateOf<TvCode?>(null) }
    var problem by remember { mutableStateOf<LoginIssue?>(null) }
    var confirming by remember { mutableStateOf(false) }
    var disconnect by remember { mutableStateOf(false) }

    fun clearRequest(issue: LoginIssue? = null) {
        val old = request
        request = null
        challenge = null
        problem = issue
        confirming = false
        disconnect = false
        old?.cancel()
    }

    fun start() {
        if (request != null) return
        val connecting = !signedIn
        confirming = false
        disconnect = false
        problem = null
        // Install the job before the provider may deliver a code or complete synchronously.
        val task = scope.launch(start = CoroutineStart.LAZY) {
            val owner = coroutineContext.job
            val failure = try {
                if (connecting) login { code ->
                    if (owner.isActive && request === owner) {
                        if (code.expiresAtMs <= clockMs()) throw LoginFailure(LoginIssue.EXPIRED)
                        if (code.address.isBlank() || code.code.isBlank()) throw LoginFailure(LoginIssue.UNKNOWN)
                        challenge = code
                    }
                } else logout()
                ensureActive()
                null
            } catch (e: CancellationException) {
                if (request === owner) clearRequest()
                throw e
            } catch (e: LoginFailure) {
                e.issue
            } catch (_: Exception) {
                LoginIssue.UNKNOWN
            }
            if (!isActive || request !== owner) return@launch
            request = null
            challenge = null
            problem = failure
            if (failure == null) onDone(connecting)
        }
        request = task
        task.start()
    }

    RemoteHandler { key ->
        when (key) {
            Remote.BACK -> { clearRequest(); back() }
            Remote.LEFT, Remote.UP -> if (confirming) disconnect = false
            Remote.RIGHT, Remote.DOWN -> if (confirming) disconnect = true
            Remote.OK -> when {
                request != null -> clearRequest()
                confirming && !disconnect -> clearRequest()
                signedIn && !confirming -> { problem = null; confirming = true }
                else -> start()
            }
            else -> Unit
        }
    }

    val code = challenge
    val window = LocalActivity.current?.window
    if(code != null && window != null) DisposableEffect(window) {
        val secure = WindowManager.LayoutParams.FLAG_SECURE
        val alreadyProtected = window.attributes.flags and secure != 0
        if(!alreadyProtected) window.addFlags(secure)
        onDispose { if(!alreadyProtected) window.clearFlags(secure) }
    }
    val issue = problem
    val busy = request != null
    Row(Modifier.fillMaxSize().background(Base).padding(horizontal = 54.dp, vertical = 34.dp),
        horizontalArrangement = Arrangement.spacedBy(46.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Image(painterResource(R.drawable.mark), null, Modifier.size(29.dp))
                Label("Кинозал", 18, bold = true)
            }
            Spacer(Modifier.height(23.dp))
            when {
                code != null -> CodeInstructions(code)
                busy -> {
                    Label(if (signedIn) "Отключаем YouTube…" else "Получаем код…", 30, bold = true)
                    Spacer(Modifier.height(12.dp))
                    Label("Подождите немного.", 17, Muted)
                }
                issue != null -> {
                    Label(if (signedIn) "Не удалось отключить YouTube" else "Вход не выполнен",
                        30, bold = true, lines = 2)
                    Spacer(Modifier.height(14.dp))
                    Label(issue.explanation(), 17, Muted, lines = 4)
                }
                confirming -> {
                    Label("Отключить YouTube?", 31, bold = true)
                    Spacer(Modifier.height(14.dp))
                    Label("Кинозал больше не сможет получать данные этого аккаунта. Для подключения потребуется снова войти с телефона.",
                        17, Muted, lines = 5)
                }
                signedIn -> {
                    Label(identity?.name?.ifBlank { identity.handle } ?: "Аккаунт YouTube", 30, bold = true, lines = 2)
                    if(identity != null && identity.handle.isNotBlank() && identity.name.isNotBlank()) Label(identity.handle,17,Muted)
                    Spacer(Modifier.height(14.dp))
                    Label("Вы разрешили Кинозалу читать данные YouTube. Здесь можно отключить аккаунт.",
                        17, Muted, lines = 4)
                }
                else -> {
                    Label("Вход в YouTube", 34, bold = true)
                    Spacer(Modifier.height(14.dp))
                    Label("Кинозал — неофициальный клиент. Google может запросить право управлять YouTube. Кинозал использует доступ для чтения ваших лент.",
                        17, Muted, lines = 5)
                    Spacer(Modifier.height(12.dp))
                    Label("Google может назвать сеанс «YouTube на телевизоре». Подтверждайте только свой запрос на сайте Google или YouTube. Не вводите пароль в Кинозале.",
                        16, lines = 5)
                }
            }
            Spacer(Modifier.height(24.dp))
            if (confirming) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Chip("Отмена", !disconnect)
                    Chip("Отключить", disconnect)
                }
            } else Chip(when {
                busy -> "Отменить"
                signedIn -> "Отключить YouTube"
                issue == LoginIssue.EXPIRED -> "Получить новый код"
                issue != null -> "Попробовать снова"
                else -> "Войти по QR-коду"
            }, true)
        }

        Box(Modifier.width(334.dp).height(364.dp).background(
            Brush.verticalGradient(listOf(Color(0xff24272e), Color(0xff141619))), RoundedCornerShape(26.dp)),
            contentAlignment = Alignment.Center) {
            if (code == null) AccountDevices(signedIn)
            else QrChallenge(code) { if (challenge == code) clearRequest(LoginIssue.EXPIRED) }
        }
    }
}

@Composable
private fun CodeInstructions(code: TvCode) {
    Label("Вход с телефона", 31, bold = true)
    Spacer(Modifier.height(14.dp))
    Label("Отсканируйте QR-код или откройте на телефоне", 16, Muted, lines = 2)
    Spacer(Modifier.height(5.dp))
    Text(code.address, color = White, fontSize = if (code.address.length > 40) 15.sp else 19.sp,
        fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(18.dp))
    Label("Введите код на сайте Google или YouTube", 16, Muted, lines = 2)
    Spacer(Modifier.height(4.dp))
    val size = when { code.code.length <= 11 -> 42; code.code.length <= 16 -> 32; else -> 22 }
    Text(code.code, color = White, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold,
        fontSize = size.sp, lineHeight = (size * 1.18f).sp, letterSpacing = 2.sp)
    Spacer(Modifier.height(10.dp))
    Label("Подтвердите доступ для Кинозала. Никому не сообщайте код.", 15, Muted, lines = 3)
}

@Composable
private fun QrChallenge(code: TvCode, expire: () -> Unit) {
    val bitmap = remember(code.address) {
        runCatching {
            val matrix = QRCodeWriter().encode(code.address, BarcodeFormat.QR_CODE, 0, 0,
                mapOf(EncodeHintType.CHARACTER_SET to "UTF-8"))
            val n = matrix.width
            val pixels = IntArray(n * n) {
                if (matrix[it % n, it / n]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
            }
            Bitmap.createBitmap(pixels, n, n, Bitmap.Config.ARGB_8888).asImageBitmap()
        }.getOrNull()
    }
    var remaining by remember(code) { mutableLongStateOf(code.expiresAtMs - clockMs()) }
    LaunchedEffect(code) {
        while (true) {
            remaining = code.expiresAtMs - clockMs()
            if (remaining <= 0L) { expire(); break }
            delay((remaining - 1) % 1000 + 1)
        }
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (bitmap != null) Image(bitmap, "Открыть страницу входа на телефоне",
            Modifier.size(258.dp), filterQuality = FilterQuality.None)
        else Label("Откройте адрес слева", 17)
        Label("Код действует ещё " + stamp(remaining + 999), 16, bold = true)
    }
}

@Composable
private fun AccountDevices(connected: Boolean) {
    val line = Color(0xff9fa7b4)
    val screen = RoundedCornerShape(12.dp)
    Box(Modifier.size(264.dp, 198.dp)) {
        Box(Modifier.offset(87.dp, 149.dp).size(48.dp, 15.dp).background(line))
        Box(Modifier.offset(64.dp, 162.dp).size(94.dp, 4.dp).background(line, CircleShape))
        Box(Modifier.offset(y = 16.dp).size(222.dp, 136.dp)
            .background(Brush.linearGradient(listOf(Color(0xff333846), Base)), screen)
            .border(3.dp, line, screen), contentAlignment = Alignment.Center) {
            Image(painterResource(R.drawable.mark), null, Modifier.size(62.dp))
        }
        Box(Modifier.align(Alignment.BottomEnd).size(76.dp, 139.dp)
            .background(Base, screen).border(3.dp, White, screen), contentAlignment = Alignment.Center) {
            Box(Modifier.align(Alignment.TopCenter).padding(top = 9.dp).size(19.dp, 3.dp).background(Panel, CircleShape))
            Box(Modifier.size(38.dp).background(if (connected) Color(0xff207954) else Red, CircleShape),
                contentAlignment = Alignment.Center) {
                Icon(if (connected) Icons.Default.Check else Icons.Default.PlayArrow, null, Modifier.size(24.dp), tint = White)
            }
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 9.dp).size(22.dp, 2.dp).background(Muted, CircleShape))
        }
    }
}

private fun LoginIssue.explanation() = when (this) {
    LoginIssue.EXPIRED -> "Срок действия кода истёк. Получите новый код и повторите вход на телефоне."
    LoginIssue.DENIED -> "Доступ не разрешён. Вы можете вернуться назад или повторить попытку."
    LoginIssue.NETWORK -> "Не удалось связаться с Google. Проверьте подключение телевизора к интернету."
    LoginIssue.UNAVAILABLE -> "Сейчас подключение к YouTube недоступно. Попробуйте позже."
    LoginIssue.STORAGE -> "Не удалось сохранить изменения на телевизоре. Проверьте свободное место."
    LoginIssue.REVOKED -> "Доступ к аккаунту отозван. Для подключения заново подтвердите вход на телефоне."
    LoginIssue.UNKNOWN -> "Что-то пошло не так. Повторите попытку позже."
}
