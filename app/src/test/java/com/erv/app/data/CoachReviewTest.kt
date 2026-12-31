package com.erv.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoachReviewTest {

    /** Shape the web companion publishes (`coachReviewSync.ts`), plus a field Android doesn't know. */
    private val webPayload = """
        {
          "ervCoachReviewVersion": 1,
          "generatedAtEpochSeconds": 1795608000,
          "periodLabel": "Last 4 weeks",
          "periodStart": "2026-10-29",
          "periodEnd": "2026-11-25",
          "weightUnit": "lb",
          "model": "test-model",
          "promptVersion": "3",
          "futureField": true,
          "review": {
            "headline": "Hold bench, add rows.",
            "status": { "consistency": "on_track", "progress": "flat", "recovery": "ok" },
            "lifts": [{ "name": "Bench Press", "trend": "flat", "next": "185 × 8, 8, 8", "why": "Reps fell." }],
            "nextWeek": [{ "action": "Add a row set.", "why": "Pulling is low." }],
            "wins": [],
            "watchOuts": [],
            "bodyWeight": null,
            "confidence": "medium",
            "missingData": null
          },
          "liftTargets": [
            { "exerciseId": "erv-weight-exercise-bench-v1", "name": "Bench Press", "trend": "flat", "next": "185 × 8, 8, 8", "why": "Reps fell." },
            { "exerciseId": "squat", "name": "Back Squat", "trend": "up", "next": "235 lb × 5", "why": "" }
          ]
        }
    """.trimIndent()

    @Test
    fun decodesWebPayloadAndIgnoresUnknownFields() {
        val payload = decodeCoachReview(webPayload)!!
        assertEquals("Hold bench, add rows.", payload.review.headline)
        assertEquals("on_track", payload.review.status.consistency)
        assertEquals(2, payload.liftTargets.size)
        assertNull(payload.review.bodyWeight)
    }

    @Test
    fun rejectsBlankOrBrokenPayloads() {
        assertNull(decodeCoachReview(null))
        assertNull(decodeCoachReview("not json"))
        assertNull(decodeCoachReview("""{"review":{"headline":""}}"""))
    }

    @Test
    fun coachLineAddsTheUnitOnlyWhenMissing() {
        val payload = decodeCoachReview(webPayload)!!
        val now = payload.generatedAtEpochSeconds + 86_400
        assertEquals("Coach: 185 × 8, 8, 8 lb", payload.coachLineFor("erv-weight-exercise-bench-v1", now))
        assertEquals("Coach: 235 lb × 5", payload.coachLineFor("squat", now))
        assertNull(payload.coachLineFor("deadlift", now))
    }

    @Test
    fun staleReviewStopsAddingCoachLines() {
        val payload = decodeCoachReview(webPayload)!!
        val later = payload.generatedAtEpochSeconds + (COACH_REVIEW_STALE_DAYS + 1) * 86_400
        assertTrue(payload.isStale(later))
        assertNull(payload.coachLineFor("erv-weight-exercise-bench-v1", later))
    }

    @Test
    fun roundTripsThroughLocalStorage() {
        val payload = decodeCoachReview(webPayload)!!
        assertEquals(payload, decodeCoachReview(encodeCoachReview(payload)))
    }

    @Test
    fun statusLabelsReadPlainly() {
        assertEquals("On track", coachStatusLabel("on_track"))
        assertEquals("OK", coachStatusLabel("ok"))
        assertEquals("Slipping", coachStatusLabel("slipping"))
    }

    @Test
    fun decodesStructuredTargetsWithDecimalRirWorkoutNameAndGuardrails() {
        val v6Payload = """
            {
              "ervCoachReviewVersion": 1,
              "generatedAtEpochSeconds": 1795700000,
              "periodLabel": "Last week",
              "periodStart": "2026-11-16",
              "periodEnd": "2026-11-22",
              "weightUnit": "lb",
              "model": "maple",
              "promptVersion": "6",
              "review": {
                "headline": "Hold bench, push squat.",
                "status": { "consistency": "on_track", "progress": "improving", "recovery": "ok" },
                "lifts": [
                  {
                    "name": "Bench Press",
                    "trend": "flat",
                    "next": "185 lb × 3 × 8",
                    "why": "Missed last session.",
                    "guardrailNote": "Holding load — no new session logged.",
                    "target": {
                      "weight": 185,
                      "sets": 3,
                      "reps": 8,
                      "repRangeMin": 6,
                      "repRangeMax": 10,
                      "rir": 1.5,
                      "action": "hold",
                      "workoutName": "Upper A (Heavy)"
                    }
                  }
                ]
              },
              "liftTargets": [
                {
                  "exerciseId": "erv-weight-exercise-bench-v1",
                  "name": "Bench Press",
                  "trend": "flat",
                  "next": "185 lb × 3 × 8",
                  "why": "Missed last session.",
                  "guardrailNote": "Holding load — no new session logged.",
                  "basedOnSessionDate": "2026-11-12",
                  "hasNewData": false,
                  "target": {
                    "weight": 185,
                    "sets": 3,
                    "reps": 8,
                    "repRangeMin": 6,
                    "repRangeMax": 10,
                    "rir": 1.5,
                    "action": "hold",
                    "workoutName": "Upper A (Heavy)"
                  }
                }
              ]
            }
        """.trimIndent()

        val decoded = decodeCoachReview(v6Payload)!!
        val lift = decoded.review.lifts.single()
        assertEquals("Holding load — no new session logged.", lift.guardrailNote)
        assertEquals(1.5, lift.target!!.rir!!, 0.001)
        assertEquals("Upper A (Heavy)", lift.target!!.workoutName)

        val lt = decoded.liftTargets.single()
        assertEquals(false, lt.hasNewData)
        assertEquals("2026-11-12", lt.basedOnSessionDate)

        val resolved = resolveCoachTarget(lt, "lb")!!
        assertEquals(185.0 * 0.453592, resolved.weightKg!!, 0.01)
        assertEquals(3, resolved.setCount)
        assertEquals(8, resolved.targetReps)
        assertEquals(6, resolved.repRangeMin)
        assertEquals(10, resolved.repRangeMax)
        assertEquals(1.5, resolved.targetRir!!, 0.001)
        assertEquals("hold", resolved.action)
        assertEquals("Upper A (Heavy)", resolved.workoutName)

        val reencoded = encodeCoachReview(decoded)
        assertEquals(decoded, decodeCoachReview(reencoded))
    }

    @Test
    fun legacyEncodeOmitsOptionalNullFields() {
        val legacy = CoachReviewSyncPayload(
            generatedAtEpochSeconds = 1_700_000_000L,
            periodLabel = "Last month",
            periodEnd = "2024-04-30",
            review = CoachReview(
                headline = "Steady.",
                lifts = listOf(CoachLift(name = "Squat", trend = "up", next = "225 × 5", why = "Clean.")),
            ),
            liftTargets = listOf(
                CoachLiftTarget(exerciseId = "squat", name = "Squat", trend = "up", next = "225 × 5", why = "Clean."),
            ),
        )
        val encoded = encodeCoachReview(legacy)
        assertFalse(encoded.contains("\"guardrailNote\""))
        assertFalse(encoded.contains("\"target\""))
        assertFalse(encoded.contains("\"hasNewData\""))
        assertFalse(encoded.contains("\"basedOnSessionDate\""))
    }

    @Test
    fun parsesFallbackPrescriptionVariants() {
        val repList = parseCoachTargetPrescription("185 × 9, 8, 8 lb (pause) @ RPE 8.5", "lb")!!
        assertEquals(185.0 * 0.453592, repList.weightKg!!, 0.01)
        assertEquals(3, repList.setCount)
        assertEquals(9, repList.targetReps)
        assertEquals(listOf(9, 8, 8), repList.perSetReps)
        assertNull(repList.repRangeMin)
        assertNull(repList.repRangeMax)

        val setsFirst = parseCoachTargetPrescription("Hold 3 × 8–10 @ 80 kg @ ~2 RIR", "lb")!!
        assertEquals(80.0, setsFirst.weightKg!!, 0.001)
        assertEquals(3, setsFirst.setCount)
        assertEquals(8, setsFirst.targetReps)
        assertEquals(8, setsFirst.repRangeMin)
        assertEquals(10, setsFirst.repRangeMax)

        val kgSetsReps = parseCoachTargetPrescription("80 kg x 4x5", "lb")!!
        assertEquals(80.0, kgSetsReps.weightKg!!, 0.001)
        assertEquals(4, kgSetsReps.setCount)
        assertEquals(5, kgSetsReps.targetReps)

        val repsBySets = parseCoachTargetPrescription("135 x 10 x 3 sets", "lb")!!
        assertEquals(135.0 * 0.453592, repsBySets.weightKg!!, 0.01)
        assertEquals(3, repsBySets.setCount)
        assertEquals(10, repsBySets.targetReps)

        val bwList = parseCoachTargetPrescription("Bodyweight × 12, 12, 12", "lb")!!
        assertNull(bwList.weightKg)
        assertEquals(3, bwList.setCount)
        assertEquals(12, bwList.targetReps)
        assertEquals(listOf(12, 12, 12), bwList.perSetReps)

        val bwSetsFirst = parseCoachTargetPrescription("3 x 8-10 bw", "lb")!!
        assertNull(bwSetsFirst.weightKg)
        assertEquals(3, bwSetsFirst.setCount)
        assertEquals(8, bwSetsFirst.repRangeMin)
        assertEquals(10, bwSetsFirst.repRangeMax)

        val timedSets = parseCoachTargetPrescription("3 × 45s hold", "lb")!!
        assertEquals(3, timedSets.setCount)
        assertEquals(45, timedSets.durationSeconds)
        assertNull(timedSets.weightKg)

        val timedOnly = parseCoachTargetPrescription("60s", "lb")!!
        assertEquals(60, timedOnly.durationSeconds)
        assertNull(timedOnly.setCount)

        // Trailing unit after rep list applies when left side omits unit
        val trailingKg = parseCoachTargetPrescription("80 x 8, 8, 8 kg", "lb")!!
        assertEquals(80.0, trailingKg.weightKg!!, 0.001)

        // Structured target takes priority over display text
        val preferred = resolveCoachTarget(
            CoachLiftTarget(
                exerciseId = "bench",
                name = "Bench",
                next = "garbage text",
                target = CoachStructuredTarget(weight = 190.0, sets = 4, reps = 6, action = "progress"),
            ),
            "lb",
        )
        assertNotNull(preferred)
        assertEquals(4, preferred!!.setCount)
        assertEquals(6, preferred.targetReps)
        assertEquals("progress", preferred.action)
    }

    @Test
    fun actionLabelsAndWorkoutNameMatchingAndNewestReview() {
        assertEquals("Progress", coachTargetActionLabel("progress"))
        assertEquals("Add Reps", coachTargetActionLabel("add_reps"))
        assertEquals("Hold", coachTargetActionLabel("hold"))
        assertEquals("Deload", coachTargetActionLabel("deload"))
        assertNull(coachTargetActionLabel("unknown"))

        assertTrue(coachWorkoutNamesMatch("Upper A (Heavy)", "upper a"))
        assertTrue(coachWorkoutNamesMatch("Push-Day!", "push day"))
        assertFalse(coachWorkoutNamesMatch("Upper A", "Upper B"))
        assertFalse(coachWorkoutNamesMatch("", "Upper A"))

        val older = CoachReviewSyncPayload(generatedAtEpochSeconds = 100L, review = CoachReview(headline = "Old"))
        val newerWeekly = CoachReviewSyncPayload(
            generatedAtEpochSeconds = 200L,
            kind = "weekly",
            weekStart = "2026-11-16",
            review = CoachReview(headline = "Weekly"),
        )
        assertEquals("Weekly", newestCoachReview(older, listOf(newerWeekly))?.review?.headline)
        assertNull(newestCoachReview(null, emptyList()))
    }
}
