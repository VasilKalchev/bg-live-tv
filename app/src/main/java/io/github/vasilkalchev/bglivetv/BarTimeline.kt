package io.github.vasilkalchev.bglivetv

/**
 * What the bar over the video spans, as clock times, and where on it things are (0 to 1).
 * At the live point it spans the programme. Behind it, it spans what can be rewound to, because on
 * a two hour programme a jump of ten seconds would not show.
 */
class BarTimeline(
    val startMs: Long,
    val endMs: Long,
    val played: Float,
    /** The video that can play without waiting for the channel is between these two. */
    val savedFrom: Float,
    val savedTo: Float,
    /** The newest video of the channel. Playback stays a little behind it, also when it is live. */
    val live: Float,
) {
    companion object {
        const val LIVE_MS = 8_000L // closer counts as live: buffering drifts a few seconds, one seek is 10

        /**
         * Whether to say that playback is behind live. It is once the viewer [left] live; without that,
         * [jumpMs] is how far the channel's live point can move away by itself.
         */
        fun isBehind(behindMs: Long, left: Boolean, jumpMs: Long): Boolean =
            left || behindMs >= maxOf(LIVE_MS, jumpMs)

        /**
         * All positions count from the oldest video that can be rewound to: [positionMs] is playback,
         * [bufferedMs] the end of what is loaded and [newestMs] the end of what the channel has sent, which
         * is on air [now]. [atLive] is false behind live, and also for a pause or a seek at the live point.
         */
        fun of(
            now: Long, programme: Programme?, positionMs: Long, bufferedMs: Long, newestMs: Long, atLive: Boolean,
        ): BarTimeline {
            val oldest = now - newestMs
            val wholeProgramme = programme != null && atLive
            val start = if (wholeProgramme) programme!!.startMs else oldest
            val end = if (wholeProgramme) programme!!.endMs else now
            fun at(position: Long) = fraction(oldest + position, start, end)
            return BarTimeline(
                start, end,
                played = at(positionMs), savedFrom = at(0), savedTo = at(bufferedMs.coerceIn(0, newestMs)), live = at(newestMs),
            )
        }

        fun fraction(time: Long, start: Long, end: Long): Float =
            if (end <= start) 0f else ((time - start).toFloat() / (end - start)).coerceIn(0f, 1f)
    }
}
