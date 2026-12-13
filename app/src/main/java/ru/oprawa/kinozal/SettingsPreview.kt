package ru.oprawa.kinozal

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import ru.oprawa.kinozal.Setting.*


// Use only covers from the active profile and the catalogue. Never label a real video
// with the synthetic sponsor intervals, or show the old profile's history while switching.
internal fun previewCover(item: Setting, videos: List<Film>, selected: Film?, channel: String?): Film? {
    return when (item) {
        ACCOUNT, PROFILE, ABOUT, UPDATE, INDEX, CLEAR_VIEWS, CLEAR_SEARCH, SAVE_SEARCH,
        SKIP, MARKS, REPEAT, SHORT_PANEL, SHORT_PREVIEW, AHEAD, HINT, BOOST -> null
        RESUME, RECORD -> selected
        CHAT, CHAT_SIDE, CHAT_WIDTH, CHAT_SIZE, CHAT_ICONS -> videos.firstOrNull { it.live }
        TIMEOUT, QUALITY, CAPTION_SIZE, DIRECT -> videos.firstOrNull { !it.live && !it.short }
        else -> videos.firstOrNull { it.channelId == channel && !it.short }
            ?: videos.firstOrNull { !it.short }
    }
}


// A style setting needs an open example even if the viewer hid chat in the player.
internal fun chatPreviewMode(item: Setting, option: Int, overlay: Boolean) = when {
    item == CHAT -> ChatDisplayMode.entries[option]
    overlay -> ChatDisplayMode.OVERLAY
    else -> ChatDisplayMode.SIDE
}

internal val exampleShade = Brush.verticalGradient(0f to Color.Transparent,.43f to Color.Transparent,1f to Color(0xe5080a0f))
private val exampleBorder = Color.White.copy(.11f)
private val previewShape = RoundedCornerShape(17.dp)

private fun SettingsGroup.explanation(signed: Boolean) = when(this) {
    SettingsGroup.HOME -> if(signed) "Часы, размер текста, загрузка обложек и порядок разделов." else
        "Часы, размер текста, загрузка обложек, разделы и закреплённые каналы."
    SettingsGroup.PLAYER -> "Выберите кнопки под шкалой, язык, качество, скорость и время показа панели."
    SettingsGroup.READING -> "Настройте текст, аватары и порядок комментариев. Видео можно ставить на паузу на время чтения."
    SettingsGroup.LIVE -> "Покажите чат рядом с видео или поверх него. Можно выбрать сторону, ширину и размер текста."
    SettingsGroup.SHORTS -> "Просмотр в меню, панель плеера, ускорение и переход к следующему ролику."
    SettingsGroup.SPONSOR -> "Пропуск рекламных интеграций по разметке зрителей. Работает в записях, если для них есть метки."
    SettingsGroup.EXTRA -> "Буфер видео, способ подключения, поиск, сведения о приложении и обновления."
    SettingsGroup.ACCOUNT -> if(signed) "Выбор канала, история просмотров, поиск и управление входом." else
        "Войдите с телефона, чтобы открыть персональные рекомендации, подписки и библиотеку YouTube."
}

