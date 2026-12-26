package com.granify.app.ui.navigation

import com.granify.app.session.MailSessionTicket
import com.granify.app.session.SessionSnapshot
import com.granify.app.session.SessionState
import com.granify.app.sharing.ScreenCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The session, not a back stack Android restored, decides which screen the reader is on. */
class SessionHomeTest {
    @Test
    fun whileRestoring_nothingMovesYet() = assertNull(sessionHome(SessionSnapshot()))

    @Test
    fun withoutAVerifiedAccount_theHomeIsNeverAnInbox() {
        assertEquals(Destinations.SIGN_IN, sessionHome(SessionSnapshot(SessionState.SignedOut)))
        assertEquals(Destinations.SIGN_IN, sessionHome(SessionSnapshot(SessionState.Unavailable)))
        assertNull(sessionHome(SessionSnapshot(SessionState.SignedIn("a@example.test"), ticket = null)))
    }

    @Test
    fun eachSessionHasItsOwnInbox() {
        fun signedIn(epoch: Int) = SessionSnapshot(
            SessionState.SignedIn("a@example.test"),
            MailSessionTicket("a@example.test", epoch) { true },
        )
        assertEquals("inbox/1", sessionHome(signedIn(1)))
        assertEquals("inbox/3", sessionHome(signedIn(3)))
        assertEquals("inbox/-1", sessionHome(SessionSnapshot(SessionState.Demo)))
    }

    @Test
    fun onlyKnownScreensAreNamedInAReport() {
        val signedIn = SessionState.SignedIn("a@example.test")
        assertEquals(ScreenCode.INBOX, screenCode(Destinations.inboxPattern, signedIn))
        assertEquals(ScreenCode.SETTINGS, screenCode(Destinations.SETTINGS, signedIn))
        assertEquals(ScreenCode.UNAVAILABLE, screenCode(Destinations.SIGN_IN, SessionState.Unavailable))
        assertEquals(ScreenCode.CHECKING, screenCode(Destinations.SIGN_IN, SessionState.Restoring))
        assertEquals(ScreenCode.SIGN_IN, screenCode(Destinations.SIGN_IN, SessionState.SignedOut))
        assertNull(screenCode(Destinations.SHARING, signedIn))
        assertNull(screenCode(null, signedIn))
    }
}
