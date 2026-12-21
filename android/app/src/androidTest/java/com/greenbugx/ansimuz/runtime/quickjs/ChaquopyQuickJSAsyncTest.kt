package com.greenbugx.ansimuz.runtime.quickjs

import android.os.Handler
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenbugx.ansimuz.app.AnsimuzApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Permanent instrumentation tests for asynchronous host callbacks, JavaScript
 * Promise settlement, bounded pending-job draining, `evaluateAsync`, and
 * `cancelEvaluation` on the real Kotlin -> Chaquopy -> Python -> QuickJS path.
 */
@RunWith(AndroidJUnit4::class)
class ChaquopyQuickJSAsyncTest {

    private val runtime: ChaquopyQuickJSRuntime
        get() = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AnsimuzApplication)
            .quickJsRuntime as ChaquopyQuickJSRuntime

    private fun uniqueId(prefix: String): String = "$prefix-${UUID.randomUUID()}"

    private fun <T> await(future: CompletableFuture<T>, timeoutSec: Long = TIMEOUT_SEC): T =
        future.get(timeoutSec, TimeUnit.SECONDS)

    private fun expectFailure(future: CompletableFuture<*>, timeoutSec: Long = TIMEOUT_SEC): Throwable {
        return try {
            future.get(timeoutSec, TimeUnit.SECONDS)
            fail("Expected CompletableFuture to fail, but it succeeded.")
            error("unreachable")
        } catch (e: ExecutionException) {
            e.cause ?: e
        } catch (e: CancellationException) {
            e
        }
    }

    private fun withContext(prefix: String, block: (contextId: String) -> Unit) {
        val id = uniqueId(prefix)
        await(runtime.createContext(id))
        try {
            block(id)
        } finally {
            try {
                await(runtime.destroyContext(id))
            } catch (_: Throwable) {
            }
        }
    }

    private fun awaitCleared(ref: WeakReference<*>, description: String) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (ref.get() != null && System.currentTimeMillis() < deadline) {
            Runtime.getRuntime().gc()
            System.runFinalization()
            Thread.sleep(50L)
        }
        assertNull("Expected $description to be garbage collected", ref.get())
    }

    @Test
    fun asyncCallbackRegistrationValidationConflictsAndIsolation() {
        val idA = uniqueId("acb-a")
        val idB = uniqueId("acb-b")
        try {
            await(runtime.createContext(idA))
            await(runtime.createContext(idB))

            val invalidNames = listOf(
                "",
                "1digit",
                "has-dash",
                "has space",
                "__ansimuz_internal",
                "__qjs_internal",
                "__py_internal",
                "await",
                "function",
                "globalThis",
                "__proto__",
                "constructor",
                "toString",
                "a".repeat(129),
            )
            for (badName in invalidNames) {
                val err = expectFailure(runtime.registerAsyncCallback(idA, badName) { _, _ -> }) as QuickJSException
                assertEquals("Expected INVALID_ARGUMENT for '$badName'", "INVALID_ARGUMENT", err.errorCode)
            }

            // Register async callback in A and verify internal bootstrap globals are hidden.
            await(runtime.registerAsyncCallback(idA, "asyncOp") { _, _ -> })
            assertEquals(
                "\"undefined,undefined,undefined\"",
                await(
                    runtime.evaluate(
                        idA,
                        "typeof __ansimuz_async_dispatch + ',' + typeof __ansimuz_async_settle + ',' + typeof __ansimuz_async_init",
                    ),
                ),
            )

            // Existing JS global conflict rejected without overwriting it.
            val mathConflict = expectFailure(runtime.registerAsyncCallback(idA, "Math") { _, _ -> }) as QuickJSException
            assertEquals("CALLBACK_NAME_CONFLICT", mathConflict.errorCode)
            assertEquals("4", await(runtime.evaluate(idA, "Math.sqrt(16)")))

            await(runtime.evaluate(idA, "var userGlobal = 321;"))
            val userConflict = expectFailure(runtime.registerAsyncCallback(idA, "userGlobal") { _, _ -> }) as QuickJSException
            assertEquals("CALLBACK_NAME_CONFLICT", userConflict.errorCode)
            assertEquals("321", await(runtime.evaluate(idA, "userGlobal")))

            // Duplicate registration rejected.
            val dupErr = expectFailure(runtime.registerAsyncCallback(idA, "asyncOp") { _, _ -> }) as QuickJSException
            assertEquals("CALLBACK_ALREADY_EXISTS", dupErr.errorCode)

            // Cross-registry conflict: sync cannot overwrite async and vice versa.
            val syncOverAsync = expectFailure(runtime.registerCallback(idA, "asyncOp") { "null" }) as QuickJSException
            assertEquals("CALLBACK_NAME_CONFLICT", syncOverAsync.errorCode)
            await(runtime.registerCallback(idA, "syncOp") { "\"sync\"" })
            val asyncOverSync = expectFailure(runtime.registerAsyncCallback(idA, "syncOp") { _, _ -> }) as QuickJSException
            assertEquals("CALLBACK_NAME_CONFLICT", asyncOverSync.errorCode)

            // Isolation between contexts and independent same-name registration.
            val missingInB = expectFailure(runtime.evaluateAsync(idB, "asyncOp()")) as QuickJSException
            assertEquals("JS_ERROR", missingInB.errorCode)
            assertTrue(missingInB.bridgeMessage.contains("ReferenceError"))

            val reqB = AtomicReference<String?>()
            val reqBLatch = CountDownLatch(1)
            await(runtime.registerAsyncCallback(idB, "asyncOp") { requestId, _ ->
                reqB.set(requestId)
                reqBLatch.countDown()
            })
            val evalB = runtime.evaluateAsync(idB, "asyncOp()")
            assertTrue("Expected asyncOp in B to start", reqBLatch.await(TIMEOUT_SEC, TimeUnit.SECONDS))
            assertFalse(evalB.isDone)
            await(runtime.completeAsyncCallback(idB, reqB.get()!!, true, "\"from-B\""))
            assertEquals("\"from-B\"", await(evalB))

            // Saved stale wrapper rejects after unregister.
            await(runtime.evaluate(idA, "var staleAsync = asyncOp;"))
            await(runtime.unregisterAsyncCallback(idA, "asyncOp"))
            val afterUnreg = expectFailure(runtime.evaluateAsync(idA, "asyncOp()")) as QuickJSException
            assertEquals("JS_ERROR", afterUnreg.errorCode)
            assertTrue(afterUnreg.bridgeMessage.contains("ReferenceError"))

            val staleErr = expectFailure(runtime.evaluateAsync(idA, "staleAsync()")) as QuickJSException
            assertEquals("JS_ERROR", staleErr.errorCode)
            assertTrue(staleErr.bridgeMessage.contains("no longer registered"))

            val unknownUnreg = expectFailure(runtime.unregisterAsyncCallback(idA, "asyncOp")) as QuickJSException
            assertEquals("CALLBACK_NOT_FOUND", unknownUnreg.errorCode)

            // Context B unaffected.
            assertEquals("\"sync\"", await(runtime.evaluate(idA, "syncOp()")))
            assertTrue(await(runtime.evaluate(idB, "typeof asyncOp === 'function'")) == "true")
        } finally {
            await(runtime.destroyContext(idA))
            await(runtime.destroyContext(idB))
        }

        val regMissing = expectFailure(runtime.registerAsyncCallback(idA, "afterDestroy") { _, _ -> }) as QuickJSException
        assertEquals("CONTEXT_NOT_FOUND", regMissing.errorCode)
        val unregMissing = expectFailure(runtime.unregisterAsyncCallback(idA, "afterDestroy")) as QuickJSException
        assertEquals("CONTEXT_NOT_FOUND", unregMissing.errorCode)
    }

    @Test
    fun unregisterAndDestroyReleaseReferencesAndPendingRequestSemantics() {
        val id = uniqueId("acb-gc")
        await(runtime.createContext(id))
        try {
            val pendingReqId = AtomicReference<String?>()
            val pendingLatch = AtomicReference(CountDownLatch(1))
            fun registerTemp(name: String, captureReq: Boolean): WeakReference<QuickJSAsyncCallback> {
                val payload = ByteArray(1024) { 3 }
                val cb = object : QuickJSAsyncCallback {
                    private val marker = payload
                    override fun invoke(requestId: String, argumentsJson: String) {
                        if (captureReq && marker.isNotEmpty()) {
                            pendingReqId.set(requestId)
                            pendingLatch.get().countDown()
                        }
                    }
                }
                await(runtime.registerAsyncCallback(id, name, cb))
                return WeakReference(cb)
            }

            // Unregister with no pending requests releases callback reference.
            val idleRef = registerTemp("idleCb", captureReq = false)
            await(runtime.unregisterAsyncCallback(id, "idleCb"))
            awaitCleared(idleRef, "unregistered idle QuickJSAsyncCallback")

            // Unregister with an outstanding request releases callback reference immediately
            // while allowing the in-flight request ID to complete cleanly.
            val inflightLatch = CountDownLatch(1)
            pendingLatch.set(inflightLatch)
            val inflightRef = registerTemp("inflightCb", captureReq = true)
            val evalInflight = runtime.evaluateAsync(id, "inflightCb('job')")
            assertTrue("Expected inflightCb to start", inflightLatch.await(TIMEOUT_SEC, TimeUnit.SECONDS))
            val reqId = pendingReqId.get()!!
            await(runtime.unregisterAsyncCallback(id, "inflightCb"))
            awaitCleared(inflightRef, "unregistered QuickJSAsyncCallback with pending request")
            assertFalse(evalInflight.isDone)
            await(runtime.completeAsyncCallback(id, reqId, true, "\"completed-after-unreg\""))
            assertEquals("\"completed-after-unreg\"", await(evalInflight))

            // Destroy context with both registered callback and pending evaluation releases both.
            val destroyLatch = CountDownLatch(1)
            pendingLatch.set(destroyLatch)
            val destroyRef = registerTemp("destroyCb", captureReq = true)
            val pendingBeforeDestroy = runtime.evaluateAsync(id, "destroyCb('bye')", "ev-destroy")
            assertTrue("Expected destroyCb to start", destroyLatch.await(TIMEOUT_SEC, TimeUnit.SECONDS))
            val destroyedReqId = pendingReqId.get()!!
            await(runtime.destroyContext(id))
            awaitCleared(destroyRef, "QuickJSAsyncCallback on destroyed context")

            val evalErr = expectFailure(pendingBeforeDestroy) as QuickJSException
            assertEquals("CONTEXT_NOT_FOUND", evalErr.errorCode)

            val lateAfterDestroy = expectFailure(
                runtime.completeAsyncCallback(id, destroyedReqId, true, "1"),
            ) as QuickJSException
            assertEquals("CONTEXT_NOT_FOUND", lateAfterDestroy.errorCode)
        } finally {
            await(runtime.destroyContext(id))
        }
    }

    @Test
    fun promiseFulfillmentRejectionChainsSerializationAndInvalidPayloads() {
        withContext("acb-promise") { id ->
            val requests = LinkedBlockingQueue<Pair<String, String>>()
            await(runtime.registerAsyncCallback(id, "fetch") { requestId, argumentsJson ->
                requests.put(requestId to argumentsJson)
            })

            // Immediate Promise resolution and rejection.
            assertEquals("42", await(runtime.evaluateAsync(id, "Promise.resolve(42)")))
            assertEquals("null", await(runtime.evaluateAsync(id, "Promise.resolve(undefined)")))
            assertEquals("9007199254740993", await(runtime.evaluateAsync(id, "Promise.resolve(9007199254740993n)")))
            assertEquals(
                "\"héllo 🎵\"",
                await(runtime.evaluateAsync(id, "Promise.resolve('héllo 🎵')")),
            )

            val immReject = expectFailure(
                runtime.evaluateAsync(id, "Promise.reject(new TypeError('bad-type'))"),
            ) as QuickJSException
            assertEquals("JS_ERROR", immReject.errorCode)
            assertTrue("Expected TypeError message, got: ${immReject.bridgeMessage}", immReject.bridgeMessage.contains("TypeError: bad-type"))

            val primReject = expectFailure(runtime.evaluateAsync(id, "Promise.reject(404)")) as QuickJSException
            assertEquals("JS_ERROR", primReject.errorCode)
            assertTrue(primReject.bridgeMessage.contains("404"))

            val nullReject = expectFailure(runtime.evaluateAsync(id, "Promise.reject(null)")) as QuickJSException
            assertEquals("JS_ERROR", nullReject.errorCode)
            assertTrue(nullReject.bridgeMessage.contains("null"))

            // Non-serializable Promise resolutions return SERIALIZATION_ERROR without breaking context.
            for (expr in listOf(
                "Promise.resolve(NaN)",
                "Promise.resolve(Infinity)",
                "Promise.resolve(-Infinity)",
                "Promise.resolve(() => {})",
                "Promise.resolve(Symbol('s'))",
                "Promise.resolve((() => { const c = {}; c.self = c; return c; })())",
                "Promise.resolve({n: 1n})",
            )) {
                val serErr = expectFailure(runtime.evaluateAsync(id, expr)) as QuickJSException
                assertEquals("Expected SERIALIZATION_ERROR for $expr", "SERIALIZATION_ERROR", serErr.errorCode)
            }

            // Unserializable arguments reject Promise without calling Kotlin.
            val badArgCalled = AtomicBoolean(false)
            await(runtime.registerAsyncCallback(id, "noBadArgs") { _, _ ->
                badArgCalled.set(true)
            })
            val bigIntArgErr = expectFailure(runtime.evaluateAsync(id, "noBadArgs(1n)")) as QuickJSException
            assertEquals("JS_ERROR", bigIntArgErr.errorCode)
            assertFalse(badArgCalled.get())

            // Chained await + nested Promise + Unicode + arrays + objects.
            val chainFuture = runtime.evaluateAsync(
                id,
                """
                (async () => {
                    const first = await fetch('step1', {lang: 'héllo 🎵'});
                    const second = await Promise.resolve(first.n).then(n => fetch('step2', n * 2));
                    return {first, second, list: [1, true, null, '🎵']};
                })()
                """.trimIndent(),
                "ev-chain",
            )
            val (req1, args1) = requests.poll(TIMEOUT_SEC, TimeUnit.SECONDS)
                ?: fail("Timed out waiting for fetch step1").let { error("unreachable") }
            assertFalse(chainFuture.isDone)
            assertEquals("""["step1",{"lang":"héllo 🎵"}]""", args1)

            // Malformed and non-finite completion JSON rejected without consuming requestId.
            for (badJson in listOf("", "{bad", "undefined", "NaN", "Infinity", "-Infinity")) {
                val bad = expectFailure(
                    runtime.completeAsyncCallback(id, req1, true, badJson),
                ) as QuickJSException
                assertEquals("Expected INVALID_ARGUMENT for '$badJson'", "INVALID_ARGUMENT", bad.errorCode)
            }
            assertFalse(chainFuture.isDone)

            await(runtime.completeAsyncCallback(id, req1, true, """{"n":21,"tag":"ok"}"""))
            val (req2, args2) = requests.poll(TIMEOUT_SEC, TimeUnit.SECONDS)
                ?: fail("Timed out waiting for fetch step2").let { error("unreachable") }
            assertFalse(chainFuture.isDone)
            assertEquals("""["step2",42]""", args2)
            await(runtime.completeAsyncCallback(id, req2, true, """{"doubled":42}"""))

            assertEquals(
                """{"first":{"n":21,"tag":"ok"},"second":{"doubled":42},"list":[1,true,null,"🎵"]}""",
                await(chainFuture),
            )

            // Rejection with Error-like JSON object and .catch() recovery.
            val catchFuture = runtime.evaluateAsync(
                id,
                """
                fetch('willFail')
                    .then(() => 'never')
                    .catch(e => e.name + ':' + e.message)
                """.trimIndent(),
            )
            val (failReq, _) = requests.poll(TIMEOUT_SEC, TimeUnit.SECONDS)
                ?: fail("Timed out waiting for willFail").let { error("unreachable") }
            await(runtime.completeAsyncCallback(id, failReq, false, """{"name":"IOException","message":"missing"}"""))
            assertEquals("\"IOException:missing\"", await(catchFuture))

            // Unhandled rejection from Kotlin callback fails eval future; context remains usable.
            val rejFuture = runtime.evaluateAsync(id, "fetch('boom')")
            val (rejReq, _) = requests.poll(TIMEOUT_SEC, TimeUnit.SECONDS)
                ?: fail("Timed out waiting for boom").let { error("unreachable") }
            await(runtime.completeAsyncCallback(id, rejReq, false, "\"disk-full\""))
            val rejErr = expectFailure(rejFuture) as QuickJSException
            assertEquals("JS_ERROR", rejErr.errorCode)
            assertTrue(rejErr.bridgeMessage.contains("disk-full"))

            assertEquals("10", await(runtime.evaluateAsync(id, "5 + 5")))
        }
    }

    @Test
    fun asyncCallbackThrownExceptionRejectsSafelyWithoutCrashingOrLeakingCause() {
        withContext("acb-throw") { id ->
            val boom = IllegalStateException("async-launch-boom")
            await(runtime.registerAsyncCallback(id, "throwOnStart") { _, _ ->
                throw boom
            })

            // Caught inside JS: returns recovered string with no crash or stale cause.
            val caught = await(
                runtime.evaluateAsync(
                    id,
                    "throwOnStart().catch(e => 'caught:' + e.message)",
                ),
            )
            assertTrue(
                "Expected JS-caught error message to contain exception detail, got: $caught",
                caught.startsWith("\"caught:") && caught.contains("IllegalStateException: async-launch-boom"),
            )

            // Uncaught: rejects evaluateAsync with original Kotlin cause attached.
            val uncaught = expectFailure(runtime.evaluateAsync(id, "throwOnStart()")) as QuickJSException
            assertEquals("JS_ERROR", uncaught.errorCode)
            assertSame(boom, uncaught.cause)

            // Subsequent unrelated error does not carry stale cause.
            val unrelated = expectFailure(
                runtime.evaluateAsync(id, "throwOnStart().catch(() => {}); Promise.reject('other')"),
            ) as QuickJSException
            assertEquals("JS_ERROR", unrelated.errorCode)
            assertNull(unrelated.cause)

            assertEquals("99", await(runtime.evaluate(id, "100 - 1")))
        }
    }

    @Test
    fun concurrentRequestsOutOfOrderCompletionAndCrossContextIsolation() {
        val idA = uniqueId("acb-conc-a")
        val idB = uniqueId("acb-conc-b")
        try {
            await(runtime.createContext(idA))
            await(runtime.createContext(idB))

            val reqsA = ConcurrentHashMap<String, String>()
            val reqsB = ConcurrentHashMap<String, String>()
            val latchA = AtomicReference(CountDownLatch(3))
            val latchB = CountDownLatch(1)
            await(runtime.registerAsyncCallback(idA, "op") { reqId, args ->
                reqsA[reqId] = args
                latchA.get().countDown()
            })
            await(runtime.registerAsyncCallback(idB, "op") { reqId, args ->
                reqsB[reqId] = args
                latchB.countDown()
            })

            val evalA = runtime.evaluateAsync(idA, "Promise.all([op('first'), op('second'), op('third')])", "ev-all")
            val evalB = runtime.evaluateAsync(idB, "op('ctxB')", "ev-b")

            assertTrue("Expected 3 requests in A", latchA.get().await(TIMEOUT_SEC, TimeUnit.SECONDS))
            assertTrue("Expected 1 request in B", latchB.await(TIMEOUT_SEC, TimeUnit.SECONDS))
            assertEquals(3, reqsA.size)
            assertEquals(1, reqsB.size)
            val id1 = reqsA.entries.single { it.value == "[\"first\"]" }.key
            val id2 = reqsA.entries.single { it.value == "[\"second\"]" }.key
            val id3 = reqsA.entries.single { it.value == "[\"third\"]" }.key
            val bId = reqsB.keys.single()
            assertEquals(4, setOf(id1, id2, id3, bId).size)

            // Cross-context completion rejected without touching owning context.
            val wrongCtx = expectFailure(
                runtime.completeAsyncCallback(idB, id1, true, "\"spoof\""),
            ) as QuickJSException
            assertEquals("REQUEST_NOT_FOUND", wrongCtx.errorCode)
            assertFalse(evalA.isDone)

            // Complete out of order (3, 1, 2) from background threads.
            val threads = listOf(
                Triple(id3, true, "\"R3\""),
                Triple(id1, true, "\"R1\""),
                Triple(id2, true, "\"R2\""),
            ).mapIndexed { idx, (rid, ok, payload) ->
                val fut = CompletableFuture<Unit>()
                Thread {
                    runtime.completeAsyncCallback(idA, rid, ok, payload).whenComplete { _, err ->
                        if (err != null) fut.completeExceptionally(err) else fut.complete(Unit)
                    }
                }.apply { name = "bg-complete-$idx"; start() }
                fut
            }
            threads.forEach { await(it) }
            assertEquals("""["R1","R2","R3"]""", await(evalA))

            // Duplicate completion fails explicitly.
            val dup = expectFailure(runtime.completeAsyncCallback(idA, id1, true, "\"again\"")) as QuickJSException
            assertEquals("REQUEST_NOT_FOUND", dup.errorCode)

            // One rejected request does not break sibling concurrent requests via allSettled.
            reqsA.clear()
            val settledLatch = CountDownLatch(2)
            latchA.set(settledLatch)
            val settledFuture = runtime.evaluateAsync(
                idA,
                "Promise.allSettled([op('ok'), op('bad')]).then(xs => xs.map(x => x.status))",
            )
            assertTrue("Expected 2 requests for allSettled", settledLatch.await(TIMEOUT_SEC, TimeUnit.SECONDS))
            val okId = reqsA.entries.single { it.value == "[\"ok\"]" }.key
            val badId = reqsA.entries.single { it.value == "[\"bad\"]" }.key
            await(runtime.completeAsyncCallback(idA, badId, false, "\"nope\""))
            await(runtime.completeAsyncCallback(idA, okId, true, "\"yes\""))
            assertEquals("""["fulfilled","rejected"]""", await(settledFuture))

            // Context B remained independent throughout.
            assertFalse(evalB.isDone)
            await(runtime.completeAsyncCallback(idB, bId, true, "\"B-done\""))
            assertEquals("\"B-done\"", await(evalB))
        } finally {
            await(runtime.destroyContext(idA))
            await(runtime.destroyContext(idB))
        }
    }

    @Test
    fun evaluateAsyncSyncValuesActiveLimitsAndIdReuse() {
        withContext("acb-eval") { id ->
            // Non-Promise values settle immediately and preserve top-level lexical declarations.
            assertEquals("42", await(runtime.evaluateAsync(id, "const topVal = 40; topVal + 2", "ev-sync")))
            assertEquals("40", await(runtime.evaluate(id, "topVal")))
            assertEquals("null", await(runtime.evaluateAsync(id, "undefined", "ev-undef")))

            // Syntax / runtime errors clean active tracking.
            val syntaxErr = expectFailure(runtime.evaluateAsync(id, "function ( {", "ev-syn")) as QuickJSException
            assertEquals("JS_ERROR", syntaxErr.errorCode)
            assertEquals("7", await(runtime.evaluateAsync(id, "3 + 4", "ev-syn")))

            // Active evaluation enforces single active top-level async eval per context.
            val pendingReq = AtomicReference<String?>()
            val waitLatch = CountDownLatch(1)
            await(runtime.registerAsyncCallback(id, "wait") { reqId, _ ->
                pendingReq.set(reqId)
                waitLatch.countDown()
            })

            val active = runtime.evaluateAsync(id, "wait()", "ev-1")
            assertTrue("Expected wait callback to start", waitLatch.await(TIMEOUT_SEC, TimeUnit.SECONDS))
            assertFalse(active.isDone)

            val dupId = expectFailure(runtime.evaluateAsync(id, "1", "ev-1")) as QuickJSException
            assertEquals("EVALUATION_ALREADY_EXISTS", dupId.errorCode)

            val busy = expectFailure(runtime.evaluateAsync(id, "1", "ev-2")) as QuickJSException
            assertEquals("EVALUATION_BUSY", busy.errorCode)

            // Sync evaluate still executes while async evaluation is awaiting external work.
            assertEquals("2", await(runtime.evaluate(id, "1 + 1")))
            assertFalse(active.isDone)

            await(runtime.completeAsyncCallback(id, pendingReq.get()!!, true, "\"settled\""))
            assertEquals("\"settled\"", await(active))

            // Same evaluationId can be reused after settlement.
            assertEquals("9", await(runtime.evaluateAsync(id, "Promise.resolve(9)", "ev-1")))
        }
    }

    @Test
    fun cancelEvaluationRejectsPromiseBlocksLateCompletionAndIsolatesOthers() {
        val idA = uniqueId("acb-cancel-a")
        val idB = uniqueId("acb-cancel-b")
        try {
            await(runtime.createContext(idA))
            await(runtime.createContext(idB))

            val reqA = AtomicReference<String?>()
            val reqB = AtomicReference<String?>()
            val latchA = CountDownLatch(1)
            val latchB = CountDownLatch(1)
            await(runtime.registerAsyncCallback(idA, "hold") { reqId, _ ->
                reqA.set(reqId)
                latchA.countDown()
            })
            await(runtime.registerAsyncCallback(idB, "hold") { reqId, _ ->
                reqB.set(reqId)
                latchB.countDown()
            })

            val evalA = runtime.evaluateAsync(
                idA,
                """
                globalThis.cancelMsg = null;
                globalThis.afterCancel = false;
                const p = hold('a');
                p.then(() => { globalThis.afterCancel = true; }, e => { globalThis.cancelMsg = e.message; });
                p;
                """.trimIndent(),
                "ev-cancel-a",
            )
            val evalB = runtime.evaluateAsync(idB, "hold('b')", "ev-keep-b")
            assertTrue("Expected hold in A to start", latchA.await(TIMEOUT_SEC, TimeUnit.SECONDS))
            assertTrue("Expected hold in B to start", latchB.await(TIMEOUT_SEC, TimeUnit.SECONDS))
            val cancelledReqId = reqA.get()!!
            val keepReqId = reqB.get()!!

            await(runtime.cancelEvaluation(idA, "ev-cancel-a"))

            val cancelErr = expectFailure(evalA)
            assertTrue("Expected CancellationException, got $cancelErr", cancelErr is CancellationException)

            // JS-side Promise was rejected and observed by its .catch handler.
            assertEquals("\"Evaluation cancelled: ev-cancel-a\"", await(runtime.evaluate(idA, "globalThis.cancelMsg")))

            // Late completion fails with REQUEST_CANCELLED and cannot resurrect or mutate JS state.
            val lateErr = expectFailure(
                runtime.completeAsyncCallback(idA, cancelledReqId, true, "\"too-late\""),
            ) as QuickJSException
            assertEquals("REQUEST_CANCELLED", lateErr.errorCode)
            assertEquals("false", await(runtime.evaluate(idA, "globalThis.afterCancel")))

            // Repeated and unknown cancellations fail deterministically with EVALUATION_NOT_FOUND.
            val repeatErr = expectFailure(runtime.cancelEvaluation(idA, "ev-cancel-a")) as QuickJSException
            assertEquals("EVALUATION_NOT_FOUND", repeatErr.errorCode)
            val unknownErr = expectFailure(runtime.cancelEvaluation(idA, "never-existed")) as QuickJSException
            assertEquals("EVALUATION_NOT_FOUND", unknownErr.errorCode)

            // Context A remains usable for new async evaluations.
            assertEquals("5", await(runtime.evaluateAsync(idA, "Promise.resolve(2 + 3)", "ev-fresh")))

            // Context B is completely unaffected.
            assertFalse(evalB.isDone)
            await(runtime.completeAsyncCallback(idB, keepReqId, true, "\"still-good\""))
            assertEquals("\"still-good\"", await(evalB))
        } finally {
            await(runtime.destroyContext(idA))
            await(runtime.destroyContext(idB))
        }
    }

    @Test
    fun boundedJobDrainStopsUnboundedMicrotaskLoop() {
        val runawayId = uniqueId("acb-loop")
        val healthyId = uniqueId("acb-healthy")
        try {
            await(runtime.createContext(runawayId))
            await(runtime.createContext(healthyId))

            val loopErr = expectFailure(
                runtime.evaluateAsync(
                    runawayId,
                    "function spin() { return Promise.resolve().then(spin); } spin();",
                    "ev-loop",
                ),
            ) as QuickJSException
            assertEquals("JOB_LIMIT_EXCEEDED", loopErr.errorCode)

            // Healthy sibling context remains unaffected.
            assertEquals("12", await(runtime.evaluateAsync(healthyId, "Promise.resolve(3 * 4)")))
        } finally {
            await(runtime.destroyContext(runawayId))
            await(runtime.destroyContext(healthyId))
        }
    }

    @Test
    fun threadingNonBlockingMainThreadAndSynchronousCompletionInsideInvoke() {
        withContext("acb-thread") { id ->
            val invokeThreads = CopyOnWriteArrayList<String>()
            val onMainThread = AtomicBoolean(false)
            val capturedReq = AtomicReference<String?>()
            val started = CountDownLatch(1)

            // Register and submit evaluateAsync from Android main thread without blocking it.
            val regElapsedMs = AtomicLong(-1L)
            val evalElapsedMs = AtomicLong(-1L)
            val evalFutureRef = AtomicReference<CompletableFuture<String>?>()
            val mainDone = CountDownLatch(1)

            Handler(Looper.getMainLooper()).post {
                val t0 = System.nanoTime()
                runtime.registerAsyncCallback(id, "asyncWork") { reqId, _ ->
                    invokeThreads.add(Thread.currentThread().name)
                    if (Looper.getMainLooper().isCurrentThread) {
                        onMainThread.set(true)
                    }
                    capturedReq.set(reqId)
                    started.countDown()
                }
                regElapsedMs.set((System.nanoTime() - t0) / 1_000_000L)

                val t1 = System.nanoTime()
                evalFutureRef.set(runtime.evaluateAsync(id, "asyncWork('hello')"))
                evalElapsedMs.set((System.nanoTime() - t1) / 1_000_000L)
                mainDone.countDown()
            }

            assertTrue("Main-thread post timed out", mainDone.await(TIMEOUT_SEC, TimeUnit.SECONDS))
            assertTrue("registerAsyncCallback blocked main thread: ${regElapsedMs.get()}ms", regElapsedMs.get() < 500L)
            assertTrue("evaluateAsync blocked main thread: ${evalElapsedMs.get()}ms", evalElapsedMs.get() < 500L)
            assertTrue("async callback did not start", started.await(TIMEOUT_SEC, TimeUnit.SECONDS))

            val evalFuture = evalFutureRef.get()!!
            val evalContinuationThread = AtomicReference<String>()
            val evalChained = evalFuture.thenApply { value ->
                evalContinuationThread.set(Thread.currentThread().name)
                value
            }

            // Complete from a separate background thread; continuation must execute on ansimuz-quickjs.
            val completeContinuationThread = AtomicReference<String>()
            val completeDone = CompletableFuture<Unit>()
            Thread {
                runtime.completeAsyncCallback(id, capturedReq.get()!!, true, "\"bg-ok\"")
                    .whenComplete { _, err ->
                        completeContinuationThread.set(Thread.currentThread().name)
                        if (err != null) completeDone.completeExceptionally(err) else completeDone.complete(Unit)
                    }
            }.apply { name = "bg-completer"; start() }

            await(completeDone)
            assertEquals("\"bg-ok\"", await(evalChained))
            assertEquals(listOf("ansimuz-quickjs"), invokeThreads.toList())
            assertFalse("Async callback must not run on Android main thread", onMainThread.get())
            assertEquals("ansimuz-quickjs", completeContinuationThread.get())
            assertEquals("ansimuz-quickjs", evalContinuationThread.get())

            // Synchronous completion submitted from inside invoke() must not race pending.set().
            await(runtime.registerAsyncCallback(id, "immediateComplete") { reqId, argsJson ->
                runtime.completeAsyncCallback(id, reqId, true, argsJson)
            })
            assertEquals("[1,2,3]", await(runtime.evaluateAsync(id, "immediateComplete(1, 2, 3)")))
        }
    }

    companion object {
        private const val TIMEOUT_SEC = 10L
    }
}
