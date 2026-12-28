package com.erv.app.stretching

import com.erv.app.ui.stretching.buildStretchWorkoutKind1Draft
import com.erv.app.ui.stretching.buildStretchWorkoutNoteContent
import java.time.LocalDate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StretchWorkoutSummaryTest {

    private val catalog = listOf(
        StretchCatalogEntry(
            id = "pigeon",
            name = "pigeon pose",
            category = "hips",
            requiresBothSides = true,
        ),
        StretchCatalogEntry(
            id = "childs-pose",
            name = "child's pose",
            category = "back",
            requiresBothSides = false,
        ),
    )

    @Test
    fun noteContent_usesRoutineNameActiveSecondsAreasAndTopics() {
        val session = StretchSession(
            id = "s-1",
            routineName = "Evening Unwind",
            stretchIds = listOf("pigeon", "childs-pose"),
            totalMinutes = 8,
        )
        val content = buildStretchWorkoutNoteContent(
            session = session,
            catalog = catalog,
            logDate = LocalDate.of(2026, 12, 28),
            activeSeconds = 275,
            personalMessage = "Felt much looser afterward.",
            topics = listOf("erv", "stretching"),
        )

        assertTrue(content.contains("Evening Unwind"))
        assertTrue(content.contains("Felt much looser afterward."))
        assertTrue(content.contains("Date: 2026-12-28"))
        assertTrue(content.contains("Duration: 4:35"))
        assertTrue(content.contains("2 stretches"))
        assertTrue(content.contains("Back"))
        assertTrue(content.contains("Hips"))
        assertTrue(content.contains("(both sides)"))
        assertTrue(content.contains("#erv"))
        assertTrue(content.contains("#stretching"))
    }

    @Test
    fun noteContent_fallsBackToDefaultTitleAndTotalMinutes() {
        val session = StretchSession(
            id = "s-2",
            routineName = "   ",
            stretchIds = listOf("childs-pose"),
            totalMinutes = 5,
        )
        val content = buildStretchWorkoutNoteContent(
            session = session,
            catalog = catalog,
            logDate = LocalDate.of(2026, 12, 28),
            activeSeconds = null,
        )

        assertTrue(content.contains("Stretching session"))
        assertTrue(content.contains("Duration: 5 min"))
        assertTrue(content.contains("1 stretch"))
        assertFalse(content.contains("(both sides)"))
    }

    @Test
    fun kind1Draft_includesExpectedHashtagsAndTopicTags() {
        val session = StretchSession(
            id = "s-3",
            routineName = "Post-Run Mobility",
            stretchIds = listOf("pigeon"),
            totalMinutes = 4,
        )
        val draft = buildStretchWorkoutKind1Draft(
            session = session,
            catalog = catalog,
            logDate = LocalDate.of(2026, 12, 28),
            activeSeconds = 240,
            hashtagsInput = "#fitness #stretching",
        )

        assertTrue(draft.content.contains("Post-Run Mobility"))
        assertTrue(draft.content.contains("Duration: 4:00"))
        assertTrue(draft.content.contains("#stretching"))
        assertTrue(draft.tags.any { it == listOf("t", "stretching") })
        assertTrue(draft.tags.any { it == listOf("t", "fitness") })
    }
}
