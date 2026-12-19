package dev.skyfall

import dev.skyfall.core.SpokenContacts
import dev.skyfall.core.SpokenContacts.Person
import dev.skyfall.core.SpokenContacts.candidates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpokenContactsTest {
    private val saved = Person(4_000_000_021L, "Eric Lenz Pérez")

    @Test fun resolvesSpeechVariantsButPreservesTheActualContactIdAndLabel() {
        val people = listOf(Person(1, "Erico Lenz Pérez"), saved, Person(2, "Erik Lend Perez"))
        for (spoken in listOf(
            "Erik Len Perez", "Eric Lenz Pérez", "ERIK LENZ PEREZ", "  Eric   Lenz  ",
            "Eric Lenz Pe\u0301rez",
        )) {
            assertEquals(spoken, listOf(saved), candidates(spoken, people))
        }
        val other = Person(8, "Erik Franz Müller")
        assertEquals(listOf(other), candidates("Eric Fran Muller", listOf(other)))
    }

    @Test fun keepsAllNamesakesIncludingExactAndPhoneticSpellingsInEitherOrder() {
        val people = listOf(Person(1, "Erik"), saved, Person(3, "Eric"), Person(4, "Erik Lee"))
        for (spoken in listOf("Eric", "Erik")) {
            assertEquals(people, candidates(spoken, people))
            assertEquals(people.reversed(), candidates(spoken, people.reversed()))
        }
        assertEquals(listOf(people.last()), candidates("Eric Lee", people))
        val ties = listOf(saved, saved.copy(id = 5), Person(6, "Erik Len Perez"), Person(7, "Eric Lenz Perez"))
        assertEquals(ties, candidates("Erik Len Perez", ties))
    }

    @Test fun eitherSurnameIsANavigationHintAndAllCompetingPeopleRemainVisible() {
        for (spoken in listOf("Eric", "Eric Lenz", "Eric Pérez", "Erik Len", "Erik Len Perez")) {
            assertEquals(spoken, listOf(saved), SpokenContacts.openingCandidates(spoken, listOf(saved)))
        }
        val both = listOf(saved, Person(7, "Erik Perez"), Person(9, "Eric Torres Pérez"))
        assertEquals(both, SpokenContacts.openingCandidates("Eric Perez", both))
        assertEquals(listOf(both[1]), candidates("Eric Perez", both))
        for (bad in listOf("Pérez", "Erik Lend", "Erik Peres", "Len Perez", "Eric\nLenz", "Eric then send")) {
            assertTrue(bad, SpokenContacts.openingCandidates(bad, listOf(saved)).isEmpty())
        }
        assertTrue(SpokenContacts.openingCandidates("Erik Perez", listOf(saved, saved.copy(name = "Ana"))).isEmpty())
    }

    @Test fun interiorPossessiveSpeechRequiresBothAnchorsAndCanOnlyOpen() {
        for (spoken in listOf("Erik Lem’s Perez", "Erik Lem's Perez", "Eric Lems Pérez", "Erik Lens Perez")) {
            assertEquals(spoken, listOf(saved), SpokenContacts.openingCandidates(spoken, listOf(saved)))
            assertTrue(spoken, SpokenContacts.openingMatch(spoken, saved.name))
            assertTrue(spoken, candidates(spoken, listOf(saved)).isEmpty())
        }
        val other = Person(21, "Erik Franz Müller")
        assertTrue(SpokenContacts.openingMatch("Eric Fran's Muller", other.name))
        for (spoken in listOf("Erik Lem S Perez", "Erik Lem's", "Erik Lem's Peres", "Mike Lem's Perez",
            "Erik Lend Perez", "Eriks and Perez", "Eric Lem’s Perez Jr", "Erik Lem’s then Perez")) {
            assertTrue(spoken, SpokenContacts.openingCandidates(spoken, listOf(saved)).isEmpty())
            assertTrue(spoken, !SpokenContacts.openingMatch(spoken, saved.name))
        }
    }

    @Test fun literalAndCorrectedSurnamesBothCountTowardAmbiguity() {
        val people = listOf(saved, Person(1, "Erik Lem's Perez"), Person(2, "Erik Lems Perez"))
        for (spoken in listOf("Erik Lem's Perez", "Erik Lems Perez")) {
            assertEquals(people, SpokenContacts.openingCandidates(spoken, people))
            assertEquals(people.reversed(), SpokenContacts.openingCandidates(spoken, people.reversed()))
        }
    }

    @Test fun shortNamesUseWholeTokensAndLongNamesCanHaveCompoundParts() {
        val jo = Person(10, "Jo")
        val people = listOf(jo, Person(11, "Joan"), Person(12, "Al Jo"))
        assertEquals(listOf(jo), candidates("Jo", people))
        val long = Person(13, "Ana-María O’Neil de la Cruz")
        assertEquals(listOf(long), candidates("Ana Maria O'Neil de la Cruz", listOf(long)))
        assertEquals(listOf(long), candidates("Ana María", listOf(long)))
        val original = Person(14, "李小明")
        assertEquals(listOf(original), candidates(original.name, listOf(original)))
    }

    @Test fun refusesSubstringsDroppedWordsArbitraryTyposAndUnanchoredPhoneticGuesses() {
        for (spoken in listOf(
            "E", "Eri", "Eris", "Eriks", "Eick", "Erico", "Eria", "Lenz", "Perez",
            "Erik Perez", "Erik Len", "Erik Lenz Per", "Erik Len Peres", "Eric Lenz Pérez Jr",
        )) {
            assertTrue(spoken, candidates(spoken, listOf(saved)).isEmpty())
        }
        assertTrue(candidates("Len", listOf(Person(1, "Lenz"))).isEmpty())
        assertTrue(candidates("Erik Len Perez", listOf(Person(1, "Eric Lenz Pérez Díaz"))).isEmpty())
    }

    @Test fun repeatedOrInvalidIdsDoNotResolveEvenWhenOneLabelMatchesExactly() {
        for (other in listOf(saved, saved.copy(name = "Riley"), saved.copy(name = "Unknown"))) {
            assertTrue(candidates("Eric", listOf(saved, other)).isEmpty())
        }
        for (bad in listOf(0L, -1L)) {
            assertTrue(candidates("Eric", listOf(saved.copy(id = bad))).isEmpty())
        }
    }

    @Test fun excludesGroupsAndInstructionsEvenWhenAskingOnlyForTheFirstName() {
        for (label in listOf(
            "Eric & Robin", "Eric + Lee", "Eric and Ava", "Eric o Juan", "Eric Team", "Eric family",
            "Eric Grupo", "Eric chat", "Eric · preview", "Eric, 12:00", "Eric then send", "Eric\nLee",
            "Eric\u202eLee", "Eric 2", "Eric...", "Eric 😀", "Eric " + "x".repeat(55),
        )) {
            assertTrue(label, candidates("Eric", listOf(Person(1, label))).isEmpty())
        }
        for (label in listOf(
            "", "  ", "?", "42", "+1 222 333 4444", "A", "A B", "Me", "Her", "Everyone", "First",
            "Segundo", "2nd", "Send", "Open WhatsApp", "tap(3)", "Group", "Unknown", "Search",
        )) {
            assertTrue(label, candidates(label, listOf(Person(1, label))).isEmpty())
        }
    }
}
