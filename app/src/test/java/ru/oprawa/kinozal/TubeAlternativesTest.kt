package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.linkhandler.LinkHandler
import org.schabi.newpipe.extractor.services.youtube.ItagItem
import org.schabi.newpipe.extractor.services.youtube.extractors.YoutubeStreamExtractor
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream
import java.io.IOException

class TubeAlternativesTest {
    private val base = "https://r1.example.googlevideo.com/videoplayback?itag="
    private val direct = base + "18&mime=video%2Fmp4&sig=test%2Bdata%3D"
    private val picture = base + "137"
    private val sound = base + "140"

    // Real NewPipe stream objects. Never fetch a page or contact a media host.
    private fun source(
        complete: () -> List<VideoStream> = { emptyList() },
        pictures: () -> List<VideoStream> = { emptyList() },
        sounds: () -> List<AudioStream> = { emptyList() },
        type: StreamType = StreamType.VIDEO_STREAM
    ): YoutubeStreamExtractor {
        ensureTube()
        val address = "https://www.youtube.com/watch?v=M7lc1UVf-VE"
        return object : YoutubeStreamExtractor(ServiceList.YouTube, LinkHandler(address, address, "M7lc1UVf-VE")) {
            override fun getStreamType() = type
            override fun getVideoStreams() = complete()
            override fun getVideoOnlyStreams() = pictures()
            override fun getAudioStreams() = sounds()
            override fun getHlsUrl(): String = throw AssertionError("HLS must remain independent")
            override fun fetchPage(): Unit = throw AssertionError("must not reload")
        }
    }

    private fun video(
        link: String = direct, only: Boolean = false, resolution: String = "360p",
        url: Boolean = true, delivery: DeliveryMethod = DeliveryMethod.PROGRESSIVE_HTTP,
        format: MediaFormat = MediaFormat.MPEG_4, codec: String? = null, height: Int = 0
    ): VideoStream {
        val builder = VideoStream.Builder().setId("item").setContent(link, url)
            .setDeliveryMethod(delivery).setMediaFormat(format).setResolution(resolution).setIsVideoOnly(only)
        if (codec != null) {
            val kind = if (only) ItagItem.ItagType.VIDEO_ONLY else ItagItem.ItagType.VIDEO
            builder.setItagItem(ItagItem(if (only) 137 else 18, kind, format, resolution).also {
                it.setHeight(height)
                it.setCodec(codec)
            })
        }
        return builder.build()
    }

    private fun audio(
        link: String = sound, type: AudioTrackType? = null, format: MediaFormat = MediaFormat.M4A,
        bitrate: Int = 128, url: Boolean = true, delivery: DeliveryMethod = DeliveryMethod.PROGRESSIVE_HTTP,
        language: String? = null
    ): AudioStream {
        val builder = AudioStream.Builder().setId("track").setContent(link, url)
            .setDeliveryMethod(delivery).setMediaFormat(format).setAverageBitrate(bitrate)
        if (type != null) builder.setAudioTrackType(type)
        if (language != null) builder.setAudioLocale(java.util.Locale.forLanguageTag(language))
        return builder.build()
    }

    @Test fun directMp4IsFirstAndSignedUrlsArePreservedWithoutLogging() {
        val rows = tubeAlternatives(source(
            complete = { listOf(video(), video()) },
            pictures = { listOf(video(picture, true, "720p60", codec = "avc1.640028", height = 1080)) },
            sounds = { listOf(audio()) }
        ))
        assertEquals(listOf(TubeAlternative(direct, null, 360), TubeAlternative(picture, sound, 1080)), rows)
        assertFalse(rows.toString().contains("googlevideo"))
        assertFalse(rows.toString().contains("sig="))
    }

    @Test fun incompleteMetadataAndAudioFailureDoNotDiscardTheMuxedVideo() {
        val rows = tubeAlternatives(source(
            complete = { listOf(video(resolution = "")) },
            pictures = { listOf(video(picture, true)) },
            sounds = { throw IOException("audio unavailable") }
        ))
        assertEquals(TubeAlternative(direct), rows.single())
        val result = tubeAlternatives(source(
            complete = { throw IOException() },
            pictures = { listOf(video(picture, true, "720p60")) },
            sounds = { listOf(audio()) }
        ))
        assertEquals(TubeAlternative(picture, sound, 720), result.single())
    }

