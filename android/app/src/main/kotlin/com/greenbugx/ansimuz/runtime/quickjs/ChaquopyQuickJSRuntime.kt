package com.greenbugx.ansimuz.runtime.quickjs

import com.chaquo.python.PyException
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * Process-wide singleton Chaquopy-backed implementation of [QuickJSRuntime].
 *
 * Ownership and lifecycle:
 * - Obtain the single process-wide instance via [getInstance] (exposed by
 *   `AnsimuzApplication.quickJsRuntime`). Direct construction is forbidden.
 * - The runtime belongs to the Android application process, not to any
 *   Activity, screen, ViewModel, or navigation destination. Those components
 *   must never call [closeAsync].
 * - Do not call [closeAsync] from `Application.onTerminate()`; the OS reclaims
 *   process resources on termination. [closeAsync] exists for explicit
 *   controlled shutdown and testing.
 * - Once [closeAsync] begins, [getInstance] continues returning the same
 *   closed instance; it never creates a replacement runtime, and subsequent
 *   operations fail immediately with [IllegalStateException] without calling
 *   Python.
 * - Closing an unused runtime shuts down its executor without loading Python
 *   or the bridge module.
 * - Callers must initialize Chaquopy beforehand (via `AnsimuzApplication`);
 *   this class verifies [Python.isStarted] on its executor thread and never
 *   calls `Python.start`.
 *
 * Threading and `CompletableFuture` continuations:
 * - All Python and QuickJS calls, Promise observations, callback handle
 *   operations, and `execute_pending_job()` draining run strictly on the single
 *   dedicated daemon executor thread (`ansimuz-quickjs`) owned by this
 *   singleton.
 * - Futures are completed directly on the `ansimuz-quickjs` thread. Therefore,
 *   non-async continuations (`thenApply`, `thenAccept`, `whenComplete`, etc.)
 *   may run on `ansimuz-quickjs` and must not perform expensive or blocking
 *   work. Use async variants (`thenApplyAsync`, `thenAcceptAsync`, etc.) with
 *   an appropriate executor (such as the main executor for UI updates) when
 *   follow-up work should not execute on the QuickJS thread.
 * - Never call `.get()` or `.join()` on an unresolved runtime future from the
 *   `ansimuz-quickjs` thread or from inside a host callback.
 *
 * Supported methods in this milestone:
 * - [createContext] (forwards `memoryLimitBytes` and `maxStackBytes`; rejects
 *   non-null `cpuTimeLimitSeconds`)
 * - [evaluate] (preserves exact `resultJson` text; top-level `undefined` and
 *   `null` both return JSON `"null"`; `BigInt` precision depends on consumers)
 * - [registerCallback] / [unregisterCallback] (synchronous JSON-boundary
 *   callbacks running on `ansimuz-quickjs`; must perform short, non-blocking
 *   work)
 * - [registerAsyncCallback] / [unregisterAsyncCallback] (asynchronous
 *   JSON-boundary callbacks returning a JavaScript Promise immediately;
 *   implementations must return without blocking `ansimuz-quickjs` and report
 *   completion via [completeAsyncCallback]. Unregistering releases the
 *   callback reference immediately; already-pending requests remain tracked by
 *   ID so in-flight host work can still complete or be cancelled/destroyed.)
 * - [completeAsyncCallback] (callable from arbitrary threads; routes Promise
 *   settlement and bounded `execute_pending_job()` draining to
 *   `ansimuz-quickjs`; rejects malformed/non-finite JSON, wrong-context,
 *   unknown, duplicate, or cancelled request IDs; preserves JSON text without
 *   parsing numbers in Kotlin)
 * - [evaluateAsync] (evaluates in global scope without wrapping source;
 *   observes returned Promises/thenables; settles synchronous non-Promise
 *   results immediately; allows one active top-level async evaluation per
 *   context; drains pending microtasks up to the bridge's safety limit of
 *   10,000 jobs per drain)
 * - [cancelEvaluation] (serialized on `ansimuz-quickjs`; detaches the
 *   evaluation observer, rejects pending JavaScript Promises belonging to that
 *   evaluation, completes the evaluation future with [CancellationException],
 *   and causes late completions for those requests to fail with
 *   `REQUEST_CANCELLED`. Cannot cancel already-started external Android work
 *   or interrupt synchronous JavaScript currently executing.)
 * - [destroyContext] (idempotent; releases all callbacks, pending requests,
 *   Promise handles, and fails any pending async evaluations for that context)
 * - [listContexts] (snapshot list serialized on the runtime thread)
 * - [closeAsync] (destroys all contexts, releases all remaining callbacks and
 *   Promise handles, and fails all remaining pending async evaluations with
 *   [IllegalStateException])
 *
 * Unsupported future methods ([executeFile]) and `cpuTimeLimitSeconds` fail
 * explicitly with [UnsupportedOperationException] (or [IllegalStateException]
 * once closed).
 */
class ChaquopyQuickJSRuntime private constructor() : QuickJSRuntime {

