package com.noshy.seshat.ui

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** A PDF handed to the app from outside (open with / share). Consumed once by the chat. */
object Incoming {
    private val _uri = MutableStateFlow<Uri?>(null)
    val uri: StateFlow<Uri?> = _uri

    fun post(u: Uri?) { _uri.value = u }
    fun take(): Uri? {
        val u = _uri.value
        _uri.value = null
        return u
    }
}
