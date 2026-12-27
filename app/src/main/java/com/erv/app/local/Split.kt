package com.erv.app.local

/** One record inside a stored value: characters [start] until [end] of its text. */
internal class SplitItem(
    val part: Part, val id: String, val date: String?, val position: Int, val start: Int, val end: Int,
    /** Its key in a map, when that can't be its id. */
    val key: String? = null,
)

/** A stored value taken apart: its records, and [rest], what is left when they are lifted out. */
internal class Split(val text: String, val rest: String, val items: List<SplitItem>) {
    fun raw(item: SplitItem): String = text.substring(item.start, item.end)
}

/** GPS points or heart rate lifted out of a record. [text] is kept exactly as it was stored. */
internal class Recording(val role: String, val text: String, val count: Int)

/** A record without its recordings, and the recordings. */
internal class Light(val json: String, val recordings: List<Recording>)

internal object Splitter {
    /** Null when [text] isn't laid out as [parts] say. It is then kept whole, as today. */
    fun split(parts: List<Part>, text: String): Split? = try {
        val items = ArrayList<SplitItem>()
        val used = HashSet<Pair<Part, String>>()
        fun add(part: Part, date: String?, start: Int, end: Int, mapKey: String? = null) {
            // Without its recordings, which play no part in the id and may be long.
            val id = mapKey?.let(Shapes::usable) ?: Shapes.idOf(part, Recordings.takeOut(part.type, text.substring(start, end), keep = false).json, date)
            var free = id
            var n = 1
            while (!used.add(part to free)) free = "$id~${++n}"
            items += SplitItem(part, free, date, items.size, start, end, mapKey?.takeIf { it != free })
        }
        val whole = parts.first()
        val rest = when {
            whole.list == null -> {
                val start = RawJson.skipSpace(text, 0)
                add(whole, null, start, RawJson.valueEnd(text, start))
                ""
            }
            whole.list.isEmpty() -> {
                RawJson.items(text).forEach { add(whole, null, it.start, it.end) }
                "[]"
            }
            else -> joinObject(
                RawJson.fields(text).map { field ->
                    val here = parts.filter { it.list == field.key }
                    val isNull = text.startsWith("null", field.start)
                    val left = when {
                        here.isEmpty() || isNull -> text.substring(field.start, field.end)
                        here[0].isMap -> {
                            RawJson.fields(text, field.start).forEach { add(here[0], null, it.start, it.end, it.key) }
                            "{}"
                        }
                        here[0].inner == null -> {
                            RawJson.items(text, field.start).forEach { add(here[0], null, it.start, it.end) }
                            "[]"
                        }
                        else -> RawJson.items(text, field.start).mapNotNull { day -> splitDay(text, day, here, ::add) }
                            .joinToString(",", "[", "]")
                    }
                    field.key to left
                },
            )
        }
        Split(text, rest, items)
    } catch (_: RawJsonException) {
        null
    } catch (_: kotlinx.serialization.SerializationException) {
        null
    }

    /** Adds the day's records. Returns what else the day holds, or null when that is nothing. */
    private fun splitDay(
        text: String,
        day: RawJson.Span,
        parts: List<Part>,
        add: (Part, String?, Int, Int, String?) -> Unit,
    ): String? {
        val fields = RawJson.fields(text, day.start)
        val dateField = fields.lastOrNull { it.key == "date" } ?: throw RawJsonException(day.start)
        if (text[dateField.start] != '"') throw RawJsonException(dateField.start)
        val date = RawJson.unquote(text.substring(dateField.start, dateField.end))
        var found = false
        val left = fields.mapNotNull { f ->
            val raw = { text.substring(f.start, f.end) }
            val part = parts.firstOrNull { it.inner == f.key }
            when {
                part != null -> {
                    if (!text.startsWith("null", f.start)) {
                        for (e in RawJson.items(text, f.start)) { add(part, date, e.start, e.end, null); found = true }
                    }
                    null
                }
                f.key == "date" -> f.key to raw()
                raw() in NOTHING -> null
                else -> f.key to raw()
            }
        }
        // A day with nothing in it is kept: it says that the day was emptied.
        return if (found && left.size == 1) null else joinObject(left)
    }

    /** Puts a value together again. [items] come in the order of their position. */
    fun join(parts: List<Part>, rest: String, items: List<JoinItem>): String {
        val whole = parts.first()
        if (whole.list == null) return items.firstOrNull()?.json ?: ""
        if (whole.list.isEmpty()) return items.joinToString(",", "[", "]") { it.json }
        val byPart = items.groupBy { it.part }
        val fields = RawJson.fields(rest).associateTo(LinkedHashMap()) { it.key to rest.substring(it.start, it.end) }
        for ((list, here) in parts.groupBy { it.list!! }) {
            val mine = here.flatMap { byPart[it].orEmpty() }
            val left = fields[list]
            if (mine.isEmpty() && (left == null || here[0].inner == null)) continue
            fields[list] = when {
                here[0].isMap -> mine.joinToString(",", "{", "}") { RawJson.quote(it.key ?: it.id) + ":" + it.json }
                here[0].inner == null -> mine.joinToString(",", "[", "]") { it.json }
                left == "null" && mine.isEmpty() -> left
                else -> joinDays(here, left?.takeIf { it != "null" }, mine)
            }
        }
        return joinObject(fields.map { it.key to it.value })
    }

