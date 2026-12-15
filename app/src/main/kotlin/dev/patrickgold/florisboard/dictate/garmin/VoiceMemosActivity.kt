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

import android.Manifest
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import dev.patrickgold.florisboard.R
import dev.patrickgold.florisboard.app.FlorisPreferenceModel
import dev.patrickgold.florisboard.app.FlorisPreferenceStore
import dev.patrickgold.florisboard.app.apptheme.FlorisAppTheme
import dev.patrickgold.florisboard.dictate.overlay.DictateAccessibilityService
import dev.patrickgold.jetpref.datastore.ui.Preference
import dev.patrickgold.jetpref.datastore.ui.PreferenceUiScope

/** FORK ADDITION (pshaddad89/DictateKeyboard): the row in Dictate's settings that opens the memos. */
@Composable
internal fun PreferenceUiScope<FlorisPreferenceModel>.VoiceMemosPreference() {
    val context = LocalContext.current
    Preference(
        icon = Icons.Default.Watch,
        title = stringResource(R.string.garmin_memo__title),
        summary = stringResource(R.string.garmin_memo__summary),
        onClick = { context.startActivity(Intent(context, VoiceMemosActivity::class.java)) },
    )
}

/**
 * FORK ADDITION (pshaddad89/DictateKeyboard): open memos, done memos, and the memo settings.
 *
 * An activity of its own rather than a route in the settings, so the app's navigation stays as upstream
 * has it, and so a reminder can open it directly.
 */
