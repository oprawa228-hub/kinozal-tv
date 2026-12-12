package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import org.schabi.newpipe.extractor.exceptions.*
import java.io.IOException
import java.net.*
import javax.net.ssl.SSLException

// No signed URLs in logs, preferences or call-site exception text.
internal enum class TubeRoute { AUTO, PREFER_DIRECT, ONLY_DIRECT, ONLY_HLS }
internal class TubeTransport(val hls: String?, val direct: TubeAlternative?, val recovery: TubeRoute?) {
    init { require((hls == null) != (direct == null)) }
    val kind get() = when {
        hls != null -> "HLS"
        direct?.audioUrl != null -> "PAIRED"
        else -> "PROGRESSIVE"
    }
}

internal class NoTubeStream : IOException()
internal class TubeHttpError(val code: Int) : IOException()

internal fun selectTubeTransport(
    live: Boolean, route: TubeRoute, cap: Int,
    playlist: () -> String?, videos: () -> List<TubeAlternative>
): TubeTransport {
    val hls = if (route == TubeRoute.ONLY_DIRECT && !live) null else try {
        playlist()?.takeIf { tubeAddress(it, media = true) }
    } catch (e: CancellationException) { throw e }
      catch (e: InterruptedException) { throw e }
      catch (_: ParsingException) { null }
    if (live || route == TubeRoute.ONLY_HLS) {
        return TubeTransport(hls ?: throw NoTubeStream(), null, null)
    }
    // HLS usually has multiple qualities, languages and subtitles. Avoid requesting
    // extra player resources for individual tracks until we actually need them.
    if (hls != null && route == TubeRoute.AUTO) return TubeTransport(hls, null, TubeRoute.ONLY_DIRECT)
    val limit = if (cap > 0) cap else 1080
    val choices = videos().filter {
        tubeAddress(it.url, media = true) && (it.audioUrl == null || tubeAddress(it.audioUrl, media = true))
    }
    val direct = choices.firstOrNull { it.height in 1..limit }
        ?: choices.minByOrNull { if (it.height > 0) it.height else Int.MAX_VALUE }
    if (direct != null) return TubeTransport(null, direct, if (hls != null) TubeRoute.ONLY_HLS else null)
    return TubeTransport(hls ?: throw NoTubeStream(), null, null)
}

internal fun tubeFailure(error: Throwable, sdk: Int): String {
    val chain = generateSequence(error) { it.cause }.take(8).toList()
    val http = chain.filterIsInstance<TubeHttpError>().firstOrNull()
    return when {
        chain.any { it is LinkageError } -> "Несовместимый компонент плеера · Android API $sdk"
        chain.any { it is AgeRestrictedContentException } -> "Видео с возрастным ограничением"
        chain.any { it is GeographicRestrictionException } -> "Видео недоступно в вашем регионе"
        chain.any { it is PaidContentException } -> "Для просмотра нужен платный доступ"
        chain.any { it is PrivateContentException } -> "Это закрытое видео"
        chain.any { it is SignInConfirmNotBotException || it is ReCaptchaException } ->
            "YouTube требует подтверждения доступа"
        chain.any { it is UpcomingLive } -> "Трансляция ещё не началась"
        chain.any { it is ContentNotAvailableException } -> "Это видео сейчас недоступно"
        chain.any { it is NoTubeStream } -> "YouTube не предоставил совместимый поток"
        chain.any { it is UnknownHostException } -> "Не найден сервер YouTube · DNS"
        chain.any { it is SSLException } -> "Ошибка защищённого соединения · TLS"
        chain.any { it is SocketTimeoutException } -> "YouTube не ответил вовремя"
        http?.code == 429 -> "YouTube временно ограничил запросы · 429"
        http != null -> "Сервер YouTube вернул ошибку · HTTP ${http.code}"
        chain.any { it is SocketException } -> "Соединение с YouTube прервано"
        chain.any { it is ParsingException } -> "Не удалось прочитать ответ YouTube · Формат"
        chain.any { it is IOException } -> "Не удалось получить данные видео · Сеть"
        else -> "Ошибка подготовки видео · Android API $sdk"
    }
}

internal fun temporaryTubeFailure(e: Throwable): Boolean =
    generateSequence(e) { it.cause }.take(8).any {
        it is SocketTimeoutException || it is SocketException ||
            it is TubeHttpError && it.code in setOf(502,503,504)
    }