    private fun joinDays(parts: List<Part>, left: String?, items: List<JoinItem>): String {
        val days = sortedMapOf<String, LinkedHashMap<String, String>>()
        for (span in left?.let { RawJson.items(it) }.orEmpty()) {
            val fields = RawJson.fields(left!!, span.start).associateTo(LinkedHashMap()) { it.key to left.substring(it.start, it.end) }
            val day = days.getOrPut(RawJson.unquote(fields.getValue("date"))) { linkedMapOf("date" to fields.getValue("date")) }
            day.putAll(fields)
        }
        for ((date, mine) in items.groupBy { it.date.orEmpty() }) {
            val day = days.getOrPut(date) { linkedMapOf("date" to RawJson.quote(date)) }
            for ((part, of) in mine.groupBy { it.part }) day[part.inner!!] = of.joinToString(",", "[", "]") { it.json }
        }
        // The date first, then the lists, then whatever else a day holds: the order the app writes.
        return days.values.joinToString(",", "[", "]") { day ->
            val lists = parts.map { it.inner!! }
            joinObject(listOf("date" to day.getValue("date")) + lists.map { it to (day[it] ?: "[]") } + day.filterKeys { it != "date" && it !in lists }.toList())
        }
    }

    fun joinObject(fields: List<Pair<String, String>>): String =
        fields.joinToString(",", "{", "}") { (k, v) -> RawJson.quote(k) + ":" + v }

    private val NOTHING = setOf("null", "[]", "{}")
}

/** A record on its way back into its value. [key] is its key in a map when that isn't its id. */
internal class JoinItem(val part: Part, val id: String, val date: String?, val json: String, val key: String? = null)

internal object Recordings {
    const val HEART_RATE = "heart_rate"
    const val GPS = "gps"
    /** The whole workout's heart rate, which each part of a composed workout carries. */
    const val RUN_HEART_RATE = "run_heart_rate"

    private val withHeartRate = setOf("weight_workout", "cardio_session", "unified_session")
    private val withLink = setOf("weight_workout", "cardio_session", "stretch_session")

    fun linked(type: String): Boolean = type in withLink
    fun holds(type: String): Boolean = type in withHeartRate || type in withLink

    /** Takes the recordings out of [entry], or with [keep] false drops them. */
    fun takeOut(type: String, entry: String, keep: Boolean = true): Light {
        if (!holds(type)) return Light(entry, emptyList())
        val found = ArrayList<Recording>()
        val json = edit(entry) { key, value ->
            when {
                key == "heartRate" && type in withHeartRate -> samples(value, HEART_RATE, found, keep)
                key == "gpsTrack" && type == "cardio_session" && value.startsWith("{") -> {
                    if (keep) {
                        val points = RawJson.fields(value).lastOrNull { it.key == "points" }
                        found += Recording(GPS, value, points?.let { RawJson.count(value, it.start) } ?: 0)
                    }
                    "null"
                }
                key == "workoutLink" && type in withLink -> edit(value) { k, v -> if (k == "sessionHeartRate") samples(v, RUN_HEART_RATE, found, keep) else v }
                else -> value
            }
        }
        return Light(json, found)
    }

    /** The opposite: [recordings] by role, as text. A role that isn't there is left out of the record. */
    fun putBack(type: String, light: String, recordings: Map<String, String>): String {
        if (recordings.isEmpty()) return light
        fun samples(value: String, role: String): String {
            val text = recordings[role] ?: return value
            val field = RawJson.fields(text).single { it.key == "samples" }
            return edit(value) { k, v -> if (k == "samples") text.substring(field.start, field.end) else v }
        }
        return edit(light) { key, value ->
            when {
                key == "heartRate" && type in withHeartRate -> samples(value, HEART_RATE)
                key == "gpsTrack" && type == "cardio_session" -> recordings[GPS] ?: value
                key == "workoutLink" && type in withLink -> edit(value) { k, v -> if (k == "sessionHeartRate") samples(v, RUN_HEART_RATE) else v }
                else -> value
            }
        }
    }

    private fun samples(value: String, role: String, found: MutableList<Recording>, keep: Boolean): String = edit(value) { k, v ->
        val count = if (k == "samples" && v.startsWith("[")) RawJson.count(v) else 0
        if (count == 0) v else {
            if (keep) found += Recording(role, """{"samples":$v}""", count)
            "[]"
        }
    }

    /** [value] with each field passed through [change]; anything but an object comes back as it is. */
    private fun edit(value: String, change: (String, String) -> String): String {
        if (!value.startsWith("{")) return value
        val out = StringBuilder(minOf(value.length, 4096))
        var from = 0
        for (f in RawJson.fields(value)) {
            val old = value.substring(f.start, f.end)
            val new = change(f.key, old)
            if (new === old) continue
            out.append(value, from, f.start).append(new)
            from = f.end
        }
        return if (from == 0) value else out.append(value, from, value.length).toString()
    }
}
