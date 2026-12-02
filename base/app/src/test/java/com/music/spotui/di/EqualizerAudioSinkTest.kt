package com.music.spotui.di

import android.app.Application
import android.content.Context
import android.media.AudioFormat
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import app.myspoti.engine.Http
import app.myspoti.engine.HttpRequest
import app.myspoti.engine.android.Media3DrmPlayer
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.EqualizerPref
import com.music.spotui.data.preferences.EqPreset
import com.music.spotui.data.preferences.readAutoEqCatalog
import com.music.spotui.extensions.ExtensionAudio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioTrack
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class EqualizerAudioSinkTest {
    @Test fun localRendererAppliesAutoEqTo16BitPcm() = checkSink(C.ENCODING_PCM_16BIT, 16)

    @Test fun localRendererAppliesAutoEqTo24BitPcm() = checkSink(C.ENCODING_PCM_24BIT, 24)

    @Test fun cachedExtensionAudioUsesAutoEq() = checkPlayback(useAutoEq = true, cachedExtension = true)

    @Test fun cachedExtensionAudioUsesManualEq() = checkPlayback(useAutoEq = false, cachedExtension = true)

    @Test fun localFileUsesAutoEq() = checkPlayback(useAutoEq = true, cachedExtension = false)

    @Test fun localFileUsesManualEq() = checkPlayback(useAutoEq = false, cachedExtension = false)

    private fun checkPlayback(useAutoEq: Boolean, cachedExtension: Boolean) {
        val app = RuntimeEnvironment.getApplication()
        Graph::class.java.getDeclaredField("app").apply { isAccessible = true }.set(null, app)
        val trackId = "extension-eq-fixture"
        val key = "ext:$trackId"
        val rate = 48_000
        val hz = 1_000.0
        val samples = ShortArray(rate) { (8192 * sin(2 * PI * hz * it / rate)).roundToInt().toShort() }
        val wav = ByteBuffer.allocate(44 + samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        wav.put("RIFF".toByteArray()).putInt(wav.capacity() - 8).put("WAVEfmt ".toByteArray())
        wav.putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        wav.put("data".toByteArray()).putInt(samples.size * 2)
        samples.forEach(wav::putShort)
        val cache = if (cachedExtension) SongPlayer.mediaCache(app) else null
        val file = if (cachedExtension) null else File.createTempFile("local-eq-", ".wav", app.cacheDir)
        val item = if (cache != null) {
            val track = ExtensionAudio.localTrack(SongsModel(1, "Test tone", "", "", "", "", spotifyTrackId = trackId))
            val spec = DataSpec.Builder().setUri(track.uri).setKey(key).setLength(wav.capacity().toLong()).build()
            val span = cache.startReadWrite(key, 0, spec.length)
            val writer = CacheDataSink.Factory().setCache(cache).createDataSink()
            try {
                writer.open(spec)
                writer.write(wav.array(), 0, wav.capacity())
            } finally {
                try { writer.close() } finally { cache.releaseHoleSpan(span) }
            }
            cache.applyContentMetadataMutations(key, ContentMetadataMutations.setContentLength(ContentMetadataMutations(), spec.length))
            assertTrue(cache.isCached(key, 0, spec.length))
            MediaItem.fromUri(track.uri)
        } else {
            val wavFile = checkNotNull(file)
            wavFile.writeBytes(wav.array())
            MediaItem.fromUri(android.net.Uri.fromFile(wavFile))
        }

        val tuning = if (useAutoEq) {
            val profile = readAutoEqCatalog(File("src/main/assets/autoeq/profiles.tsv").bufferedReader())
                .single { it.model == "Sennheiser HD 600" && it.matches(listOf("oratory1990")) }.tuning()
            EqualizerPref.setAutoEqProfile(app, profile)
            EqTuning(profile.gains, profile.preamp, profile.fixedBands)
        } else {
            val preset = EqPreset.VOCAL
            EqualizerPref.setPreset(app, preset)
            EqualizerPref.setEnabled(app, true)
            EqTuning(preset.gains, preset.preamp)
        }
        val build = LocalPlayer::class.java.getDeclaredMethod("build", Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
        val player = build.apply { isAccessible = true }.invoke(LocalPlayer, true, false) as ExoPlayer
        val pcm = ConcurrentLinkedQueue<ByteArray>()
        val listener = ShadowAudioTrack.OnAudioDataWrittenListener { _, data, _ -> pcm.add(data) }
        ShadowAudioTrack.addAudioDataListener(listener)
        try {
            player.setMediaItem(item)
            player.prepare()
            player.play()
            val deadline = System.nanoTime() + 10_000_000_000L
            while (pcm.sumOf { it.size } < samples.size * 2 && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                player.playerError?.let { throw it }
                if (player.playbackState == Player.STATE_ENDED) break
                Thread.sleep(5)
            }
            val captured = pcm.toList()
            assertEquals("decoded samples", samples.size * 2, captured.sumOf { it.size })
            val output = ByteBuffer.wrap(captured.reduce(ByteArray::plus)).order(ByteOrder.LITTLE_ENDIAN)
            output.position(output.limit() / 2)
            var energy = 0.0
            while (output.hasRemaining()) {
                val sample = output.short.toDouble()
                energy += sample * sample
            }
            val original = samples.drop(samples.size / 2).sumOf { it.toDouble() * it }
            val expected = referenceEqDb(tuning, hz, rate)
            val measured = 10 * log10(energy / original)
            assertEquals(expected, measured, 0.01)
        } finally {
            ShadowAudioTrack.removeAudioDataListener(listener)
            player.release()
            EqualizerPref.setEnabled(app, false)
            cache?.removeResource(key)
            file?.delete()
        }
    }

    @Test fun nativeSpotifySinkAppliesBothEqualizersDuringPlayback() {
        val app = RuntimeEnvironment.getApplication()
        val player = Media3DrmPlayer(
            app, http = object : Http {
                override suspend fun request(request: HttpRequest): Nothing = error("No network in this test")
            }, looper = Looper.getMainLooper(), audioProcessors = arrayOf(EqualizerProcessor()),
        )
        try {
            val renderers = Class.forName("${Media3DrmPlayer::class.java.name}\$Renderers")
                .declaredConstructors.single().apply { isAccessible = true }.newInstance(player)
            val sink = buildAudioSink(app, renderers, enableFloatOutput = true)
            val aac = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).setChannelCount(2).setSampleRate(48_000).build()
            assertFalse(sink.supportsFormat(aac))
            assertFalse(sink.getFormatOffloadSupport(aac).isFormatSupported)
            checkSink(C.ENCODING_PCM_16BIT, 16, sink)
        } finally {
            player.release()
        }
    }

    private fun checkSink(encoding: Int, bits: Int, playerSink: AudioSink? = null) {
        val app = RuntimeEnvironment.getApplication()
        Graph::class.java.getDeclaredField("app").apply { isAccessible = true }.set(null, app)
        val profile = readAutoEqCatalog(File("src/main/assets/autoeq/profiles.tsv").bufferedReader())
            .single { it.model == "Sennheiser HD 600" && it.matches(listOf("oratory1990")) }.tuning()
        val rate = 48_000
        val frames = rate
        val hz = 16_000.0
        val sink = playerSink ?: buildLocalAudioSink(app)
        val captured = ByteArrayOutputStream()
        val listener = ShadowAudioTrack.OnAudioDataWrittenListener { _, data, format ->
            assertEquals(AudioFormat.ENCODING_PCM_16BIT, format.encoding)
            assertEquals(rate, format.sampleRate)
            captured.write(data)
        }
        ShadowAudioTrack.addAudioDataListener(listener)
        try {
            EqualizerPref.setEnabled(app, false)
            val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setSampleRate(rate).setChannelCount(1).setPcmEncoding(encoding).build()
            sink.configure(format, 0, null)
            sink.play()
            fun play(startUs: Long): Double {
                captured.reset()
                val chunkFrames = 480
                val input = ByteBuffer.allocateDirect(chunkFrames * (bits / 8)).order(ByteOrder.LITTLE_ENDIAN)
                for (start in 0 until frames step chunkFrames) {
                    input.clear()
                    repeat(chunkFrames) { i ->
                        val sample = (0.2 * (1 shl (bits - 1)) * sin(2 * PI * hz * (start + i) / rate)).roundToInt()
                        input.put(sample.toByte()).put((sample shr 8).toByte())
                        if (bits == 24) input.put((sample shr 16).toByte())
                    }
                    input.flip()
                    assertTrue(sink.handleBuffer(input, startUs + start * 1_000_000L / rate, 1))
                }
                val output = ByteBuffer.wrap(captured.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
                assertEquals(frames * Short.SIZE_BYTES, output.remaining())
                output.position(output.limit() / 2)
                var energy = 0.0
                while (output.hasRemaining()) {
                    val sample = output.short.toDouble()
                    energy += sample * sample
                }
                return energy
            }
            val withoutEq = play(0L)
            EqualizerPref.setPreset(app, EqPreset.BASS_BOOST)
            EqualizerPref.setAutoEqProfile(app, profile)
            val withEq = play(1_000_000L)
            val measured = 10 * log10(withEq / withoutEq)
            val expected = referenceEqDb(EqTuning(profile.gains, profile.preamp, profile.fixedBands), hz, rate)
            println("${bits}-bit input at $hz Hz: AudioTrack $measured dB, reference $expected dB")
            assertEquals(expected, measured, 0.01)
            EqualizerPref.setAutoEqEnabled(app, false)
            val manual = EqPreset.BASS_BOOST
            assertEquals(referenceEqDb(EqTuning(manual.gains, manual.preamp), hz, rate),
                10 * log10(play(2_000_000L) / withoutEq), 0.01)
            EqualizerPref.setAutoEqEnabled(app, true)
            assertEquals(expected, 10 * log10(play(3_000_000L) / withoutEq), 0.01)
            EqualizerPref.setEnabled(app, false)
            assertEquals(0.0, 10 * log10(play(4_000_000L) / withoutEq), 0.01)
        } finally {
            ShadowAudioTrack.removeAudioDataListener(listener)
            sink.release()
            EqualizerPref.setEnabled(app, false)
        }
    }

    private fun buildLocalAudioSink(context: Context): AudioSink {
        val renderers = Class.forName("${LocalPlayer::class.java.name}\$Renderers")
            .getDeclaredField("INSTANCE").apply { isAccessible = true }.get(null)
        return buildAudioSink(context, renderers, enableFloatOutput = true)
    }

    private fun buildAudioSink(context: Context, renderers: Any, enableFloatOutput: Boolean): AudioSink {
        val build = DefaultRenderersFactory::class.java.getDeclaredMethod(
            "buildAudioSink", Context::class.java, Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType
        ).apply { isAccessible = true }
        return (build.invoke(renderers, context, enableFloatOutput, true) as AudioSink).also { sink ->
            sink.setListener(object : AudioSink.Listener {
                override fun onPositionDiscontinuity() = Unit
                override fun onUnderrun(bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) = Unit
                override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) = Unit
            })
        }
    }
}
