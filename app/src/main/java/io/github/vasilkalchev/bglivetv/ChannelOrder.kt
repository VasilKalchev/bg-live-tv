package io.github.vasilkalchev.bglivetv

import android.content.Context
import androidx.annotation.StringRes

/**
 * The user's channel order and hidden channels, shared by the app's lists and the TV's channel list.
 * Saved as channel names, so it survives app updates: channels the order doesn't mention yet
 * (added by an update) go at the end in their default order, and removed ones are dropped.
 */
object ChannelOrder {
    private const val PREFS = "channel_order"
    private const val PREF_NAMES = "names"
    private const val PREF_HIDDEN = "hidden"

    /** The channels that aren't Bulgarian, hidden until the user shows them. */
    val HIDDEN_BY_DEFAULT = setOf("DW", "France 24")

    enum class Preset(@StringRes val label: Int) {
        DEFAULT(R.string.order_default),
        ALPHABETICAL(R.string.order_alphabetical),
    }

    /** The channels to show, in the user's order. Never empty. */
    fun channels(context: Context): List<Channel> = visible(all(context), hidden(context))

    /** Also the hidden ones. */
    fun all(context: Context): List<Channel> =
        ordered(StreamResolver.channels, prefs(context).getString(PREF_NAMES, null)?.split('\n').orEmpty())

    /** Names of the hidden channels: [HIDDEN_BY_DEFAULT] until the user hides or shows one. */
    fun hidden(context: Context): Set<String> = parseHidden(prefs(context).getString(PREF_HIDDEN, null))

    /** An empty [saved] means that the user shows every channel. */
    fun parseHidden(saved: String?): Set<String> =
        saved?.split('\n')?.filter { it.isNotEmpty() }?.toSet() ?: HIDDEN_BY_DEFAULT

    fun saveHidden(context: Context, names: Set<String>) {
        prefs(context).edit().putString(PREF_HIDDEN, names.joinToString("\n")).apply()
    }

    fun ordered(all: List<Channel>, saved: List<String>): List<Channel> {
        val byName = all.associateBy { it.name }
        val ordered = saved.mapNotNull { byName[it] }
        return ordered + all.filter { it !in ordered }
    }

    /** All of them if none would be left, which an update that removes channels can cause. */
    fun visible(all: List<Channel>, hidden: Set<String>): List<Channel> =
        all.filter { it.name !in hidden }.ifEmpty { all }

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
