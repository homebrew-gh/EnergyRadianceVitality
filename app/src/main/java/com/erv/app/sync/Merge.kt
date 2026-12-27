package com.erv.app.sync

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Three copies of one record's fields made into one (SCHEMA §9.4).
 *
 * [mine]: the phone's fields that the server doesn't have yet. [theirs]: the server's that the phone
 * didn't have. [clash]: both sides changed them, and not to the same.
 */
internal class Merged(val mine: Set<String>, val theirs: Set<String>, val clash: Set<String>)

internal object Merge {
    /**
     * [base] is what both sides last had; null when they never met. [sent] is what the phone last put
     * on the wire, whose answer may have been lost: a value of the server's that is in it came from here.
     */
    fun of(type: String, mine: JsonObject, base: JsonObject?, theirs: JsonObject, sent: JsonObject?): Merged {
        val kept = HashSet<String>()
        val took = HashSet<String>()
        val clash = HashSet<String>()
        for (k in mine.keys + theirs.keys + base?.keys.orEmpty()) {
            val (m, t) = mine[k] to theirs[k]
            if (Mapping.same(k, m, t)) continue
            when {
                k in Shaper.STAMPS -> if (stamp(m) > stamp(t)) kept += k else took += k
                // They never met: what only one side says is kept, and what the phone doesn't know is learned.
                base == null -> when {
                    Mapping.blank(k, m) || k in Shaper.IMPORTERS_OWN -> took += k
                    Mapping.blank(k, t) -> kept += k
                    sent != null && k in sent && near(k, sent[k], t) -> kept += k
                    else -> clash += k
                }
                Mapping.same(k, base[k], t) -> kept += k
                Mapping.same(k, base[k], m) -> took += k
                sent != null && near(k, sent[k], t) -> kept += k
                k in Shaper.IMPORTERS_OWN -> took += k
                else -> clash += k
            }
        }
        // Only the time it was saved is newer here: nothing worth sending.
        if (kept.all { it in Shaper.STAMPS }) kept.clear()
        return Merged(kept, took, clash)
    }

    /** Whether the server's value is the one it was sent, perhaps with the spaces around it taken off. */
    fun near(field: String, sent: JsonElement?, theirs: JsonElement?): Boolean = Mapping.same(field, sent, theirs) ||
        sent is JsonPrimitive && theirs is JsonPrimitive && sent.isString && theirs.isString && sent.content.trim() == theirs.content.trim()

    fun stamp(v: JsonElement?): Long = (v as? JsonPrimitive)?.longOrNull ?: 0L

    /** When an entry says it was last changed; 0 when it doesn't. */
    fun changedAt(body: JsonObject): Long = Shaper.STAMPS.maxOf { stamp(body[it]) }
}
