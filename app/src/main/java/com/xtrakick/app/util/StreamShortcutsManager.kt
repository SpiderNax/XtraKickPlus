package com.xtrakick.app.util

import android.content.Context
import android.content.Intent
import androidx.core.content.edit
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.xtrakick.app.R
import com.xtrakick.app.ui.main.MainActivity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID

@Serializable
data class SavedStreamShortcut(
    val id: String,
    val label: String,
    val url: String,
)

object StreamShortcutsManager {
    const val MAX_SHORTCUTS = 4

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun load(context: Context): List<SavedStreamShortcut> {
        val raw = context.prefs().getString(AppConstants.STREAM_SHORTCUTS_JSON, null)
            ?.takeIf { it.isNotBlank() } ?: return emptyList()
        return runCatching {
            json.decodeFromString<List<SavedStreamShortcut>>(raw).take(MAX_SHORTCUTS)
        }.getOrDefault(emptyList())
    }

    fun save(context: Context, shortcuts: List<SavedStreamShortcut>) {
        val trimmed = shortcuts.take(MAX_SHORTCUTS)
        val encoded = json.encodeToString(trimmed)
        context.prefs().edit {
            putString(AppConstants.STREAM_SHORTCUTS_JSON, encoded)
        }
        syncDynamicShortcuts(context, trimmed)
    }

    fun add(context: Context, label: String, url: String): Boolean {
        val current = load(context)
        if (current.size >= MAX_SHORTCUTS) return false
        val item = SavedStreamShortcut(
            id = "kick_stream_${UUID.randomUUID()}",
            label = label.trim(),
            url = url.trim(),
        )
        save(context, current + item)
        return true
    }

    fun update(context: Context, id: String, label: String, url: String) {
        val updated = load(context).map { existing ->
            if (existing.id == id) {
                existing.copy(label = label.trim(), url = url.trim())
            } else {
                existing
            }
        }
        save(context, updated)
    }

    fun remove(context: Context, id: String) {
        val updated = load(context).filterNot { it.id == id }
        save(context, updated)
    }

    fun syncDynamicShortcuts(
        context: Context,
        shortcuts: List<SavedStreamShortcut> = load(context),
    ) {
        val maxAllowed = ShortcutManagerCompat.getMaxShortcutCountPerActivity(context)
            .takeIf { it > 0 }
            ?.coerceAtMost(MAX_SHORTCUTS)
            ?: MAX_SHORTCUTS

        val dynamicShortcuts = shortcuts.take(maxAllowed).mapIndexed { index, entry ->
            val launchIntent = Intent(context, MainActivity::class.java).apply {
                action = MainActivity.INTENT_OPEN_STREAM_SHORTCUT
                putExtra(MainActivity.EXTRA_SHORTCUT_STREAM_URL, entry.url)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            ShortcutInfoCompat.Builder(context, entry.id)
                .setShortLabel(entry.label)
                .setLongLabel(entry.label)
                .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
                .setIntent(launchIntent)
                .setRank(index)
                .build()
        }

        try {
            ShortcutManagerCompat.setDynamicShortcuts(context, dynamicShortcuts)
        } catch (_: Exception) {
        }
    }
}
