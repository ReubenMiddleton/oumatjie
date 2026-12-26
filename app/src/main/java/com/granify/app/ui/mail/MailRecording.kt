package com.granify.app.ui.mail

import com.granify.app.data.InboxLoad
import com.granify.app.sharing.Outcome
import com.granify.app.sharing.Recorder
import com.granify.app.sharing.TaskCode
import com.granify.app.sharing.troubleOf

/* Turns what happened to mail into the recorder's codes. Nothing else about the mail is passed on. */

internal fun Recorder.inboxLoaded(load: InboxLoad) = ended(
    TaskCode.LOAD_INBOX,
    when {
        load.isUnreadable -> Outcome.FAILED
        load.isComplete -> Outcome.OK
        else -> Outcome.INCOMPLETE
    },
)

internal fun Recorder.failed(task: TaskCode, failure: Throwable) = if (failure.requestsReconnect()) {
    ended(task, Outcome.NEEDS_GOOGLE)
} else {
    ended(task, Outcome.FAILED, troubleOf(failure))
}

/** The viewer records how opening went, so only a download the reader left counts here. */
internal fun Recorder.downloadLeft(state: MailUiState) {
    if (state.downloadingAttachmentId != null) ended(TaskCode.OPEN_DOCUMENT, Outcome.ABANDONED)
}
