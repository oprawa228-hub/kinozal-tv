package ru.oprawa.kinozal

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.Image
import ru.oprawa.kinozal.Setting.*

private val previewGradient = Brush.linearGradient(
    0f to Color(0xff23354d), .42f to Color(0xff455977),
    .76f to Color(0xff463849), 1f to Color(0xff25222d)
)
private val previewShade = Brush.verticalGradient(
    0f to Base.copy(.62f), .38f to Base.copy(.10f), .68f to Base.copy(.46f), 1f to Base.copy(.95f)
)
private const val exampleLength = 30_000L

// Use only covers from the active profile and the catalogue. Never label a real video
// with the synthetic sponsor intervals, or show the old profile's history while switching.
internal fun previewCover(item: Setting, videos: List<Film>, selected: Film?, channel: String?): Film? {
    return when (item) {
        ACCOUNT, PROFILE, ABOUT, UPDATE, INDEX, CLEAR_VIEWS, CLEAR_SEARCH, SAVE_SEARCH,
        SKIP, MARKS, REPEAT, AHEAD -> null
        RESUME, RECORD -> selected
        CHAT, CHAT_SIZE, CHAT_ICONS -> videos.firstOrNull { it.live }
        TIMEOUT, QUALITY, CAPTION_SIZE, DIRECT -> videos.firstOrNull { !it.live && !it.short }
        else -> videos.firstOrNull { it.channelId == channel && !it.short }
            ?: videos.firstOrNull { !it.short }
    }
}

