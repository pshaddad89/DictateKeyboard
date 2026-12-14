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

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.patrickgold.florisboard.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * FORK ADDITION (pshaddad89/DictateKeyboard): plays a memo's audio, also from the notification with the app
 * closed, which Android allows only to a foreground service. Starting the memo that is playing stops it.
 */
class MemoPlaybackService : Service() {
    private var player: MediaPlayer? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always answered, even when there is nothing to play: Android crashes the app otherwise
        goForeground()
        val id = intent?.data?.schemeSpecificPart?.toLongOrNull()
        val toggledOff = id == _playing.value
        release()
        if (id == null || toggledOff || !play(id)) stop()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        release()
        super.onDestroy()
    }

    private fun play(id: Long): Boolean {
        val audio = MemoStore.get(this).audio(id)
        if (!audio.exists()) return false
        val player = MediaPlayer()
        this.player = player
        return runCatching {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            player.setOnCompletionListener { stop() }
            player.setOnErrorListener { _, _, _ ->
                stop()
                true
            }
            player.setDataSource(audio.absolutePath)
            player.prepare()
            player.start()
            _playing.value = id
        }.onFailure { Log.w("GarminMemo", "Can't play: ${it.javaClass.simpleName}") }.isSuccess
    }

    private fun release() {
        player?.release()
        player = null
        _playing.value = null
    }

    private fun stop() {
        release()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun goForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                getString(R.string.garmin_memo__channel_playback),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        val stop = PendingIntent.getService(
            this,
            0,
            // No memo in it: that stops whatever is playing
            Intent(this, MemoPlaybackService::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_dictate_tile)
            .setContentTitle(getString(R.string.garmin_memo__playing))
            .setOngoing(true)
            .setSilent(true)
            .setLocalOnly(true)
            .addAction(0, getString(R.string.garmin_memo__stop), stop)
            .build()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    companion object {
        private const val CHANNEL = "garmin_memo_playback"
        private const val NOTIFICATION_ID = 4771

        private val _playing = MutableStateFlow<Long?>(null)

        /** Id of the memo that is playing. */
        val playing: StateFlow<Long?> = _playing

        fun toggle(context: Context, id: Long) = ContextCompat.startForegroundService(context, intent(context, id))

        fun pendingIntent(context: Context, id: Long): PendingIntent = PendingIntent.getForegroundService(
            context,
            0,
            intent(context, id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        private fun intent(context: Context, id: Long) =
            Intent(context, MemoPlaybackService::class.java).setData(memoUri(id))
    }
}
