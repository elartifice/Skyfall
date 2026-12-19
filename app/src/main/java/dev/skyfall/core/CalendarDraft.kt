package dev.skyfall.core

import java.time.Clock
import java.time.LocalTime

/** Parse before splitting commands. A declined request must never fall through to a tap or model. */
sealed interface CalendarDraft {
    data object Unrelated : CalendarDraft
    data object Declined : CalendarDraft
    data class Ready(val title: String, val startMillis: Long, val endMillis: Long, val zoneId: String) : CalendarDraft

    companion object {
        private fun pattern(value: String) = Regex(value, RegexOption.IGNORE_CASE)
        private val action = pattern(
            """\b(?:put|add|create|start|make|book|schedule|draft|insert|invite|save|set up|reschedule|cancel|delete)\b""",
        )
        private val topic = pattern("""\b(?:calendar|events?|appointments?|meetings?)\b""")
        private val scheduling = pattern("""^(?:do not |don't |don’t |never )?schedule\b""")
        private val blankEditor = pattern(
            """(?:please )?(?:create|add|start|schedule|make|open) (?:(?:a|an) )?(?:new )?(?:calendar )?event""",
        )
        private val courtesy = pattern("""^(?:(?:can|could|would) you )?(?:please,? )?""")
        private val review = pattern("""[.,]? (?:and )?let me review it(?: first)?$""")
        private val range = pattern("""(.{1,140}?) (?:for )?(today|tomorrow),? (?:from )?(.{1,13}?) (?:to|until) (.{1,13})""")
        // Android offline speech can transcribe "nine thirty AM" as "9 30 a.m.".
        private val time = pattern("""([0-9]{1,2})(?:[: ]([0-9]{2}))?(?: ?([ap])\.? ?m\.?)?""")
        private val calendar = pattern(
            """(?:put|add|schedule) (.+?) (?:on|in|to|into) (?:(?:my|the) )?(?:google )?calendar""",
        )
        private val named = pattern(
            """(?:create|make|draft|schedule|add) (?:(?:a|an) )?(?:new )?(?:calendar )?""" +
                """(?:event|appointment|meeting) (?:called|named|titled|for) (.+)""",
        )
        private val schedule = pattern("""schedule (.+)""")
        private val titleWords = Regex("""\p{L}[\p{L}\p{M}]*(?:[ '’\-]\p{L}[\p{L}\p{M}]*)*""")
        private val excluded = pattern(
            """\b(?:no|not|never|don't|cannot|can't|without|and|or|then|also|with|for|to|on|at|before|after|""" +
                """today|tomorrow|yesterday|every|daily|weekly|monthly|next|repeat|recurring|calendar|event|guests?|attendees?|""" +
                """monday|tuesday|wednesday|thursday|friday|saturday|sunday|""" +
                """remind|reminders?|send|share|email|call|message|text|tap|press|click|open|launch|type|write|""" +
                """publish|submit|confirm|post|remove|pay|buy)\b""",
        )
        private val untitled = pattern("""(?:(?:a|an|the|my) )?(?:new )?(?:appointment|meeting|it|a|an|the)""")
        private val controls = Regex("""[\p{Cc}\p{Cf}]""")
        private val spaces = Regex("""\p{Zs}+""")

        fun parse(utterance: String, clock: Clock = Clock.systemDefaultZone()): CalendarDraft {
            val words = spaces.replace(utterance, " ").trim(' ').trimEnd('.', '!', '?')
            val request = review.replace(courtesy.replaceFirst(words, ""), "")
            if (DraftCommands.isType(words) || blankEditor.matches(words) ||
                !action.containsMatchIn(words) || (!topic.containsMatchIn(words) && !scheduling.containsMatchIn(request))
            ) return Unrelated
            if (utterance.length > 240 || controls.containsMatchIn(utterance)) return Declined
            val (subject, day, first, last) = range.matchEntire(request)?.destructured ?: return Declined
            val title = sequenceOf(calendar, named, schedule).mapNotNull { it.matchEntire(subject) }
                .firstOrNull()?.groupValues?.get(1)?.removeSurrounding("\"")?.removeSurrounding("“", "”")
                ?: return Declined
            if (title.length > 60 || !titleWords.matches(title) || action.containsMatchIn(title) ||
                excluded.containsMatchIn(title.replace('’', '\'')) || untitled.matches(title)
            ) return Declined

            val start = time.matchEntire(first)?.groupValues ?: return Declined
            val end = time.matchEntire(last)?.groupValues ?: return Declined
            val period = end[3]
            // A final AM or PM covers both times. Without it require explicit 24-hour notation.
            if (period.isEmpty() && (start[3].isNotEmpty() || !explicit24Hour(start, end))) return Declined
            val from = localTime(start, start[3].ifEmpty { period }) ?: return Declined
            val until = localTime(end, period) ?: return Declined
            if (until <= from) return Declined

            val now = clock.instant()
            val zone = clock.zone
            val today = now.atZone(zone).toLocalDate()
            val date = if (day.equals("tomorrow", true)) today.plusDays(1) else today
            val begin = date.atTime(from)
            val finish = date.atTime(until)
            // Reject nonexistent or repeated local times and ranges crossing an offset change.
            val offset = zone.rules.getValidOffsets(begin).singleOrNull() ?: return Declined
            if (zone.rules.getValidOffsets(finish).singleOrNull() != offset) return Declined
            val instant = begin.toInstant(offset)
            if (instant <= now) return Declined
            return Ready(title, instant.toEpochMilli(), finish.toInstant(offset).toEpochMilli(), zone.id)
        }

        private fun explicit24Hour(vararg times: List<String>): Boolean =
            times.all { it[1].length == 2 && ':' in it[0] && it[2].isNotEmpty() } &&
                times.any { it[1].startsWith('0') || it[1].toInt() > 12 }

        /** A verified 24-hour picker can disambiguate a complete HH:mm such as 10:45. */
        internal fun correctionTime(text: String, verified24HourPicker: Boolean = false): LocalTime? {
            val parts = time.matchEntire(text)?.groupValues ?: return null
            val complete = verified24HourPicker && parts[1].length == 2 && ':' in text && parts[2].length == 2
            if (parts[3].isEmpty() && !complete && !explicit24Hour(parts)) return null
            return localTime(parts, parts[3])
        }

        private fun localTime(parts: List<String>, period: String): LocalTime? {
            val hour = parts[1].toInt()
            val minute = parts[2].ifEmpty { "0" }.toInt()
            if (minute > 59 || hour > 23) return null
            if (period.isEmpty()) return LocalTime.of(hour, minute)
            if (hour !in 1..12) return null
            return LocalTime.of(hour % 12 + if (period.equals("p", true)) 12 else 0, minute)
        }
    }
}