private fun Setting.description(lib: Library, option: Int): String = when(this) {
    ACCOUNT -> SettingsGroup.ACCOUNT.explanation(lib.signedIn)
    CLOCK -> "Дата и время на главной, в разделе «Для вас» и часы на панели плеера."
    MOTION -> "Плавное раскрытие меню и движение в примерах. При отключении сразу виден результат."
    SECTIONS -> "OK скрывает раздел или возвращает его. Удерживайте OK, чтобы изменить порядок."
    PINS -> "Быстрый доступ к каналам из меню. Можно переместить или убрать канал, сохранив подписку."
    HIDDEN -> "Верните в рекомендации скрытое видео или канал."
    LARGE -> "Размер текста в меню, каталоге и плеере. В подписках остаются две колонки."
    PREFETCH -> if(option==0) "Загружать картинки только при появлении карточек на экране." else
        "Заранее загрузить обложки и аватары для следующих ${if(option == 1) "трёх" else "шести"} карточек главной. Использует немного больше трафика."
    BUTTONS -> "OK скрывает или возвращает кнопку. Удерживайте OK для перестановки. Пауза остаётся по центру."
    RESUME -> when {
        !lib.resume -> "Начинать видео сначала."
        lib.signedIn -> "Начинать с позиции, которую вернул YouTube. Если позиции нет, ролик начнётся сначала."
        !lib.flag("record") -> "Чтобы продолжать с места остановки, включите историю просмотров в «Дополнительно»."
        else -> "При следующем открытии видео продолжится с места остановки."
    }
    QUALITY -> "Ограничение разрешения в автоматическом режиме. В плеере можно выбрать другое качество для одного видео."
    TIMEOUT -> if(timeouts[option]==0) "Панель остаётся до нажатия «Назад»." else
        "Панель скроется после последнего нажатия. Во время паузы и выбора дорожки она остаётся на экране."
    SPEED -> "Скорость обычных видео при запуске. Применяется и к текущему видео после выхода из настроек."
    SOUND -> if(option==0) "Автоматически выбирать русский звук, если он доступен. Язык меняется со следующего видео." else
        "Предпочитать выбранный язык со следующего видео. Если дорожки нет, плеер выберет доступную."
    SUBTITLES -> when(option) {
        0 -> "Начинать следующие видео без субтитров."
        1 -> "При следующем запуске выбор зависит от видео и настроек Android."
        else -> "Включать субтитры на выбранном языке со следующего видео, если они доступны."
    }
    CAPTION_SIZE -> "Размер текста относительно высоты кадра. Язык можно выбрать отдельно."
    READ_SIZE -> "Размер текста в описании, комментариях и ответах."
    READ_AVATARS -> "Показывать аватары рядом с именами авторов комментариев и ответов."
    RANK -> if(option==0) "Начинать с более свежих комментариев текущей страницы." else "Оставлять комментарии в порядке, который предлагает YouTube."
    READ_PAUSE -> if(lib.flag("pauseOnRead",false)) "Остановить видео на время чтения. При выходе оно продолжится, если до этого шло." else "Пока открыты описание или комментарии, воспроизведение продолжается."
    CHAT -> when(ChatDisplayMode.entries[option]) {
        ChatDisplayMode.SIDE -> "Чат открывается рядом с видео. Кадр уменьшается, чтобы сообщения его не закрывали."
        ChatDisplayMode.OVERLAY -> "Сообщения появляются поверх эфира. Видео остаётся на весь экран."
        ChatDisplayMode.HIDDEN -> "Эфир открывается без чата. Кнопка чата в плеере вернёт сообщения на прежнее место."
    }
    CHAT_SIDE, CHAT_WIDTH, CHAT_SIZE, CHAT_ICONS -> if(!lib.chatVisible)
        "Чат скрыт. Так будут выглядеть сообщения, когда вы откроете его в плеере." else when(this) {
        CHAT_SIDE -> "Показывать сообщения слева или справа."
        CHAT_WIDTH -> if(lib.chatOverlay) "Выберите, какую часть кадра могут занимать сообщения."
            else "Увеличьте ширину для длинных сообщений или оставьте больше места видео."
        CHAT_SIZE -> "Размер текста сообщений в прямом эфире."
        else -> "Показывать аватары рядом с сообщениями зрителей."
    }
    REPEAT -> if(option == 1) "После окончания этот же ролик начнётся сначала." else "После окончания начнётся следующий доступный ролик."
    SHORT_PANEL -> when(ShortPanelMode.read(option)) {
        ShortPanelMode.ON_OK -> "Ролик открывается без панели. Нажмите OK, чтобы увидеть кнопки."
        ShortPanelMode.TWO_SECONDS -> "В начале каждого ролика покажем кнопки на две секунды. Нажмите OK, чтобы вернуть панель."
        ShortPanelMode.ALWAYS -> "Панель остаётся на экране. Стрелки ← → выбирают действие, ↑ ↓ переключают ролики."
    }
    SHORT_PREVIEW -> if(!lib.flag(Page.SHORTS.name))
        "Показан пример для скрытого раздела. Чтобы вернуть Shorts, откройте «Главная и меню» → «Разделы меню»."
    else when(ShortPreviewMode.read(option)) {
        ShortPreviewMode.OFF -> "В меню ролик не запускается. Нажмите OK или → для просмотра."
        ShortPreviewMode.MUTED -> "В меню ролик начнётся без звука. Нажмите OK или →, чтобы продолжить со звуком."
        ShortPreviewMode.SOUND -> "Если задержаться на Shorts, ролик начнётся со звуком. OK или → откроет его на весь экран."
    }
    AHEAD -> if(lib.shortAhead) "Пока вы смотрите, приложение загружает первые секунды следующего ролика. Это расходует дополнительный трафик."
        else "Загружать следующий ролик только после перехода. Начало просмотра может занять больше времени."
    BOOST -> if(option==0) "Удержание → не ускоряет Shorts." else "Удерживайте → для ускорения. Отпустите, чтобы вернуть обычную скорость."
    HINT -> "Подсказка на панели Shorts напоминает, как перейти к следующему ролику."
    SKIP -> when(SkipMode.entries[option]) {
        SkipMode.AUTO -> "Перейти к концу интеграции. Сразу после пропуска нажмите OK, чтобы вернуться."
        SkipMode.ASK -> "В начале интеграции появится «Пропустить». Нажмите OK для перехода к концу."
        SkipMode.OFF -> "Воспроизводить ролик целиком. Цветные метки можно оставить на шкале."
    }
    MARKS -> "Показывать размеченные зрителями участки мятным цветом. Работает и с выключенным пропуском."
    BUFFER -> when(option) {
        0 -> "Меньше данных в памяти. Подходит для слабых приставок со стабильной сетью."
        2 -> "Больше видео в запасе при перебоях сети. Требуется больше памяти, запуск может занять дольше."
        else -> "Стандартный запас Media3. Меняйте, если видео часто останавливается или приставке не хватает памяти."
    } + " Действует со следующего видео."
    DIRECT -> "Если обычное видео не запускается, попробуйте сначала прямой поток. В нём может не быть выбора языков. Для эфиров остаётся HLS."
    PROFILE -> "Переключить гостевые данные на этом телевизоре. Подключение канала YouTube выполняется отдельно."
    INDEX -> "Для поиска дополнительных каналов подтверждённая фраза передаётся в Wikidata и Википедию."
    RECORD -> "Сохранять на телевизоре просмотренные видео и позиции. Отключение оставляет прежние записи."
    SAVE_SEARCH -> "Запоминать только подтверждённые фразы. Отключение скрывает прежние запросы."
    CLEAR_VIEWS -> "Удалить просмотры и позиции гостя с этого ТВ. Поисковые запросы сохранятся."
    CLEAR_SEARCH -> "Удалить поисковые запросы гостя с этого ТВ. Просмотры сохранятся."
    ABOUT -> "Автор, версия и изменения последних выпусков."
    UPDATE -> "Проверить обновления на GitHub или выбрать APK. Перед установкой OprawaTube сверит версию, пакет и подпись."
}

