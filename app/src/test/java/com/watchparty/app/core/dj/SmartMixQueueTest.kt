package com.watchparty.app.core.dj

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SmartMixQueueTest {
    @Test fun fullSongStartsAtZeroAndAnExplicitIntroIsPreserved() {
        val song = SmartMixPlanner.Track(durationMs = 240_000L)
        assertEquals(0L, SmartMixPlanner.cueMs(song, highlight = false))
        assertEquals(7_250L, SmartMixPlanner.cueMs(song, highlight = false, introMs = 7_250L))
    }

    @Test fun firstListenUsesTheDurationOfTheIncomingTrack() {
        val history = SmartMixHistory()
        history.record("playing", 360_000L, 40_000L, 0.8f)
        val next = history.track("incoming", standbyDurationMs = 240_000L)
        assertEquals(60_000L, SmartMixPlanner.cueMs(next, highlight = true))
        assertEquals(0L, SmartMixPlanner.cueMs(history.track("other", 0L), highlight = true))
    }

    @Test fun shortUnknownAndLongFormTracksDoNotGetArbitrarySeeks() {
        for (duration in listOf(-1L, 0L, 30_000L, 90_000L, 721_000L)) {
            assertEquals(0L, SmartMixPlanner.cueMs(SmartMixPlanner.Track(duration), true))
        }
        assertEquals(10_000L, SmartMixPlanner.cueMs(SmartMixPlanner.Track(100_000L), true))
        assertEquals(90_000L, SmartMixPlanner.cueMs(SmartMixPlanner.Track(480_000L), true))
        assertEquals(0L, SmartMixPlanner.cueMs(SmartMixPlanner.Track(10_000L), true, introMs = 15_000L))
    }

    @Test fun replayUsesStrongestTwelveSecondsMeasuredForThatTrack() {
        val history = SmartMixHistory()
        for (second in 0..85) {
            val level = if (second in 34..45) 0.9f else 0.1f
            history.record("a", 240_000L, second * 1000L, level)
            history.record("b", 240_000L, second * 1000L, 0.3f)
        }
        assertEquals(34_000L, SmartMixPlanner.cueMs(history.track("a", 0L), true))
        assertEquals(60_000L, SmartMixPlanner.cueMs(history.track("b", 0L), true))
        // New media with the same identifier and a changed duration cannot inherit an old cue.
        assertEquals(50_000L, SmartMixPlanner.cueMs(history.track("a", 200_000L), true))
    }

    @Test fun seeksAndPartialWindowsDoNotManufactureAHighlight() {
        val history = SmartMixHistory()
        for (second in 5..15) history.record("a", 240_000L, second * 1000L, 0.9f)
        for (second in 75..80) history.record("a", 240_000L, second * 1000L, 0.9f)
        assertEquals(60_000L, SmartMixPlanner.cueMs(history.track("a", 0L), true))
    }

    @Test fun verifiedIntroIsALowerBoundAndBeatCandidatesUseMeasuredFrames() {
        val energy = List(75) { if (it in 30..41) 0.9 else 0.1 }
        val track = SmartMixPlanner.Track(240_000L, 120.0, listOf(0L, 12_000L, 30_250L, 180_000L), energy)
        val plan = SmartMixPlanner.plan(track, track, highlight = true)
        assertEquals(30_250L, plan.cueMs)
        assertEquals(true, plan.beatAligned)
        assertEquals(65_000L, SmartMixPlanner.cueMs(track, highlight = true, introMs = 65_000L))
    }

    @Test fun queueCuesTheSelectedItemOnceEvenWithDuplicatesOrEmptyEntries() {
        val calls = mutableListOf<String>()
        val next = QueueAdvance.select(listOf("a", "", "a", "b", "c"), "a") { id ->
            calls += id
            30_250L
        }!!
        assertEquals(listOf("b"), calls)
        assertEquals("b", next.videoId)
        assertEquals(listOf("c"), next.remaining)
        assertEquals(30.25, next.startSeconds, 0.0)
        assertNull(QueueAdvance.select(listOf("a", "a"), "a") { error("No next item") })
        assertNull(QueueAdvance.select(emptyList(), "a") { error("Queue empty") })
    }

    @Test fun groupCueMustMatchCurrentSongAndNextQueueItem() {
        assertEquals(true, SmartMixPlanner.matchesSharedCue("a", "b", "a", "b", 60_000L))
        assertEquals(false, SmartMixPlanner.matchesSharedCue("c", "b", "a", "b", 60_000L))
        assertEquals(false, SmartMixPlanner.matchesSharedCue("a", "c", "a", "b", 60_000L))
        assertEquals(false, SmartMixPlanner.matchesSharedCue("a", "b", "a", "b", -1L))
        assertEquals(false, SmartMixPlanner.matchesSharedCue("a", "b", "a", "b", 90_001L))
    }

    @Test fun preparedCueRequiresBufferFromItsOwnPosition() {
        assertEquals(false, SmartMixPlanner.bufferedAtCue(60_000L, 0L, 45_000L, 240_000L))
        assertEquals(false, SmartMixPlanner.bufferedAtCue(60_000L, 60_000L, 79_999L, 240_000L))
        assertEquals(true, SmartMixPlanner.bufferedAtCue(60_000L, 60_000L, 80_000L, 240_000L))
        assertEquals(true, SmartMixPlanner.bufferedAtCue(95_000L, 95_000L, 100_000L, 100_000L))
        assertEquals(false, SmartMixPlanner.bufferedAtCue(60_000L, 61_000L, 100_000L, 240_000L))
        assertEquals(false, SmartMixPlanner.bufferedAtCue(0L, 0L, 30_000L, 0L))
    }

    @Test fun adaptiveMixUsesMeasuredGridsAndKeepsRequestedDuration() {
        val a = BeatGrid(120.0, 40.0, 0.9, 0.65)
        val b = BeatGrid(124.0, 80.0, 0.9, 0.55)
        val cue = AdaptiveMixPlanner.cue(30_000L, 240_000L, a, b)
        assertEquals(true, cue in 30_000L..30_900L)
        for (ms in listOf(4_000L, 6_000L, 15_000L)) {
            val plan = AdaptiveMixPlanner.plan(a, b, cue, 240_000L, ms, 1)
            assertEquals(ms, plan.durationMs)
            assertEquals(true, plan.aligned)
            assertEquals((120.0/124.0).toFloat(), plan.speed, 0.001f)
            assertEquals(true, plan.outgoingStartMs <= 240_000L - ms)
            assertEquals(true, 240_000L - ms - plan.outgoingStartMs <= 500L)
        }
    }

    @Test fun adaptiveMixFallsBackWhenTempoOrBeatDataIsUnsafe() {
        val a = BeatGrid(120.0, 0.0, 0.9, 0.5)
        val weak = BeatGrid(124.0, 0.0, 0.2, 0.5)
        val fast = BeatGrid(165.0, 0.0, 0.9, 0.7)
        for (b in listOf(null, weak, fast)) {
            assertEquals(30_000L, AdaptiveMixPlanner.cue(30_000L, 240_000L, a, b))
            val plan = AdaptiveMixPlanner.plan(a, b, 30_000L, 240_000L, 6_000L, 1)
            assertEquals(false, plan.aligned)
            assertEquals(1f, plan.speed, 0f)
            assertEquals(234_000L, plan.outgoingStartMs)
            assertEquals(1, plan.style)
            assertEquals(true, plan.valid())
        }
        val gentle = AdaptiveMixPlanner.plan(a.copy(bassShare = 0.1), a.copy(bassShare = 0.1), 30_000L, 240_000L, 6_000L, 1)
        assertEquals(0, gentle.style)
        val (left, right) = AdaptiveMixPlanner.headroom(0.8f, 0.8f)
        assertEquals(1f, left + right, 0.0001f)
    }

    @Test fun beatEnvelopeFindsRegularPulsesAndRejectsSilence() {
        val envelope = BeatEnvelope()
        val rate = 8000
        repeat(rate * 12) { i ->
            val x = if ((i / 160) % 25 == 0) 0.6f else 0.02f
            envelope.feed(x, rate, 30_000L)
        }
        val grid = envelope.grid!!
        assertEquals(120.0, grid.bpm, 1.0)
        assertEquals(true, grid.usable())
        assertEquals(true, grid.phaseMs >= 30_000.0)
        envelope.reset()
        repeat(rate * 12) { envelope.feed(0f, rate, 0L) }
        assertNull(envelope.grid)
    }

    @Test fun fifteenSongQueueCarriesOneStartPositionPerTransition() {
        val ids = (1..15).map { "track-$it" }
        val durations = ids.mapIndexed { i, id -> id to (180_000L + i * 4000) }.toMap()
        var queue = ids
        var current = ids.first()
        val played = mutableListOf(current)
        while (queue.isNotEmpty()) {
            val next = QueueAdvance.select(queue, current) { id ->
                SmartMixPlanner.cueMs(SmartMixPlanner.Track(durations.getValue(id)), true)
            }!!
            assertEquals(durations.getValue(next.videoId) / 4, (next.startSeconds * 1000).toLong())
            played += next.videoId
            current = next.videoId
            queue = next.remaining
        }
        assertEquals(ids, played)
    }
}
