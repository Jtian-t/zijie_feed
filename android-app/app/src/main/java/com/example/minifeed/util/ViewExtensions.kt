package com.example.minifeed.util

import android.content.Context
import android.graphics.Rect
import android.view.View

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

fun View.hitTestRaw(rawX: Float, rawY: Float): Boolean {
    if (visibility != View.VISIBLE || !isShown) return false
    val rect = Rect()
    return getGlobalVisibleRect(rect) && rect.contains(rawX.toInt(), rawY.toInt())
}

fun Long.formatDuration(): String {
    val totalSeconds = (this.coerceAtLeast(0L) / 1000L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "%d:%02d".format(minutes, seconds)
}