@Composable
internal fun SettingsPreview(library: Library, item: Setting, cursor: Int?, identity: AccountIdentity?,
                             loading: Boolean, group: SettingsGroup?) {
    val option = cursor ?: item.selection(library).coerceAtLeast(0)
    val value = if(cursor != null && item !in listOf(CLEAR_VIEWS,CLEAR_SEARCH,INDEX))
        item.options(item.language(library))[cursor] else item.value(library)
    val title = group?.title ?: item.title
    val note = group?.explanation(library.signedIn) ?: item.description(library,option)
    Column(Modifier.fillMaxWidth().clearAndSetSemantics {}) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f/9).clip(previewShape).background(Color(0xff141619))
            .border(1.dp,exampleBorder,previewShape)) {
            AnimatedExample(library,if(group==SettingsGroup.EXTRA) ABOUT else item,option,value,identity,loading)
        }
        Spacer(Modifier.height(17.dp))
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Label(title,20,bold=true,modifier=Modifier.weight(1f,fill=false))
            if(group==null && value.isNotBlank() && item !in listOf(ABOUT,PINS,HIDDEN,ACCOUNT)) {
                Label("  ·  ",16,Muted)
                Label(value,17,SettingsMint,true)
            }
        }
        Spacer(Modifier.height(8.dp))
        Label(note,15,Muted,lines=5)
    }
}

@Composable
internal fun previewElapsed(motion: Boolean): Long {
    if(!motion) return 3000L
    var elapsed by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        val start = withFrameNanos { it }
        while(true) {
            val t = (withFrameNanos { it }-start)/1_000_000L
            if(t-elapsed >= 33) elapsed = t
        }
    }
    return elapsed
}

