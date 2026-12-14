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
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * FORK ADDITION (pshaddad89/DictateKeyboard): the voice memo settings.
 *
 * In a file of their own instead of AppPrefs, so upstream merges never touch them.
 */
class MemoSettings(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("garmin_memo", Context.MODE_PRIVATE)

    /** Post a reminder again when it is swiped away without Done. */
    var showAgain: Boolean
        get() = prefs.getBoolean("show_again", true)
        set(value) = prefs.edit { putBoolean("show_again", value) }

    /** Float the open memos over the screen after an unlock. */
    var showOnUnlock: Boolean
        get() = prefs.getBoolean("show_on_unlock", false)
        set(value) = prefs.edit { putBoolean("show_on_unlock", value) }

    /** Tidy the transcript into a short note with the rewording provider. */
    var memoStyle: Boolean
        get() = prefs.getBoolean("memo_style", false)
        set(value) = prefs.edit { putBoolean("memo_style", value) }

    /** Saving a blank prompt brings the default back. */
    var memoStylePrompt: String
        get() = prefs.getString("memo_style_prompt", null)?.takeIf { it.isNotBlank() } ?: DEFAULT_PROMPT
        set(value) = prefs.edit { putString("memo_style_prompt", value.trim()) }

    private companion object {
        const val DEFAULT_PROMPT =
            "Turn this dictated voice memo into a short note or to-do for the person who dictated it. " +
                "Remove filler words, repetitions and false starts. Keep every name, number, dose, date and " +
                "time exactly as it was said, and add nothing. If there are several tasks, put each on its " +
                "own line starting with \"- \". Keep the language of the memo. Reply with the note only."
    }
}
