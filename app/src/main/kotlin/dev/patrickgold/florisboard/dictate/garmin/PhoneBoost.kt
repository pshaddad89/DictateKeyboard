/*
 * Copyright (C) 2026 pshaddad89 (fork addition to Dictate by DevEmperor)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.dictate.garmin

import android.util.Log
import dev.patrickgold.florisboard.dictate.audio.AudioDecode
import dev.patrickgold.florisboard.dictate.audio.AudioEncode
import dev.patrickgold.florisboard.dictate.audio.AudioWav
import java.io.File
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * FORK ADDITION (pshaddad89/DictateKeyboard): makes a quiet watch recording as loud as normal speech.
 *
 * One gain for the whole memo, so it changes the volume and nothing else: no noise is removed and no words
 * are squeezed, which is what made the watch's own filter sound processed.
 */
object PhoneBoost {
    private const val TAG = "GarminMemo"

    /** Average level of the spoken parts to aim for. */
    const val TARGET_DB = -20f

    /** Never more than this (16 times): beyond it a memo without speech would become a roar of noise. */
    const val MAX_GAIN_DB = 24f

    /** Level above which peaks are rounded off instead of clipped. */
    private const val KNEE = 0.8f

    /** 30 ms at 16 kHz. */
    private const val FRAME = 480

    /**
     * Writes a louder copy of [input] to [output] as m4a. False when it can't be decoded or encoded, or is
     * loud enough already; the caller then uses the original.
     */
    suspend fun boost(input: File, output: File): Boolean {
        val samples = runCatching { AudioDecode.decodeToMono16k(input) }.getOrElse {
            Log.w(TAG, "Boost: can't decode: ${it.javaClass.simpleName}")
            return false
        }
        val gain = gainFor(samples)
        Log.i(TAG, "Boost: gain x$gain")
        if (gain <= 1f) return false
        amplify(samples, gain)
        val wav = File(output.parentFile, "${output.nameWithoutExtension}.wav")
        val partial = File(output.parentFile, "${output.nameWithoutExtension}.tmp")
        return try {
            AudioWav.write(samples, AudioDecode.TARGET_SAMPLE_RATE, wav) &&
                AudioEncode.toM4a(wav, partial) != null &&
                partial.renameTo(output)
        } finally {
            wav.delete()
            partial.delete()
        }
    }

    /** The factor that brings the spoken parts of [samples] to the target level; 1 when there is nothing to do. */
    fun gainFor(samples: FloatArray): Float {
        val levels = ArrayList<Float>(samples.size / FRAME + 1)
        var start = 0
        while (start + FRAME <= samples.size) {
            levels.add(level(samples, start, start + FRAME))
            start += FRAME
        }
        if (levels.isEmpty()) return 1f
        // The loudest quarter is speech; pauses would drag the average down and overdo the gain.
        levels.sortDescending()
        val speech = levels.take((levels.size / 4).coerceAtLeast(1))
        val level = sqrt(speech.sumOf { (it * it).toDouble() } / speech.size).toFloat()
        if (level <= 1e-6f) return 1f
        val gainDb = (TARGET_DB - 20 * log10(level)).coerceIn(0f, MAX_GAIN_DB)
        return 10f.pow(gainDb / 20)
    }

    fun amplify(samples: FloatArray, gain: Float) {
        for (i in samples.indices) samples[i] = soften(samples[i] * gain)
    }

    private fun level(samples: FloatArray, from: Int, until: Int): Float {
        var sum = 0.0
        for (i in from until until) sum += samples[i] * samples[i]
        return sqrt(sum / (until - from)).toFloat()
    }

    /** Leaves normal samples alone and bends peaks so they approach 1 but never pass it. */
    private fun soften(value: Float): Float {
        val size = abs(value)
        if (size <= KNEE) return value
        val over = (size - KNEE) / (1 - KNEE)
        val bent = KNEE + (1 - KNEE) * (over / (1 + over))
        return if (value < 0) -bent else bent
    }
}
