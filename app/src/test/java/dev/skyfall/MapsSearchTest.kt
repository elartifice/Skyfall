package dev.skyfall

import dev.skyfall.core.MapsSearch
import org.junit.Assert.*
import org.junit.Test

class MapsSearchTest {
    @Test fun preservesTheLiteralPlaceAndRequiresAnExplicitMapsDestination() {
        for ((words, place) in listOf(
            "Find the Eiffel Tower in Paris on Maps" to "the Eiffel Tower in Paris",
            "Search for Café Central, Vienna in Google Maps." to "Café Central, Vienna",
            "Find the Eiffel Tower on Google Map" to "the Eiffel Tower",
            "Please look up St. Paul in Maps" to "St. Paul",
            "FIND Musée du Louvre on Maps" to "Musée du Louvre",
        )) {
            assertTrue(words, MapsSearch.isRequest(words))
            assertEquals(words, place, MapsSearch.query(words))
        }
    }

    @Test fun rejectsUnsafeOrAmbiguousRequestsWithoutFallingThrough() {
        for (words in listOf(
            "Find on Maps", "Find Maps in Maps", "Find Paris on Apple Maps",
            "Find Paris on Maps then call Sam", "Search for Paris and send it on Maps",
            "Look up Rome, type hello on Maps", "Find London or Paris in Maps",
            "Find directions to Paris on Maps", "Find Lyon to Paris on Maps", "Navigate home on Maps",
            "Find my location on Maps", "Find 48.8584, 2.2945 on Maps",
            "Find https://example.com on Maps", "Find geo:0,0?q=Paris on Maps",
            "Find example.com on Maps", "Look up Paris&mode=d on Maps",
            "Find \"Paris\" on Maps", "Find ‘Paris’ on Maps", "Find Paris\non Maps",
            "Find Paris on Maps\n", "Find Pa\u0000ris on Maps", "Find Pa\u202Eris on Maps",
        )) {
            assertTrue(words, MapsSearch.isRequest(words))
            assertNull(words, MapsSearch.query(words))
        }
    }

    @Test fun ignoresDictationAndUnrelatedRequests() {
        for (words in listOf(
            "Type look up Melbourne on Maps", "Send Find Paris on Google Maps",
            "Open Mark's chat and type find London on Maps", "Open Google Maps",
            "Find the Eiffel Tower in Paris", "Search for mapsheets", "What is on Maps?",
        )) {
            assertFalse(words, MapsSearch.isRequest(words))
            assertNull(words, MapsSearch.query(words))
        }
    }
}