class VoiceMemosActivity : ComponentActivity() {
    private val prefs by FlorisPreferenceStore
    private val notificationsOn = mutableStateOf(true)
    private val overlayReady = mutableStateOf(false)
    private val exactAlarms = mutableStateOf(true)
    private val askForNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) MemoReminders.restore(applicationContext)
            check()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Keeps memo text out of the recent apps preview
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setRecentsScreenshotEnabled(false)
        setContent {
            val theme = remember { prefs.other.settingsTheme.get() }
            FlorisAppTheme(theme) { Screen() }
        }
        if (savedInstanceState == null) requestNotifications()
    }

    override fun onResume() {
        super.onResume()
        check()
        GarminBridge.start(this)
    }

    private fun check() {
        notificationsOn.value = NotificationManagerCompat.from(this).areNotificationsEnabled()
        overlayReady.value = DictateAccessibilityService.isRunning
        exactAlarms.value = MemoReminders.exactAlarmsAllowed(this)
    }

    private fun requestNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            askForNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun openNotificationSettings() = startActivity(
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName),
    )

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Screen() {
        val memos by remember { MemoStore.get(this).memos }.collectAsState()
        var tab by rememberSaveable { mutableIntStateOf(0) }
        val open = memos.filter { !it.done }
        val done = memos.filter { it.done }
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.garmin_memo__title)) },
                    navigationIcon = {
                        IconButton(onClick = { finish() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.garmin_memo__back))
                        }
                    },
                )
            },
        ) { padding ->
            Column(Modifier.padding(padding).fillMaxSize().imePadding()) {
                TabRow(selectedTabIndex = tab) {
                    val titles = listOf(
                        stringResource(R.string.garmin_memo__tab_open, open.size),
                        stringResource(R.string.garmin_memo__tab_done, done.size),
                        stringResource(R.string.garmin_memo__tab_settings),
                    )
                    titles.forEachIndexed { index, title ->
                        Tab(selected = tab == index, onClick = { tab = index }, text = { Text(title) })
                    }
                }
                if (!notificationsOn.value) {
                    Hint(stringResource(R.string.garmin_memo__no_notifications)) { openNotificationSettings() }
                } else if (!exactAlarms.value && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    Hint(stringResource(R.string.garmin_memo__no_exact_alarms)) {
                        startActivity(
                            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, android.net.Uri.parse("package:$packageName")),
                        )
                    }
                }
                when (tab) {
                    0 -> MemoList(open, stringResource(R.string.garmin_memo__empty_open))
                    1 -> MemoList(done, stringResource(R.string.garmin_memo__empty_done))
                    else -> MemoSettingsTab()
                }
            }
        }
    }

    /** Something is off; the button leads to where it can be turned on. */
    @Composable
    private fun Hint(text: String, onTurnOn: () -> Unit) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text, Modifier.weight(1f), MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onTurnOn) { Text(stringResource(R.string.garmin_memo__turn_on)) }
        }
    }

    @Composable
    private fun MemoList(memos: List<Memo>, emptyText: String) {
        if (memos.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(32.dp), Alignment.Center) {
                Text(emptyText, style = MaterialTheme.typography.bodyLarge)
            }
            return
        }
        var editing by remember { mutableStateOf<Memo?>(null) }
        var deleting by remember { mutableStateOf<Memo?>(null) }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(memos, key = { it.id }) { memo ->
                MemoCard(memo, onEdit = { editing = memo }, onDelete = { deleting = memo })
            }
        }
        editing?.let { EditDialog(it) { editing = null } }
        deleting?.let { DeleteDialog(it) { deleting = null } }
    }

    @Composable
    private fun MemoCard(memo: Memo, onEdit: () -> Unit, onDelete: () -> Unit) {
        val context = LocalContext.current
        val playing by MemoPlaybackService.playing.collectAsState()
        val hasText = !memo.text.isNullOrBlank()
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(start = 16.dp, top = 12.dp, end = 4.dp, bottom = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        timeOf(context, memo.recordedAt) +
                            // Unknown for a memo the watch saved after a crash
                            if (memo.durationMs > 0) " · " + DateUtils.formatElapsedTime(memo.durationMs / 1000) else "",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    IconButton(onClick = { MemoPlaybackService.toggle(context, memo.id) }) {
                        if (playing == memo.id) {
                            Icon(Icons.Default.Stop, stringResource(R.string.garmin_memo__stop))
                        } else {
                            Icon(Icons.Default.PlayArrow, stringResource(R.string.garmin_memo__play))
                        }
                    }
                }
                SelectionContainer(Modifier.padding(end = 12.dp)) {
                    Text(
                        MemoTranscriber.displayText(context, memo),
                        color = if (hasText) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error
                            .takeIf { memo.failed } ?: MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!memo.isDue() && !memo.done) {
                    Text(
                        stringResource(R.string.garmin_memo__snoozed_until, timeOf(context, memo.snoozedUntil)),
                        Modifier.padding(top = 4.dp),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (memo.done) {
                        TextButton(onClick = { MemoReminders.reopen(context, memo.id) }) {
                            Text(stringResource(R.string.garmin_memo__reopen))
                        }
                    } else {
                        TextButton(onClick = { MemoReminders.done(context, memo.id) }) {
                            Text(stringResource(R.string.garmin_memo__done))
                        }
                        SnoozeButton(memo)
                    }
                    Box(Modifier.weight(1f), Alignment.CenterEnd) {
                        MoreMenu(memo, hasText, onEdit, onDelete)
                    }
                }
            }
        }
    }

    @Composable
    private fun SnoozeButton(memo: Memo) {
        val context = LocalContext.current
        var expanded by remember { mutableStateOf(false) }
        Box {
            TextButton(onClick = { expanded = true }) { Text(stringResource(R.string.garmin_memo__snooze)) }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                MenuEntry(R.string.garmin_memo__snooze_hour) {
                    expanded = false
                    MemoReminders.snooze(context, memo.id, MemoReminders.inOneHour())
                }
                MenuEntry(R.string.garmin_memo__snooze_tomorrow) {
                    expanded = false
                    MemoReminders.snooze(context, memo.id, MemoReminders.tomorrowMorning())
                }
            }
        }
    }

    @Composable
    private fun MoreMenu(memo: Memo, hasText: Boolean, onEdit: () -> Unit, onDelete: () -> Unit) {
        val context = LocalContext.current
        var expanded by remember { mutableStateOf(false) }
        IconButton(onClick = { expanded = true }) {
            Icon(Icons.Default.MoreVert, stringResource(R.string.garmin_memo__more))
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            if (hasText) {
                MenuEntry(R.string.garmin_memo__copy) {
                    expanded = false
                    copy(context, memo.text.orEmpty())
                }
                MenuEntry(R.string.garmin_memo__share) {
                    expanded = false
                    share(context, memo.text.orEmpty())
                }
            }
            MenuEntry(R.string.garmin_memo__edit) {
                expanded = false
                onEdit()
            }
            if (!memo.pending) {
                MenuEntry(R.string.garmin_memo__retry) {
                    expanded = false
                    MemoStore.get(context).update(memo.id) { it.copy(text = null, problem = null, failed = false) }
                    MemoTranscribeJob.schedule(context, memo.id)
                }
            }
            MenuEntry(R.string.garmin_memo__delete) {
                expanded = false
                onDelete()
            }
        }
    }

    @Composable
    private fun MenuEntry(label: Int, onClick: () -> Unit) =
        DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = onClick)

    @Composable
    private fun EditDialog(memo: Memo, onClose: () -> Unit) {
        val context = LocalContext.current
        var text by rememberSaveable(memo.id) { mutableStateOf(memo.text.orEmpty()) }
        AlertDialog(
            onDismissRequest = onClose,
            title = { Text(stringResource(R.string.garmin_memo__edit)) },
            text = { OutlinedTextField(text, onValueChange = { text = it }, Modifier.fillMaxWidth(), minLines = 3) },
            confirmButton = {
                TextButton(
                    enabled = text.isNotBlank(),
                    onClick = {
                        MemoStore.get(context).update(memo.id) {
                            it.copy(text = text.trim(), problem = null, failed = false)
                        }
                        MemoNotifier.post(context, memo.id, alert = false)
                        onClose()
                    },
                ) { Text(stringResource(R.string.garmin_memo__save)) }
            },
            dismissButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.garmin_memo__cancel)) } },
        )
    }

    @Composable
    private fun DeleteDialog(memo: Memo, onClose: () -> Unit) {
        val context = LocalContext.current
        AlertDialog(
            onDismissRequest = onClose,
            text = { Text(stringResource(R.string.garmin_memo__delete_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    MemoReminders.delete(context, memo.id)
                    onClose()
                }) { Text(stringResource(R.string.garmin_memo__delete)) }
            },
            dismissButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.garmin_memo__cancel)) } },
        )
    }

    @Composable
    private fun MemoSettingsTab() {
        val context = LocalContext.current
        val settings = remember { MemoSettings(context) }
        var showAgain by remember { mutableStateOf(settings.showAgain) }
        var showOnUnlock by remember { mutableStateOf(settings.showOnUnlock) }
        var memoStyle by remember { mutableStateOf(settings.memoStyle) }
        var prompt by remember { mutableStateOf(settings.memoStylePrompt) }
        val status by GarminBridge.status.collectAsState()
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text(stringResource(R.string.garmin_memo__watch), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(statusText(status)), style = MaterialTheme.typography.bodyMedium)
            }
            Toggle(R.string.garmin_memo__show_again, R.string.garmin_memo__show_again_summary, showAgain) {
                showAgain = it
                settings.showAgain = it
            }
            Toggle(R.string.garmin_memo__show_on_unlock, R.string.garmin_memo__show_on_unlock_summary, showOnUnlock) {
                showOnUnlock = it
                settings.showOnUnlock = it
            }
            if (showOnUnlock && !overlayReady.value) {
                Hint(stringResource(R.string.garmin_memo__needs_accessibility)) {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
            }
            Toggle(R.string.garmin_memo__memo_style, R.string.garmin_memo__memo_style_summary, memoStyle) {
                memoStyle = it
                settings.memoStyle = it
            }
            if (memoStyle) {
                OutlinedTextField(
                    value = prompt,
                    onValueChange = {
                        prompt = it
                        settings.memoStylePrompt = it
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    label = { Text(stringResource(R.string.garmin_memo__memo_style_prompt)) },
                )
            }
            Text(
                stringResource(R.string.garmin_memo__provider_note),
                Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }

    @Composable
    private fun Toggle(title: Int, summary: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
        Row(
            Modifier
                .fillMaxWidth()
                .toggleable(checked, role = Role.Switch, onValueChange = onChange)
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 16.dp)) {
                Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(summary), style = MaterialTheme.typography.bodyMedium)
            }
            Switch(checked, onCheckedChange = null)
        }
    }

    private fun statusText(status: GarminBridge.Status): Int = when (status) {
        GarminBridge.Status.STARTING -> R.string.garmin_memo__status_starting
        GarminBridge.Status.NO_GARMIN_CONNECT -> R.string.garmin_memo__status_no_gcm
        GarminBridge.Status.UNAVAILABLE -> R.string.garmin_memo__status_unavailable
        GarminBridge.Status.NO_WATCH -> R.string.garmin_memo__status_no_watch
        GarminBridge.Status.WATCH_AWAY -> R.string.garmin_memo__status_away
        GarminBridge.Status.CONNECTED -> R.string.garmin_memo__status_connected
    }

    private fun timeOf(context: Context, time: Long): String = DateUtils.formatDateTime(
        context,
        time,
        DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH,
    )

    /** Marked sensitive, so Android doesn't show it in the copy preview. */
    private fun copy(context: Context, text: String) {
        val clip = ClipData.newPlainText(context.getString(R.string.garmin_memo__title), text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    }

    private fun share(context: Context, text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        context.startActivity(Intent.createChooser(send, null))
    }
}