@Composable
private fun BoxScope.AnimatedExample(lib: Library,item: Setting,option: Int,value: String,
                                      identity: AccountIdentity?,loading: Boolean) {
    val motion = lib.flag("motion")
    val stopped = item == READ_PAUSE && lib.flag("pauseOnRead",false)
    val restart = when(item) {
        TIMEOUT, SKIP, REPEAT, BOOST, SHORT_PREVIEW, SHORT_PANEL -> option
        else -> 0
    }
    val tick = key(item,restart) {
        val still = item == SHORT_PREVIEW && ShortPreviewMode.read(option) == ShortPreviewMode.OFF
        previewElapsed(motion && !stopped && item != PREFETCH && !still)
    }
    val phase = previewPlayhead(tick)
    when(item) {
        MOTION,SECTIONS,PINS -> RailSample(lib,item,tick)
        PREFETCH -> PreloadSample(option)
        READ_SIZE, READ_AVATARS, RANK, READ_PAUSE -> ReadingSample(lib,item,option,phase,stopped)
        CHAT,CHAT_ICONS,CHAT_SIZE,CHAT_SIDE,CHAT_WIDTH -> {
            val left = if(item==CHAT_SIDE) option==0 else lib.chatLeft
            val width = if(item==CHAT_WIDTH) option else lib.chatWidth
            val size = if(item==CHAT_SIZE) option else lib.chatSize
            val mode = chatPreviewMode(item,option,lib.chatOverlay)
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                val scene = if(mode == ChatDisplayMode.SIDE)
                    Modifier.align(if(left) AbsoluteAlignment.CenterRight else AbsoluteAlignment.CenterLeft)
                        .fillMaxWidth(1f-chatPaneFraction(width)).aspectRatio(16f/9)
                else Modifier.fillMaxSize()
                PreviewScene(phase,0,scene)
                if(mode != ChatDisplayMode.HIDDEN)
                    ChatLayoutPreview(lib,left,width,size,phase,Modifier.fillMaxSize(),overlay = mode == ChatDisplayMode.OVERLAY)
            }
        }
        REPEAT,AHEAD,HINT,BOOST -> ShortsSample(lib,item,option,tick,motion)
        SHORT_PANEL -> ShortPanelSample(lib,ShortPanelMode.read(option),tick,motion)
        SHORT_PREVIEW -> ShortMenuSample(lib,ShortPreviewMode.read(option),tick,motion)
        BUTTONS,QUALITY,SPEED,TIMEOUT,SKIP,MARKS,RESUME,CAPTION_SIZE,SOUND,SUBTITLES ->
            PlayerSample(lib,item,option,tick,motion,value)
        else -> {
            PreviewScene(phase,if(item==ABOUT || item==UPDATE || item==PROFILE || item==ACCOUNT) 1 else 0,
                Modifier.fillMaxSize(), reserveClock = item == CLOCK || item == LARGE)
            Box(Modifier.fillMaxSize().background(exampleShade))
            when(item) {
                CLOCK,LARGE -> {
                    if(lib.flag("clock")) Box(Modifier.align(Alignment.TopEnd).padding(10.dp)
                        .background(Base.copy(.65f),CircleShape).padding(11.dp,4.dp)) { WatchClock() }
                    Column(Modifier.align(Alignment.BottomStart).padding(start=19.dp, bottom=10.dp)) {
                        Label("Масюся и Моисей",23,bold=true)
                        Label("У озера   ·   8 минут",14,White)
                    }
                }
                ACCOUNT -> {
                    Column(Modifier.align(Alignment.BottomStart).padding(22.dp), verticalArrangement=Arrangement.spacedBy(7.dp)) {
                        if(lib.signedIn && identity!=null) Avatar(identity.portrait(),54)
                        else SettingGlyph(ACCOUNT,null,White,Modifier.size(37.dp))
                        Label(when {
                            !lib.signedIn -> "Вход с телефона"
                            identity!=null -> identity.name.ifBlank { identity.handle }
                            loading -> "Получаем имя…"
                            else -> "Имя пока недоступно"
                        },23,bold=true)
                        if(lib.signedIn && identity!=null && identity.handle.isNotEmpty() && identity.handle!=identity.name)
                            Label(identity.handle,15)
                    }
                }
                ABOUT,UPDATE -> Column(Modifier.align(Alignment.BottomStart).padding(22.dp),
                    verticalArrangement=Arrangement.spacedBy(5.dp)) {
                    Image(painterResource(R.drawable.mark),null,Modifier.size(45.dp))
                    Label("OprawaTube",25,bold=true)
                    Label("GitHub Releases   ·   "+BuildConfig.VERSION_NAME,15)
                }
                else -> DataSample(lib,item,value,option,phase)
            }
        }
    }
}

