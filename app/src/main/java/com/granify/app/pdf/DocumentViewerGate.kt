package com.granify.app.pdf

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * Decides whether an opened document may stay on screen. The viewer is opened with the current
 * [key] and closes as soon as the key changes: when the mail session ends, and after Android
 * recreates the viewer in a new process, where no session has been verified yet.
 */
class DocumentViewerGate {
    private val _key = MutableStateFlow(newKey())
    val key: StateFlow<String> = _key.asStateFlow()

    fun closeOpenDocuments() {
        _key.value = newKey()
    }

    private fun newKey() = UUID.randomUUID().toString()
}
