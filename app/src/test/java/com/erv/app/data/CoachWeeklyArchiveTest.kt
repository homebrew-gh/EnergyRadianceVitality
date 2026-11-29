package com.erv.app.data

import com.erv.app.nostr.CoachReviewSync
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoachWeeklyArchiveTest {

    private fun weekly(weekStart: String, generatedAt: Long, headline: String = "Week $weekStart") =
        CoachReviewSyncPayload(
            generatedAtEpochSeconds = generatedAt,
            review = CoachReview(headline = headline),
            kind = "weekly",
            weekStart = weekStart,
        )

    @Test
    fun keepsOnePerWeekNewestWriteWinsNewestWeekFirst() {
        val current = listOf(weekly("2026-11-09", 100, "Old copy"), weekly("2026-11-02", 50))
        val incoming = listOf(weekly("2026-11-09", 200, "Rewritten"), weekly("2026-11-16", 300))
        val merged = mergeCoachWeeklyUpdates(current, incoming)
        assertEquals(listOf("2026-11-16", "2026-11-09", "2026-11-02"), merged.map { it.weekStart })
        assertEquals("Rewritten", merged[1].review.headline)
    }

    @Test
    fun ignoresManualReviewsAndEmptyHeadlines() {
        val manual = weekly("2026-11-16", 10).copy(kind = "review")
        val empty = weekly("2026-11-09", 10, headline = "")
        assertTrue(mergeCoachWeeklyUpdates(emptyList(), listOf(manual, empty)).isEmpty())
    }

    @Test
    fun archiveRoundTripsAndLabelsTheWeek() {
        val archive = CoachWeeklyArchive(listOf(weekly("2026-11-30", 1)))
        val decoded = decodeCoachWeeklyArchive(encodeCoachWeeklyArchive(archive))
        assertEquals(archive, decoded)
        assertEquals("Nov 30 to Dec 6", decoded.updates.single().weekLabel())
        assertEquals(CoachWeeklyArchive(), decodeCoachWeeklyArchive("not json"))
    }

    @Test
    fun weeklyTagsAreRecognized() {
        assertTrue(CoachReviewSync.isWeeklyTag("erv/coach/review/week/2026-11-16"))
        assertFalse(CoachReviewSync.isWeeklyTag(CoachReviewSync.D_TAG))
        assertFalse(CoachReviewSync.isWeeklyTag("erv/coach/review/week/latest"))
    }
}
