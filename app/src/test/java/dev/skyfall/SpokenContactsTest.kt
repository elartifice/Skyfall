package dev.skyfall

import dev.skyfall.core.SpokenContacts
import dev.skyfall.core.SpokenContacts.Person
import dev.skyfall.core.SpokenContacts.candidates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpokenContactsTest {
    private val saved = Person(4_000_000_021L, "Marc Sanz López")

    @Test fun resolvesSpeechVariantsButPreservesTheActualContactIdAndLabel() {
        val people = listOf(Person(1, "Marco Sanz López"), saved, Person(2, "Mark Sand Lopez"))
        for (spoken in listOf(
            "Mark San Lopez", "Marc Sanz López", "MARK SANZ LOPEZ", "  Marc   Sanz  ",
            "Marc Sanz Lo\u0301pez",
        )) {
            assertEquals(spoken, listOf(saved), candidates(spoken, people))
        }
        val other = Person(8, "Erik Franz Müller")
        assertEquals(listOf(other), candidates("Eric Fran Muller", listOf(other)))
    }

    @Test fun keepsAllNamesakesIncludingExactAndPhoneticSpellingsInEitherOrder() {
        val people = listOf(Person(1, "Mark"), saved, Person(3, "Marc"), Person(4, "Mark Lee"))
        for (spoken in listOf("Marc", "Mark")) {
            assertEquals(people, candidates(spoken, people))
            assertEquals(people.reversed(), candidates(spoken, people.reversed()))
        }
        assertEquals(listOf(people.last()), candidates("Marc Lee", people))
        val ties = listOf(saved, saved.copy(id = 5), Person(6, "Mark San Lopez"), Person(7, "Marc Sanz Lopez"))
        assertEquals(ties, candidates("Mark San Lopez", ties))
    }

    @Test fun eitherSurnameIsANavigationHintAndAllCompetingPeopleRemainVisible() {
        for (spoken in listOf("Marc", "Marc Sanz", "Marc López", "Mark San", "Mark San Lopez")) {
            assertEquals(spoken, listOf(saved), SpokenContacts.openingCandidates(spoken, listOf(saved)))
        }
        val both = listOf(saved, Person(7, "Mark Lopez"), Person(9, "Marc Torres López"))
        assertEquals(both, SpokenContacts.openingCandidates("Marc Lopez", both))
        assertEquals(listOf(both[1]), candidates("Marc Lopez", both))
        for (bad in listOf("López", "Mark Sand", "Mark Lopes", "San Lopez", "Marc\nSanz", "Marc then send")) {
            assertTrue(bad, SpokenContacts.openingCandidates(bad, listOf(saved)).isEmpty())
        }
        assertTrue(SpokenContacts.openingCandidates("Mark Lopez", listOf(saved, saved.copy(name = "Ana"))).isEmpty())
    }

    @Test fun interiorPossessiveSpeechRequiresBothAnchorsAndCanOnlyOpen() {
        for (spoken in listOf("Mark Sam’s Lopez", "Mark Sam's Lopez", "Marc Sams López", "Mark Sans Lopez")) {
            assertEquals(spoken, listOf(saved), SpokenContacts.openingCandidates(spoken, listOf(saved)))
            assertTrue(spoken, SpokenContacts.openingMatch(spoken, saved.name))
            assertTrue(spoken, candidates(spoken, listOf(saved)).isEmpty())
        }
        val other = Person(21, "Erik Franz Müller")
        assertTrue(SpokenContacts.openingMatch("Eric Fran's Muller", other.name))
        for (spoken in listOf("Mark Sam S Lopez", "Mark Sam's", "Mark Sam's Lopes", "Mike Sam's Lopez",
            "Mark Sand Lopez", "Marks and Lopez", "Marc Sam’s Lopez Jr", "Mark Sam’s then Lopez")) {
            assertTrue(spoken, SpokenContacts.openingCandidates(spoken, listOf(saved)).isEmpty())
            assertTrue(spoken, !SpokenContacts.openingMatch(spoken, saved.name))
        }
    }

    @Test fun literalAndCorrectedSurnamesBothCountTowardAmbiguity() {
        val people = listOf(saved, Person(1, "Mark Sam's Lopez"), Person(2, "Mark Sams Lopez"))
        for (spoken in listOf("Mark Sam's Lopez", "Mark Sams Lopez")) {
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
            "M", "Mar", "Mars", "Marks", "Mack", "Marco", "Mara", "Sanz", "Lopez",
            "Mark Lopez", "Mark San", "Mark Sanz Lop", "Mark San Lopes", "Marc Sanz López Jr",
        )) {
            assertTrue(spoken, candidates(spoken, listOf(saved)).isEmpty())
        }
        assertTrue(candidates("San", listOf(Person(1, "Sanz"))).isEmpty())
        assertTrue(candidates("Mark San Lopez", listOf(Person(1, "Marc Sanz López Díaz"))).isEmpty())
    }

    @Test fun repeatedOrInvalidIdsDoNotResolveEvenWhenOneLabelMatchesExactly() {
        for (other in listOf(saved, saved.copy(name = "Riley"), saved.copy(name = "Unknown"))) {
            assertTrue(candidates("Marc", listOf(saved, other)).isEmpty())
        }
        for (bad in listOf(0L, -1L)) {
            assertTrue(candidates("Marc", listOf(saved.copy(id = bad))).isEmpty())
        }
    }

    @Test fun excludesGroupsAndInstructionsEvenWhenAskingOnlyForTheFirstName() {
        for (label in listOf(
            "Marc & Robin", "Marc + Lee", "Marc and Ava", "Marc o Juan", "Marc Team", "Marc family",
            "Marc Grupo", "Marc chat", "Marc · preview", "Marc, 12:00", "Marc then send", "Marc\nLee",
            "Marc\u202eLee", "Marc 2", "Marc...", "Marc 😀", "Marc " + "x".repeat(55),
        )) {
            assertTrue(label, candidates("Marc", listOf(Person(1, label))).isEmpty())
        }
        for (label in listOf(
            "", "  ", "?", "42", "+1 222 333 4444", "A", "A B", "Me", "Her", "Everyone", "First",
            "Segundo", "2nd", "Send", "Open WhatsApp", "tap(3)", "Group", "Unknown", "Search",
        )) {
            assertTrue(label, candidates(label, listOf(Person(1, label))).isEmpty())
        }
    }
}
