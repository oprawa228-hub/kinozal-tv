@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package ru.oprawa.kinozal

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import ru.oprawa.kinozal.NativeAction.*

@Composable
internal fun NativePlayer(film: Film, library: Library, close: () -> Unit,
        tube: TubePlayback? = null, reload: ((Long?) -> Unit)? = null,
        switchShort: (Int) -> Boolean = { false }, recover: ((Long?) -> Unit)? = null,
        recoveryPosition: Long? = null, onArchive: (() -> Unit)? = null,
        refreshLive: (suspend () -> LiveSource)? = null, recommendationsVisible: Boolean = false,
        openChannel: ((Film) -> Unit)? = null, onPlaying: () -> Unit = {},
        preview: Boolean = false, shortHome: HomeState? = null, warm: ShortWarmup? = null,
        nextShort: Film? = null, switchTime: Long = 0L, guide: () -> Unit) {
    val context = LocalContext.current
    val session = remember(film, library, tube) {
        val buffer = if (film.short && tube != null && !preview) warm?.claim(tube,library) else null
        NativeSession(context, film, library, tube, refreshLive != null, openChannel != null, preview, switchTime, buffer)
    }
    val reportHistory = remember(session, library.revision,preview) {
        !preview && canReportWatch(film, tube?.film?.id, library.signedIn, library.signedIn && library.flag("youtubeHistory",false))
    }
    val historyAccount = if (reportHistory) LocalTvAccount.current else null
    val captionSize = remember(library,library.revision) { library.captionSize }
    // Permission may now change while this player is paused under Settings.
    SideEffect {
        if(!preview) session.promote()
        if (historyAccount == null) {
            session.history?.cancel()
            session.history = null
        } else if (session.history == null) session.history = historyAccount.watchHistory(film.id)
    }
    if (library.signedIn) SideEffect { session.protectAccountPlayback() }
    if (tube != null && !film.live) BindTubeFrames(session, tube.frames)
    val host = androidx.activity.compose.LocalActivity.current as MainActivity
    var visible by remember { mutableStateOf(true) }
    if(film.youtube && !film.short && visible && session.playing && session.firstFrame) LaunchedEffect(session) {
        delay(2200)
        if(!session.disposed && session.player.isPlaying) onPlaying()
    }
    if (film.youtube && visible && !preview) LaunchedEffect(session) {
        val details = playerByline(film)
        currentCoroutineContext().ensureActive()
        session.applyByline(details)
        playerChannel(details)?.let(::posterRequest)?.let { PosterStore.load(it,large = false) }
    }
    val chat = remember(film.id,library) { ChatPanelState(library) }
    val hasChat = film.live && !tube?.chatToken.isNullOrEmpty()
    val docked = hasChat && !session.ended && chat.hasPanel && !session.reading && session.error == null
    val dockedChoices = docked && session.panel == NativePanel.CHOICES
    val showChat = docked && !dockedChoices
    if (hasChat) ChatSubscription(chat,film.id,tube.chatToken.orEmpty(),
        visible && !session.settingsOpen && session.error == null && !session.ended)
    LaunchedEffect(session, session.requestAlternate, visible) {
        if (visible && !session.disposed && session.requestAlternate) recover?.invoke(session.restartPosition() ?: recoveryPosition)
    }
    val request = session.liveRequest
    if (request != null && visible && session.playing && refreshLive != null) {
        LaunchedEffect(session,request) {
            val result = refreshLive()
            currentCoroutineContext().ensureActive()
            if (visible && host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                session.replaceLiveSource(request,result)
            }
        }
    }
    val next by rememberUpdatedState(switchShort)
    val pageSize = shortHome?.fetched?.get("SHORTS")?.size
    LaunchedEffect(session,session.ended,visible,preview,pageSize,shortHome?.shortFeed?.loading) {
        if (!preview && visible && session.advanceShort && session.ended && !session.settingsOpen &&
            session.panel in listOf(NativePanel.HIDDEN,NativePanel.BAR)) {
            if (library.flag("shortRepeat",false)) {
                session.advanceShort = false
                session.handle(Remote.PLAY,close,guide)
            } else if (next(1)) session.advanceShort = false
            else if (shortHome?.shortFeed?.loading != true) {
                session.advanceShort = false
                session.panel = NativePanel.BAR
                session.command = PLAY
            }
        }
    }
    if (film.short && warm != null && !preview) {
        // STATE_ENDED clears playing in the same frame as the automatic hand-off.
        val keep = library.shortAhead && visible && session.firstFrame && (session.playing || session.ended) &&
            !session.settingsOpen && session.error == null
        LaunchedEffect(session,nextShort?.id,keep) {
            if(!keep || nextShort == null) { warm.clear(); return@LaunchedEffect }
            delay(240)
            if(!session.disposed && !session.ended) warm.prepareNext(nextShort,library,context) {
                !session.disposed && session.player.isPlaying && canBufferShort(
                    session.player.totalBufferedDuration,session.player.duration - session.player.currentPosition)
            }
        }
    }
    if (film.short && !preview && !session.settingsOpen && session.panel == NativePanel.HIDDEN && session.error == null) {
        DisposableEffect(session) {
            host.shortSpeed = { hold ->
                session.holdShort(hold)
            }
            onDispose {
                session.holdShort(false)
                host.shortSpeed = null
            }
        }
    }
    val sponsor = if(preview) SponsorStatus() else rememberSponsorStatus(film, library)
    val raw = sponsor.markers
    // Never use a catalogue duration, especially for adaptive streams with changing windows.
    val segments = remember(raw, session.duration) { normalize(raw, session.duration) }
    val latest by rememberUpdatedState(segments)
    // The topmost remote handler can belong to a sheet, a channel or a chat panel.
    // Playback must follow the Activity even when that sheet owns all input.
    DisposableEffect(host,session) {
        val lifecycle = host.lifecycle
        visible = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        session.foreground = visible
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when(event) {
                Lifecycle.Event.ON_PAUSE -> {
                    visible = false
                    session.suspendPlayback()
                }
                Lifecycle.Event.ON_RESUME -> {
                    session.foreground = true
                    visible = true
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        session.open(recoveryPosition)
        onDispose {
            lifecycle.removeObserver(observer)
            session.release()
        }
    }
    LaunchedEffect(session) {
        while (isActive) {
            session.tick(latest)
            delay(if (latest.isNotEmpty()) 90L else 200L)
        }
    }
    val peer = remember(film.stream) { discussionPeerId(film) }
    if (peer != null) {
        LaunchedEffect(session) {
            val text = peerDescription(peer)
            if (text.isNotBlank()) {
                session.description = listOf(film.info, text).filter { it.isNotBlank() }.joinToString("\n\n")
                session.chapters = parseChapters(text,film.length)
                session.reportGuest("Media3 chapters=${session.chapters.size}")
            }
        }
        if (session.wantPreviews) LaunchedEffect(session) {
            session.board = peerBoard(peer)
            session.reportGuest("Media3 previews=${session.board != null}")
        }
    }
    LaunchedEffect(session, session.firstInput) {
        val input = session.firstInput
        if (input != 0L) {
            withFrameNanos {
                session.reportGuest("Media3 firstKeyToFrameCallbackMs=${clockMs() - input}")
            }
        }
    }
    fun leavePlayer() {
        if (session.live) {
            visible = false
            session.suspendPlayback()
        }
        close()
    }
    if(!preview) PlayerRemoteHandler(if (hasChat && chat.focused) null else session, pause = { session.suspendPlayback() }) { key ->
        when {
            session.settingsOpen -> Unit
            session.live && session.ended && key == Remote.OK && onArchive != null -> onArchive()
            session.live && session.error != null && key == Remote.OK && reload != null -> reload(null)
            session.live && session.ended && key == Remote.OK && reload != null -> reload(session.restartPosition() ?: recoveryPosition)
            session.live && (session.error != null || session.ended) -> session.handle(key,::leavePlayer,guide)
            session.error != null && key == Remote.OK && reload != null -> reload(session.restartPosition() ?: recoveryPosition)
            hasChat && chat.focused -> chat.handle(key,{ session.panel = NativePanel.INFO },guide)
            key == Remote.OK && session.buttonTarget == CHANNEL ->
                session.channel?.let { owner ->
                    session.player.pause()
                    session.command = PLAY
                    session.panel = NativePanel.BAR
                    openChannel?.invoke(owner)
                }
            hasChat && session.buttonTarget == CHAT &&
                (key == Remote.OK || key == Remote.HOLD) -> {
                chat.toggle(key == Remote.HOLD)
                session.panel = NativePanel.HIDDEN
            }
            hasChat && key == Remote.HOLD -> { session.panel = NativePanel.HIDDEN; chat.showControls() }
            film.short && session.panel in listOf(NativePanel.HIDDEN,NativePanel.BAR) &&
                key in listOf(Remote.UP,Remote.DOWN) -> {
                if (!switchShort(if(key == Remote.DOWN) 1 else -1)) {
                    session.boundary(key,shortHome?.shortFeed?.loading == true)
                }
            }
            film.short && session.panel == NativePanel.HIDDEN && key in listOf(Remote.LEFT,Remote.RIGHT) ->
                session.stepShort(if(key == Remote.RIGHT) 3000 else -3000)
            else -> session.handle(key,::leavePlayer,guide)
        }
    }
    Box(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize().background(Color.Black), horizontalArrangement = chatDockOrder(library.chatLeft)) {
            Box(Modifier.weight(1f).fillMaxHeight()) {
                if (film.short) Poster(film,Modifier.matchParentSize().alpha(.2f).blur(26.dp))
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            useController = false
                            isFocusable = false
                            player = session.player
                        }
                    },
                    modifier = Modifier.fillMaxHeight().fillMaxWidth(if (session.reading) .59f else 1f),
                    onRelease = { it.player = null },
                    update = { view ->
                        view.player = session.player
                        view.subtitleView?.configureCaptions(captionSize)
                        // Positioned WebVTT cues ignore bottomPaddingFraction. Reserve the actual
                        // space under the panel while keeping the video and the text size fixed.
                        val bottom = if (recommendationsVisible) .50f else when (session.panel) {
                            NativePanel.BAR -> if(film.short) 0f else .46f
                            NativePanel.SEEK -> .44f
                            NativePanel.CHAPTERS -> .40f
                            else -> 0f
                        }
                        val side = if(session.panel == NativePanel.CHOICES && !dockedChoices) .40f else 0f
                        view.subtitleView?.setPadding(0,0,(view.width * side).toInt(),(view.height * bottom).toInt())
                    }
                )
                if(film.short && !session.firstFrame && session.error == null) {
                    Poster(film,Modifier.align(Alignment.Center).fillMaxHeight().aspectRatio(9f/16f))
                }
                if (session.dim) Box(Modifier.fillMaxSize().background(Color.Black.copy(.55f)))
                if (!preview && hasChat && chat.overlay && !session.settingsOpen && !session.ended &&
                    session.error == null && !recommendationsVisible && (session.panel == NativePanel.HIDDEN ||
                    session.panel == NativePanel.BAR || session.panel == NativePanel.SEEK)) {
                    ChatOverlay(chat,library,controls = session.panel != NativePanel.HIDDEN)
                }
                if (!preview && !session.settingsOpen) NativeOverlay(session, if (library.marks) segments else emptyList(), dockedChoices)
            }
            if (dockedChoices) {
                Box(Modifier.fillMaxWidth(chatPaneFraction(library.chatWidth)).fillMaxHeight().background(Base)) {
                    SelectTrack(session, docked = true)
                }
            } else if (showChat) ChatSide(chat,library)
        }
        if (film.short && !preview && shortHome != null && session.firstFrame) {
            ShortActions(session,shortHome)
        } else if (!film.live && film.youtube && !preview && shortHome != null && session.firstFrame && library.signedIn) {
            PlayerAccountActions(session,shortHome)
        }
        if (session.settingsOpen) PlayerSettingsOverlay(library) {
            session.finishSettings(host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        }
    }
}