@Composable
private fun BoxScope.ShortPanelSample(lib: Library, mode: ShortPanelMode, tick: Long, motion: Boolean) {
    ShortsSample(lib,SHORT_PANEL,mode.ordinal,tick,motion)
    val frame = shortPanelFrame(tick,mode,motion)
    if(mode == ShortPanelMode.ON_OK) {
        Label("OK",16,if(frame.okPressed) Base else White,true,
            modifier=Modifier.align(Alignment.CenterStart).padding(start=48.dp)
                .background(if(frame.okPressed) White else Panel, CircleShape).padding(14.dp,10.dp))
    }
    if(!frame.visible) return
    if(frame.remaining > 0) Label("${frame.remaining} с",16,bold=true,
        modifier=Modifier.align(Alignment.TopStart).padding(16.dp).background(Panel,CircleShape).padding(12.dp,7.dp))
    ShortPlayerButtonPreview(lib)
}

@Composable
private fun ShortMenuSample(lib: Library, mode: ShortPreviewMode, tick: Long, motion: Boolean) {
    val position = shortMenuPlayhead(tick,mode,motion)
    val pages = remember(lib,lib.revision) {
        (lib.sections().filterNot { it == Page.TEST } + Page.SHORTS).distinct()
    }
    Row(Modifier.fillMaxSize()) {
        Column(Modifier.width(172.dp).fillMaxHeight().background(Base).padding(9.dp),
            verticalArrangement=Arrangement.Center) {
            for(page in pages) {
                val selected = page == Page.SHORTS
                val tint = if(selected) Base else Muted
                Row(Modifier.fillMaxWidth().height(38.dp).background(if(selected) White else Color.Transparent,Corner),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.width(34.dp),contentAlignment=Alignment.Center) { Glyph(page,tint) }
                    Label(page.title,14,tint,selected)
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxHeight(),contentAlignment=Alignment.Center) {
            PreviewScene(.3f,1,Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Base.copy(.85f)))
            Box(Modifier.fillMaxHeight().aspectRatio(9f/16)) {
                PreviewScene(previewPlayhead(position ?: 0L),0,Modifier.fillMaxSize())
                if(position != null) Meter(previewPlayhead(position),Modifier.align(Alignment.BottomCenter)
                    .fillMaxWidth().height(4.dp))
            }
            if(position != null) {
                val muted = mode == ShortPreviewMode.MUTED
                PlayerGlyph(NativeAction.AUDIO,White,Modifier.align(Alignment.TopEnd).padding(13.dp)
                    .background(Base.copy(.85f),CircleShape).padding(10.dp).size(24.dp).drawWithContent {
                        drawContent()
                        if(muted) {
                            val a = Offset.Zero
                            val b = Offset(size.width,size.height)
                            drawLine(Base,a,b,5.dp.toPx(),StrokeCap.Round)
                            drawLine(White,a,b,2.dp.toPx(),StrokeCap.Round)
                        }
                    })
            }
        }
    }
}

@Composable
private fun BoxScope.DataSample(lib: Library, item: Setting, value: String, option: Int, phase: Float) {
    val text = when(item) {
        PROFILE -> value
        DIRECT -> if(lib.flag("directVideo",false)) "Сначала прямой поток" else "Автовыбор потока"
        HIDDEN -> "Скрыто видео и каналов   ·   "+value
        CLEAR_SEARCH,SAVE_SEARCH -> "Запросов в истории   ·   "+readQueries(lib.prefs.getString(HISTORY_KEY,null)?:"[]").size
        CLEAR_VIEWS,RECORD -> "Видео в истории   ·   "+lib.list("history").size
        INDEX -> "Wikidata и Википедия"
        BUFFER -> value+" буфер"
        else -> item.title
    }
    Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(24.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        SettingGlyph(item,null,White,Modifier.size(30.dp))
        Label(text,21,bold=true,lines=2)
        if(item==BUFFER) {
            val target = when(option) { 0 -> .27f; 1 -> .66f; else -> 1f }
            val level = if(lib.flag("motion")) ((phase % .5f) * 5).coerceAtMost(1f) else 1f
            Box(Modifier.fillMaxWidth().height(7.dp).background(Color.White.copy(.28f),CircleShape)) {
                Box(Modifier.fillMaxWidth(level*target).fillMaxHeight().background(SettingsMint,CircleShape))
            }
        }
    }
}

