package io.github.vasilkalchev.bglivetv

/**
 * What the bar over the video spans, as clock times, and where on it things are (0 to 1).
 * At the live point it spans the programme. Behind it, it spans what can be rewound to, because on
 * a two hour programme a jump of ten seconds would not show.
 */
class BarTimeline(
    val startMs: Long,
    val endMs: Long,
    /** False when [endMs] is the live point, which moves, instead of the end of a programme. */
    val endsWithProgramme: Boolean,
    val played: Float,
    /** Up to here it has been on air. */
    val aired: Float,
) {
    companion object {
        const val LIVE_MS = 8_000L // closer counts as live: buffering drifts a few seconds, one seek is 10

        /**
         * [behindMs] is how far playback is behind live and [windowMs] how far back it can go.
         * [scrubbing] also spans the window while at the live point, for a pause or a seek.
         */
        fun of(now: Long, programme: Programme?, behindMs: Long, windowMs: Long, scrubbing: Boolean): BarTimeline {
            if (programme != null && !scrubbing && behindMs < LIVE_MS) {
                val at = fraction(now, programme.startMs, programme.endMs)
                return BarTimeline(programme.startMs, programme.endMs, true, at, at)
            }
            val start = now - windowMs
            val played = if (behindMs < LIVE_MS) 1f else fraction(now - behindMs, start, now)
            return BarTimeline(start, now, false, played, 1f)
        }

        fun fraction(time: Long, start: Long, end: Long): Float =
            if (end <= start) 0f else ((time - start).toFloat() / (end - start)).coerceIn(0f, 1f)
    }
}
