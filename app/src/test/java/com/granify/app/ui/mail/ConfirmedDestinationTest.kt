package com.granify.app.ui.mail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfirmedDestinationTest {

    @Test
    fun leaveMessageExplanation_alwaysShowsTheFullAddress() {
        for (isFirstContact in listOf(true, false)) {
            assertTrue(DESTINATION in leaveMessageExplanation(DESTINATION, isFirstContact))
        }
    }

    @Test
    fun leaveMessageExplanation_onlyAddsToItForANewSender() {
        val known = leaveMessageExplanation(DESTINATION, isFirstContact = false)
        val new = leaveMessageExplanation(DESTINATION, isFirstContact = true)

        assertFalse(FIRST_CONTACT in known)
        assertEquals("$known\n\n$FIRST_CONTACT Only open the link if you were expecting it.", new)
    }

    private companion object {
        const val DESTINATION = "https://example.com/account?id=1"
    }
}
