package org.munajaat.maqbool

import androidx.media3.common.PlaybackException
import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.munajaat.maqbool.data.Content

/** Verifies Arabic/Urdu/English search normalisation and audio error messages on real content. */
class SearchAndAudioErrorTest {

    private val content = Json { ignoreUnknownKeys = true }.decodeFromString(
        Content.serializer(),
        File("src/main/assets/content/munajaat.json").readText()
    )

    @Test
    fun normalizesArabicHarakatAndVariants() {
        assertEquals("ربنا", AppViewModel.normalizeArabicUrdu("رَبَّنَا"))
        assertEquals("اللهم", AppViewModel.normalizeArabicUrdu("اَللّٰهُمَّ"))
        assertEquals("الدنيا", AppViewModel.normalizeArabicUrdu("الدُّنْيَا"))
        assertEquals("يا الله", AppViewModel.normalizeArabicUrdu("یا اللہ"))
        // Arabic comma (U+060C) is punctuation, not a diacritic mark.
        assertEquals("ا، ب", AppViewModel.normalizeArabicUrdu("أَ، بِ"))
    }

    @Test
    fun unvocalizedArabicQueriesMatchRealContent() {
        assertEquals(18, AppViewModel.searchContent(content, "ربنا").size)
        assertEquals(18, AppViewModel.searchContent(content, "رَبَّنَا").size)
        assertEquals(145, AppViewModel.searchContent(content, "اللهم").size)
        assertEquals(17, AppViewModel.searchContent(content, "الدنيا").size)
    }

    @Test
    fun urduAndEnglishQueriesMatchRealContent() {
        assertTrue(AppViewModel.searchContent(content, "یا اللہ").isNotEmpty())
        assertTrue(AppViewModel.searchContent(content, "ہدایت").isNotEmpty())
        assertTrue(AppViewModel.searchContent(content, "goodness").isNotEmpty())
        assertTrue(AppViewModel.searchContent(content, "   ").isEmpty())
    }

    @Test
    fun audioErrorMessagesDistinguishNetworkFailures() {
        val networkMsg = AppViewModel.audioErrorMessage(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
        )
        assertTrue(networkMsg.contains("internet connection", ignoreCase = true))

        val timeoutMsg = AppViewModel.audioErrorMessage(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
        )
        assertTrue(timeoutMsg.contains("internet connection", ignoreCase = true))

        val otherMsg = AppViewModel.audioErrorMessage(
            PlaybackException.ERROR_CODE_DECODING_FAILED
        )
        assertTrue(otherMsg.isNotBlank())
    }
}
