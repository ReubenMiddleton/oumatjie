package com.granify.app.data

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MockMailRepositoryTest {
    @Test
    fun markDone_marksTheMessageAsRead() = runTest {
        val repository = MockMailRepository()

        assertTrue(repository.loadMessage("statement", session = null).summary.isUnread)
        repository.markDone("statement", session = null)

        assertFalse(repository.loadMessage("statement", session = null).summary.isUnread)
        assertFalse(repository.loadInbox(session = null).messages.first { it.id == "statement" }.isUnread)
    }

    @Test
    fun moveToTrash_removesTheMessageFromTheInbox() = runTest {
        val repository = MockMailRepository()

        repository.moveToTrash("statement", session = null)

        assertTrue(repository.loadInbox(session = null).messages.none { it.id == "statement" })
    }

    @Test
    fun loadInbox_returnsTheSameMessagesTwiceAndDoesNotGrow() = runTest {
        val repository = MockMailRepository()

        val first = repository.loadInbox(session = null)
        val second = repository.loadInbox(session = null)

        assertEquals(first.messages.map { it.id }, second.messages.map { it.id })
        assertEquals(first.messages.size, second.messages.size)
        assertTrue(first.isComplete)
        assertTrue(second.isComplete)
    }
}
