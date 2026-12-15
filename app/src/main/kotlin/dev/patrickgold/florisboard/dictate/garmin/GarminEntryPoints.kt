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

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.Cursor
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.garmin.android.connectiq.ConnectIQ
import com.garmin.android.connectiq.IQApp
import com.garmin.android.connectiq.IQDevice
import com.garmin.monkeybrains.serialization.MonkeyArray
import com.garmin.monkeybrains.serialization.MonkeyHash
import com.garmin.monkeybrains.serialization.MonkeyType
import com.garmin.monkeybrains.serialization.Serializer
import kotlin.concurrent.thread

/**
 * FORK ADDITION (pshaddad89/DictateKeyboard): starts the voice memo parts whenever the app's process starts.
 *
 * A content provider that provides nothing: Android creates it on every process start, which saves an edit
 * in FlorisApplication. Not before the first unlock after a restart, when the memos can't be read yet.
 */
class GarminStartup : ContentProvider() {
    override fun onCreate(): Boolean {
        val context = context?.applicationContext ?: return false
        // After Application.onCreate, and contained, so a problem here never keeps the keyboard from starting
        Handler(Looper.getMainLooper()).post {
            runCatching {
                val events = IntentFilter(Intent.ACTION_USER_PRESENT).apply {
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_SCREEN_ON)
                }
                ContextCompat.registerReceiver(context, LockReceiver(), events, ContextCompat.RECEIVER_NOT_EXPORTED)
                GarminBridge.start(context)
                thread(name = "garmin-memo-restore") {
                    runCatching { MemoReminders.restore(context) }
                }
            }.onFailure { Log.e("GarminMemo", "Voice memos not started: ${it.javaClass.simpleName}") }
        }
        return true
    }

    /** Hides memo text when the screen goes off, and brings it back on unlock. */
    private class LockReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    MemoNotifier.onLockChanged(context, locked = true)
                    MemoUnlockCard.hide()
                }
                Intent.ACTION_USER_PRESENT -> {
                    MemoNotifier.onLockChanged(context, locked = false)
                    GarminBridge.start(context)
                    MemoUnlockCard.showIfWanted(context)
                }
                // Back on before the phone had locked itself: there will be no unlock
                Intent.ACTION_SCREEN_ON -> {
                    val keyguard = context.getSystemService(KeyguardManager::class.java)
                    if (!keyguard.isKeyguardLocked) {
                        MemoNotifier.onLockChanged(context, locked = false)
                        MemoUnlockCard.showIfWanted(context)
                    }
                }
            }
        }
    }

    override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<String>?): Int = 0
}

/**
 * FORK ADDITION (pshaddad89/DictateKeyboard): the broadcast Garmin Connect sends for each watch message.
 *
 * The SDK registers for it only while the app runs, and Android holds such broadcasts back from an app in
 * the background. Declared in the manifest, it wakes the app instead, so memos arrive with Dictate closed.
 *
 * It has to be exported for Garmin Connect, so any app could send one. What comes in is therefore only ever
 * treated as memo audio of limited size.
 */
class GarminMessageReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ConnectIQ.INCOMING_MESSAGE) return
        val (watch, messages) = runCatching { read(intent) }.getOrElse {
            Log.w("GarminMemo", "Unreadable message: ${it.javaClass.simpleName}")
            null
        } ?: return
        GarminBridge.start(context)
        val pending = goAsync()
        GarminBridge.onMessages(context, watch, messages) { pending.finish() }
    }

    private fun read(intent: Intent): Pair<IQDevice, List<Any?>>? {
        val app = IntentCompat.getParcelableExtra(intent, ConnectIQ.EXTRA_REMOTE_APPLICATION, IQApp::class.java)
        val watch = IntentCompat.getParcelableExtra(intent, ConnectIQ.EXTRA_REMOTE_DEVICE, IQDevice::class.java)
        val payload = intent.getByteArrayExtra(ConnectIQ.EXTRA_PAYLOAD)
        if (watch == null || payload == null || !isOurs(app)) return null
        return watch to Serializer.deserialize(payload).map { plain(it) }
    }

    /** Unwraps the SDK's types, as its own listener does (its helper for that is internal). */
    private fun plain(value: Any?): Any? = when (value) {
        is MonkeyHash -> value.toJava().entries.associate { plain(it.key) to plain(it.value) }
        is MonkeyArray -> value.toJava().map { plain(it) }
        is MonkeyType<*> -> value.toJava()
        else -> value
    }

    private fun isOurs(app: IQApp?): Boolean =
        app?.applicationId?.replace("-", "").equals(WATCH_APP_ID.replace("-", ""), ignoreCase = true)
}
