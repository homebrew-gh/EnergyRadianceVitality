package com.erv.app.hr

import com.erv.app.cardio.CardioHrSample
import com.erv.app.cardio.CardioHrScaffolding
import com.erv.app.data.TrainingProfileNostrPayload
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class HeartRateAnalyticsTest {

    @Test
    fun estimateMaxHrFromAge_uses220MinusAge() {
        assertEquals(190, estimateMaxHrFromAge(30))
        assertEquals(160, estimateMaxHrFromAge(60))
    }

    @Test
    fun heartRateZoneIndex_percentMax_mapsZones() {
        assertEquals(1, heartRateZoneIndex(100, 200, method = HeartRateZoneMethod.PERCENT_MAX_HR))
        assertEquals(2, heartRateZoneIndex(130, 200, method = HeartRateZoneMethod.PERCENT_MAX_HR))
        assertEquals(5, heartRateZoneIndex(190, 200, method = HeartRateZoneMethod.PERCENT_MAX_HR))
    }

    @Test
    fun resolvedMaxHr_prefersManualOverAge() {
        assertEquals(185, resolvedMaxHrForZones(185, 40))
        assertEquals(180, resolvedMaxHrForZones(null, 40))
    }

    @Test
    fun summaryZones_matchTheLiveBar_whenNoMaxIsSet() {
        // An easy ride peaking at 135 bpm with nothing set in Settings. The summary used to treat
        // the 135 peak as max HR, which put the whole 125-135 stretch in zone 5.
        val inputs = HeartRateZoneInputs()
        val samples = (0 until 60).map { CardioHrSample(it.toLong(), if (it < 50) 125 else 135) }
        val maxHr = resolvedMaxHrForZones(inputs)
        assertEquals(DEFAULT_MAX_HR_FOR_ZONES, maxHr)
        val zones = zoneDurationsSeconds(samples, inputs)
        val liveZone = heartRateZoneIndex(125, maxHr, inputs.restingBpm, inputs.method)
        assertEquals(3, liveZone)
        assertEquals(60, zones[liveZone - 1])
        assertEquals(0, zones[4])
        assertEquals(DEFAULT_MAX_HR_FOR_ZONES, buildHeartRateLoadSummary(CardioHrScaffolding(samples = samples), inputs)?.maxBpm)
    }

    @Test
    fun withProfileFallback_fillsBlanksFromTheWebProfile() {
        val profile = TrainingProfileNostrPayload(
            ageYears = 45,
            heartRateMaxBpm = 182,
            heartRateRestingBpm = 55,
            heartRateZoneMethod = "karvonen_hrr",
        )
        val fromProfile = HeartRateZoneInputs().withProfileFallback(profile, phoneMethodSet = false)
        assertEquals(182, fromProfile.manualMaxBpm)
        assertEquals(45, fromProfile.ageYears)
        assertEquals(55, fromProfile.restingBpm)
        assertEquals(HeartRateZoneMethod.KARVONEN_HRR, fromProfile.method)

        val phoneWins = HeartRateZoneInputs(manualMaxBpm = 190, method = HeartRateZoneMethod.PERCENT_MAX_HR)
            .withProfileFallback(profile, phoneMethodSet = true)
        assertEquals(190, phoneWins.manualMaxBpm)
        assertEquals(HeartRateZoneMethod.PERCENT_MAX_HR, phoneWins.method)
    }

    @Test
    fun zoneDurationsSeconds_assignsIntervals() {
        val samples = listOf(
            CardioHrSample(0L, 100),
            CardioHrSample(60L, 140),
            CardioHrSample(120L, 180),
        )
        val zones = zoneDurationsSeconds(samples, 200)
        assertEquals(60, zones[0])
        assertEquals(60, zones[2])
        assertEquals(60, zones[4])
    }

    @Test
    fun karvonenZone_usesRestingHr() {
        val zone = heartRateZoneIndex(
            bpm = 130,
            maxHr = 200,
            restingBpm = 60,
            method = HeartRateZoneMethod.KARVONEN_HRR,
        )
        assertEquals(2, zone)
    }

    @Test
    fun heartRateWithinZoneFraction_placesTheReadingInsideItsZone() {
        // Max 200: zone 2 is 120-139 bpm.
        assertEquals(0f, heartRateWithinZoneFraction(120, 2, 200), 0.001f)
        assertEquals(10f / 19, heartRateWithinZoneFraction(130, 2, 200), 0.001f)
        assertEquals(1f, heartRateWithinZoneFraction(139, 2, 200), 0.001f)
        // The open top zone (180 and up) counts as 20 bpm wide.
        assertEquals(0.5f, heartRateWithinZoneFraction(190, 5, 200), 0.001f)
    }
}
