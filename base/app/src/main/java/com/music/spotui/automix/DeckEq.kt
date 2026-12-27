/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.automix

import android.annotation.TargetApi
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.os.Build
import app.myspoti.automix.Features
import kotlin.math.abs

/**
 * A player's three-band EQ for the mixes (low under 180 Hz, mid, high over 2.5 kHz), as Android's
 * DynamicsProcessing on its audio session: it acts on what is heard now, not after the player's
 * buffer (an AudioProcessor would be late by the whole buffer). Neutral (0 dB) outside a mix. Null
 * when the phone refuses the effect: the mixes then use the gains alone.
 */
abstract class DeckEq private constructor() {
    abstract fun set(lowDb: Double, highDb: Double)
    abstract fun release()
    fun neutral() = set(0.0, 0.0)

    private class Oreo(private val eq: Equalizer) : DeckEq() {
        private val range = eq.bandLevelRange
        private val bands = List(eq.numberOfBands.toInt()) { eq.getCenterFreq(it.toShort()) / 1000 }
        private val levels = IntArray(bands.size) { Int.MIN_VALUE }

        override fun set(lowDb: Double, highDb: Double) {
            runCatching {
                bands.forEachIndexed { index, hz ->
                    val gain = when {
                        hz <= Features.LOW_HZ -> lowDb
                        hz >= Features.HIGH_HZ -> highDb
                        else -> 0.0
                    }
                    val level = (gain * 100).toInt().coerceIn(range[0].toInt(), range[1].toInt())
                    if (level != levels[index]) { eq.setBandLevel(index.toShort(), level.toShort()); levels[index] = level }
                }
            }
        }

        override fun release() { runCatching { eq.release() } }
    }

    @TargetApi(28)
    private class Modern(private val dp: DynamicsProcessing) : DeckEq() {
        private var low = 0f
        private var high = 0f

        /** Band levels in dB (0 = untouched, down to -30). */
        override fun set(lowDb: Double, highDb: Double) {
            val l = lowDb.toFloat().coerceIn(-40f, 0f)
            val h = highDb.toFloat().coerceIn(-40f, 0f)
            if (abs(l - low) < 0.25f && abs(h - high) < 0.25f) return
            runCatching {
                if (abs(l - low) >= 0.25f) dp.setPreEqBandAllChannelsTo(0, DynamicsProcessing.EqBand(true, Features.LOW_HZ.toFloat(), l))
                if (abs(h - high) >= 0.25f) dp.setPreEqBandAllChannelsTo(2, DynamicsProcessing.EqBand(true, 20_000f, h))
                low = l; high = h
            }
        }

        override fun release() { runCatching { dp.release() } }
    }

    companion object {
        fun attach(sessionId: Int): DeckEq? {
            if (sessionId <= 0) return null
            return try {
                if (Build.VERSION.SDK_INT >= 28) modern(sessionId) else oreo(sessionId)
            } catch (e: Exception) {
                AutoMix.journal("EQ unavailable on session $sessionId: ${e.javaClass.simpleName}: ${e.message}"); null
            } catch (e: LinkageError) {
                AutoMix.journal("EQ unavailable on session $sessionId: ${e.javaClass.simpleName}: ${e.message}"); null
            }
        }

        private fun oreo(sessionId: Int): DeckEq {
            val eq = Equalizer(0, sessionId)
            try { return Oreo(eq).also { it.neutral(); eq.enabled = true } }
            catch (e: Exception) { runCatching { eq.release() }; throw e }
            catch (e: LinkageError) { runCatching { eq.release() }; throw e }
        }

        @TargetApi(28)
        private fun modern(sessionId: Int): DeckEq {
            val cfg = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2, true, 3, false, 0, false, 0, false,
            ).setPreferredFrameDuration(10f).build()
            val eq = DynamicsProcessing.Eq(true, true, 3)
            eq.setBand(0, DynamicsProcessing.EqBand(true, Features.LOW_HZ.toFloat(), 0f))
            eq.setBand(1, DynamicsProcessing.EqBand(true, Features.HIGH_HZ.toFloat(), 0f))
            eq.setBand(2, DynamicsProcessing.EqBand(true, 20_000f, 0f))
            cfg.setPreEqAllChannelsTo(eq)
            val dp = DynamicsProcessing(0, sessionId, cfg)
            try { dp.enabled = true; return Modern(dp) }
            catch (e: Exception) { runCatching { dp.release() }; throw e }
            catch (e: LinkageError) { runCatching { dp.release() }; throw e }
        }
    }
}
