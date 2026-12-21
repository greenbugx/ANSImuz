package com.greenbugx.ansimuz.runtime.quickjs

/**
 * Exception representing a structured failure reported by the Python QuickJS
 * bridge or a malformed bridge response.
 *
 * [message] returns the formatted string `"[<errorCode>] <bridgeMessage>"`,
 * while [bridgeMessage] retains the original unformatted message text.
 */
class QuickJSException(
    val errorCode: String,
    message: String,
    val contextId: String? = null,
    cause: Throwable? = null,
) : RuntimeException("[$errorCode] $message", cause) {
    val bridgeMessage: String = message
}
