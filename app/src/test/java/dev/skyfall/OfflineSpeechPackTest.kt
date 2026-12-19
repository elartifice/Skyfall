package dev.skyfall

import dev.skyfall.voice.OfflineSpeechPack
import dev.skyfall.voice.OfflineSpeechPack.Status
import org.junit.Assert.assertEquals
import org.junit.Test

class OfflineSpeechPackTest {
    @Test fun onlyOfferDownloadForTheRequestedMissingVariant() {
        val available = listOf("en-US", "es-ES")
        val installed = listOf("en_GB", "es_es")
        val pending = listOf("EN_us")
        assertEquals(Status.AVAILABLE, OfflineSpeechPack.status("en-US", installed, emptyList(), available))
        assertEquals(Status.PENDING, OfflineSpeechPack.status("en-US", installed, pending, available))
        assertEquals(Status.READY, OfflineSpeechPack.status("es-ES", installed, pending, available))
        assertEquals(Status.UNAVAILABLE, OfflineSpeechPack.status("es-MX", installed, pending, available))
        assertEquals(Status.UNAVAILABLE, OfflineSpeechPack.status("en-US", listOf("en"), emptyList(), emptyList()))
    }
}
