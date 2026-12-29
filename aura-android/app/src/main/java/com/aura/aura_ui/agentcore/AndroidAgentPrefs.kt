package com.aura.aura_ui.agentcore

import android.content.Context

private const val LOG_PREFS = "agentcore_logs"
private const val KEY_KEEP_DAYS = "keep_days"
private const val KEY_REVIEW_ON = "screen_review"
private const val KEY_REVIEWED_AT = "screens_reviewed_at"

private fun logPrefs(context: Context) = context.getSharedPreferences(LOG_PREFS, Context.MODE_PRIVATE)

/** How many days the user keeps run logs on this phone; 0 means never delete. Prefs `agentcore_logs`. */
fun LogKeep.days(context: Context): Long = logPrefs(context).getLong(KEY_KEEP_DAYS, DEFAULT)

fun LogKeep.set(context: Context, days: Long) = logPrefs(context).edit().putLong(KEY_KEEP_DAYS, days).apply()

/** The "Screen review: Cloud / Off" choice on the Run logs page; on by default. Prefs `agentcore_logs`. */
fun ScreenReview.Companion.isOn(context: Context): Boolean = logPrefs(context).getBoolean(KEY_REVIEW_ON, true)

fun ScreenReview.Companion.setOn(context: Context, on: Boolean) = logPrefs(context).edit().putBoolean(KEY_REVIEW_ON, on).apply()

/** When the newest reviewed run ended. */
fun ScreenReview.Companion.reviewedAt(context: Context): Long = logPrefs(context).getLong(KEY_REVIEWED_AT, 0)

fun ScreenReview.Companion.setReviewedAt(context: Context, atMs: Long) = logPrefs(context).edit().putLong(KEY_REVIEWED_AT, atMs).apply()

/** Fails: an unreadable asset gives an empty list, so every label is held back (closed). */
fun UiWords.Companion.load(context: Context): UiWords =
    parse(runCatching { context.assets.open("ui_words.txt").bufferedReader().use { it.readText() } }.getOrDefault(""))
