package com.xishensoft.duocut.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineTest {
    private fun clip(id: String, fromMs: Long, toMs: Long) =
        Clip(id = id, mediaId = "m1", tIn = Us.ofMillis(fromMs), tOut = Us.ofMillis(toMs))

    @Test
    fun clipDurationIsOutMinusIn() {
        assertEquals(3_000_000L, clip("c1", 1_000, 4_000).duration.value)
    }

    @Test(expected = IllegalArgumentException::class)
    fun clipNeedsPositiveDuration() {
        clip("c1", 1_000, 1_000)
    }

    @Test
    fun trackDurationIsTheLastOutPoint() {
        val track = Track("v1", TrackType.VIDEO, listOf(clip("c1", 0, 2_000), clip("c2", 2_000, 5_000)))
        assertEquals(5_000_000L, track.duration.value)
        assertTrue(track.overlaps().isEmpty())
    }

    @Test
    fun trackReportsOverlappingNeighbours() {
        val track = Track("v1", TrackType.VIDEO, listOf(clip("c1", 0, 3_000), clip("c2", 2_000, 4_000)))
        val overlaps = track.overlaps()
        assertEquals(1, overlaps.size)
        assertEquals("c1", overlaps[0].first.id)
    }

    @Test
    fun timelineTakesTheLongestTrack() {
        val timeline = Timeline(
            fps = 30,
            tracks = listOf(
                Track("v1", TrackType.VIDEO, listOf(clip("c1", 0, 2_000))),
                Track("a1", TrackType.AUDIO, emptyList()),
            ),
        )
        assertEquals(2_000_000L, timeline.duration.value)
        assertEquals(1, timeline.tracksOf(TrackType.VIDEO).size)
        assertEquals(1, timeline.allClips().size)
    }

    @Test(expected = IllegalArgumentException::class)
    fun timelineRejectsUnusualFrameRate() {
        Timeline(fps = 240, tracks = emptyList())
    }
}
