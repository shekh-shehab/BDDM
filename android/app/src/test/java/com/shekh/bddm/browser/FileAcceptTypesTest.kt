package com.shekh.bddm.browser

import org.junit.Assert.*
import org.junit.Test

/** Item 169: accept attribute -> picker MIME types. */
class FileAcceptTypesTest {

    @Test
    fun noAcceptMeansAnything() {
        assertEquals(listOf("*/*"), FileAcceptTypes.mimeTypes(null))
        assertEquals(listOf("*/*"), FileAcceptTypes.mimeTypes(arrayOf()))
        assertEquals(listOf("*/*"), FileAcceptTypes.mimeTypes(arrayOf("")))
    }

    @Test
    fun keepsMimeAndWildcards() {
        assertEquals(listOf("image/*"), FileAcceptTypes.mimeTypes(arrayOf("image/*")))
        assertEquals(listOf("image/png", "image/jpeg"), FileAcceptTypes.mimeTypes(arrayOf("image/png", "image/jpeg")))
    }

    @Test
    fun mapsExtensions() {
        assertEquals(listOf("image/jpeg", "image/png"), FileAcceptTypes.mimeTypes(arrayOf(".jpg", ".png")))
        assertEquals(listOf("application/pdf"), FileAcceptTypes.mimeTypes(arrayOf(".PDF")))
    }

    @Test
    fun splitsCommaSeparatedEntries() {
        assertEquals(
            listOf("image/jpeg", "image/png", "application/pdf"),
            FileAcceptTypes.mimeTypes(arrayOf("image/jpeg, image/png,.pdf")),
        )
    }

    @Test
    fun wildcardCoversSpecificTypesAndAnythingWins() {
        assertEquals(listOf("image/*"), FileAcceptTypes.mimeTypes(arrayOf("image/*", ".png")))
        assertEquals(listOf("*/*"), FileAcceptTypes.mimeTypes(arrayOf("image/*", "*/*")))
    }

    @Test
    fun unknownExtensionsFallBackToAnything() {
        assertEquals(listOf("*/*"), FileAcceptTypes.mimeTypes(arrayOf(".unknownext")))
    }
}
