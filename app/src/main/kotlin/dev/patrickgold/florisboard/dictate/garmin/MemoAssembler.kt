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
import java.io.RandomAccessFile

/** What the watch says about a memo in its "start" message. */
data class MemoHeader(val noise: Int, val boost: Boolean)

/**
 * FORK ADDITION (pshaddad89/DictateKeyboard): puts the watch's messages back together into audio files.
 * The message layout is in PROTOCOL.md of the garmin-voice-memo repository.
 *
 * Everything goes straight to [dir], so a memo that is being streamed survives this process being killed
 * between two chunks. Only audio that continues the file is kept: its length is then the one thing to
 * remember, and after a lost chunk the watch is told to carry on from there. No Android in here, so it can
 * be unit tested.
 */
class MemoAssembler(
    private val dir: File,
    /** Whether a memo with this id was stored before, even if it has been deleted since. */
    private val isKnown: (id: Long) -> Boolean,
    /** Takes over the finished audio. Returns only once it is safely stored; throws if that fails. */
    private val store: (id: Long, header: MemoHeader, durationMs: Long, audio: File) -> Unit,
) {

    /** Handles one message and returns the answer for the watch, if it gets one. */
    fun onMessage(message: Any?): Map<String, Any>? {
        val fields = message as? Map<*, *> ?: return null
        val id = (fields["id"] as? Number)?.toLong()?.takeIf { it > 0 } ?: return null
        return when (fields["t"]) {
            "start" -> start(id, fields)
            "chunk" -> {
                chunk(id, fields)
                null
            }
            "end" -> end(id, fields)
            else -> null
        }
    }

    private fun start(id: Long, fields: Map<*, *>): Map<String, Any>? {
        if (isKnown(id)) return saved(id)
        dir.mkdirs()
        val noise = (fields["noise"] as? Number)?.toInt() ?: 0
        headerFile(id).writeText("$noise ${fields["boost"] == true}")
        return null
    }

    private fun chunk(id: Long, fields: Map<*, *>) {
        val offset = (fields["o"] as? Number)?.toLong() ?: return
        val data = bytesOf(fields["d"]) ?: return
        // Without a header this is not a memo that was announced
        if (offset < 0 || offset + data.size > MAX_BYTES || !headerFile(id).exists()) return
        val file = audioFile(id)
        val have = file.length()
        // Behind a gap, or already there (the watch repeats what it heard no answer to)
        if (offset > have || offset + data.size <= have) return
        RandomAccessFile(file, "rw").use {
            it.seek(offset)
            it.write(data)
        }
    }

    private fun end(id: Long, fields: Map<*, *>): Map<String, Any> {
        if (isKnown(id)) return saved(id)
        val expected = (fields["bytes"] as? Number)?.toLong() ?: return failed(id, "Bad message")
        if (expected !in 1..MAX_BYTES) return failed(id, "Bad size")
        val file = audioFile(id)
        val have = file.length()
        if (have > expected) {
            file.delete()
            return missing(id, 0)
        }
        // The header can be lost too; the audio is no use without knowing whether to boost it
        if (!headerFile(id).exists()) return failed(id, "Missed the start")
        if (have < expected) return missing(id, have)
        return try {
            RandomAccessFile(file, "rw").use { it.fd.sync() }
            store(id, readHeader(id), (fields["ms"] as? Number)?.toLong() ?: 0L, file)
            headerFile(id).delete()
            saved(id)
        } catch (e: Exception) {
            failed(id, "Couldn't save")
        }
    }

    /** Throws away halves of memos whose rest never came. */
    fun cleanUp(olderThan: Long) {
        dir.listFiles()?.filter { it.lastModified() < olderThan }?.forEach { it.delete() }
    }

    private fun readHeader(id: Long): MemoHeader {
        val parts = headerFile(id).readText().split(' ')
        return MemoHeader(parts.getOrNull(0)?.toIntOrNull() ?: 0, parts.getOrNull(1) == "true")
    }

    private fun audioFile(id: Long) = File(dir, "$id.ogg")

    private fun headerFile(id: Long) = File(dir, "$id.head")

    private fun saved(id: Long) = mapOf<String, Any>("t" to "ack", "id" to id, "ok" to true)

    private fun missing(id: Long, from: Long) =
        mapOf<String, Any>("t" to "ack", "id" to id, "ok" to false, "from" to from)

    private fun failed(id: Long, reason: String) =
        mapOf<String, Any>("t" to "ack", "id" to id, "ok" to false, "msg" to reason)

    /** Garmin's SDK delivers a watch ByteArray as a List<Byte>. */
    private fun bytesOf(value: Any?): ByteArray? = when (value) {
        is ByteArray -> value
        is List<*> -> ByteArray(value.size) { (value[it] as? Number ?: return null).toByte() }
        else -> null
    }?.takeIf { it.isNotEmpty() }

    companion object {
        /** Far more than the watch's five minutes of Opus. */
        const val MAX_BYTES = 8L * 1024 * 1024
    }
}
