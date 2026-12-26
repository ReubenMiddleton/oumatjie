package com.granify.app.sharing

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DeliveryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val server = OneAnswerServer()
    private lateinit var desk: ReportDesk

    @Before
    fun setUp() {
        desk = ReportDesk(folder.root)
    }

    @After
    fun tearDown() = server.close()

    private fun deliver() = Delivery(desk.files, desk.book, ReportSender(server.url)) { desk.today }.run()

    private fun crashAtTheStart() =
        desk.files.appendCrash(CrashNote(desk.today.toString(), isStart = true, "java.lang.IllegalStateException"))

    @Test
    fun crashesWrittenDownBeforeAnythingElseWorked_getOut() {
        repeat(2) { crashAtTheStart() }

        assertTrue(deliver())

        assertEquals("a crash and a failure to start", 2, server.requests)
        assertEquals(emptyList<Any>(), desk.outbox())
    }

    @Test
    fun whenTheReceiverIsDown_everythingIsKeptForLater() {
        crashAtTheStart()
        server.status = 500
        assertFalse(deliver())
        assertEquals(listOf("crash 1"), desk.problems())

        server.status = 204
        assertTrue(deliver())
        assertEquals(emptyList<Any>(), desk.outbox())
    }

    @Test
    fun aRefusedReport_isNotSentForever() {
        crashAtTheStart()
        server.status = 400

        assertTrue(deliver())
        assertEquals(emptyList<Any>(), desk.outbox())
    }

    @Test
    fun aCancelledKey_stopsSharing() {
        crashAtTheStart()
        server.status = 401

        assertTrue("the receiver knows already", deliver())
        assertFalse(desk.files.isEnabled)
        assertEquals(BookState(), desk.files.records.readState())
    }

    @Test
    fun theReceiverIsToldThatSharingStopped() {
        desk.files.stop(thenDelete = false)
        server.status = 500
        assertFalse(deliver())
        server.status = 204
        assertTrue(deliver())

        assertTrue(server.lastRequest.startsWith("POST /stopped"))
        assertTrue(deliver())
        assertEquals("only once", 2, server.requests)
    }

    @Test
    fun aDeletionWaits_untilItIsConfirmed() {
        desk.files.stop(thenDelete = true)
        server.status = 500
        assertFalse(deliver())
        server.status = 204
        assertTrue(deliver())

        assertTrue(server.lastRequest.startsWith("DELETE /phone"))
        assertEquals("", desk.everythingStored())
    }

    @Test
    fun withoutConsent_nothingIsEverSent() {
        desk = ReportDesk(folder.newFolder(), isAgreed = false)
        desk.files.appendCrash(CrashNote("2027-01-10", isStart = true))

        assertTrue(deliver())
        assertEquals(0, server.requests)
    }
}
