package com.granify.app.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class DocumentViewerGateTest {
    @Test
    fun aDocumentStaysOpenUntilTheSessionEnds() {
        val gate = DocumentViewerGate()
        val openedWith = gate.key.value
        assertEquals(openedWith, gate.key.value)

        gate.closeOpenDocuments()

        assertNotEquals(openedWith, gate.key.value)
    }

    @Test
    fun aDocumentFromAnEarlierProcessNeverMatches() {
        assertNotEquals(DocumentViewerGate().key.value, DocumentViewerGate().key.value)
    }
}
