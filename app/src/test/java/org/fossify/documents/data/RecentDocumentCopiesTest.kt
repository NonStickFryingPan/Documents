package org.fossify.documents.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecentDocumentCopiesTest {
    @Test
    fun recentCopyKeyIsDeterministicAndFixedLength() {
        val uri = "content://com.whatsapp.provider.media/item/12345"
        val first = recentCopyKey(uri)
        val second = recentCopyKey(uri)

        assertEquals(first, second)
        assertEquals(32, first.length)
        assertTrue(first.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun recentCopyKeyDiffersForDifferentUris() {
        val first = recentCopyKey("content://com.whatsapp.provider.media/item/1")
        val second = recentCopyKey("content://com.whatsapp.provider.media/item/2")

        assertNotEquals(first, second)
    }

    @Test
    fun sanitizeCopyFileNameKeepsValidNameAndExtension() {
        val name = sanitizeCopyFileName(
            displayName = "Invoice 2026.pdf",
            mimeType = "application/pdf",
            extensionResolver = { "pdf" },
        )

        assertEquals("Invoice 2026.pdf", name)
    }

    @Test
    fun sanitizeCopyFileNameAddsExtensionFromMimeTypeWhenMissing() {
        val name = sanitizeCopyFileName(
            displayName = "WhatsApp Document",
            mimeType = "application/pdf; charset=binary",
            extensionResolver = { mime -> if (mime == "application/pdf") "pdf" else null },
        )

        assertEquals("WhatsApp Document.pdf", name)
    }

    @Test
    fun sanitizeCopyFileNameStripsPathTraversalAndUnsafeChars() {
        val name = sanitizeCopyFileName(
            displayName = "../../bad:name*?.pdf",
            mimeType = "application/pdf",
            extensionResolver = { "pdf" },
        )

        assertEquals("bad_name__.pdf", name)
    }

    @Test
    fun sanitizeCopyFileNameFallsBackWhenBlankOrDots() {
        val name = sanitizeCopyFileName(
            displayName = "...",
            mimeType = "text/plain",
            extensionResolver = { mime -> if (mime == "text/plain") "txt" else null },
        )

        assertEquals("document.txt", name)
    }

    @Test
    fun sanitizeCopyFileNameTruncatesLongStemAndPreservesExtension() {
        val longName = "a".repeat(250) + ".pdf"
        val name = sanitizeCopyFileName(
            displayName = longName,
            mimeType = "application/pdf",
            extensionResolver = { "pdf" },
        )

        assertTrue(name.endsWith(".pdf"))
        assertTrue(name.toByteArray(Charsets.UTF_8).size <= 180)
    }
}
