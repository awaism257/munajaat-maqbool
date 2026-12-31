package org.munajaat.maqbool.audio

import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.munajaat.maqbool.data.Content

/** Previous/next and highlighting, checked on the app's real content. */
class DuaTimelineTest {
    private val content = Json { ignoreUnknownKeys = true }.decodeFromString(
        Content.serializer(), File("src/main/assets/content/munajaat.json").readText()
    )

    @Test
    fun nextWalksThroughEveryDua() = content.days.forEach { day ->
        var position = 0L
        val visited = mutableListOf(DuaTimeline.itemAt(day, position)!!.n)
        while (true) {
            val next = DuaTimeline.next(day, position) ?: break
            position = DuaTimeline.startMs(next)
            assertEquals(next.n, DuaTimeline.itemAt(day, position)!!.n)
            visited += next.n
        }
        assertEquals(day.items.map { it.n }, visited)
    }

    @Test
    fun previousWalksBackToTheFirst() = content.days.forEach { day ->
        var position = DuaTimeline.startMs(day.items.last())
        for (expected in day.items.dropLast(1).reversed()) {
            val previous = DuaTimeline.previous(day, position)!!
            assertEquals(expected.n, previous.n)
            position = DuaTimeline.startMs(previous)
        }
        assertEquals(1, DuaTimeline.previous(day, position)!!.n)
    }

    @Test
    fun previousRestartsADuaAlreadyUnderWay() {
        val day = content.days[0]
        val third = day.items[2]
        assertEquals(3, DuaTimeline.previous(day, DuaTimeline.startMs(third) + 3_500)!!.n)
        assertEquals(2, DuaTimeline.previous(day, DuaTimeline.startMs(third) + 1_000)!!.n)
    }

    @Test
    fun edges() = content.days.forEach { day ->
        assertEquals(1, DuaTimeline.itemAt(day, 0)!!.n)
        assertNull(DuaTimeline.next(day, Long.MAX_VALUE / 2))
        day.items.forEach { assertTrue(DuaTimeline.endMs(it) > DuaTimeline.startMs(it)) }
    }
}