    private val stateLock = Any()
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, EXECUTOR_THREAD_NAME).apply {
            isDaemon = true
        }
    }

    // Guarded by stateLock.
    private var closed: Boolean = false
    private var closeFuture: CompletableFuture<Unit>? = null
    private val pendingEvaluations = LinkedHashMap<EvalKey, CompletableFuture<String>>()

    // Accessed exclusively on the executor thread.
    private var bridgeModule: PyObject? = null
    private var lastCallbackFailure: CallbackFailure? = null

    private data class EvalKey(
        val contextId: String,
        val evaluationId: String,
    )

    private data class CallbackFailure(
        val message: String,
        val throwable: Throwable,
    )

    override fun createContext(
        contextId: String,
        config: QuickJSContextConfig,
    ): CompletableFuture<Unit> {
        synchronized(stateLock) {
            if (closed) {
                return failedFuture(closedException())
            }
            if (config.cpuTimeLimitSeconds != null) {
                return failedFuture(
                    UnsupportedOperationException(
                        "cpuTimeLimitSeconds is not supported by the QuickJS runtime.",
                    ),
                )
            }
        }

        return submit {
            val bridge = ensureBridge()
            val raw = bridge.callAttr(
                "create_context",
                contextId,
                config.memoryLimitBytes,
                config.maxStackBytes,
            )
            val envelope = requireOkEnvelope(raw, "create_context")
            val returnedId = requireString(envelope, "contextId", "create_context")
            if (returnedId != contextId) {
                throw QuickJSException(
                    errorCode = ERROR_RUNTIME_ERROR,
                    message = "Bridge returned mismatched contextId for create_context: expected '$contextId', got '$returnedId'.",
                    contextId = contextId,
                )
            }
        }
    }

    override fun evaluate(
        contextId: String,
        source: String,
    ): CompletableFuture<String> {
        return submit {
            val bridge = ensureBridge()
            lastCallbackFailure = null
            try {
                val raw = bridge.callAttr("evaluate", contextId, source)
                val envelope = requireOkEnvelope(raw, "evaluate", lastCallbackFailure)
                val returnedId = requireString(envelope, "contextId", "evaluate")
                if (returnedId != contextId) {
                    throw QuickJSException(
                        errorCode = ERROR_RUNTIME_ERROR,
                        message = "Bridge returned mismatched contextId for evaluate: expected '$contextId', got '$returnedId'.",
                        contextId = contextId,
                    )
                }
                requireString(envelope, "resultJson", "evaluate")
            } finally {
                lastCallbackFailure = null
            }
        }
    }

    override fun evaluateAsync(
        contextId: String,
        source: String,
        evaluationId: String,
    ): CompletableFuture<String> {
        val evalKey = EvalKey(contextId, evaluationId)
        val evalFuture = CompletableFuture<String>()
        synchronized(stateLock) {
            if (closed) {
                evalFuture.completeExceptionally(closedException())
                return evalFuture
            }
            if (pendingEvaluations.containsKey(evalKey)) {
                evalFuture.completeExceptionally(
                    QuickJSException(
                        errorCode = ERROR_EVALUATION_ALREADY_EXISTS,
                        message = "Evaluation already active in context '$contextId': $evaluationId",
                        contextId = contextId,
                    ),
                )
                return evalFuture
            }
            pendingEvaluations[evalKey] = evalFuture
            try {
                executor.execute {
                    lastCallbackFailure = null
                    var settlementToApply: Pair<CompletableFuture<String>, Result<String>>? = null
                    try {
                        val bridge = ensureBridge()
                        val raw = bridge.callAttr("start_async_eval", contextId, source, evaluationId)
                        val envelope = requireOkEnvelope(raw, "start_async_eval", lastCallbackFailure)
                        val returnedId = requireString(envelope, "contextId", "start_async_eval")
                        if (returnedId != contextId) {
                            throw QuickJSException(
                                errorCode = ERROR_RUNTIME_ERROR,
                                message = "Bridge returned mismatched contextId for start_async_eval: expected '$contextId', got '$returnedId'.",
                                contextId = contextId,
                            )
                        }
                        val returnedEvalId = requireString(envelope, "evaluationId", "start_async_eval")
                        if (returnedEvalId != evaluationId) {
                            throw QuickJSException(
                                errorCode = ERROR_RUNTIME_ERROR,
                                message = "Bridge returned mismatched evaluationId for start_async_eval: expected '$evaluationId', got '$returnedEvalId'.",
                                contextId = contextId,
                            )
                        }
                        val settled = requireBoolean(envelope, "settled", "start_async_eval")
                        requireNonNegativeInt(envelope, "jobsExecuted", "start_async_eval")
                        val settledObj = optionalDict(envelope, "settledEvaluation", "start_async_eval")
                        if (settled) {
                            if (settledObj == null) {
                                throw QuickJSException(
                                    errorCode = ERROR_RUNTIME_ERROR,
                                    message = "Bridge reported settled=true without 'settledEvaluation' for start_async_eval.",
                                    contextId = contextId,
                                )
                            }
                            settlementToApply = prepareSettlement(
                                evalKey = evalKey,
                                settledMap = settledObj,
                                operation = "start_async_eval.settledEvaluation",
                                callbackFailure = lastCallbackFailure,
                            )
                        } else if (settledObj != null) {
                            throw QuickJSException(
                                errorCode = ERROR_RUNTIME_ERROR,
                                message = "Bridge returned 'settledEvaluation' while settled=false for start_async_eval.",
                                contextId = contextId,
                            )
                        }
                    } catch (error: PyException) {
                        val removed = removePendingEvaluation(evalKey)
                        val wrapped = QuickJSException(
                            errorCode = ERROR_RUNTIME_ERROR,
                            message = error.message ?: "Python bridge raised an exception.",
                            contextId = contextId,
                            cause = error,
                        )
                        if (removed != null) {
                            settlementToApply = removed to Result.failure(wrapped)
                        }
                    } catch (error: Throwable) {
                        val removed = removePendingEvaluation(evalKey)
                        if (removed != null) {
                            settlementToApply = removed to Result.failure(error)
                        }
                    } finally {
                        lastCallbackFailure = null
                    }
                    // Complete outside stateLock so non-async continuations may safely re-enter runtime methods.
                    settlementToApply?.let { (future, outcome) ->
                        applyOutcome(future, outcome)
                    }
                }
            } catch (error: RejectedExecutionException) {
                pendingEvaluations.remove(evalKey)
                evalFuture.completeExceptionally(error)
            }
        }
        return evalFuture
    }

    override fun cancelEvaluation(
        contextId: String,
        evaluationId: String,
    ): CompletableFuture<Unit> {
        return submit {
            val bridge = ensureBridge()
            lastCallbackFailure = null
            var cancelledFuture: CompletableFuture<String>? = null
            try {
                val raw = bridge.callAttr("cancel_async_eval", contextId, evaluationId)
                val envelope = requireOkEnvelope(raw, "cancel_async_eval", lastCallbackFailure)
                val returnedId = requireString(envelope, "contextId", "cancel_async_eval")
                if (returnedId != contextId) {
                    throw QuickJSException(
                        errorCode = ERROR_RUNTIME_ERROR,
                        message = "Bridge returned mismatched contextId for cancel_async_eval: expected '$contextId', got '$returnedId'.",
                        contextId = contextId,
                    )
                }
                val returnedEvalId = requireString(envelope, "evaluationId", "cancel_async_eval")
                if (returnedEvalId != evaluationId) {
                    throw QuickJSException(
                        errorCode = ERROR_RUNTIME_ERROR,
                        message = "Bridge returned mismatched evaluationId for cancel_async_eval: expected '$evaluationId', got '$returnedEvalId'.",
                        contextId = contextId,
                    )
                }
                val cancelled = requireBoolean(envelope, "cancelled", "cancel_async_eval")
                if (!cancelled) {
                    throw QuickJSException(
                        errorCode = ERROR_RUNTIME_ERROR,
                        message = "Bridge reported cancelled=false for cancel_async_eval('$evaluationId').",
                        contextId = contextId,
                    )
                }
                requireNonNegativeInt(envelope, "cancelledRequests", "cancel_async_eval")
                requireNonNegativeInt(envelope, "jobsExecuted", "cancel_async_eval")
                val drainErrorCode = optionalString(envelope, "drainErrorCode", "cancel_async_eval")
                val drainError = optionalString(envelope, "drainError", "cancel_async_eval")

                cancelledFuture = removePendingEvaluation(EvalKey(contextId, evaluationId))
                if (drainErrorCode != null) {
                    cancelledFuture?.completeExceptionally(
                        CancellationException("Evaluation '$evaluationId' was cancelled in context '$contextId'."),
                    )
                    cancelledFuture = null
                    throw QuickJSException(
                        errorCode = drainErrorCode,
                        message = drainError ?: "Pending job drain failed after cancelling evaluation '$evaluationId'.",
                        contextId = contextId,
                    )
                }
            } finally {
                lastCallbackFailure = null
                cancelledFuture?.completeExceptionally(
                    CancellationException("Evaluation '$evaluationId' was cancelled in context '$contextId'."),
                )
            }
        }
    }

    override fun destroyContext(contextId: String): CompletableFuture<Unit> {
        return submit {
            val bridge = ensureBridge()
            var toFail: List<CompletableFuture<String>> = emptyList()
            lastCallbackFailure = null
            try {
                val raw = bridge.callAttr("destroy_context", contextId)
                val envelope = requireOkEnvelope(raw, "destroy_context")
                val returnedId = requireString(envelope, "contextId", "destroy_context")
                if (returnedId != contextId) {
                    throw QuickJSException(
                        errorCode = ERROR_RUNTIME_ERROR,
                        message = "Bridge returned mismatched contextId for destroy_context: expected '$contextId', got '$returnedId'.",
                        contextId = contextId,
                    )
                }
                requireBoolean(envelope, "destroyed", "destroy_context")
                toFail = removePendingEvaluationsForContext(contextId)
            } finally {
                if (toFail.isNotEmpty()) {
                    val destroyedError = QuickJSException(
                        errorCode = ERROR_CONTEXT_NOT_FOUND,
                        message = "Context was destroyed while evaluation was pending.",
                        contextId = contextId,
                    )
                    toFail.forEach { it.completeExceptionally(destroyedError) }
                }
            }
        }
    }

    /**
     * Returns a snapshot list of active context IDs from the Python bridge,
     * serialized on the runtime executor thread.
     */
    fun listContexts(): CompletableFuture<List<String>> {
        return submit {
            val bridge = ensureBridge()
            val raw = bridge.callAttr("list_contexts")
                ?: throw QuickJSException(
                    errorCode = ERROR_RUNTIME_ERROR,
                    message = "Bridge returned null for list_contexts.",
                )
            if (!isBuiltinType(raw, "list")) {
                throw QuickJSException(
                    errorCode = ERROR_RUNTIME_ERROR,
                    message = "Bridge returned a non-list value for list_contexts (got ${describePythonType(raw)}).",
                )
            }
            val list = try {
                raw.asList()
            } catch (e: Exception) {
                throw QuickJSException(
                    errorCode = ERROR_RUNTIME_ERROR,
                    message = "Failed to read list returned by list_contexts.",
                    cause = e,
                )
            }
            list.map { item ->
                pyToStrictString(item, "list_contexts item")
            }
        }
    }

    override fun executeFile(
        contextId: String,
        path: String,
    ): CompletableFuture<String> = unsupportedFuture("executeFile")

    override fun registerCallback(
        contextId: String,
        name: String,
        callback: QuickJSCallback,
    ): CompletableFuture<Unit> {
        return submit {
            val bridge = ensureBridge()
            val wrapped = QuickJSCallback { argumentsJson ->
                try {
                    callback.invoke(argumentsJson)
                } catch (error: Throwable) {
                    val formatted = formatCallbackFailure(error)
                    lastCallbackFailure = CallbackFailure(message = formatted, throwable = error)
                    throw RuntimeException(formatted, error)
                }
            }
            val raw = bridge.callAttr("register_callback", contextId, name, wrapped)
            val envelope = requireOkEnvelope(raw, "register_callback")
            val returnedId = requireString(envelope, "contextId", "register_callback")
            if (returnedId != contextId) {
                throw QuickJSException(
                    errorCode = ERROR_RUNTIME_ERROR,
                    message = "Bridge returned mismatched contextId for register_callback: expected '$contextId', got '$returnedId'.",
                    contextId = contextId,
                )
            }
            val returnedName = requireString(envelope, "name", "register_callback")
            if (returnedName != name) {
                throw QuickJSException(
                    errorCode = ERROR_RUNTIME_ERROR,
                    message = "Bridge returned mismatched callback name for register_callback: expected '$name', got '$returnedName'.",
                    contextId = contextId,
                )
            }
        }
    }

    override fun unregisterCallback(
        contextId: String,
        name: String,
    ): CompletableFuture<Unit> {
        return submit {
            val bridge = ensureBridge()
            val raw = bridge.callAttr("unregister_callback", contextId, name)
            val envelope = requireOkEnvelope(raw, "unregister_callback")
            val returnedId = requireString(envelope, "contextId", "unregister_callback")
            if (returnedId != contextId) {
                throw QuickJSException(
                    errorCode = ERROR_RUNTIME_ERROR,
                    message = "Bridge returned mismatched contextId for unregister_callback: expected '$contextId', got '$returnedId'.",
                    contextId = contextId,
                )
            }
            val returnedName = requireString(envelope, "name", "unregister_callback")
            if (returnedName != name) {
                throw QuickJSException(
                    errorCode = ERROR_RUNTIME_ERROR,
                    message = "Bridge returned mismatched callback name for unregister_callback: expected '$name', got '$returnedName'.",
                    contextId = contextId,
                )
            }
            val unregistered = requireBoolean(envelope, "unregistered", "unregister_callback")
            if (!unregistered) {
                throw QuickJSException(
                    errorCode = ERROR_RUNTIME_ERROR,
                    message = "Bridge reported unregistered=false for unregister_callback('$name').",
                    contextId = contextId,
                )
            }
        }
    }

    override fun registerAsyncCallback(
        contextId: String,
        name: String,
        callback: QuickJSAsyncCallback,
    ): CompletableFuture<Unit> {
        return submit {
            val bridge = ensureBridge()
            val wrapped = QuickJSAsyncCallback { requestId, argumentsJson ->
                try {
                    callback.invoke(requestId, argumentsJson)
                } catch (error: Throwable) {
                    val formatted = formatCallbackFailure(error)
                    lastCallbackFailure = CallbackFailure(message = formatted, throwable = error)
                    throw RuntimeException(formatted, error)
                }
            }
            val raw = bridge.callAttr("register_async_callback", contextId, name, wrapped)
            val envelope = requireOkEnvelope(raw, "register_async_callback")
            val returnedId = requireString(envelope, "contextId", "register_async_callback")
            if (returnedId != contextId) {
                throw QuickJSException(
                    errorCode = ERROR_RUNTIME_ERROR,
                    message = "Bridge returned mismatched contextId for register_async_callback: expected '$contextId', got '$returnedId'.",
                    contextId = contextId,
                )
            }
            val returnedName = requireString(envelope, "name", "register_async_callback")
            if (returnedName != name) {
                throw QuickJSException(
                    errorCode = ERROR_RUNTIME_ERROR,
                    message = "Bridge returned mismatched callback name for register_async_callback: expected '$name', got '$returnedName'.",
                    contextId = contextId,
                )
            }
        }
    }

    override fun unregisterAsyncCallback(
        contextId: String,
        name: String,
    ): CompletableFuture<Unit> {
        return submit {
            val bridge = ensureBridge()
            val raw = bridge.callAttr("unregister_async_callback", contextId, name)
            val envelope = requireOkEnvelope(raw, "unregister_async_callback")
            val returnedId = requireString(envelope, "contextId", "unregister_async_callback")
            if (returnedId != contextId) {
                throw QuickJSException(
                    errorCode = ERROR_RUNTIME_ERROR,
                    message = "Bridge returned mismatched contextId for unregister_async_callback: expected '$contextId', got '$returnedId'.",
                    contextId = contextId,
                )
            }
            val returnedName = requireString(envelope, "name", "unregister_async_callback")
            if (returnedName != name) {
                throw QuickJSException(
                    errorCode = ERROR_RUNTIME_ERROR,
                    message = "Bridge returned mismatched callback name for unregister_async_callback: expected '$name', got '$returnedName'.",
                    contextId = contextId,
                )
            }
            val unregistered = requireBoolean(envelope, "unregistered", "unregister_async_callback")
            if (!unregistered) {
                throw QuickJSException(
                    errorCode = ERROR_RUNTIME_ERROR,
                    message = "Bridge reported unregistered=false for unregister_async_callback('$name').",
                    contextId = contextId,
                )
            }
        }
    }

    override fun completeAsyncCallback(
        contextId: String,
        requestId: String,
        success: Boolean,
        payloadJson: String,
    ): CompletableFuture<Unit> {
        return submit {
            val bridge = ensureBridge()
            lastCallbackFailure = null
            var settlementToApply: Pair<CompletableFuture<String>, Result<String>>? = null
            try {
                val raw = bridge.callAttr(
                    "complete_async_callback",
                    contextId,
                    requestId,
                    success,
                    payloadJson,
                )
                val envelope = toEnvelopeMap(raw, "complete_async_callback")
                val okValue = envelope["ok"]
                    ?: throw QuickJSException(
                        errorCode = ERROR_RUNTIME_ERROR,
                        message = "Bridge response for complete_async_callback is missing 'ok'.",
                        contextId = contextId,
                    )
                val ok = pyToStrictBoolean(okValue, "complete_async_callback.ok")
                val settledObj = optionalDict(envelope, "settledEvaluation", "complete_async_callback")
                if (!ok) {
                    if (settledObj != null) {
                        settlementToApply = prepareSettlementFromUnknownKey(
                            settledMap = settledObj,
                            operation = "complete_async_callback.settledEvaluation",
                            callbackFailure = lastCallbackFailure,
                        )
                    }
                    throw buildEnvelopeException(envelope, "complete_async_callback", lastCallbackFailure)
                }

                val returnedId = requireString(envelope, "contextId", "complete_async_callback")
                if (returnedId != contextId) {
                    throw QuickJSException(
                        errorCode = ERROR_RUNTIME_ERROR,
                        message = "Bridge returned mismatched contextId for complete_async_callback: expected '$contextId', got '$returnedId'.",
                        contextId = contextId,
                    )
                }
                val returnedRequestId = requireString(envelope, "requestId", "complete_async_callback")
                if (returnedRequestId != requestId) {
                    throw QuickJSException(
                        errorCode = ERROR_RUNTIME_ERROR,
                        message = "Bridge returned mismatched requestId for complete_async_callback: expected '$requestId', got '$returnedRequestId'.",
                        contextId = contextId,
                    )
                }
                val completed = requireBoolean(envelope, "completed", "complete_async_callback")
                if (!completed) {
                    throw QuickJSException(
                        errorCode = ERROR_RUNTIME_ERROR,
                        message = "Bridge reported completed=false for complete_async_callback('$requestId').",
                        contextId = contextId,
                    )
                }
                requireNonNegativeInt(envelope, "jobsExecuted", "complete_async_callback")
                if (settledObj != null) {
                    settlementToApply = prepareSettlementFromUnknownKey(
                        settledMap = settledObj,
                        operation = "complete_async_callback.settledEvaluation",
                        callbackFailure = lastCallbackFailure,
                    )
                }
            } finally {
                lastCallbackFailure = null
                settlementToApply?.let { (future, outcome) ->
                    applyOutcome(future, outcome)
                }
            }
        }
    }

    override fun closeAsync(): CompletableFuture<Unit> {
        val result: CompletableFuture<Unit>
        synchronized(stateLock) {
            closeFuture?.let { return it }
            closed = true
            result = CompletableFuture()
            closeFuture = result

            try {
                executor.execute {
                    var failure: Throwable? = null
                    var remainingEvaluations: List<CompletableFuture<String>> = emptyList()
                    try {
                        val bridge = bridgeModule
                        if (bridge != null) {
                            val raw = bridge.callAttr("destroy_all_contexts")
                            val envelope = requireOkEnvelope(raw, "destroy_all_contexts")
                            requireNonNegativeInt(envelope, "destroyedCount", "destroy_all_contexts")
                        }
                    } catch (error: Throwable) {
                        failure = error
                    } finally {
                        remainingEvaluations = removeAllPendingEvaluations()
                        lastCallbackFailure = null
                        bridgeModule = null
                        executor.shutdown()
                    }

                    if (remainingEvaluations.isNotEmpty()) {
                        val closedError = closedException()
                        remainingEvaluations.forEach { it.completeExceptionally(closedError) }
                    }
                    if (failure != null) {
                        result.completeExceptionally(failure)
                    } else {
                        result.complete(Unit)
                    }
                }
            } catch (error: RejectedExecutionException) {
                val remainingEvaluations = removeAllPendingEvaluations()
                executor.shutdown()
                val closedError = closedException()
                remainingEvaluations.forEach { it.completeExceptionally(closedError) }
                result.completeExceptionally(error)
            }
        }
        return result
    }

    private fun prepareSettlementFromUnknownKey(
        settledMap: Map<String, PyObject?>,
        operation: String,
        callbackFailure: CallbackFailure?,
    ): Pair<CompletableFuture<String>, Result<String>>? {
        val ctxId = requireString(settledMap, "contextId", operation)
        val evalId = requireString(settledMap, "evaluationId", operation)
        return prepareSettlement(
            evalKey = EvalKey(ctxId, evalId),
            settledMap = settledMap,
            operation = operation,
            callbackFailure = callbackFailure,
        )
    }

    private fun prepareSettlement(
        evalKey: EvalKey,
        settledMap: Map<String, PyObject?>,
        operation: String,
        callbackFailure: CallbackFailure?,
    ): Pair<CompletableFuture<String>, Result<String>>? {
        val future = removePendingEvaluation(evalKey)
        val returnedCtx = requireString(settledMap, "contextId", operation)
        val returnedEval = requireString(settledMap, "evaluationId", operation)
        if (returnedCtx != evalKey.contextId || returnedEval != evalKey.evaluationId) {
            val mismatch = QuickJSException(
                errorCode = ERROR_RUNTIME_ERROR,
                message = "Bridge returned mismatched settlement identity for $operation: expected (${evalKey.contextId}, ${evalKey.evaluationId}), got ($returnedCtx, $returnedEval).",
                contextId = evalKey.contextId,
            )
            return future?.let { it to Result.failure(mismatch) }
        }
        val okValue = settledMap["ok"]
            ?: run {
                val err = QuickJSException(
                    errorCode = ERROR_RUNTIME_ERROR,
                    message = "Bridge settlement response for $operation is missing 'ok'.",
                    contextId = evalKey.contextId,
                )
                return future?.let { it to Result.failure(err) }
            }
        val ok = try {
            pyToStrictBoolean(okValue, "$operation.ok")
        } catch (error: Throwable) {
            return future?.let { it to Result.failure(error) }
        }
        val outcome: Result<String> = if (ok) {
            try {
                Result.success(requireString(settledMap, "resultJson", operation))
            } catch (error: Throwable) {
                Result.failure(error)
            }
        } else {
            val err = try {
                buildEnvelopeException(settledMap, operation, callbackFailure)
            } catch (error: Throwable) {
                error
            }
            Result.failure(err)
        }
        return future?.let { it to outcome }
    }

    private fun removePendingEvaluation(key: EvalKey): CompletableFuture<String>? {
        synchronized(stateLock) {
            return pendingEvaluations.remove(key)
        }
    }

    private fun removePendingEvaluationsForContext(contextId: String): List<CompletableFuture<String>> {
        synchronized(stateLock) {
            val matching = ArrayList<CompletableFuture<String>>()
            val iterator = pendingEvaluations.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key.contextId == contextId) {
                    matching.add(entry.value)
                    iterator.remove()
                }
            }
            return matching
        }
    }

    private fun removeAllPendingEvaluations(): List<CompletableFuture<String>> {
        synchronized(stateLock) {
            if (pendingEvaluations.isEmpty()) {
                return emptyList()
            }
            val copy = ArrayList(pendingEvaluations.values)
            pendingEvaluations.clear()
            return copy
        }
    }

    private fun applyOutcome(future: CompletableFuture<String>, outcome: Result<String>) {
        outcome.onSuccess { future.complete(it) }
            .onFailure { future.completeExceptionally(it) }
    }

    private fun formatCallbackFailure(error: Throwable): String {
        val detail = error.message?.trim()?.takeIf { it.isNotEmpty() }
        return if (detail != null) {
            "${error::class.java.simpleName}: $detail"
        } else {
            error::class.java.simpleName
        }
    }

    private fun <T> submit(operation: () -> T): CompletableFuture<T> {
        val future = CompletableFuture<T>()
        synchronized(stateLock) {
            if (closed) {
                future.completeExceptionally(closedException())
                return future
            }
            try {
                executor.execute {
                    try {
                        future.complete(operation())
                    } catch (error: PyException) {
                        future.completeExceptionally(
                            QuickJSException(
                                errorCode = ERROR_RUNTIME_ERROR,
                                message = error.message ?: "Python bridge raised an exception.",
                                cause = error,
                            ),
                        )
                    } catch (error: Throwable) {
                        future.completeExceptionally(error)
                    }
                }
            } catch (error: RejectedExecutionException) {
                future.completeExceptionally(error)
            }
        }
        return future
    }

    private fun ensureBridge(): PyObject {
        bridgeModule?.let { return it }
        if (!Python.isStarted()) {
            throw IllegalStateException(
                "Chaquopy Python runtime is not started. Ensure AnsimuzApplication initializes Python before using ChaquopyQuickJSRuntime.",
            )
        }
        val module = Python.getInstance().getModule(BRIDGE_MODULE_NAME)
        bridgeModule = module
        return module
    }

    private fun <T> unsupportedFuture(methodName: String): CompletableFuture<T> {
        synchronized(stateLock) {
            if (closed) {
                return failedFuture(closedException())
            }
        }
        return failedFuture(
            UnsupportedOperationException(
                "$methodName is not supported by the current QuickJS runtime milestone.",
            ),
        )
    }

    private fun closedException(): IllegalStateException =
        IllegalStateException("QuickJS runtime is closed.")

    private fun <T> failedFuture(error: Throwable): CompletableFuture<T> =
        CompletableFuture<T>().apply { completeExceptionally(error) }

    private fun requireOkEnvelope(
        raw: PyObject?,
        operation: String,
        callbackFailure: CallbackFailure? = null,
    ): Map<String, PyObject?> {
        val envelope = toEnvelopeMap(raw, operation)
        val okValue = envelope["ok"]
            ?: throw QuickJSException(
                errorCode = ERROR_RUNTIME_ERROR,
                message = "Bridge response for $operation is missing 'ok'.",
            )
        val ok = pyToStrictBoolean(okValue, "$operation.ok")
        if (ok) {
            return envelope
        }
        throw buildEnvelopeException(envelope, operation, callbackFailure)
    }

    private fun buildEnvelopeException(
        envelope: Map<String, PyObject?>,
        operation: String,
        callbackFailure: CallbackFailure? = null,
    ): QuickJSException {
        val errorCode = requireString(envelope, "errorCode", operation)
        if (errorCode.isBlank()) {
            throw QuickJSException(
                errorCode = ERROR_RUNTIME_ERROR,
                message = "Bridge error response for $operation has a blank 'errorCode'.",
            )
        }
        val errorMessage = requireString(envelope, "error", operation)
        val contextId = optionalString(envelope, "contextId", operation)
        val cause = if (
            callbackFailure != null &&
            errorCode == ERROR_JS_ERROR &&
            errorMessage.contains(callbackFailure.message)
        ) {
            callbackFailure.throwable
        } else {
            null
        }
        return QuickJSException(
            errorCode = errorCode,
            message = errorMessage,
            contextId = contextId,
            cause = cause,
        )
    }

    private fun toEnvelopeMap(
        raw: PyObject?,
        operation: String,
    ): Map<String, PyObject?> {
        if (raw == null) {
            throw QuickJSException(
                errorCode = ERROR_RUNTIME_ERROR,
                message = "Bridge returned null for $operation.",
            )
        }
        if (!isBuiltinType(raw, "dict")) {
            throw QuickJSException(
                errorCode = ERROR_RUNTIME_ERROR,
                message = "Bridge returned a non-dict response for $operation (got ${describePythonType(raw)}).",
            )
        }
        val pyMap = try {
            raw.asMap()
        } catch (e: Exception) {
            throw QuickJSException(
                errorCode = ERROR_RUNTIME_ERROR,
                message = "Failed to read dict response for $operation.",
                cause = e,
            )
        }
        val result = LinkedHashMap<String, PyObject?>(pyMap.size)
        for ((key, value) in pyMap) {
            val keyString = pyToStrictString(key, "$operation key")
            result[keyString] = value
        }
        return result
    }

    private fun optionalDict(
        envelope: Map<String, PyObject?>,
        field: String,
        operation: String,
    ): Map<String, PyObject?>? {
        val value = envelope[field] ?: return null
        if (isBuiltinType(value, "NoneType")) {
            return null
        }
        return toEnvelopeMap(value, "$operation.$field")
    }

    private fun requireString(
        envelope: Map<String, PyObject?>,
        field: String,
        operation: String,
    ): String {
        if (!envelope.containsKey(field)) {
            throw QuickJSException(
                errorCode = ERROR_RUNTIME_ERROR,
                message = "Bridge response for $operation is missing '$field'.",
            )
        }
        val value = envelope[field]
            ?: throw QuickJSException(
                errorCode = ERROR_RUNTIME_ERROR,
                message = "Bridge response field '$operation.$field' must be a string, got None.",
            )
        return pyToStrictString(value, "$operation.$field")
    }

    private fun optionalString(
        envelope: Map<String, PyObject?>,
        field: String,
        operation: String,
    ): String? {
        val value = envelope[field] ?: return null
        if (isBuiltinType(value, "NoneType")) {
            return null
        }
        return pyToStrictString(value, "$operation.$field")
    }

    private fun requireBoolean(
        envelope: Map<String, PyObject?>,
        field: String,
        operation: String,
    ): Boolean {
        if (!envelope.containsKey(field)) {
            throw QuickJSException(
                errorCode = ERROR_RUNTIME_ERROR,
                message = "Bridge response for $operation is missing '$field'.",
            )
        }
        val value = envelope[field]
            ?: throw QuickJSException(
                errorCode = ERROR_RUNTIME_ERROR,
                message = "Bridge response field '$operation.$field' must be a boolean, got None.",
            )
        return pyToStrictBoolean(value, "$operation.$field")
    }

    private fun requireNonNegativeInt(
        envelope: Map<String, PyObject?>,
        field: String,
        operation: String,
    ): Long {
        if (!envelope.containsKey(field)) {
            throw QuickJSException(
                errorCode = ERROR_RUNTIME_ERROR,
                message = "Bridge response for $operation is missing '$field'.",
            )
        }
        val value = envelope[field]
            ?: throw QuickJSException(
                errorCode = ERROR_RUNTIME_ERROR,
                message = "Bridge response field '$operation.$field' must be an integer, got None.",
            )
        val number = pyToStrictLong(value, "$operation.$field")
        if (number < 0L) {
            throw QuickJSException(
                errorCode = ERROR_RUNTIME_ERROR,
                message = "Bridge response field '$operation.$field' must be non-negative, got $number.",
            )
        }
        return number
    }

    private fun isBuiltinType(value: PyObject, expectedName: String): Boolean {
        return try {
            val typeObj = value.type()
            val name = typeObj.get("__name__")?.toJava(String::class.java)
            val module = typeObj.get("__module__")?.toJava(String::class.java)
            name == expectedName && module == "builtins"
        } catch (_: Exception) {
            false
        }
    }

    private fun describePythonType(value: PyObject): String {
        return try {
            val typeObj = value.type()
            val module = typeObj.get("__module__")?.toString()
            val name = typeObj.get("__name__")?.toString()
            if (!module.isNullOrBlank() && module != "builtins") {
                "$module.$name"
            } else {
                name ?: "unknown"
            }
        } catch (_: Exception) {
            "unknown"
        }
    }

    private fun pyToStrictString(value: PyObject?, field: String): String {
        if (value == null) {
            throw QuickJSException(
                errorCode = ERROR_RUNTIME_ERROR,
                message = "Bridge response field '$field' must be a string, got None.",
            )
        }
        if (!isBuiltinType(value, "str")) {
            throw QuickJSException(
                errorCode = ERROR_RUNTIME_ERROR,
                message = "Bridge response field '$field' must be a str, got ${describePythonType(value)}.",
            )
        }
        return try {
            value.toJava(String::class.java)
        } catch (e: Exception) {
            throw QuickJSException(
                errorCode = ERROR_RUNTIME_ERROR,
                message = "Failed to convert bridge response field '$field' to String.",
                cause = e,
            )
        }
    }

    private fun pyToStrictBoolean(value: PyObject?, field: String): Boolean {
        if (value == null) {
            throw QuickJSException(
                errorCode = ERROR_RUNTIME_ERROR,
                message = "Bridge response field '$field' must be a boolean, got None.",
            )
        }
        if (!isBuiltinType(value, "bool")) {
            throw QuickJSException(
                errorCode = ERROR_RUNTIME_ERROR,
                message = "Bridge response field '$field' must be a bool, got ${describePythonType(value)}.",
            )
        }
        return try {
            value.toJava(Boolean::class.javaObjectType)
        } catch (e: Exception) {
            throw QuickJSException(
                errorCode = ERROR_RUNTIME_ERROR,
                message = "Failed to convert bridge response field '$field' to Boolean.",
                cause = e,
            )
        }
    }

    private fun pyToStrictLong(value: PyObject?, field: String): Long {
        if (value == null) {
            throw QuickJSException(
                errorCode = ERROR_RUNTIME_ERROR,
                message = "Bridge response field '$field' must be an integer, got None.",
            )
        }
        if (!isBuiltinType(value, "int")) {
            throw QuickJSException(
                errorCode = ERROR_RUNTIME_ERROR,
                message = "Bridge response field '$field' must be an int, got ${describePythonType(value)}.",
            )
        }
        return try {
            value.toJava(Long::class.javaObjectType)
        } catch (e: Exception) {
            throw QuickJSException(
                errorCode = ERROR_RUNTIME_ERROR,
                message = "Bridge response field '$field' is outside Kotlin Long range or invalid.",
                cause = e,
            )
        }
    }

    companion object {
        private const val BRIDGE_MODULE_NAME = "ansimuz.runtime.quickjs"
        private const val EXECUTOR_THREAD_NAME = "ansimuz-quickjs"
        private const val ERROR_RUNTIME_ERROR = "RUNTIME_ERROR"
        private const val ERROR_JS_ERROR = "JS_ERROR"
        private const val ERROR_CONTEXT_NOT_FOUND = "CONTEXT_NOT_FOUND"
        private const val ERROR_EVALUATION_ALREADY_EXISTS = "EVALUATION_ALREADY_EXISTS"

        @Volatile
        private var instance: ChaquopyQuickJSRuntime? = null

        /**
         * Returns the process-wide [ChaquopyQuickJSRuntime] singleton.
         *
         * Thread-safe and lazy. Yes lazy like you lmao, ok nevermind back to work...
         *
         * Does not touch Python or spawn work until an
         * operation is invoked. After [closeAsync] is called, this method
         * continues returning the same closed instance and never creates a
         * replacement runtime.
         */
        fun getInstance(): ChaquopyQuickJSRuntime {
            instance?.let { return it }
            return synchronized(this) {
                instance ?: ChaquopyQuickJSRuntime().also { instance = it }
            }
        }
    }
}
