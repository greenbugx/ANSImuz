package com.greenbugx.ansimuz.runtime.quickjs

/**
 * Synchronous host callback exposed to JavaScript through the runtime bridge.
 *
 * Arguments and return values are JSON text. Implementations run off the
 * Android main thread on the runtime owner thread and must validate arguments.
 */
fun interface QuickJSCallback {
    @Throws(Exception::class)
    fun invoke(argumentsJson: String): String
}

/**
 * Asynchronous host callback exposed to JavaScript through the runtime bridge.
 *
 * Implementations must start the work without blocking the runtime thread and
 * later report completion via [QuickJSRuntime.completeAsyncCallback] using
 * the provided [requestId].
 */
fun interface QuickJSAsyncCallback {
    fun invoke(requestId: String, argumentsJson: String)
}
