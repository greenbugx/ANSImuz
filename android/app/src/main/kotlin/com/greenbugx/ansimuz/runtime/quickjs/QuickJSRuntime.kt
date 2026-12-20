package com.greenbugx.ansimuz.runtime.quickjs

import java.util.UUID
import java.util.concurrent.CompletableFuture

/**
 * Kotlin-facing boundary for the Chaquopy-backed QuickJS Python runtime.
 *
 * Threading and lifecycle contract:
 * - Implementations must serialize all Python and QuickJS calls on a single
 *   dedicated background thread so QuickJS context thread ownership is
 *   preserved and the Android main thread is never blocked.
 * - Background work started by [QuickJSAsyncCallback] must never call Python
 *   or QuickJS directly; it must report results via [completeAsyncCallback].
 * - All values cross the boundary as JSON text.
 * - A context supports one active top-level asynchronous evaluation at a time;
 *   cancelling that evaluation rejects pending JavaScript Promises but does not
 *   automatically cancel external Android work started by callbacks.
 *
 * Integration status:
 * - No concrete Chaquopy implementation is wired yet because
 *   the concrete implementation of the packaged Python module and its public
 *   entry points are not implemented yet.
 */
interface QuickJSRuntime {

    fun createContext(
        contextId: String,
        config: QuickJSContextConfig = QuickJSContextConfig(),
    ): CompletableFuture<Unit>

    fun evaluate(
        contextId: String,
        source: String,
    ): CompletableFuture<String>

    fun evaluateAsync(
        contextId: String,
        source: String,
        evaluationId: String = UUID.randomUUID().toString(),
    ): CompletableFuture<String>

    fun cancelEvaluation(
        contextId: String,
        evaluationId: String,
    ): CompletableFuture<Unit>

    fun executeFile(
        contextId: String,
        path: String,
    ): CompletableFuture<String>

    fun registerCallback(
        contextId: String,
        name: String,
        callback: QuickJSCallback,
    ): CompletableFuture<Unit>

    fun unregisterCallback(
        contextId: String,
        name: String,
    ): CompletableFuture<Unit>

    fun registerAsyncCallback(
        contextId: String,
        name: String,
        callback: QuickJSAsyncCallback,
    ): CompletableFuture<Unit>

    fun unregisterAsyncCallback(
        contextId: String,
        name: String,
    ): CompletableFuture<Unit>

    fun completeAsyncCallback(
        contextId: String,
        requestId: String,
        success: Boolean,
        payloadJson: String,
    ): CompletableFuture<Unit>

    fun destroyContext(contextId: String): CompletableFuture<Unit>

    fun closeAsync(): CompletableFuture<Unit>
}