@Composable
internal fun SettingsPreview(library: Library, item: Setting, cursor: Int?, identity: AccountIdentity?, identityLoading: Boolean) {
    val profile = if (library.signedIn) "" else profiles[library.profile]
    // Guest covers, subscriptions and watched positions do not describe an online account.
    val guestPreview = !library.signedIn && item != ACCOUNT
    val videos = if (!guestPreview) emptyList() else remember(library, library.revision) {
        val hidden = library.list("hidden").map { it.key }.toSet()
        val excluded = library.list("excluded").map { it.id }.toSet()
        (library.list("feed.v3") + featured).distinctBy { it.key }.filter {
            it.youtube && it.kind == Kind.VIDEO && it.key !in hidden && it.channelId !in excluded
        }
    }
    val selected = if (!guestPreview) null else when (item) {
        RESUME -> library.unfinished()
        RECORD -> if (library.flag("record")) library.list("history").firstOrNull { it.youtube } else null
        else -> null
    }
    val channel = if (!guestPreview) null else {
        library.list("pins").firstOrNull() ?: library.list("subscriptions").firstOrNull()
    }
    val sample = previewCover(item, videos, selected, channel?.id)
    val mode = if (item == SKIP && cursor != null) SkipMode.entries[cursor] else library.mode
    val timeout = if (item == TIMEOUT && cursor != null) timeouts[cursor] else library.timeout
    val value = when (item) {
        QUALITY, RANK, CAPTION_SIZE, CHAT_SIZE, READ_SIZE, REPEAT -> cursor?.let { item.options()[it] } ?: item.value(library)
        SKIP -> modeLabel(mode)
        TIMEOUT -> timeLabel(timeout)
        PROFILE -> profiles[cursor ?: library.profile]
        CLEAR_SEARCH, CLEAR_VIEWS -> profile
        else -> item.value(library)
    }
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(278.dp).clip(Corner).background(previewGradient)) {
            if (sample != null) Poster(sample, Modifier.fillMaxSize(), large = true, backdrop = previewGradient)
            Box(Modifier.fillMaxSize().background(previewShade))
            when (item) {
                ACCOUNT -> {
                    Box(Modifier.align(Alignment.TopStart).padding(24.dp)) {
                        if(identity != null) Avatar(Film("me",identity.name,identity.name,kind=Kind.CHANNEL,thumb=identity.avatar),72)
                        else Image(painterResource(R.drawable.mark), null, Modifier.size(48.dp))
                    }
                    Column(Modifier.align(Alignment.BottomStart).padding(24.dp)) {
                        val heading = when {
                            !library.signedIn -> "Вход с телефона"
                            identity != null -> identity.name.ifBlank { identity.handle }
                            identityLoading -> "Загружаем профиль…"
                            else -> "Имя пока недоступно"
                        }
                        Label(heading, 27, bold = true, lines=2)
                        Spacer(Modifier.height(6.dp))
                        Label(when {
                            !library.signedIn -> "Рекомендации и подписки YouTube"
                            identity != null && identity.handle.isNotBlank() && identity.handle != heading -> identity.handle
                            else -> "Аккаунт YouTube"
                        }, 16, lines = 2)
                    }
                }
                CLOCK, RESUME, RECORD -> {
                    if (item == CLOCK && library.flag("clock")) {
                        Box(Modifier.align(Alignment.TopEnd).padding(18.dp)) { WatchClock() }
                    }
                    Column(Modifier.align(Alignment.BottomStart).padding(21.dp)) {
                        if (sample != null) {
                            Label(sample.author, 15, bold = true)
                            Spacer(Modifier.height(6.dp))
                            Label(sample.title, 23, bold = true, lines = 2)
                        } else when (item) {
                            RESUME -> Label(when {
                                !library.resume -> "С начала"
                                library.signedIn -> "С позиции YouTube"
                                library.flag("record") -> "Нет начатых видео"
                                else -> "С начала"
                            },23,bold=true)
                            RECORD -> Label(if (library.flag("record")) "История пока пуста" else "История отключена", 23, bold = true)
                            else -> Label("Главная", 23, bold = true)
                        }
                        if (item == RESUME && sample != null) {
                            val position = library.start(sample)
                            val length = library.duration(sample)
                            if (position > 0 && length > 0) {
                                Spacer(Modifier.height(9.dp))
                                Meter(position.toFloat() / length, Modifier.fillMaxWidth(.7f).height(4.dp))
                                Label("Продолжить с " + stamp(position), 15)
                            }
                        }
                    }
                }
                SECTIONS, MOTION, PINS -> MenuExample(library, item)
                CHAT, CHAT_SIZE, CHAT_ICONS -> {
                    Column(Modifier.align(Alignment.BottomEnd).width(260.dp).fillMaxHeight().background(Base.copy(.93f)).padding(15.dp),
                        verticalArrangement = Arrangement.Center) {
                        if(item==CHAT && !library.chatVisible) Label("Чат скрыт", 16, Muted)
                        else ChatBubblePreview(if(item==CHAT_SIZE && cursor!=null) cursor else library.chatSize,library.chatAvatars)
                    }
                }
                READ_AVATARS, READ_SIZE, RANK, READ_PAUSE -> {
                    if (item == READ_PAUSE) {
                        Box(Modifier.align(Alignment.CenterStart).padding(start=16.dp)
                            .background(Base.copy(.87f),CircleShape).padding(14.dp,8.dp)) {
                            Label(if (library.flag("pauseOnRead",false)) "Пауза" else "Видео идёт",15,bold=true)
                        }
                    }
                    val font = readingSizes[if(item==READ_SIZE && cursor!=null) cursor else library.readingSize]
                    Column(Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(295.dp).background(Base.copy(.96f)).padding(19.dp),
                        verticalArrangement=Arrangement.spacedBy(14.dp)) {
                        Label(if(item == RANK) value else "Комментарии",18,bold=true)
                        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                            if(library.flag("discussionAvatars")) Avatar(Film("K","Кинозал","Кинозал",kind=Kind.CHANNEL),35)
                            Label("Кинозал",16,bold=true)
                        }
                        Text("Так выглядит длинный комментарий. Текст переносится внутри панели.",color=White,
                            fontSize=font.sp,lineHeight=(font*1.3f).sp)
                    }
                }
                REPEAT, AHEAD -> ShortExample(item, value, library, videos.filter { it.short }.take(2))
                CAPTION_SIZE -> CaptionExample(cursor ?: library.captionSize)
                TIMEOUT -> TimerExample(timeout, sample)
                MARKS, SKIP -> {
                    if (mode != SkipMode.OFF) {
                        Label(if (mode == SkipMode.AUTO) "Интеграция пропущена · Вернуть" else "Интеграция · Пропустить",
                            15, bold = true, modifier = Modifier.align(Alignment.TopCenter).padding(top = 20.dp)
                                .background(Panel, Corner).padding(14.dp, 9.dp))
                    }
                    Column(Modifier.align(Alignment.BottomStart).padding(22.dp)) {
                        Label("Пример разметки", 22, bold = true)
                        Spacer(Modifier.height(8.dp))
                        val markers = if (library.marks) listOf(Segment(5000, 12000), Segment(20000, 24000)) else emptyList()
                        Timeline(if (mode == SkipMode.AUTO) 12000L else 5000L, exampleLength, markers, stamp(exampleLength))
                    }
                }
                else -> Column(Modifier.align(Alignment.BottomStart).padding(22.dp)) {
                    when (item) {
                        INDEX -> Label("Wikidata и Википедия", 23, bold = true)
                        LARGE -> { Label("Для вас", 23,bold=true); if (sample != null) Label(sample.title,16,bold=true,lines=2) }
                        DIRECT -> Label(if (library.flag("directVideo",false)) "Сначала прямой поток" else "Автовыбор потока", 21,bold=true)
                        QUALITY -> Label("Качество  ·  $value", 22,bold=true)
                        HIDDEN -> {
                            Label("Скрыто видео  ·  " + library.list("hidden").size, 17)
                            Label("Каналы  ·  " + library.list("excluded").size,17)
                        }
                        UPDATE -> { Label("Обновление с GitHub", 21,bold=true); Label("Установлена " + BuildConfig.VERSION_NAME, 17) }
                        PROFILE -> Label(value, 27, bold = true)
                        ABOUT -> {
                            Image(painterResource(R.drawable.mark), null, Modifier.size(50.dp))
                            Label("Кинозал", 29, bold = true)
                            Label("Oprawa   ·   ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", 17)
                        }
                        CLEAR_VIEWS, CLEAR_SEARCH, SAVE_SEARCH -> {
                            val count = if (item == CLEAR_VIEWS) library.list("history").size
                            else readQueries(library.prefs.getString(HISTORY_KEY, null) ?: "[]").size
                            Label(profile, 23, bold = true)
                            Label(if (item == CLEAR_VIEWS) "Просмотров в истории · $count" else "Запросов в истории · $count", 16)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(15.dp))
        Label(listOf(item.title, value).filter(String::isNotEmpty).joinToString("  ·  "), 18, bold = true)
        Spacer(Modifier.height(7.dp))
        val note = when (item) {
            ACCOUNT -> if (library.signedIn)
                "Нажмите ОК, чтобы выбрать канал или настроить историю просмотров."
            else "Нажмите ОК и подтвердите вход на телефоне."
            CLOCK -> "Дата и время на главной и в разделе «Для вас»."
            MOTION -> "Плавное раскрытие бокового меню."
            SECTIONS -> "Порядок разделов и их видимость в боковом меню."
            PINS -> "Быстрый доступ к каналам в меню. Подписки сохраняются отдельно."
            RESUME -> when {
                library.signedIn && library.resume -> "Если YouTube передал позицию просмотра, видео продолжится с этого места. Отправка истории настраивается в аккаунте."
                library.signedIn -> "Видео начинается с первой секунды. Эта настройка не отключает историю YouTube."
                !library.flag("record") -> "Чтобы запоминать позицию, включите историю просмотров."
                !library.resume -> "Видео начинается с первой секунды."
                library.unfinished() == null -> "После выхода из ролика просмотр можно будет продолжить."
                else -> "При повторном открытии видео продолжится с сохранённого места."
            }
            TIMEOUT -> "Через сколько секунд плеер скроет панель управления. На паузе панель остаётся."
            SKIP, MARKS -> "Пропускает отмеченные зрителями интеграции в роликах. Без эфиров и рекламы YouTube. " +
                "Сервису sponsor.ajay.app передаются 4 знака хеша ID. Метки CC BY-NC-SA 4.0."
            CAPTION_SIZE -> "Язык выбирается в плеере. Если в следующем ролике есть такие субтитры, Кинозал включит их автоматически."
            DIRECT -> "Если ролики не запускаются, попробуйте сначала прямой поток. В нём качество выбирается при запуске, выбор звука и субтитров может быть недоступен. Эфиры продолжат работать через HLS."
            QUALITY -> "Ограничение разрешения при автоматическом выборе качества. Набор дорожек зависит от видео. Ручной выбор действует до закрытия ролика."
            HIDDEN -> "Верните скрытый ролик или канал в рекомендации. Подписки и библиотека не изменятся."
            LARGE -> "Размер текста в меню, каталоге и плеере. В подписках остаются две колонки."
            READ_SIZE -> "Размер текста в описании, комментариях и ответах."
            READ_AVATARS -> "Показывать аватары авторов комментариев и ответов."
            READ_PAUSE -> "При открытии описания или комментариев ролик встанет на паузу. После выхода продолжится, только если до чтения он шёл."
            RANK -> "Можно оставить порядок YouTube или сначала показать свежие комментарии на текущей странице."
            CHAT, CHAT_SIZE, CHAT_ICONS -> "Чат доступен в эфирах с открытым обсуждением. В чате нажмите → для чтения. OK возвращает к свежим сообщениям."
            REPEAT -> "Когда ролик закончится, можно перейти к следующему или посмотреть этот ещё раз."
            AHEAD -> "После остановки на Shorts загружается обложка следующего ролика. Второе видео и звук не запускаются."
            UPDATE -> "Проверьте обновления на GitHub или выберите файл APK. Кинозал сверит версию, пакет и подпись. Установку нужно подтвердить в Android."
            PROFILE -> "История, закрепления, сохранённые и отложенные видео хранятся на телевизоре отдельно для каждого профиля."
            INDEX -> "Для поиска дополнительных каналов приложение передаст подтверждённые запросы внешним сервисам Wikidata и Википедии."
            RECORD -> "История сохраняет просмотренные видео и позиции. Отключение оставляет прежние записи."
            CLEAR_VIEWS -> "Из профиля «$profile» будут удалены просмотренные видео из истории и их позиции. Запросы сохранятся."
            SAVE_SEARCH -> "Запоминаются только подтверждённые фразы. Отключение скрывает прежние запросы и останавливает запись."
            CLEAR_SEARCH -> "Из профиля «$profile» будут удалены все поисковые запросы. Просмотры сохранятся."
            ABOUT -> "Кинозал — независимое приложение для Android TV. В плеере можно выбирать качество видео и пропускать интеграции с помощью SponsorBlock."
        }
        Label(note, 15, Muted, lines = 5)
    }
}

@Composable
private fun MenuExample(library: Library, item: Setting) {
    val animate = item == MOTION && library.flag("motion")
    var ready by remember(animate) { mutableStateOf(!animate) }
    LaunchedEffect(animate) {
        if (animate) {
            delay(350)
            ready = true
        }
    }
    val width by animateDpAsState(if (ready) 222.dp else 42.dp, tween(192), label = "menu")
    Column(Modifier.fillMaxHeight().width(if (animate) width else 222.dp)
        .background(Base.copy(.94f)).clip(Corner).padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        if (item == PINS) {
            val pins = library.list("pins")
            Label("Закреплённые", 14, Muted)
            if (pins.isEmpty()) Label("Пока нет каналов", 15)
            pins.take(6).forEach {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    Avatar(it, 24)
                    Label(it.title, 15)
                }
            }
        } else {
            library.sections().forEach { page ->
                Label(page.title, 15, if (page == Page.HOME) White else Muted, page == Page.HOME)
            }
        }
    }
}