@Composable
private fun BoxScope.RailSample(lib: Library,item: Setting,tick: Long) {
    val until = tick%4000L
    val expansion = if(item!=MOTION || !lib.flag("motion")) 1f else when {
        until<450 -> 0f
        until<642 -> (until-450)/192f
        until<3150 -> 1f
        else -> (1f-(until-3150)/192f).coerceAtLeast(0f)
    }
    PreviewScene(previewPlayhead(tick),0,Modifier.fillMaxSize().graphicsLayer { translationX = size.width*.26f*expansion })
    val pins = lib.list("pins")
    val pages = lib.sections()
    Box(Modifier.align(Alignment.CenterStart).fillMaxHeight().width((46+143*expansion).dp)
        .clipToBounds().background(Base.copy(.97f))) {
        Column(Modifier.wrapContentWidth(Alignment.Start,unbounded=true).width(189.dp).align(Alignment.CenterStart).fillMaxHeight().padding(8.dp),
            verticalArrangement=Arrangement.Center) {
            if(item == PINS && pins.isEmpty()) Label("Нет закреплений",15,Muted,modifier=Modifier.padding(10.dp))
            else if(item==PINS) pins.take(6).forEach {
                Row(Modifier.height(38.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                    Avatar(it,29)
                    Label(it.title,14)
                }
            }
            else pages.forEach { page ->
                Row(Modifier.height(38.dp).fillMaxWidth().background(if(page==Page.HOME) Panel else Color.Transparent, Corner),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.width(30.dp),contentAlignment=Alignment.Center) { Glyph(page,White) }
                    Label(page.title,14,bold=page==Page.HOME)
                }
            }
        }
    }
}

@Composable
private fun PreloadSample(ahead: Int) {
    Column(Modifier.fillMaxSize().background(Panel).padding(horizontal=30.dp,vertical=10.dp),
        verticalArrangement=Arrangement.spacedBy(8.dp)) {
        repeat(3) { row ->
            Row(Modifier.weight(1f),horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                repeat(3) { col ->
                    Box(Modifier.weight(1f).fillMaxHeight().clip(Corner).background(White.copy(.06f))) {
                        if(row<=ahead) PreviewScene(.3f,(row+col)%3,Modifier.fillMaxSize())
                        if(row>0) Box(Modifier.fillMaxSize().background(Base.copy(.36f)))
                        if(row==0 && col==0) Box(Modifier.fillMaxSize().border(3.dp,White,Corner))
                    }
                }
            }
        }
    }
}

@Composable
private fun BoxScope.ReadingSample(lib: Library,item: Setting,option: Int,phase: Float,paused: Boolean) {
    val font = readingSizes[if(item==READ_SIZE) option else lib.readingSize]
    val rank = if(item==RANK) option==1 else lib.flag("rankComments",false)
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Box(Modifier.align(Alignment.CenterStart).fillMaxWidth(.48f).aspectRatio(16f/9).clipToBounds()) {
            PreviewScene(phase,0,Modifier.fillMaxSize())
            if(paused) Row(Modifier.align(Alignment.TopEnd).padding(5.dp).size(30.dp).background(Base.copy(.64f),CircleShape),
                horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically) {
                repeat(2) { Box(Modifier.padding(2.dp).size(4.dp,15.dp).background(White)) }
            }
        }
        Column(Modifier.align(Alignment.CenterEnd).fillMaxWidth(.52f).fillMaxHeight().background(Color(0xff17191d))
            .padding(15.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Label("Комментарии",17,bold=true)
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                if(lib.flag("discussionAvatars")) Avatar(if(rank) Film("m","Миша","Миша",kind=Kind.CHANNEL) else Film("l","Лера","Лера",kind=Kind.CHANNEL),28)
                Label(if(rank) "Миша  ·  2 дня" else "Лера  ·  5 мин",13,Muted)
            }
            Label(if(rank) "Моисей так уютно устроился рядом с Масюсей!" else
                "Смотрите, Масюся тянется лапкой к светлячку!",font,lines=5)
        }
    }
}
