package com.erv.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class LaunchPadTileOrderTest {

    @Test
    fun resolveVisibleLaunchPadTileOrder_usesDefaultOrder_whenNoSavedOrder() {
        val visible = setOf(
            LaunchPadTileId.TRAINING,
            LaunchPadTileId.STRETCHING,
            LaunchPadTileId.CARDIO,
            LaunchPadTileId.WEIGHT_TRAINING,
            LaunchPadTileId.HOT_COLD,
            LaunchPadTileId.BODY_TRACKER,
        )

        val resolved = resolveVisibleLaunchPadTileOrder(
            storedOrder = emptyList(),
            visibleTileIds = visible,
        )

        assertEquals(
            listOf(
                LaunchPadTileId.TRAINING,
                LaunchPadTileId.STRETCHING,
                LaunchPadTileId.CARDIO,
                LaunchPadTileId.WEIGHT_TRAINING,
                LaunchPadTileId.HOT_COLD,
                LaunchPadTileId.BODY_TRACKER,
            ),
            resolved,
        )
    }

    @Test
    fun mergeVisibleLaunchPadTileOrder_preservesHiddenTileSlots() {
        val stored = listOf(
            LaunchPadTileId.TRAINING,
            LaunchPadTileId.SUPPLEMENTS,
            LaunchPadTileId.STRETCHING,
            LaunchPadTileId.CARDIO,
            LaunchPadTileId.LIGHT_THERAPY,
            LaunchPadTileId.WEIGHT_TRAINING,
            LaunchPadTileId.HOT_COLD,
            LaunchPadTileId.BODY_TRACKER,
        )

        val merged = mergeVisibleLaunchPadTileOrder(
            storedOrder = stored,
            visibleOrder = listOf(
                LaunchPadTileId.BODY_TRACKER,
                LaunchPadTileId.TRAINING,
                LaunchPadTileId.STRETCHING,
                LaunchPadTileId.CARDIO,
                LaunchPadTileId.WEIGHT_TRAINING,
                LaunchPadTileId.HOT_COLD,
            ),
        )

        assertEquals(
            listOf(
                LaunchPadTileId.BODY_TRACKER,
                LaunchPadTileId.SUPPLEMENTS,
                LaunchPadTileId.TRAINING,
                LaunchPadTileId.STRETCHING,
                LaunchPadTileId.LIGHT_THERAPY,
                LaunchPadTileId.CARDIO,
                LaunchPadTileId.WEIGHT_TRAINING,
                LaunchPadTileId.HOT_COLD,
            ),
            merged,
        )
    }

    @Test
    fun decodeLaunchPadHiddenTiles_ignores_unknown_entries() {
        val encoded = encodeLaunchPadHiddenTiles(
            setOf(
                LaunchPadTileId.PROGRAMS,
                LaunchPadTileId.WORKOUT_LAUNCHER,
                LaunchPadTileId.HOT_COLD,
            )
        )

        assertEquals(
            setOf(
                LaunchPadTileId.HOT_COLD,
            ),
            decodeLaunchPadHiddenTiles(encoded),
        )
    }

    @Test
    fun decodeLaunchPadTileOrder_appendsStandardsTile_toOlderSavedOrder() {
        // A layout saved before the Fitness Standards tile existed.
        val saved = """["CARDIO","TRAINING"]"""

        val decoded = decodeLaunchPadTileOrder(saved)

        assertEquals(LaunchPadTileId.STANDARDS, decoded.last())
        assertEquals(listOf(LaunchPadTileId.CARDIO, LaunchPadTileId.TRAINING), decoded.take(2))
    }
}