@Composable
private fun BoxScope.TimerExample(seconds: Int, sample: Film?) {
    var visible by remember(seconds) { mutableStateOf(true) }
    LaunchedEffect(seconds) {
        if (seconds > 0) {
            delay(seconds * 1000L)
            visible = false
        }
    }
    if (visible) Column(Modifier.align(Alignment.BottomCenter).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val duration = sample?.length?.takeIf { it > 0 } ?: exampleLength
        Label(sample?.title ?: "Панель плеера", 20, bold = true)
        Timeline(duration / 5, duration, emptyList(), stamp(duration))
        Row(Modifier.align(Alignment.CenterHorizontally).size(36.dp).background(White, CircleShape),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            repeat(2) { Box(Modifier.padding(2.dp).size(4.dp, 15.dp).background(Base)) }
        }
    }
}
@Composable
private fun BoxScope.ShortExample(item: Setting, value: String, library: Library, images: List<Film>) {
    val repeat = if(item == REPEAT) value == "Повтор" else library.flag("shortRepeat",false)
    val motion = library.flag("motion")
    var tick by remember(repeat,motion) { mutableIntStateOf(0) }
    LaunchedEffect(repeat,motion) {
        if(motion) while(true) { delay(80); tick = (tick+1) % 70 }
    }
    val i = if(repeat || images.size < 2) 0 else tick / 35
    Box(Modifier.fillMaxSize().background(Base.copy(.72f)),contentAlignment=Alignment.Center) {
        Box(Modifier.fillMaxHeight().aspectRatio(9f/16).background(previewGradient), contentAlignment=Alignment.Center) {
            if (images.isEmpty()) Label("Shorts", 23, bold = true)
            else Poster(images[i],Modifier.fillMaxSize(),backdrop=previewGradient)
            Meter(if(motion) (tick%35)/34f else .7f,Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp))
        }
        if(item==AHEAD && library.flag("shortAhead") && images.size>1) Poster(images[1-i],Modifier.align(Alignment.CenterEnd).padding(end=20.dp).size(60.dp,106.dp))
    }
}
