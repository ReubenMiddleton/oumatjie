package com.granify.app.data.senders

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test

class KnownSendersKeyTest {
    @Test
    fun everyAccountAndTheDemo_haveTheirOwnList() {
        val first = knownSendersKey("first@example.test")
        assertNotEquals(first, knownSendersKey("second@example.test"))
        assertNotEquals(first, knownSendersKey(null))
        assertEquals(first, knownSendersKey("First@Example.test"))
    }

    @Test
    fun theKey_doesNotContainTheAddress() {
        assertFalse(knownSendersKey("first@example.test").contains("first"))
    }
}
