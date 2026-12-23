package io.github.vasilkalchev.bglivetv

import android.content.Context
import kotlin.math.abs

data class Reminder(val channel: String, val startMs: Long, val endMs: Long, val title: String)

/**
 * Programmes the viewer wants to be told about when they start. The player asks for the due ones
 * while it is on screen; nothing wakes the TV or opens the app.
 */
object Reminders {
    private const val PREFS = "reminders"
    private const val PREF_LIST = "list"
    /** How far a programme may move in a newer guide and still be the same one. */
    private const val MAX_SHIFT_MS = 60 * 60 * 1000L

    private var cache: List<Reminder>? = null

    @Synchronized
    fun all(context: Context): List<Reminder> =
        cache ?: decode(prefs(context).getString(PREF_LIST, null).orEmpty()).also { cache = it }

    fun has(context: Context, channel: String, p: Programme) =
        all(context).any { it.channel == channel && it.startMs == p.startMs }

    /** Adds or removes the reminder for [p]. Returns whether it is set now. */
    @Synchronized
    fun toggle(context: Context, channel: String, p: Programme): Boolean {
        val had = has(context, channel, p)
        save(
            context,
            if (had) all(context).filterNot { it.channel == channel && it.startMs == p.startMs }
            else all(context) + Reminder(channel, p.startMs, p.endMs, p.title),
        )
        return !had
    }

    /** Takes the first programme that is on now off the list and returns it. Missed ones are dropped. */
    @Synchronized
    fun takeDue(context: Context, now: Long): Reminder? {
        val list = all(context)
        if (list.none { it.startMs <= now }) return null
        val due = list.filter { it.startMs <= now && now < it.endMs }.minByOrNull { it.startMs }
        save(context, list.filter { it.endMs > now && it != due })
        return due
    }

    /** Moves the reminders along when a newer guide has their programmes at other times. */
    @Synchronized
    fun follow(context: Context, guide: Guide) {
        val moved = moved(all(context), guide)
        if (moved != all(context)) save(context, moved)
    }

    internal fun moved(list: List<Reminder>, guide: Guide) = list.map { r ->
        val key = EpgSources.titleKey(r.title)
        guide.programmes[r.channel].orEmpty()
            .filter { EpgSources.titleKey(it.title) == key && abs(it.startMs - r.startMs) <= MAX_SHIFT_MS }
            .minByOrNull { abs(it.startMs - r.startMs) }
            ?.let { r.copy(startMs = it.startMs, endMs = it.endMs) } ?: r
    }.distinctBy { it.channel to it.startMs }

    internal fun encode(list: List<Reminder>) = list.joinToString("\n") {
        "${it.startMs}\t${it.endMs}\t${it.channel}\t${it.title.replace(Regex("\\s+"), " ")}"
    }

    internal fun decode(text: String) = text.split('\n').mapNotNull { line ->
        val f = line.split('\t', limit = 4)
        if (f.size < 4) return@mapNotNull null
        Reminder(f[2], f[0].toLongOrNull() ?: return@mapNotNull null, f[1].toLongOrNull() ?: return@mapNotNull null, f[3])
    }

    private fun save(context: Context, list: List<Reminder>) {
        cache = list
        prefs(context).edit().putString(PREF_LIST, encode(list)).apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
