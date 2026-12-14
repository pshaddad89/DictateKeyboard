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

import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MemoAssemblerTest {
    private val dir = File.createTempFile("memo", "").let { File(it.path + "-dir") }
    private val stored = HashMap<Long, ByteArray>()
    private var header: MemoHeader? = null
    private var diskFull = false
    private var assembler = newAssembler()

    private fun newAssembler() = MemoAssembler(dir, isKnown = { it in stored }) { id, memoHeader, _, audio ->
        if (diskFull) throw IOException()
        stored[id] = audio.readBytes()
        header = memoHeader
        audio.delete()
    }

    private val audio = ByteArray(10_000) { (it % 251).toByte() }

    private fun start(id: Long = 7) =
        assembler.onMessage(mapOf("t" to "start", "id" to id.toInt(), "noise" to 1, "nrec" to false, "boost" to true))

    /** As the SDK delivers it: the byte array as a list. */
    private fun chunk(from: Int, until: Int, id: Long = 7) = assembler.onMessage(
        mapOf("t" to "chunk", "id" to id.toInt(), "o" to from, "d" to audio.copyOfRange(from, until).toList()),
    )

    private fun end(bytes: Int = audio.size, id: Long = 7) =
        assembler.onMessage(mapOf("t" to "end", "id" to id.toInt(), "bytes" to bytes, "ms" to 5000))

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun aWholeMemoIsStoredAndConfirmed() {
        assertNull(start())
        chunk(0, 4096)
        chunk(4096, 8192)
        chunk(8192, 10_000)
        assertEquals(true, end()?.get("ok"))
        assertContentEquals(audio, stored[7])
        assertEquals(MemoHeader(noise = 1, boost = true), header)
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun repeatedMessagesChangeNothing() {
        repeat(2) { start() }
        repeat(2) { chunk(0, 4096) }
        repeat(2) { chunk(4096, 10_000) }
        chunk(0, 4096)
        repeat(2) { assertEquals(true, end()?.get("ok")) }
        assertContentEquals(audio, stored[7])
    }

    @Test
    fun aLostChunkIsAskedForAndFilledIn() {
        start()
        chunk(0, 4096)
        chunk(8192, 10_000)
        val answer = end()
        assertEquals(false, answer?.get("ok"))
        assertEquals(4096L, answer?.get("from"))
        chunk(4096, 8192)
        chunk(8192, 10_000)
        assertEquals(true, end()?.get("ok"))
        assertContentEquals(audio, stored[7])
    }

    @Test
    fun theChunkSizeMayChangeHalfway() {
        start()
        chunk(0, 4096)
        chunk(4096, 6000)
        // Overlaps what is there
        chunk(5000, 10_000)
        assertEquals(true, end()?.get("ok"))
        assertContentEquals(audio, stored[7])
    }

    @Test
    fun aMemoSurvivesTheAppBeingKilled() {
        start()
        chunk(0, 4096)
        assembler = newAssembler()
        chunk(4096, 10_000)
        assertEquals(true, end()?.get("ok"))
        assertContentEquals(audio, stored[7])
    }

    @Test
    fun twoMemosCanArriveAtOnce() {
        start(7)
        start(8)
        chunk(0, 5000, 7)
        chunk(0, 2000, 8)
        chunk(5000, 10_000, 7)
        assertEquals(true, end(id = 7)?.get("ok"))
        assertEquals(true, end(bytes = 2000, id = 8)?.get("ok"))
        assertEquals(2000, stored[8]?.size)
    }

    @Test
    fun nothingIsConfirmedThatCouldNotBeStored() {
        start()
        chunk(0, 10_000)
        diskFull = true
        assertEquals(false, end()?.get("ok"))
        diskFull = false
        assertEquals(true, end()?.get("ok"))
    }

    @Test
    fun aMemoThatIsAlreadyThereIsConfirmedAtTheStart() {
        stored[7] = audio
        assertEquals(true, start()?.get("ok"))
    }

    @Test
    fun withoutItsStartAMemoIsNotAccepted() {
        chunk(0, 10_000)
        assertEquals(false, end()?.get("ok"))
        assertTrue(stored.isEmpty())
    }

    @Test
    fun nonsenseIsIgnored() {
        assertNull(assembler.onMessage(null))
        assertNull(assembler.onMessage("hello"))
        assertNull(assembler.onMessage(mapOf("t" to "start")))
        assertNull(assembler.onMessage(mapOf("t" to "chunk", "id" to 7, "o" to -5, "d" to listOf(1))))
        start()
        assertEquals(false, end(bytes = -1)?.get("ok"))
        assertFalse(stored.containsKey(7))
    }
}

class PhoneBoostTest {
    /** One second of tone between two seconds of silence. */
    private fun speech(peak: Float) = FloatArray(48_000) {
        if (it in 16_000 until 32_000) peak * sin(2 * PI * 200 * it / 16_000).toFloat() else 0f
    }

    @Test
    fun quietSpeechIsBroughtToTheTarget() {
        val samples = speech(0.02f)
        val gain = PhoneBoost.gainFor(samples)
        PhoneBoost.amplify(samples, gain)
        // A sine's level is its peak / sqrt(2); -20 dB is 0.1
        assertEquals(0.1414f, samples.maxOf { abs(it) }, 0.005f)
    }

    @Test
    fun theGainHasALimit() {
        assertEquals(15.85f, PhoneBoost.gainFor(speech(0.0005f)), 0.01f)
    }

    @Test
    fun loudSpeechAndSilenceAreLeftAlone() {
        assertEquals(1f, PhoneBoost.gainFor(speech(0.8f)))
        assertEquals(1f, PhoneBoost.gainFor(FloatArray(16_000)))
        assertEquals(1f, PhoneBoost.gainFor(FloatArray(0)))
    }

    @Test
    fun peaksAreRoundedOffNotClipped() {
        val samples = floatArrayOf(0.1f, 0.5f, -0.9f)
        PhoneBoost.amplify(samples, 4f)
        assertEquals(0.4f, samples[0], 0.001f)
        assertTrue(samples[1] > 0.8f && samples[1] < 1f)
        assertTrue(samples[2] < -samples[1] && samples[2] > -1f)
    }
}

class SnoozeTest {
    private fun morning(now: String) = LocalDateTime.ofInstant(
        java.time.Instant.ofEpochMilli(MemoReminders.tomorrowMorning(LocalDateTime.parse(now))),
        ZoneId.systemDefault(),
    ).toString()

    @Test
    fun tomorrowMorningIsEightOClock() {
        assertEquals("2026-12-15T08:00", morning("2026-12-14T22:30"))
        assertEquals("2026-12-15T08:00", morning("2026-12-14T07:00"))
    }

    @Test
    fun afterMidnightItIsTheMorningThatFollows() {
        assertEquals("2026-12-15T08:00", morning("2026-12-15T01:30"))
    }
}
