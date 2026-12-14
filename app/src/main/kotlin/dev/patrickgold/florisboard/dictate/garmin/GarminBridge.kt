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
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.garmin.android.connectiq.ConnectIQ
import com.garmin.android.connectiq.ConnectIQ.IQConnectType
import com.garmin.android.connectiq.ConnectIQ.IQMessageStatus
import com.garmin.android.connectiq.ConnectIQ.IQSdkErrorStatus
import com.garmin.android.connectiq.IQApp
import com.garmin.android.connectiq.IQDevice
import com.garmin.android.connectiq.IQDevice.IQDeviceStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.Executors

/** Same id as in watch/manifest.xml of the garmin-voice-memo repository. */
const val WATCH_APP_ID = "c262c72a-cdb7-4a2d-a834-9b0287ebf5b3"

/**
 * FORK ADDITION (pshaddad89/DictateKeyboard): receives memos from the Garmin watch, through the Garmin
 * Connect app, and confirms them.
 *
 * Messages can come in twice: from the SDK's own listener while this process runs, and through
 * [GarminMessageReceiver], for which Android also wakes the app. Both end up in [onMessages], where the
 * second copy changes nothing.
 */
object GarminBridge {
    private const val TAG = "GarminMemo"
    private const val RECONNECT_MS = 30_000L
    private const val INCOMPLETE_KEPT_MS = 30L * 24 * 60 * 60 * 1000

    enum class Status { STARTING, NO_GARMIN_CONNECT, UNAVAILABLE, NO_WATCH, WATCH_AWAY, CONNECTED }

    private val _status = MutableStateFlow(Status.STARTING)
    val status: StateFlow<Status> = _status

    private val main = Handler(Looper.getMainLooper())

    /** Everything about messages happens here, in order and off the main thread. */
    private val worker = Executors.newSingleThreadExecutor()
    private val watchApp = IQApp(WATCH_APP_ID)
    private val listeningTo = HashSet<Long>()

    @Volatile
    private var sdk: ConnectIQ? = null

    @Volatile
    private var ready = false

    /** Answers waiting for the SDK, after a message woke the app. Only touched by [worker]. */
    private val unsent = ArrayList<Pair<IQDevice, Map<String, Any>>>()

    /** Only touched by [worker]. */
    private var assembler: MemoAssembler? = null

    /** Connects to Garmin Connect, or looks for watches again when connected. Main thread. */
    fun start(context: Context) {
        val app = context.applicationContext
        if (sdk != null) {
            refresh(app)
            return
        }
        _status.value = Status.STARTING
        val connectIQ = ConnectIQ.getInstance(app, IQConnectType.WIRELESS)
        sdk = connectIQ
        runCatching {
            connectIQ.initialize(app, false, object : ConnectIQ.ConnectIQListener {
                override fun onSdkReady() {
                    ready = true
                    refresh(app)
                    worker.execute { flushAnswers() }
                }

                override fun onInitializeError(error: IQSdkErrorStatus?) {
                    val missing = error == IQSdkErrorStatus.GCM_NOT_INSTALLED
                    lost(app, if (missing) Status.NO_GARMIN_CONNECT else Status.UNAVAILABLE, retry = !missing)
                }

                override fun onSdkShutDown() {
                    // Also called by our own shutdown() in lost(), which has cleared sdk by then
                    lost(app, Status.UNAVAILABLE, retry = true)
                }
            })
        }.onFailure { lost(app, Status.UNAVAILABLE, retry = true) }
    }

    private fun lost(context: Context, status: Status, retry: Boolean) {
        val old = sdk ?: return
        sdk = null
        ready = false
        listeningTo.clear()
        _status.value = status
        runCatching { old.shutdown(context) }
        if (retry) main.postDelayed({ if (sdk == null) start(context) }, RECONNECT_MS)
    }

    private fun refresh(context: Context) {
        val connectIQ = sdk?.takeIf { ready } ?: return
        runCatching {
            val watches = connectIQ.knownDevices.orEmpty()
            watches.filter { it.deviceIdentifier !in listeningTo }.forEach { watch ->
                listenTo(context, connectIQ, watch)
                listeningTo.add(watch.deviceIdentifier)
            }
            _status.value = when {
                watches.isEmpty() -> Status.NO_WATCH
                watches.any { connectIQ.getDeviceStatus(it) == IQDeviceStatus.CONNECTED } -> Status.CONNECTED
                else -> Status.WATCH_AWAY
            }
        }.onFailure {
            Log.w(TAG, "Garmin Connect unavailable: ${it.javaClass.simpleName}")
            lost(context, Status.UNAVAILABLE, retry = true)
        }
    }

    private fun listenTo(context: Context, connectIQ: ConnectIQ, watch: IQDevice) {
        connectIQ.registerForDeviceEvents(watch) { _, _ -> refresh(context) }
        // Also what makes Garmin Connect send the broadcast GarminMessageReceiver gets
        connectIQ.registerForAppEvents(watch, watchApp) { device, _, messages, status ->
            if (status == IQMessageStatus.SUCCESS) onMessages(context, device, messages.orEmpty())
        }
    }

    /** Handles [messages] from [watch], then calls [done]. Any thread. */
    fun onMessages(context: Context, watch: IQDevice, messages: List<Any?>, done: () -> Unit = {}) {
        worker.execute {
            try {
                val assembler = assembler ?: newAssembler(context.applicationContext).also { assembler = it }
                for (message in messages) {
                    assembler.onMessage(message)?.let { unsent.add(watch to it) }
                }
                flushAnswers()
            } catch (e: Exception) {
                Log.e(TAG, "Message not handled: ${e.javaClass.simpleName}")
            } finally {
                done()
            }
        }
    }

    private fun newAssembler(context: Context): MemoAssembler {
        val store = MemoStore.get(context)
        return MemoAssembler(store.incomingDir, store::isKnown) { id, header, durationMs, audio ->
            store.add(Memo(id = id, durationMs = durationMs, noise = header.noise, boost = header.boost), audio)
            // Stored: nothing after this may make the watch think it wasn't
            runCatching {
                MemoNotifier.post(context, id, alert = false)
                MemoTranscribeJob.schedule(context, id)
            }.onFailure { Log.e(TAG, "Memo stored, but not started: ${it.javaClass.simpleName}") }
        }.also { it.cleanUp(System.currentTimeMillis() - INCOMPLETE_KEPT_MS) }
    }

    private fun flushAnswers() {
        val connectIQ = sdk?.takeIf { ready } ?: return
        while (unsent.isNotEmpty()) {
            val (watch, answer) = unsent.removeAt(0)
            // A lost answer does no harm: the watch asks again
            runCatching {
                connectIQ.sendMessage(watch, watchApp, answer) { _, _, status ->
                    if (status != IQMessageStatus.SUCCESS) Log.w(TAG, "Answer not delivered: $status")
                }
            }.onFailure { Log.w(TAG, "Answer not sent: ${it.javaClass.simpleName}") }
        }
    }
}
