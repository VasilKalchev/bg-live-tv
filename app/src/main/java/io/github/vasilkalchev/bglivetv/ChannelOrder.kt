package io.github.vasilkalchev.bglivetv

import android.content.Context
import androidx.annotation.StringRes

/**
 * The user's channel order, shared by the app's menu, its grid and the TV's channel list.
 * Saved as channel names, so it survives app updates: channels the order doesn't mention yet
 * (added by an update) go at the end in their default order, and removed ones are dropped.
 */
object ChannelOrder {
    private const val PREFS = "channel_order"
    private const val PREF_NAMES = "names"

    enum class Preset(@StringRes val label: Int) {
        DEFAULT(R.string.order_default),
        ALPHABETICAL(R.string.order_alphabetical),
    }

    fun channels(context: Context): List<Channel> {
        val saved = prefs(context).getString(PREF_NAMES, null)?.split('\n') ?: return StreamResolver.channels
        val byName = StreamResolver.channels.associateBy { it.name }
        val ordered = saved.mapNotNull { byName[it] }
        return ordered + StreamResolver.channels.filter { it !in ordered }
    }

    /** The channel number at [index], padded with a digit-wide space so names line up in lists. */
    fun paddedNumber(index: Int) = "${index + 1}".padStart(2, '\u2007')

    fun isCustom(context: Context) = prefs(context).contains(PREF_NAMES)

    fun save(context: Context, channels: List<Channel>) {
        prefs(context).edit().putString(PREF_NAMES, channels.joinToString("\n") { it.name }).apply()
    }

    fun apply(context: Context, preset: Preset) {
        when (preset) {
            Preset.DEFAULT -> prefs(context).edit().remove(PREF_NAMES).apply()
            Preset.ALPHABETICAL -> save(context, StreamResolver.channels.sortedBy { it.name.lowercase() })
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
