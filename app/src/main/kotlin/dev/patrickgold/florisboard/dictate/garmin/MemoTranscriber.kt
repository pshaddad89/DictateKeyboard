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
import android.util.Log
import dev.patrickgold.florisboard.R
import dev.patrickgold.florisboard.app.FlorisPreferenceModel
import dev.patrickgold.florisboard.app.FlorisPreferenceStore
import dev.patrickgold.florisboard.appContext
import dev.patrickgold.florisboard.dictate.askai.AskAiModels
import dev.patrickgold.florisboard.dictate.audio.AudioConvert
import dev.patrickgold.florisboard.dictate.dictateProxyConfig
import dev.patrickgold.florisboard.dictate.provider.DictateApiException
import dev.patrickgold.florisboard.dictate.provider.DictateRewording
import dev.patrickgold.florisboard.dictate.provider.OpenAiCompatibleClient
import dev.patrickgold.florisboard.dictate.provider.TranscriptionApi
import dev.patrickgold.florisboard.dictate.provider.chatModelFor
import dev.patrickgold.florisboard.dictate.provider.rewordingBlocker
import dev.patrickgold.florisboard.dictate.provider.rewordingKeyFor
import dev.patrickgold.florisboard.dictate.rewordingReasoningWire
import dev.patrickgold.florisboard.dictate.wear.PhoneTranscriber
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/**
 * FORK ADDITION (pshaddad89/DictateKeyboard): turns one memo's audio into text.
 *
 * The transcription itself is [PhoneTranscriber], unchanged: the user's own provider, language, custom
 * words and automatic rewording, exactly as for a Wear OS watch.
 */
object MemoTranscriber {
    private const val TAG = "GarminMemo"

    /** Worth another try without the user doing anything. */
    private val TRY_LATER = setOf(
        DictateApiException.Kind.NETWORK,
        DictateApiException.Kind.TIMEOUT,
        DictateApiException.Kind.SERVER_ERROR,
    )

    /** One at a time: an on-device model is large, and several memos can arrive at once. */
    private val mutex = Mutex()

    /** Returns false when it should be tried again later, for example without a connection. */
    suspend fun run(context: Context, id: Long): Boolean = mutex.withLock { attempt(context, id) }

    private suspend fun attempt(context: Context, id: Long): Boolean {
        val store = MemoStore.get(context)
        val memo = store.get(id)?.takeIf { it.pending } ?: return true
        val app by context.appContext()
        app.preferenceStoreLoaded.first { it }
        val prefs by FlorisPreferenceStore
        try {
            if (memo.boost && store.boosted(id).length() == 0L) {
                PhoneBoost.boost(store.original(id), store.boosted(id))
            }
            var text = transcribe(context, prefs, store.audio(id))
            val settings = MemoSettings(context)
            if (settings.memoStyle) text = tidy(prefs, text, settings.memoStylePrompt)
            // Text typed in by hand meanwhile wins
            store.update(id) { if (it.text == null) it.copy(text = text, problem = null) else it }
            MemoNotifier.post(context, id, alert = true)
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: DictateApiException) {
            // The provider's message can quote the request, so only its kind goes to the log
            Log.w(TAG, "Transcription failed: ${e.kind}")
            val later = e.kind in TRY_LATER
            report(context, id, e.message ?: e.kind.name, failed = !later)
            return !later
        } catch (e: Exception) {
            Log.w(TAG, "Transcription failed: ${e.javaClass.simpleName}")
            report(context, id, e.message ?: e.javaClass.simpleName, failed = true)
            return true
        }
    }

    private fun report(context: Context, id: Long, reason: String, failed: Boolean) {
        val store = MemoStore.get(context)
        val first = store.get(id)?.problem == null
        store.update(id) { it.copy(problem = reason.take(200), failed = failed) }
        // Speak up once, not at every retry
        MemoNotifier.post(context, id, alert = first || failed)
    }

    private suspend fun transcribe(context: Context, prefs: FlorisPreferenceModel, audio: File): String {
        val account = prefs.dictate.providerAccounts.get().getOrEmpty(prefs.dictate.transcriptionProviderId.get())
        val preset = AskAiModels.presetFor(account)
        val converted = if (preset.transcriptionApi == TranscriptionApi.LOCAL_ONDEVICE) {
            null
        } else {
            AudioConvert.toAccepted(context.cacheDir, audio, preset.acceptedAudioContainers)
        }
        try {
            return PhoneTranscriber.transcribe(context, prefs, converted ?: audio)
        } finally {
            converted?.delete()
        }
    }

    /** The "memo style" prompt, sent to the rewording provider. Keeps [text] when that isn't possible. */
    private suspend fun tidy(prefs: FlorisPreferenceModel, text: String, prompt: String): String {
        if (text.isBlank()) return text
        val accounts = prefs.dictate.providerAccounts.get()
        val account = accounts.getOrEmpty(prefs.dictate.rewordingProviderId.get())
        val preset = AskAiModels.presetFor(account)
        val key = rewordingKeyFor(account, accounts.getOrEmpty(prefs.dictate.transcriptionProviderId.get()))
        if (rewordingBlocker(account, preset, key) != null) return text
        val model = chatModelFor(account, preset)
        val client = OpenAiCompatibleClient.from(
            preset,
            key,
            baseUrlOverride = account.customBaseUrl
                .takeIf { it.isNotBlank() && (account.isCustom || preset.allowsCustomBaseUrl) },
            proxy = prefs.dictate.dictateProxyConfig(),
            trustUserCerts = account.trustUserCerts,
            clientCertAlias = account.clientCertAlias,
            timeoutSeconds = prefs.dictate.requestTimeout.get().toLong(),
        )
        return DictateRewording.apply(
            client = client,
            chatModel = model,
            transcript = text,
            autoFormatting = false,
            languageName = null,
            systemPrompt = null,
            autoApplyPrompts = listOf(DictateRewording.Prompt(prompt)),
            reasoningEffort = rewordingReasoningWire(account, preset, model),
        )
    }

    /** The memo's text, or what to show in its place while there is none. */
    fun displayText(context: Context, memo: Memo): String = when {
        !memo.text.isNullOrBlank() -> memo.text
        memo.text != null -> context.getString(R.string.garmin_memo__no_words)
        memo.problem == null -> context.getString(R.string.garmin_memo__transcribing)
        memo.failed -> context.getString(R.string.garmin_memo__failed, memo.problem)
        else -> context.getString(R.string.garmin_memo__will_retry, memo.problem)
    }
}