    @Test fun originalAudioAndAvcArePreferredWithVp9AndOpusAsAnotherOption() {
        val vp9 = base + "248"
        val opus = base + "251"
        val high = base + "313"
        val rows = tubeAlternatives(source(
            pictures = { listOf(
                video(high, true, "2160p", format = MediaFormat.WEBM, codec = "vp9"),
                video(vp9, true, "1080p", format = MediaFormat.WEBM, codec = "vp09.00"),
                video(picture, true, "720p", codec = "avc1.64001f")
            ) },
            sounds = { listOf(
                audio(base + "141", AudioTrackType.DUBBED, bitrate = 256),
                audio(opus, AudioTrackType.ORIGINAL, MediaFormat.WEBMA_OPUS, 160),
                audio(base + "139", AudioTrackType.ORIGINAL, bitrate = 48),
                audio(sound, AudioTrackType.ORIGINAL)
            ) }
        ))
        assertEquals(listOf(picture, vp9, high), rows.map { it.url })
        assertEquals(listOf(sound, opus, opus), rows.map { it.audioUrl })
    }

    @Test fun aKnownRussianDubWinsOverUnspecifiedMuxedAudioUnlessTheViewerChoseAnotherLanguage() {
        val voice = base + "141"
        val audioDescription = base + "139"
        val page = source(
            complete = { listOf(video()) },
            pictures = { listOf(video(picture,true,"720p")) },
            sounds = { listOf(
                audio(sound,AudioTrackType.ORIGINAL,language="en"),
                audio(audioDescription,AudioTrackType.DESCRIPTIVE,language="ru"),
                audio(voice,AudioTrackType.DUBBED,language="ru-RU")
            ) }
        )
        assertEquals(voice,tubeAlternatives(page).first().audioUrl)
        assertEquals(sound,tubeAlternatives(page,"en").first().audioUrl)
        assertEquals(direct,tubeAlternatives(page,"ja").first().url)
        assertEquals(sound,tubeAlternatives(page,"ja").last().audioUrl)
    }

    @Test fun rejectsOtfPlaylistsPartialResponsesAndForeignHosts() {
        val bad = listOf(
            video(url = false), video(delivery = DeliveryMethod.DASH), video(delivery = DeliveryMethod.HLS),
            video("$direct&source=yt_otf"), video("$direct&type=FORMAT_STREAM_TYPE_OTF"),
            video("$direct&sq=7"), video("$direct&range=0-63"), video("$direct&live=1"),
            video(direct.replace("https:", "http:")), video(direct.replace("https://", "https://user@")),
            video(direct.replace(".com/", ".com.example/")), video(direct.replace(".com/", ".com:80/")),
            video(direct.replace("videoplayback", "api/manifest/hls_playlist")),
            video(direct.replace("video%2Fmp4", "audio%2Fmp4")), video(format = MediaFormat.WEBM),
            video(codec = "av01.0.08M.08")
        )
        assertTrue(tubeAlternatives(source(complete = { bad })).isEmpty())
    }

    @Test fun noSilentVideoWithoutAUsableCompanionEvenIfMarkedInWrongList() {
        val result = tubeAlternatives(source(
            complete = { listOf(video(picture, true)) },
            pictures = { listOf(video(picture, true), video()) },
            sounds = { listOf(audio(url = false), audio(delivery = DeliveryMethod.DASH),
                audio("https://example.net/videoplayback"), audio("$sound&otf=1")) }
        ))
        assertTrue(result.isEmpty())
    }

    @Test fun liveAndPostLiveDoNotUseProgressiveSources() {
        for (type in listOf(StreamType.LIVE_STREAM, StreamType.POST_LIVE_STREAM)) {
            assertTrue(tubeAlternatives(source(complete = { fail(); listOf(video()) }, type = type)).isEmpty())
        }
    }

    @Test fun userCancellationIsNotTreatedAsMissingAudio() {
        assertThrows(CancellationException::class.java) {
            tubeAlternatives(source(complete = { listOf(video()) }, pictures = { listOf(video(picture, true)) },
                sounds = { throw CancellationException() }))
        }
    }
}
