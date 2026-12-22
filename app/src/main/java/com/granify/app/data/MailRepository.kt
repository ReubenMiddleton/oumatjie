package com.granify.app.data

import com.granify.app.session.MailSessionTicket

/**
 * One inbox page from [MailRepository.loadInbox].
 *
 * [isComplete] is false when the source listed messages it could not turn into summaries.
 * An empty [messages] list with [isComplete] true is a genuinely empty inbox. Callers that
 * already have a usable inbox must not replace it with an incomplete page. [hasMore] is true when
 * the inbox continues past this page.
 */
data class InboxLoad(val messages: List<MailSummary>, val isComplete: Boolean, val hasMore: Boolean = false)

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
