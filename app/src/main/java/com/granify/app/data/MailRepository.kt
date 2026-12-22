package com.granify.app.data

import com.granify.app.session.MailSessionTicket

/** One inbox page from [MailRepository.loadInbox]. */
data class InboxLoad(
    val messages: List<MailSummary>,
    /** Every message the source listed, in order. One that is not in [messages] could not be read. */
    val listedIds: List<String> = messages.map { it.id },
    /** True when the inbox continues past this page. */
    val hasMore: Boolean = false,
) {
    /** False when a listed message could not be read. Only a complete, empty page is an empty inbox. */
    val isComplete: Boolean get() = messages.size == listedIds.size

    /** True when messages were listed but none could be read, so this page says nothing useful. */
    val isUnreadable: Boolean get() = messages.isEmpty() && !isComplete

    /**
     * This page, with any message that could not be read this time filled in from [shown], the inbox
     * already on screen. New mail comes in, and one bad read never takes a message away.
     */
    fun messagesKeeping(shown: List<MailSummary>): List<MailSummary> {
        val known = (shown + messages).associateBy { it.id }
        return listedIds.mapNotNull { known[it] }
    }
}

/**
 * Every operation carries the [MailSessionTicket] it belongs to, so the real Gmail
 * implementation can authorize for that exact verified account and refuse to dispatch at
 * all once the session has been invalidated (Codex HIGH 3). Demo implementations ignore it.
 */
interface MailRepository {
    suspend fun loadInbox(session: MailSessionTicket?): InboxLoad
    suspend fun loadMessage(id: String, session: MailSessionTicket?): MailMessage
    suspend fun markDone(id: String, session: MailSessionTicket?)
    suspend fun moveToTrash(id: String, session: MailSessionTicket?)
}
