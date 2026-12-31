package org.munajaat.maqbool.audio

import org.munajaat.maqbool.data.Day
import org.munajaat.maqbool.data.DuaItem

/** Where each dua sits in its day's single recording. */
object DuaTimeline {
    /** "Previous" goes back to the start of the current dua once this far into it. */
    private const val RESTART_THRESHOLD_MS = 3_000L

    fun startMs(item: DuaItem): Long = (item.audio_start * 1000).toLong()
    fun endMs(item: DuaItem): Long = (item.audio_end * 1000).toLong()

    /** Before the first dua counts as the first one, after the last as the last. */
    fun indexAt(day: Day, positionMs: Long): Int =
        day.items.indexOfLast { startMs(it) <= positionMs }.coerceAtLeast(0)

    fun itemAt(day: Day, positionMs: Long): DuaItem? = day.items.getOrNull(indexAt(day, positionMs))

    /** Null on the last dua. */
    fun next(day: Day, positionMs: Long): DuaItem? = day.items.getOrNull(indexAt(day, positionMs) + 1)

    fun previous(day: Day, positionMs: Long): DuaItem? {
        val index = indexAt(day, positionMs)
        val current = day.items.getOrNull(index) ?: return null
        return if (index == 0 || positionMs - startMs(current) > RESTART_THRESHOLD_MS) current
        else day.items[index - 1]
    }
}
