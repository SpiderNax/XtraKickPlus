package com.xtrakick.app.util

import android.content.Context
import androidx.core.content.edit
import com.xtrakick.app.R

internal fun Context.playerDefaultQuality(cellular: Boolean): String {
    val key = if (cellular) AppConstants.PLAYER_DEFAULT_CELLULAR_QUALITY else AppConstants.PLAYER_DEFAULTQUALITY
    val fallback = if (cellular) "360" else "720p60"
    val prefs = prefs()
    val current = prefs.getString(key, null) ?: return fallback
    if (current != "saved") return current.substringBefore(' ')

    // Convert a legacy shared selection once per network. Preserve explicit overrides.
    val remembered = prefs.getString(AppConstants.PLAYER_QUALITY, null)?.substringBefore(' ')
    val values = resources.getStringArray(R.array.playerQualityValues)
    val entries = resources.getStringArray(R.array.playerQualityEntries)
    val choice = values.firstOrNull { it == remembered }
        ?: values.getOrNull(entries.indexOfFirst { it == remembered })
        ?: fallback
    prefs.edit { putString(key, choice) }
    return choice
}
