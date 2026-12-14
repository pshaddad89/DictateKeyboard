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

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.text.format.DateUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.isVisible
import dev.patrickgold.florisboard.R
import dev.patrickgold.florisboard.dictate.overlay.DictateAccessibilityService
import java.lang.ref.WeakReference

/**
 * FORK ADDITION (pshaddad89/DictateKeyboard): the card with open memos that floats over the screen after an
 * unlock. It stays until it is closed, emptied, or the screen goes off.
 *
 * It uses the same kind of window as the floating dictation button, owned by Dictate's accessibility
 * service, so it needs no permission of its own and works only while that service is on. Main thread only.
 */
@SuppressLint("StaticFieldLeak") // the view is gone when the screen goes off, and the service is held weakly
object MemoUnlockCard {
    private var owner = WeakReference<DictateAccessibilityService>(null)
    private var card: View? = null

    /** Called by the accessibility service once it can show windows. */
    fun attach(service: DictateAccessibilityService) {
        owner = WeakReference(service)
    }

    fun showIfWanted(context: Context) {
        if (MemoSettings(context).showOnUnlock) render(choosingSnooze = null)
    }

    fun hide() {
        val view = card ?: return
        card = null
        runCatching { windowManager(view.context).removeViewImmediate(view) }
    }

    private fun render(choosingSnooze: Long?) {
        hide()
        val service = owner.get()?.takeIf { DictateAccessibilityService.isRunning } ?: return
        val memos = MemoStore.get(service).memos.value.filter { it.isDue() }
        if (memos.isEmpty()) return
        val view = CardView(service, memos, choosingSnooze)
        val params = WindowManager.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            // Not focusable: the app behind keeps the keyboard and every touch beside the card
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP }
        runCatching { windowManager(service).addView(view, params) }
            .onSuccess { card = view }
            .onFailure { Log.w("GarminMemo", "Card not shown: ${it.javaClass.simpleName}") }
    }

    private fun windowManager(context: Context) = context.getSystemService(WindowManager::class.java)

    /** Plain views: a Compose window outside an activity needs a lifecycle of its own. */
    @SuppressLint("ViewConstructor")
    private class CardView(context: Context, memos: List<Memo>, choosingSnooze: Long?) : LinearLayout(context) {
        private val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
        private val textColor = if (night) Color.WHITE else Color.rgb(0x1C, 0x1B, 0x1F)
        private val quietColor = if (night) Color.rgb(0xCA, 0xC4, 0xD0) else Color.rgb(0x49, 0x45, 0x4F)
        private val accentColor = if (night) Color.rgb(0x9E, 0xCA, 0xFF) else Color.rgb(0x00, 0x55, 0xAA)

        init {
            orientation = VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            val body = LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(dp(16), dp(8), dp(8), dp(8))
                elevation = dp(6).toFloat()
                background = GradientDrawable().apply {
                    cornerRadius = dp(20).toFloat()
                    setColor(if (night) Color.rgb(0x2B, 0x29, 0x30) else Color.WHITE)
                }
            }
            addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

            val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            header.addView(
                label(context.getString(R.string.garmin_memo__title), 16f, textColor).apply {
                    typeface = Typeface.DEFAULT_BOLD
                },
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
            )
            header.addView(button(R.string.garmin_memo__close) { hide() })
            body.addView(header)

            val list = LinearLayout(context).apply { orientation = VERTICAL }
            memos.forEach { list.addView(row(it, it.id == choosingSnooze)) }
            // At most half the screen, then it scrolls
            val limit = resources.displayMetrics.heightPixels / 2
            body.addView(object : ScrollView(context) {
                override fun onMeasure(width: Int, height: Int) =
                    super.onMeasure(width, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
            }.apply { addView(list) })
        }

        private fun row(memo: Memo, choosingSnooze: Boolean) = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(0, dp(4), 0, dp(4))
            val time = DateUtils.getRelativeTimeSpanString(memo.recordedAt)
            addView(label(time, 12f, quietColor))
            addView(
                label(MemoTranscriber.displayText(context, memo), 15f, textColor).apply {
                    maxLines = 4
                    ellipsize = TextUtils.TruncateAt.END
                },
            )
            val main = LinearLayout(context).apply {
                addView(button(R.string.garmin_memo__done) {
                    MemoReminders.done(context, memo.id)
                    render(choosingSnooze = null)
                })
                addView(button(R.string.garmin_memo__snooze) { render(choosingSnooze = memo.id) })
                isVisible = !choosingSnooze
            }
            val snooze = LinearLayout(context).apply {
                addView(button(R.string.garmin_memo__snooze_hour) {
                    MemoReminders.snooze(context, memo.id, MemoReminders.inOneHour())
                    render(choosingSnooze = null)
                })
                addView(button(R.string.garmin_memo__snooze_tomorrow) {
                    MemoReminders.snooze(context, memo.id, MemoReminders.tomorrowMorning())
                    render(choosingSnooze = null)
                })
                isVisible = choosingSnooze
            }
            addView(main)
            addView(snooze)
        }

        private fun label(text: CharSequence, size: Float, color: Int) = TextView(context).apply {
            this.text = text
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        }

        private fun button(text: Int, onClick: () -> Unit) =
            label(context.getString(text), 14f, accentColor).apply {
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                minWidth = dp(48)
                minHeight = dp(44)
                setPadding(0, 0, dp(20), 0)
                isClickable = true
                setOnClickListener { onClick() }
            }

        private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    }
}
