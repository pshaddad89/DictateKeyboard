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

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

/**
 * FORK ADDITION (pshaddad89/DictateKeyboard): one voice memo from the Garmin watch.
 *
 * @property id when it was recorded, in seconds since 1970; also names its files
 * @property text null until it was transcribed; empty when nothing was understood
 * @property problem why there is no text yet, in words for the user
 * @property failed the problem will not go away by itself, so it is not tried again
 * @property dismissed swiped away while "Show again" was off
 */
@Serializable
data class Memo(
    val id: Long,
    val durationMs: Long = 0,
    val noise: Int = 0,
    val boost: Boolean = false,
    val text: String? = null,
    val problem: String? = null,
    val failed: Boolean = false,
    val done: Boolean = false,
    val snoozedUntil: Long = 0,
    val dismissed: Boolean = false,
) {
    val recordedAt: Long get() = id * 1000

    /** Still needs a transcription attempt. */
    val pending: Boolean get() = text == null && !failed

    fun isDue(now: Long = System.currentTimeMillis()): Boolean = !done && snoozedUntil <= now
}

/**
 * FORK ADDITION (pshaddad89/DictateKeyboard): the memos and their audio.
 *
 * They can mention patients, so they live in `noBackupFilesDir`: private to the app, and left out of
 * Android's cloud backup and phone-to-phone transfer by the system itself, whatever the backup rules say.
 * Never log a memo's text.
 */
class MemoStore private constructor(context: Context) {

    @Serializable
    private data class Contents(
        val memos: List<Memo> = emptyList(),
        /** Ids of deleted memos, so the watch repeating one does not bring it back. */
        val deleted: List<Long> = emptyList(),
    )

    private val root = File(context.noBackupFilesDir, "garmin_memos").apply { mkdirs() }
    private val audioDir = File(root, "audio").apply { mkdirs() }
    private val index = AtomicFile(File(root, "memos.json"))
    private val json = Json { ignoreUnknownKeys = true }
    private var deleted: List<Long> = emptyList()

    private val _memos = MutableStateFlow<List<Memo>>(emptyList())

    /** Newest first. */
    val memos: StateFlow<List<Memo>> = _memos

    /** Where chunks are collected until a memo is complete. */
    val incomingDir = File(root, "incoming")

    init {
        load()
    }

    fun get(id: Long): Memo? = _memos.value.firstOrNull { it.id == id }

    fun isKnown(id: Long): Boolean = synchronized(this) { get(id) != null || id in deleted }

    /** The audio exactly as the watch recorded it. */
    fun original(id: Long) = File(audioDir, "$id.ogg")

    /** The louder copy, when Phone boost made one. */
    fun boosted(id: Long) = File(audioDir, "$id.m4a")

    /** What to play and transcribe. */
    fun audio(id: Long): File = boosted(id).takeIf { it.length() > 0 } ?: original(id)

    /** Takes over [audio]. On return both the audio and the list are on disk. */
    @Throws(IOException::class)
    fun add(memo: Memo, audio: File) {
        synchronized(this) {
            if (!audio.renameTo(original(memo.id))) throw IOException("rename failed")
            save((_memos.value + memo).sortedByDescending { it.id }, deleted)
        }
    }

    /** Changes one memo; returns it, or null when it was deleted meanwhile. */
    fun update(id: Long, change: (Memo) -> Memo): Memo? {
        synchronized(this) {
            val old = get(id) ?: return null
            val new = change(old)
            if (new != old) trySave(_memos.value.map { if (it.id == id) new else it }, deleted)
            return new
        }
    }

    fun delete(id: Long) {
        synchronized(this) {
            trySave(_memos.value.filter { it.id != id }, (deleted + id).takeLast(MAX_DELETED))
            original(id).delete()
            boosted(id).delete()
        }
    }

    /** A full disk must not crash the keyboard; the change then holds until the app restarts. */
    private fun trySave(memos: List<Memo>, deleted: List<Long>) {
        try {
            save(memos, deleted)
        } catch (e: IOException) {
            Log.e(TAG, "Memo list not saved: ${e.javaClass.simpleName}")
            this.deleted = deleted
            _memos.value = memos
        }
    }

    private fun save(memos: List<Memo>, deleted: List<Long>) {
        val bytes = json.encodeToString(Contents.serializer(), Contents(memos, deleted)).toByteArray()
        val out = index.startWrite()
        try {
            out.write(bytes)
            index.finishWrite(out)
        } catch (e: IOException) {
            index.failWrite(out)
            throw e
        }
        this.deleted = deleted
        _memos.value = memos
    }

    private fun load() {
        val contents = if (!index.baseFile.exists()) {
            Contents()
        } else {
            runCatching { json.decodeFromString(Contents.serializer(), String(index.readFully())) }.getOrElse {
                Log.e(TAG, "Memo list unreadable, rebuilding it from the audio")
                runCatching { index.baseFile.copyTo(File(root, "memos.broken.json"), overwrite = true) }
                Contents()
            }
        }
        deleted = contents.deleted
        // Audio without an entry: the app died between storing the two, or the list was unreadable.
        val listed = contents.memos.mapTo(HashSet()) { it.id }
        val orphans = audioDir.listFiles().orEmpty()
            .filter { it.extension == "ogg" }
            .mapNotNull { it.nameWithoutExtension.toLongOrNull() }
            .filter { it !in listed }
        orphans.filter { it in deleted }.forEach {
            original(it).delete()
            boosted(it).delete()
        }
        val found = orphans.filter { it !in deleted }.map { Memo(id = it) }
        _memos.value = (contents.memos + found).sortedByDescending { it.id }
        if (found.isNotEmpty()) trySave(_memos.value, deleted)
    }

    companion object {
        private const val TAG = "GarminMemo"
        private const val MAX_DELETED = 500

        @Volatile
        private var instance: MemoStore? = null

        fun get(context: Context): MemoStore = instance ?: synchronized(this) {
            instance ?: MemoStore(context.applicationContext).also { instance = it }
        }
    }
}
