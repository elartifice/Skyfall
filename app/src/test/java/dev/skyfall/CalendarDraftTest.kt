package dev.skyfall

import dev.skyfall.core.CalendarDraft
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class CalendarDraftTest {
    private val madrid = ZoneId.of("Europe/Madrid")
    private val clock = Clock.fixed(Instant.parse("2026-12-19T13:00:00Z"), madrid)

    @Test
    fun dentistJourneyAndEquivalentSpeechProduceOneLocalDraft() {
        val expected = CalendarDraft.Ready(
            "Dentist", millis("2026-12-20T08:00:00Z"), millis("2026-12-20T08:30:00Z"), madrid.id,
        )
        for (request in listOf(
            "Put Dentist on my calendar tomorrow from 9 to 9:30 AM. Let me review it first.",
            "Add Dentist to my calendar tomorrow from 9am to 9:30am",
            "Please schedule Dentist for tomorrow from 9 to 9:30 a.m.",
            "Create a calendar event called “Dentist” tomorrow, from 09:00 to 09:30",
            "Could you please put Dentist in my Google Calendar tomorrow 9 AM until 9:30 AM?",
            "put Dentist on my calendar tomorrow from 9 to 9:30\u202fAM and let me review it first",
        )) assertEquals(request, expected, CalendarDraft.parse(request, clock))
    }

    @Test
    fun acceptsSpokenMinutesOnlyWithAnUnambiguousPeriod() {
        val prefix = "put dentist on my calendar tomorrow from "
        val expected = CalendarDraft.parse(prefix + "9:00 AM to 9:30 AM", clock) as CalendarDraft.Ready
        assertEquals(expected, CalendarDraft.parse(prefix + "9 to 9 30 a.m. let me review it first", clock))
        assertEquals(expected, CalendarDraft.parse(prefix + "9 00 AM to 9 30 AM", clock))
        for (invalid in listOf("9 to 9 30", "09 00 to 09 30", "9 to 9 60 am", "9 to 9 3 am", "9 to 9 30 10 am")) {
            decline(prefix + invalid)
        }
    }

    @Test
    fun preservesTitleAndResolvesExplicitTimesAgainstTheDeviceDate() {
        val ny = ZoneId.of("America/New_York")
        val yearEnd = Clock.fixed(Instant.parse("2027-01-01T04:30:00Z"), ny) // December 31 locally.
        assertEquals(
            CalendarDraft.Ready("Café check-in", millis("2027-01-01T16:30:00Z"), millis("2027-01-01T17:15:00Z"), ny.id),
            CalendarDraft.parse("Add Café check-in to my calendar tomorrow from 11:30 AM to 12:15 PM", yearEnd),
        )
        assertEquals(
            CalendarDraft.Ready("Team sync", millis("2026-12-19T14:00:00Z"), millis("2026-12-19T14:45:00Z"), madrid.id),
            CalendarDraft.parse("Schedule Team sync today from 15:00 to 15:45", clock),
        )
        assertEquals(
            CalendarDraft.Ready("Night shift", millis("2026-12-19T23:00:00Z"), millis("2026-12-20T00:00:00Z"), madrid.id),
            CalendarDraft.parse("Schedule Night shift tomorrow from 12 AM to 1 AM", clock),
        )
    }

    @Test
    fun rejectsMissingAmbiguousPastAndReversedTimes() {
        for (suffix in listOf(
            "", "tomorrow", "from 9 to 9:30 AM", "tomorrow at 9 AM", "tomorrow from 9 to 9:30",
            "tomorrow from 10:00 to 11:30", "tomorrow from 9 AM to 9:30",
            "tomorrow from 9:60 to 10 AM", "tomorrow from 13 to 14 PM", "tomorrow from 00 to 1 AM",
            "tomorrow from 23:30 to 24:00", "tomorrow from 9 to 9 AM", "tomorrow from 10 to 9 AM",
            "tomorrow from 11 to 1 PM", "tomorrow from 9 PM to 10 AM", "today from 2 to 3 PM",
            "today from 8 to 9 AM", "next Friday from 9 to 10 AM", "tomorrow from 9 to 10 AM PST",
        )) decline("Put Dentist on my calendar $suffix")
    }

    @Test
    fun neverGuessesAnOffsetDuringClockChanges() {
        for ((instant, times) in listOf(
            "2026-03-28T14:00:00Z" to "2:15 to 3:15 AM", // Nonexistent start.
            "2026-03-28T14:00:00Z" to "1:30 to 3:30 AM", // Crosses the transition.
            "2026-10-24T14:00:00Z" to "1:30 to 2:30 AM", // Repeated end.
        )) {
            val beforeChange = Clock.fixed(Instant.parse(instant), madrid)
            assertEquals(CalendarDraft.Declined, CalendarDraft.parse("Schedule Dentist tomorrow from $times", beforeChange))
        }
    }

    @Test
    fun declinesWholeRequestWhenAnyPartIsUnsafe() {
        val request = "Put Dentist on my calendar tomorrow from 9 to 9:30 AM"
        for (text in listOf(
            "Do not $request", "Please don't $request", "Never $request", "Open Clock and then $request",
            "$request and invite Alex", "$request then tap Save", "$request and send a message",
            "$request. Let me review it first. Then press Send.", "$request and add a reminder",
            "$request every day", "$request\n", request.replace("Dentist", "Dent\u202Eist"),
            request.replace("Dentist", "Dentist with Alex"), request.replace("Dentist", "Dentist and tap Send"),
            request.replace("Dentist", "Dentist or Pilates"), request.replace("Dentist", "not Dentist"),
            request.replace("Dentist", "a@example.org"), request.replace("Dentist", "Dentist Monday"),
            request.replace("Dentist", "A".repeat(61)), "Schedule an appointment tomorrow from 9 to 10 AM",
            "Create a calendar event and then tap Save",
        )) decline(text)
    }

    @Test
    fun leavesExistingCommandsAndLiteralDictationAlone() {
        for (text in listOf(
            "Open Calendar", "Create a new calendar event", "Please add an event.", "Create new event",
            "Turn on the 05:20 alarm", "Start a stopwatch", "Find Santiago on Maps",
            "What is on my schedule?", "Type Put Dentist on my calendar tomorrow from 9 to 9:30 AM",
        )) assertEquals(text, CalendarDraft.Unrelated, CalendarDraft.parse(text, clock))
    }

    private fun decline(text: String) = assertEquals(text, CalendarDraft.Declined, CalendarDraft.parse(text, clock))
    private fun millis(instant: String) = Instant.parse(instant).toEpochMilli()
}