internal enum class NativePanel { HIDDEN, BAR, SEEK, CHOICES, INFO, CHAPTERS, DISCUSSION, MORE }

internal class NativeSession(context: Context, val film: Film, private val library: Library,
    tube: TubePlayback? = null, private val canRefreshLive: Boolean = false,
    private val canOpenChannel: Boolean = false, private var previewOnly: Boolean = false,
    private val switchTime: Long = 0L, private val buffer: ShortBuffer? = null) : Player.Listener, PlayerInput {
    // A late pause or release after sign-out must never write an account video to the guest library.
    private var accountPlayback = library.signedIn
    private val guest get() = !accountPlayback && !library.signedIn

    fun protectAccountPlayback() {
        if (accountPlayback) return
        accountPlayback = true
        if (SAVE in available) updateActions()
        if (command == SAVE) command = PLAY
    }

    fun reportGuest(message: String) {
        if (guest) report(message)
    }

    var disposed = false
        private set
    private fun playerBuilder(context: Context) = ExoPlayer.Builder(context,CaptionRenderers(context))
        .setAudioAttributes(AudioAttributes.DEFAULT, !previewOnly || library.shortPreview == ShortPreviewMode.SOUND)
        .setHandleAudioBecomingNoisy(true)
    private val prepared = buffer?.attach { playerBuilder(context.applicationContext) }
    private val bufferedSource = prepared?.second
    val player = prepared?.first ?: playerBuilder(context.applicationContext)
        .apply { configureVideoBuffer(this,library.bufferMode) }.build()
    private val hasChat = film.live && !tube?.chatToken.isNullOrEmpty()
    val chatOn get() = hasChat && library.chatVisible
    private val transport = tube?.transport
    private val direct = transport?.direct
    private val source = MediaItem.Builder().setMediaId(film.id)
        .setUri(transport?.hls ?: direct?.url ?: film.stream.ifBlank { "android.resource://${context.packageName}/raw/iceland" })
        .apply {
            if (transport?.hls != null) setMimeType(MimeTypes.APPLICATION_M3U8)
            if (film.live) setLiveConfiguration(MediaItem.LiveConfiguration.Builder()
                .setMinPlaybackSpeed(.97f).setMaxPlaybackSpeed(1.03f).build())
        }
        .build()
    private val paired = direct?.audioUrl?.let { url ->
        val factory = DefaultMediaSourceFactory(context.applicationContext)
        val audioItem = MediaItem.Builder().setMediaId(film.id).setUri(url).build()
        MergingMediaSource(true, true, factory.createMediaSource(source), factory.createMediaSource(audioItem))
    }
    var requestAlternate by mutableStateOf(false)
        private set
    var foreground = true
    private val reconnect = LiveRecovery(canRefreshLive)
    var liveRequest by mutableStateOf<LiveAttempt?>(null)
        private set
    private var started = clockMs()
    private var lastSave = started
    private var lastInput = started
    var firstFrame by mutableStateOf(false)
        private set
    var history: WatchHistory? = null
    private var firstAudio = false
    private var ready = false
    var firstInput by mutableLongStateOf(0L)
        private set
    private var skipMode = library.mode
    private var skip = SkipSession(film.live, skipMode)
    private var undoTarget: Long? = null
    private val trackPreferences = TrackPreferences(library.prefs)
    private var triedInferredVoice = false
    private var previousTracks: TrackSelectionParameters? = null
    private var rollbackUntil = 0L
    private var quality: TrackSelectionOverride? = null
    private var tracks = Tracks.EMPTY
    private var languages by mutableStateOf<Map<NativeAction,List<NativeOption>>>(emptyMap())
    private var messageUntil = 0L
    private var bufferingSince = started
    var buffering by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var message by mutableStateOf<String?>(null)
    var panel by mutableStateOf(NativePanel.HIDDEN)
    val reading get() = panel == NativePanel.INFO || panel == NativePanel.DISCUSSION
    private val readingPause = ReadingPause()
    private val settingsPause = ReadingPause()
    var settingsOpen by mutableStateOf(false)
        private set
    var advanceShort = false
    var confirmLike by mutableStateOf<AccountAction?>(null)
    private var likeAction by mutableStateOf<AccountAction?>(null)
    val shortLiked get() = likeAction == AccountAction.REMOVE_LIKE
    fun updateLike(action: AccountAction?) {
        if(likeAction == action) return
        likeAction = action
        updateActions()
    }
    fun reactionFeedback(text: String) {
        if(text.isNotBlank()) notifyUser(text)
        lastInput = clockMs()
    }
    val shortHint get() = film.short && library.shortHint
    val clockVisible get() = library.flag("clock")
    var shortBoost by mutableFloatStateOf(1f)
        private set
    val discussion by lazy { DiscussionReader(library.flag("rankComments",false)) }
    var byline by mutableStateOf(film)
        private set
    val channel get() = if (canOpenChannel) playerChannel(byline) else null
    fun applyByline(details: Film) {
        if (disposed || details.key != film.key || details == byline) return
        byline = details
        if (!live && (channel != null) != (CHANNEL in available)) updateActions()
    }
    var command by mutableStateOf(PLAY)
    private var buttons = library.playerButtons()
    private var available = listOf(PLAY)
    private var barWidth = 884
    var strip by mutableStateOf(buttons.layout(available,barWidth))
        private set
    var moreIndex by mutableIntStateOf(0)
        private set
    val buttonTarget get() = when (panel) {
        NativePanel.MORE -> strip.overflow.getOrNull(moreIndex)
        NativePanel.BAR -> strip.anchor(command)
        else -> null
    }
    var options by mutableStateOf(emptyList<NativeOption>())
    var selection by mutableIntStateOf(0)
    var duration by mutableLongStateOf(0L)
    var position by mutableLongStateOf(0L)
    var cursor by mutableLongStateOf(0L)
    private val window = Timeline.Window()
    private val selectionLive = LiveCursor()
    var liveEdge by mutableLongStateOf(0L)
        private set
    var liveDelay by mutableLongStateOf(0L)
        private set
    var live by mutableStateOf(film.live)
    var playing by mutableStateOf(true)
    val saved get() = guest && library.has("saved", film)
    var dim by mutableStateOf(false)
    var ended by mutableStateOf(false)
    var videoQuality by mutableStateOf(NativeVideoQuality())
        private set
    // Called on the playback thread for every frame. Sample on the existing UI tick
    // instead of posting callbacks or touching Compose state at video frame rate.
    @Volatile private var frameHeight = 0
    private var outputStarted = false
    private val frameMetadata = VideoFrameMetadataListener { _, _, format, _ ->
        if (frameHeight != format.height) frameHeight = format.height
    }
    private var preferredSpeed = library.defaultSpeed
    private var preferredQuality = library.qualityCap
    private var ranked = library.flag("rankComments",false)
    var speed by mutableFloatStateOf(if (film.short || film.live) 1f else preferredSpeed)
    var notice by mutableStateOf<Segment?>(null)
    var canUndo by mutableStateOf(false)
    val noticeDuration get() = skip.noticeDuration(position)
    var infoScroll by mutableIntStateOf(0)
    var infoMax = 0
    var infoStep = 1
    var description by mutableStateOf(film.info)
    var chapters by mutableStateOf(tube?.chapters.orEmpty())
    var chapter by mutableIntStateOf(0)
    var wantPreviews by mutableStateOf(false)
    var board by mutableStateOf<ChapterBoard?>(null)

    fun currentChapter(at: Long = position) = chapters.indexOfLast { it.start <= at }

    private val stalls = VodWatchdog()
    private var droppedFrames = 0L
    private val audio = object : AnalyticsListener {
        override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
            this@NativeSession.droppedFrames += droppedFrames
        }

        override fun onAudioPositionAdvancing(eventTime: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) {
            if (firstAudio) return
            firstAudio = true
            if(film.short && switchTime > 0) reportGuest("Shorts switchToAudioMs=${clockMs() - switchTime}")
            reportGuest("Media3 audioAdvancingMs=${clockMs() - started} mime=${player.audioFormat?.sampleMimeType}")
        }
    }

    fun promote() {
        if(!previewOnly || disposed) return
        previewOnly = false
        player.repeatMode = Player.REPEAT_MODE_OFF
        player.setAudioAttributes(AudioAttributes.DEFAULT,true)
        player.volume = 1f
        if(firstFrame) {
            if(guest) library.watched(film)
            firstShortPanel()
        }
        reportGuest("Shorts promoted position=${player.currentPosition} volume=${player.volume}")
    }

    private fun firstShortPanel() {
        if(film.short && !previewOnly && panel == NativePanel.HIDDEN &&
            library.shortPanel != ShortPanelMode.ON_OK) {
            lastInput = clockMs()
            panel = NativePanel.BAR
        }
    }

    fun restartPosition(): Long? =
        if(live || film.short || !firstFrame || ended) null else player.currentPosition.coerceAtLeast(0)

    fun open(recoveryPosition: Long?) {
        if(previewOnly) {
            player.volume = if(library.shortPreview == ShortPreviewMode.SOUND) 1f else 0f
            player.repeatMode = Player.REPEAT_MODE_ONE
            reportGuest("Shorts preview volume=${player.volume}")
        }
        player.addListener(this)
        player.addAnalyticsListener(audio)
        player.setVideoFrameMetadataListener(frameMetadata)
        val start = if (film.live || film.id == "segment-test") C.TIME_UNSET
            else recoveryPosition ?: library.start(film).takeIf { guest || it > 0 } ?: C.TIME_UNSET
        if (speed != 1f) player.setPlaybackSpeed(speed)
        val cap = preferredQuality
        if(cap > 0) {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setMaxVideoSize(Int.MAX_VALUE, cap).build()
            reportGuest("Media3 preferredHeight=$cap")
        }
        player.trackSelectionParameters = trackPreferences.prepare(player.trackSelectionParameters)
        when {
            bufferedSource != null -> {
                reportGuest("Shorts buffered complete=${buffer?.completed}")
                player.setMediaSource(bufferedSource, start.coerceAtLeast(0))
            }
            paired != null -> player.setMediaSource(paired, start)
            else -> player.setMediaItem(source, start)
        }
        reportGuest("Media3 open id=${film.id} startMs=${start.takeIf { it >= 0 } ?: 0}")
        player.prepare()
        if (foreground) player.play()
    }

    override fun onRenderedFirstFrame() {
        if (disposed || player.currentMediaItem?.mediaId != film.id) return
        outputStarted = true
        updateOutput()
        if (firstFrame) return
        firstFrame = true
        history?.samplePlayer()
        if (guest && !previewOnly) library.watched(film)
        if (film.short && guest) reportGuest("Shorts firstFrame preview=$previewOnly record=${!previewOnly && library.flag("record")}")
        firstShortPanel()
        if(film.short && switchTime > 0) reportGuest("Shorts switchToFrameMs=${clockMs() - switchTime}")
        reportGuest("Media3 firstFrameMs=${clockMs() - started} position=${player.currentPosition} duration=${player.duration} live=${player.isCurrentMediaItemLive}")
    }

    private var hasCaption = false
    override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) {
        val showing = cueGroup.cues.isNotEmpty()
        if (showing != hasCaption) {
            hasCaption = showing
            if (BuildConfig.DEBUG) reportGuest("Media3 captions visible=$showing")
        }
    }

    override fun onVideoSizeChanged(videoSize: VideoSize) {
        if (videoSize.height > 0) reportGuest("Media3 output=${videoSize.width}x${videoSize.height} position=${player.currentPosition}")
    }

    private fun updateOutput() {
        if (!outputStarted) return
        val next = videoQuality.withOutput(frameHeight, player.videoSize.height)
        if (next != videoQuality) {
            videoQuality = next
            reportGuest("Media3 quality current=${next.current} manual=${next.manual} cap=${next.cap}")
        }
    }

    override fun onTrackSelectionParametersChanged(parameters: TrackSelectionParameters) {
        updateQualityMode(parameters)
        if (panel == NativePanel.CHOICES && command == QUALITY) options = choices(QUALITY)
    }

    private fun updateQualityMode(parameters: TrackSelectionParameters) {
        // A live playlist refresh can remove the group targeted by an old override.
        val selected = parameters.overrides.values.firstOrNull { choice ->
            choice.mediaTrackGroup.type == C.TRACK_TYPE_VIDEO && choice.trackIndices.size == 1 &&
                tracks.groups.any { it.mediaTrackGroup == choice.mediaTrackGroup && it.isTrackSupported(choice.trackIndices[0]) }
        }
        quality = selected
        videoQuality = videoQuality.copy(
            manual = selected?.let { it.mediaTrackGroup.getFormat(it.trackIndices[0]).height } ?: 0,
            cap = parameters.maxVideoHeight.takeIf { it in 1 until Int.MAX_VALUE } ?: 0
        )
    }

    override fun onTracksChanged(tracks: Tracks) {
        this.tracks = tracks
        updateQualityMode(player.trackSelectionParameters)
        languages = listOf(AUDIO,CAPTIONS).associateWith { nativeOptions(it,tracks,null,speed) }
        updateActions()
        if (!live && !firstFrame && !triedInferredVoice && previousTracks == null &&
            tracks.isTypeSelected(C.TRACK_TYPE_AUDIO) && choices(AUDIO).isNotEmpty()) {
            val preferred = trackPreferences.defaults().preferredAudio
            inferredVoice(choices(AUDIO),preferred)?.override?.let { voice ->
                // Try once before the first frame. This is not a user choice and must not be persisted.
                triedInferredVoice = true
                previousTracks = player.trackSelectionParameters
                rollbackUntil = clockMs() + 10000
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setOverrideForType(voice).build()
            }
        }
        reportGuest("Media3 tracks quality=${choices(QUALITY).map { it.label }} audio=${tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)} " +
            "audioOptions=${choices(AUDIO).size} text=${choices(CAPTIONS).size} " +
            "sound=${activeLanguage(AUDIO)?.compact} subtitles=${activeLanguage(CAPTIONS)?.compact}")
    }

    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
        val nowLive = film.live || player.isCurrentMediaItemLive
        if (nowLive) updateLiveWindow()
        if (nowLive != live) updateActions()
    }

    private fun updateLiveWindow() {
        val timeline = player.currentTimeline
        val index = player.currentMediaItemIndex
        val at = if (index in 0 until timeline.windowCount)
            timeline.getWindow(index,window).defaultPositionMs else 0
        liveEdge = broadcastEdge(player.isCurrentMediaItemSeekable,at,player.duration)
        liveDelay = behindBroadcast(liveEdge,player.currentPosition)
        if ((liveDelay > 0) != (EDGE in available)) updateActions()
        if (panel == NativePanel.SEEK) {
            if (liveEdge <= 0) panel = NativePanel.BAR
            else cursor = selectionLive.target(liveEdge)
        }
    }

    private fun updateActions() {
        live = film.live || player.isCurrentMediaItemLive
        available = if (live) broadcastActions(
            hasChat,choices(QUALITY).isNotEmpty(),liveDelay > 0,
            captions = choices(CAPTIONS).isNotEmpty(),audio = choices(AUDIO).isNotEmpty()
        ) else buildList {
            if (film.short && guest) add(SAVE)
            if (!guest && likeAction != null) add(LIKE)
            if (channel != null) add(CHANNEL)
            add(DETAILS)
            if (canDiscuss(film)) add(COMMENTS)
            add(PLAY)
            if (choices(QUALITY).isNotEmpty()) add(QUALITY)
            add(SPEED)
            if (choices(CAPTIONS).isNotEmpty()) add(CAPTIONS)
            if (choices(AUDIO).isNotEmpty()) add(AUDIO)
        }
        updateStrip()
    }

    fun fitButtons(widthDp: Int) {
        if (barWidth == widthDp) return
        barWidth = widthDp
        updateStrip()
    }

    fun displayStrip(widthDp: Int): PlayerStrip {
        val current = strip
        return if (widthDp == barWidth) current else buttons.layout(available,widthDp)
    }

    private fun updateStrip() {
        val focused = strip.overflow.getOrNull(moreIndex)
        strip = buttons.layout(available,barWidth)
        moreIndex = strip.overflow.indexOf(focused).coerceAtLeast(0)
        if (panel == NativePanel.MORE && strip.overflow.isEmpty()) {
            panel = NativePanel.BAR
            command = focused?.let(strip::anchor) ?: PLAY
        }
        if (command !in strip.actions && command !in strip.overflow) {
            command = PLAY
            if (panel == NativePanel.CHOICES) panel = NativePanel.BAR
        } else if (panel == NativePanel.CHOICES) {
            val selectedChoice = options.getOrNull(selection)
            options = choices(command)
            selection = options.indexOfFirst { it.description == selectedChoice?.description }
                .takeIf { it >= 0 } ?: selection.coerceIn(0, options.lastIndex.coerceAtLeast(0))
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState != Player.STATE_READY && playbackState != Player.STATE_ENDED) history?.interrupt()
        ended = playbackState == Player.STATE_ENDED
        advanceShort = ended && film.short && !previewOnly && !settingsOpen && confirmLike == null &&
            panel in listOf(NativePanel.BAR,NativePanel.HIDDEN)
        playing = player.playWhenReady && !ended
        if (playbackState == Player.STATE_BUFFERING) bufferingSince = clockMs()
        if (live && playbackState == Player.STATE_READY && messageUntil == Long.MAX_VALUE) message = null
        if (!ready && playbackState == Player.STATE_READY) {
            ready = true
            reportGuest("Media3 readyMs=${clockMs() - started} seekable=${player.isCurrentMediaItemSeekable}")
        }
        if (ended) {
            if (live) {
                reconnect.finish()
                liveRequest = null
                panel = NativePanel.HIDDEN
                message = null
            }
            history?.checkpoint(ended = true)
            save()
            reportGuest("Media3 ended position=${player.currentPosition}")
        }
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        playing = playWhenReady && !ended
        if (!playWhenReady) {
            if (live && messageUntil == Long.MAX_VALUE) message = null
            history?.checkpoint()
            save()
        }
        reportGuest("Media3 playWhenReady=$playWhenReady position=${player.currentPosition}")
    }

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        history?.interrupt()
    }

    override fun onPlayerError(error: PlaybackException) {
        if (disposed || live && (reconnect.terminal || liveRequest != null)) return
        history?.checkpoint()
        reportGuest("Media3 error=${error.errorCodeName} elapsedMs=${clockMs() - started}")
        skip.dismiss()
        val previous = previousTracks
        previousTracks = null
        if (live) {
            val problem = liveProblem(error)
            if (problem != LiveProblem.UNAVAILABLE) {
                queueLive(problem,clockMs())
                return
            }
        }
        if (previous != null && clockMs() < rollbackUntil) {
            player.trackSelectionParameters = previous
            trackPreferences.rollback()
            notifyUser("Дорожка недоступна. Возвращаем прежнюю")
            player.prepare()
            return
        }
        val recoverable = error.errorCode in setOf(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
        if (!live && (!firstFrame || recoverable && !film.short) && player.playWhenReady && foreground &&
            transport?.recovery != null && !requestAlternate) {
            requestAlternate = true
            reportGuest("Media3 source failure, retry with ${transport.recovery}")
            return
        }
        if (live) reconnect.finish()
        this.error = when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> "Нет соединения с источником"
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "Источник не ответил вовремя"
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "Сервер отклонил запрос видео"
            PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> "Фрагмент больше не доступен в эфире"
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> "Устройство не может воспроизвести этот формат"
            else -> if (live) "Прямой эфир недоступен" else "Не получилось воспроизвести видео"
        }
        panel = NativePanel.HIDDEN
    }

    private fun queueLive(problem: LiveProblem, now: Long) {
        val attempt = reconnect.fail(problem,now)
        if (attempt != null) {
            reportGuest("Media3 live recovery=${attempt.action} attempt=${attempt.number} cause=$problem")
            return
        }
        error = if (problem == LiveProblem.UNAVAILABLE || problem == LiveProblem.EXPIRED)
            "Прямой эфир недоступен" else "Не удалось восстановить эфир"
        panel = NativePanel.HIDDEN
        message = null
        if (player.playbackState != Player.STATE_IDLE) player.stop()
    }

    // Run after Media3 has completed its error transition to IDLE. Reconnect in the
    // same player so volume, track preferences, chat, history and play intent survive.
    private fun monitorLive(now: Long) {
        val allowed = foreground && player.playWhenReady &&
            player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
        val state = player.playbackState
        val monitor = allowed && liveRequest == null &&
            (state == Player.STATE_BUFFERING || state == Player.STATE_READY)
        if (reconnect.stalled(now,position,monitor,state == Player.STATE_BUFFERING)) {
            player.stop()
            queueLive(LiveProblem.STALLED,now)
        }
        val waiting = liveRequest ?: reconnect.pending ?: return
        if (!allowed) return
        message = waiting.label
        messageUntil = Long.MAX_VALUE
        val attempt = reconnect.take(now,allowed) ?: return
        when (attempt.action) {
            LiveAction.EDGE -> {
                player.seekToDefaultPosition()
                player.prepare()
            }
            LiveAction.REFRESH -> liveRequest = attempt
        }
    }

    fun replaceLiveSource(attempt: LiveAttempt, result: LiveSource) {
        if (disposed || !foreground || !player.playWhenReady || liveRequest !== attempt ||
            !live || ended || error != null || reconnect.terminal) return
        liveRequest = null
        when (result) {
            LiveSource.Temporary -> queueLive(LiveProblem.NETWORK,clockMs())
            LiveSource.Unavailable -> queueLive(LiveProblem.UNAVAILABLE,clockMs())
            LiveSource.Finished -> {
                reconnect.finish()
                player.pause()
                player.stop()
                playing = false
                ended = true
                panel = NativePanel.HIDDEN
                message = null
            }
            is LiveSource.Updated -> {
                val item = source.buildUpon().setUri(result.hls).setMimeType(MimeTypes.APPLICATION_M3U8).build()
                outputStarted = false
                frameHeight = 0
                videoQuality = NativeVideoQuality()
                player.setMediaItem(item)
                if (!disposed && !reconnect.terminal && reconnect.pending == null) player.prepare()
            }
        }
    }

    private fun save() {
        if (guest && !previewOnly && firstFrame && !live && film.id != "segment-test") {
            library.save(film, player.currentPosition, player.duration, ended)
        }
        lastSave = clockMs()
    }

    fun suspendPlayback() {
        readingPause.cancel()
        settingsPause.cancel()
        if (!foreground || disposed) return
        foreground = false
        player.pause()
        save()
    }

    fun release() {
        disposed = true
        reconnect.finish()
        liveRequest = null
        history?.let {
            if (library.signedIn && library.flag("youtubeHistory",false)) {
                if (player.isPlaying) it.samplePlayer()
                it.finish()
            } else it.cancel()
        }
        save()
        reportGuest("Media3 release position=${player.currentPosition} frame=$firstFrame dropped=$droppedFrames")
        player.removeListener(this)
        player.removeAnalyticsListener(audio)
        player.clearVideoFrameMetadataListener(frameMetadata)
        try { player.release() } finally { buffer?.close() }
    }

    private fun notifyUser(text: String) {
        message = text
        messageUntil = clockMs() + 2000
    }

    private fun WatchHistory.samplePlayer(now: Long = clockMs(), at: Long = player.currentPosition,
                                         length: Long = player.duration) {
        sample(now, at, firstFrame && player.currentMediaItem?.mediaId == film.id,
            player.isPlaying && error == null, live, length)
    }

    fun tick(segments: List<Segment>) {
        val now = clockMs()
        updateOutput()
        position = player.currentPosition.coerceAtLeast(0)
        duration = player.duration.coerceAtLeast(0)
        history?.samplePlayer(now, position, duration)
        val isReady = player.playbackState == Player.STATE_READY
        buffering = player.playbackState == Player.STATE_BUFFERING && now - bufferingSince > 500 &&
            foreground && player.playWhenReady
        if (!live && !previewOnly && !disposed && error == null && !requestAlternate) {
            when(stalls.sample(now, foreground && player.playWhenReady && !ended,
                player.playbackState == Player.STATE_BUFFERING, player.isPlaying, transport?.recovery != null)) {
                VodAction.WAIT -> Unit
                VodAction.SWITCH -> {
                    history?.checkpoint()
                    reportGuest("Media3 buffering timeout, switching transport")
                    requestAlternate = true
                    return
                }
                VodAction.PREPARE -> {
                    notifyUser("Повторяем подключение…")
                    player.stop()
                    player.prepare()
                    return
                }
                VodAction.STOP -> {
                    error = "Источник не ответил вовремя"
                    panel = NativePanel.HIDDEN
                    player.stop()
                    return
                }
            }
        }
        if (live && !ended) updateLiveWindow()
        if (message != null && now > messageUntil) message = null
        if (live && !ended && error == null && !disposed) monitorLive(now)
        if (guest && player.isPlaying && now - lastSave >= 3000) save()
        if(film.short && !previewOnly && !settingsOpen && firstFrame && !ended && error == null &&
            panel == NativePanel.HIDDEN && library.shortPanel == ShortPanelMode.ALWAYS) {
            command = PLAY
            panel = NativePanel.BAR
        }
        val timeout = if(film.short) shortPanelTimeout(library.shortPanel,library.timeout)
            else library.timeout * 1000L
        if (timeout > 0 && !settingsOpen && confirmLike == null && panel == NativePanel.BAR &&
            playing && firstFrame && now - lastInput >= timeout) {
            panel = NativePanel.HIDDEN
        }
        if (live || error != null || !firstFrame) return
        if (skip.update(position, isReady || ended, now)) {
            reportGuest("SponsorBlock seekConfirmed position=$position")
        }
        undoTarget?.let { target ->
            if (isReady && position in target..(target + 1500)) {
                reportGuest("SponsorBlock undoConfirmed position=$position")
                undoTarget = null
            }
        }
        if (player.isPlaying && panel != NativePanel.SEEK) {
            skip.enter(position, segments, now, player.isCurrentMediaItemSeekable)?.let { skipTo(position,it) }
        }
        notice = skip.skipped ?: skip.offer
        canUndo = skip.skipped != null
    }

    private fun skipTo(from: Long, target: Long) {
        reportGuest("SponsorBlock skip id=${film.id} from=$from to=$target skippedMs=${target - from}")
        player.seekTo(target)
    }

    private fun acceptNotice() {
        val now = clockMs()
        if (canUndo) {
            skip.undo(now)?.let { target ->
                reportGuest("SponsorBlock undo from=${player.currentPosition} to=$target")
                undoTarget = target
                player.seekTo(target)
            }
        } else if (player.isCurrentMediaItemSeekable) {
            val from = player.currentPosition
            skip.accept(from, now)?.let { skipTo(from,it) }
        }
        notice = null
    }

    private fun choices(action: NativeAction) = languages[action] ?: nativeOptions(action, tracks, quality, speed)

    fun activeLanguage(action: NativeAction) = languages[action]?.firstOrNull { it.active }

    private fun choose(option: NativeOption) {
        if (command == SPEED) {
            speed = option.speed
            player.setPlaybackSpeed(speed)
        } else {
            val type = command.type
            previousTracks = player.trackSelectionParameters
            rollbackUntil = clockMs() + 10000
            val change = player.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(type)
                .setTrackTypeDisabled(type, command == CAPTIONS && option.override == null)
            if(command == QUALITY) {
                val cap = if(option.override == null) library.qualityCap else 0
                change.setMaxVideoSize(Int.MAX_VALUE,if(cap > 0) cap else Int.MAX_VALUE)
            }
            option.override?.let { change.setOverrideForType(it) }
            trackPreferences.choose(command, option, change)
            player.trackSelectionParameters = change.build()
            if (command == QUALITY) {
                notifyUser("Качество · ${option.label}")
            }
        }
        reportGuest("Media3 choice=$command value=${option.description} position=${player.currentPosition} play=$playing")
        panel = NativePanel.BAR
    }

    private fun play() {
        if (ended) {
            skip = SkipSession(live, library.mode)
            notice = null
            player.seekToDefaultPosition()
        }
        player.play()
    }

    fun boundary(key: Remote, loading: Boolean) = notifyUser(when {
        key == Remote.UP -> "Первый ролик"
        loading -> "Загружаем ещё…"
        else -> "Конец подборки"
    })

    fun holdShort(held: Boolean) {
        if (disposed || !film.short) return
        val target = if (held) library.shortBoost else 1f
        if (target == shortBoost) return
        shortBoost = target
        player.setPlaybackSpeed(if (held) target else speed)
        reportGuest("Media3 shortSpeed=" + player.playbackParameters.speed)
    }

    fun stepShort(delta: Long) {
        if (duration > 0 && player.isCurrentMediaItemSeekable) seekTo(player.currentPosition + delta)
    }

    private fun seek() {
        if (live) {
            updateLiveWindow()
            if (liveEdge <= 0) {
                notifyUser("На этом эфире перемотка недоступна")
                return
            }
            selectionLive.start(liveEdge,player.currentPosition)
            cursor = selectionLive.target(liveEdge)
        } else {
            if (!player.isCurrentMediaItemSeekable || duration <= 0) return
            cursor = player.currentPosition
            wantPreviews = true
        }
        panel = NativePanel.SEEK
    }

    override fun press(button: PlayerButton, heldMs: Long): Boolean {
        if (disposed || settingsOpen || error != null) return false
        if (live && (!foreground || ended || liveRequest != null || reconnect.pending != null)) return false
        val gesture = if (live) liveGesture(button,panel,liveEdge,heldMs)
            else playerGesture(button,panel,film.short,live,heldMs)
        if (gesture == PlayerGesture.PASS || !player.isCurrentMediaItemSeekable || player.duration <= 0) return false
        duration = player.duration
        recordInput(button.name)
        when (gesture) {
            PlayerGesture.SCRUB -> {
                if (panel != NativePanel.SEEK) seek()
                if (live) {
                    if (liveEdge <= 0) return false
                    if (!selectionLive.move(liveEdge,button.direction,heldMs) && heldMs > 0) return false
                    cursor = selectionLive.target(liveEdge)
                } else {
                    val next = seekCursor(cursor,duration,button.direction,heldMs)
                    if (heldMs > 0 && next == cursor) return false
                    cursor = next
                }
                if (heldMs == 0L) reportGuest("Media3 seekPreview key=$button cursor=$cursor")
            }
            PlayerGesture.CHAPTER_FOCUS -> {
                chapter = (chapter + button.direction).coerceIn(0,chapters.lastIndex.coerceAtLeast(0))
            }
            PlayerGesture.CHAPTER_SEEK, PlayerGesture.CHAPTER_PREVIEW -> {
                val preview = gesture == PlayerGesture.CHAPTER_PREVIEW
                val target = chapterTarget(chapters,if (preview) cursor else player.currentPosition,
                    duration,button.direction)
                when {
                    target == null -> notifyUser(when {
                        chapters.isEmpty() -> "У видео нет глав"
                        button.direction < 0 -> "Первая глава"
                        else -> "Последняя глава"
                    })
                    preview -> cursor = target
                    else -> seekTo(target)
                }
            }
            PlayerGesture.PASS -> return false
        }
        return true
    }

    private fun goLive() {
        player.seekToDefaultPosition()
        player.play()
        panel = NativePanel.HIDDEN
        reportGuest("Media3 returnLive position=${player.currentPosition}")
    }

    private fun commitLiveSeek() {
        updateLiveWindow()
        if (liveEdge <= 0) return
        if (selectionLive.behind == 0L) return goLive()
        val target = selectionLive.target(liveEdge)
        reportGuest("Media3 liveSeek delayMs=${liveEdge-target} edgeMs=$liveEdge target=$target")
        player.seekTo(target)
        panel = NativePanel.HIDDEN
    }

    private fun seekTo(time: Long) {
        skip.dismiss()
        notice = null
        undoTarget = null
        reportGuest("Media3 manualSeek from=${player.currentPosition} to=$time")
        player.seekTo(time.coerceIn(0, duration))
        panel = NativePanel.HIDDEN
    }

    private fun beginReading(target: NativePanel) {
        if (readingPause.enter(library.flag("pauseOnRead",false), playing, live)) player.pause()
        panel = target
    }

    fun finishReading() {
        if (!reading) return
        lastInput = clockMs()
        // A Short that ended during reading must not jump to the next item on Back.
        if (ended) command = PLAY
        panel = if (ended || panel == NativePanel.INFO || film.short && library.shortPanel == ShortPanelMode.ALWAYS) NativePanel.BAR else NativePanel.HIDDEN
        if (readingPause.leave(ended) && error == null && !disposed && foreground) player.play()
    }

    fun finishSettings(resumed: Boolean) {
        if (!settingsOpen || disposed) return
        lastInput = clockMs()
        settingsOpen = false
        buttons = library.playerButtons()
        if (skipMode != library.mode) {
            skipMode = library.mode
            skip = SkipSession(live, skipMode)
            notice = null
            canUndo = false
            undoTarget = null
        }
        val newOrder = library.flag("rankComments",false)
        if (ranked != newOrder) {
            ranked = newOrder
            discussion.choose(if (ranked) 1 else 0, film.youtube)
        }
        if (!live && !film.short && preferredSpeed != library.defaultSpeed) {
            preferredSpeed = library.defaultSpeed
            speed = preferredSpeed
            player.setPlaybackSpeed(speed)
        }
        if (preferredQuality != library.qualityCap) {
            preferredQuality = library.qualityCap
            // An explicit choice for this video has priority over the automatic cap.
            if (quality == null) {
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setMaxVideoSize(Int.MAX_VALUE, preferredQuality.takeIf { it > 0 } ?: Int.MAX_VALUE)
                    .build()
            }
        }
        updateActions()
        command = SETTINGS
        panel = NativePanel.BAR
        if (settingsPause.leave(ended) && resumed && foreground && error == null) player.play()
    }

    fun transportKey(key: Remote): Boolean {
        when (key) {
            Remote.PAUSE -> { readingPause.cancel(); player.pause() }
            Remote.PLAY -> { readingPause.cancel(); play() }
            Remote.TOGGLE -> { readingPause.cancel(); if (playing) player.pause() else play() }
            else -> return false
        }
        return true
    }

    private fun execute() {
        if (panel == NativePanel.BAR) command = strip.anchor(command)
        when (command) {
            PLAY -> if (playing) player.pause() else play()
            MORE -> panel = NativePanel.MORE
            SETTINGS -> {
                if (settingsPause.enter(true,playing,false)) player.pause()
                settingsOpen = true
            }
            EDGE -> goLive()
            SAVE -> if (guest) library.toggle("saved", film)
            LIKE -> confirmLike = likeAction
            DIM -> dim = !dim
            COMMENTS -> beginReading(NativePanel.DISCUSSION)
            DETAILS -> beginReading(NativePanel.INFO)
            else -> {
                options = choices(command)
                selection = options.indexOfFirst { it.active }.coerceAtLeast(0)
                if (options.isNotEmpty()) panel = NativePanel.CHOICES
            }
        }
    }

    private fun move(delta: Int) {
        val actions = strip.actions
        val index = actions.indexOf(strip.anchor(command))
        command = actions[(index + delta).coerceIn(0, actions.lastIndex)]
        panel = NativePanel.BAR
    }

    private fun recordInput(key: String) {
        lastInput = clockMs()
        if (firstInput == 0L) {
            firstInput = lastInput
            reportGuest("Media3 firstKey=$key elapsedMs=${lastInput - started}")
        }
    }

    fun handle(key: Remote, close: () -> Unit, guide: () -> Unit) {
        if (!foreground && key != Remote.BACK) return
        recordInput(key.name)
        if (live && (error != null || ended)) {
            if (key == Remote.BACK) close()
            if (key == Remote.OK && foreground && !disposed) {
                player.stop()
                reconnect.manualRetry()
                error = null
                ended = false
                player.play()
                playing = player.playWhenReady
                queueLive(if (canRefreshLive) LiveProblem.EXPIRED else LiveProblem.WINDOW,clockMs())
            }
            return
        }
        if (error != null) {
            if (key == Remote.BACK) close()
            if (key == Remote.OK) {
                started = clockMs()
                error = null
                if (live) player.seekToDefaultPosition()
                player.prepare()
                player.play()
            }
            return
        }
        if (transportKey(key)) return
        when (panel) {
            NativePanel.MORE -> when (key) {
                Remote.BACK, Remote.LEFT -> { panel = NativePanel.BAR; command = MORE }
                Remote.UP -> moreIndex = (moreIndex - 1).coerceAtLeast(0)
                Remote.DOWN -> moreIndex = (moreIndex + 1).coerceAtMost(strip.overflow.lastIndex.coerceAtLeast(0))
                Remote.OK -> strip.overflow.getOrNull(moreIndex)?.let { action ->
                    command = action
                    execute()
                    if (panel == NativePanel.MORE) { panel = NativePanel.BAR; command = MORE }
                }
                else -> Unit
            }
            NativePanel.DISCUSSION -> if (key == Remote.BACK) finishReading()
            NativePanel.CHAPTERS -> when (key) {
                Remote.BACK -> panel = NativePanel.HIDDEN
                Remote.UP -> panel = NativePanel.BAR
                Remote.DOWN -> { panel = NativePanel.HIDDEN; guide() }
                Remote.LEFT -> chapter = (chapter - 1).coerceAtLeast(0)
                Remote.RIGHT -> chapter = (chapter + 1).coerceAtMost(chapters.lastIndex)
                Remote.OK -> chapters.getOrNull(chapter)?.let { seekTo(it.start) }
                else -> Unit
            }
            NativePanel.INFO -> when (key) {
                Remote.BACK, Remote.LEFT -> finishReading()
                Remote.DOWN -> infoScroll = minOf(infoMax, infoScroll + infoStep)
                Remote.UP -> infoScroll = maxOf(0, infoScroll - infoStep)
                else -> Unit
            }
            NativePanel.CHOICES -> when (key) {
                Remote.BACK, Remote.LEFT -> {
                    if (command in strip.overflow) {
                        command = MORE
                        panel = NativePanel.MORE
                    } else panel = NativePanel.BAR
                }
                Remote.UP -> selection = (selection - 1).coerceAtLeast(0)
                Remote.DOWN -> selection = (selection + 1).coerceAtMost(options.lastIndex)
                Remote.OK -> options.getOrNull(selection)?.let(::choose)
                else -> Unit
            }
            NativePanel.SEEK -> when (key) {
                Remote.BACK -> panel = NativePanel.HIDDEN
                Remote.DOWN -> panel = NativePanel.BAR
                Remote.LEFT, Remote.RIGHT -> press(if (key == Remote.LEFT) PlayerButton.LEFT else PlayerButton.RIGHT,0)
                Remote.OK -> if (live) commitLiveSeek() else seekTo(cursor)
                else -> Unit
            }
            NativePanel.HIDDEN, NativePanel.BAR -> {
                val hidden = panel == NativePanel.HIDDEN
                if (hidden) command = PLAY
                when (key) {
                    Remote.BACK -> when {
                        !hidden && film.short && library.shortPanel == ShortPanelMode.ALWAYS -> close()
                        !hidden -> panel = NativePanel.HIDDEN
                        notice != null -> { skip.dismiss(); notice = null }
                        else -> close()
                    }
                    Remote.OK -> when {
                        !hidden -> execute()
                        notice != null -> acceptNotice()
                        else -> panel = NativePanel.BAR
                    }
                    Remote.LEFT -> move(-1)
                    Remote.RIGHT -> move(1)
                    Remote.UP -> seek()
                    Remote.DOWN -> {
                        if (!live && chapters.isNotEmpty() && duration > 0 && player.isCurrentMediaItemSeekable) {
                            chapter = currentChapter().coerceAtLeast(0)
                            wantPreviews = true
                            panel = NativePanel.CHAPTERS
                        } else {
                            panel = NativePanel.HIDDEN
                            guide()
                        }
                    }
                    else -> Unit
                }
            }
        }
    }
}
