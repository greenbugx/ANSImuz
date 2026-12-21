package com.greenbugx.ansimuz.runtime.quickjs

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenbugx.ansimuz.app.AnsimuzApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Isolated shutdown test for the permanent process-wide [ChaquopyQuickJSRuntime]
 * singleton.
 *
 * Because closing the singleton is irreversible for the process lifetime, this
 * test runs only when invoked in its own instrumentation process with:
 * `-e class com.greenbugx.ansimuz.runtime.quickjs.ChaquopyQuickJSShutdownTest -e runShutdownTest true`
 */
@RunWith(AndroidJUnit4::class)
class ChaquopyQuickJSShutdownTest {

    private fun <T> await(future: CompletableFuture<T>, timeoutSec: Long = 10L): T =
        future.get(timeoutSec, TimeUnit.SECONDS)

    private fun expectFailure(future: CompletableFuture<*>): Throwable {
        return try {
            future.get(10L, TimeUnit.SECONDS)
            fail("Expected CompletableFuture to fail, but it succeeded.")
            error("unreachable")
        } catch (e: ExecutionException) {
            e.cause ?: e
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
    fun closeAsyncFinishesQueuedWorkReleasesCallbacksAndStaysClosed() {
        val enabled = InstrumentationRegistry.getArguments().getString("runShutdownTest") == "true"
        assumeTrue("Run in an isolated process with -e runShutdownTest true", enabled)

        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AnsimuzApplication
        val runtime = app.quickJsRuntime as ChaquopyQuickJSRuntime
        val idA = "shutdown-a-${UUID.randomUUID()}"
        val idB = "shutdown-b-${UUID.randomUUID()}"

        await(runtime.createContext(idA))
        await(runtime.createContext(idB))

        fun registerCapturing(contextId: String, name: String, value: Int): WeakReference<QuickJSCallback> {
            val payload = ByteArray(1024) { value.toByte() }
            val cb = object : QuickJSCallback {
                private val marker = payload
                override fun invoke(argumentsJson: String): String = marker[0].toInt().toString()
            }
            await(runtime.registerCallback(contextId, name, cb))
            return WeakReference(cb)
        }
        val refA = registerCapturing(idA, "valA", 10)
        val refB = registerCapturing(idB, "valB", 20)

        val pendingReqId = AtomicReference<String?>()
        val requestStarted = CountDownLatch(1)
        fun registerAsyncCapturing(contextId: String, name: String, value: Int): WeakReference<QuickJSAsyncCallback> {
            val payload = ByteArray(1024) { value.toByte() }
            val cb = object : QuickJSAsyncCallback {
                private val marker = payload
                override fun invoke(requestId: String, argumentsJson: String) {
                    if (marker[0].toInt() == 30) {
                        pendingReqId.set(requestId)
                        requestStarted.countDown()
                    }
                }
            }
            await(runtime.registerAsyncCallback(contextId, name, cb))
            return WeakReference(cb)
        }
        val asyncRefA = registerAsyncCapturing(idA, "asyncA", 30)
        val asyncRefB = registerAsyncCapturing(idB, "asyncB", 40)

        val pendingEval = runtime.evaluateAsync(idA, "asyncA('hold')", "shutdown-eval-a")
        assertTrue("Expected pending async callback to start", requestStarted.await(10L, TimeUnit.SECONDS))

        val eval1 = runtime.evaluate(idA, "valA() + 1")
        val eval2 = runtime.evaluate(idB, "valB() + 2")
        val close1 = runtime.closeAsync()
        val close2 = runtime.closeAsync()
        assertSame(close1, close2)

        assertEquals("11", await(eval1))
        assertEquals("22", await(eval2))
        await(close1)
        await(close2)

        val pendingErr = expectFailure(pendingEval)
        assertTrue("Expected pending async eval to fail with IllegalStateException, got $pendingErr", pendingErr is IllegalStateException)

        awaitCleared(refA, "callback A after runtime shutdown")
        awaitCleared(refB, "callback B after runtime shutdown")
        awaitCleared(asyncRefA, "async callback A after runtime shutdown")
        awaitCleared(asyncRefB, "async callback B after runtime shutdown")

        assertSame(runtime, ChaquopyQuickJSRuntime.getInstance())
        assertSame(runtime, app.quickJsRuntime)

        val postOps = listOf<CompletableFuture<*>>(
            runtime.createContext("after-close"),
            runtime.evaluate(idA, "1"),
            runtime.registerCallback(idA, "cb") { "null" },
            runtime.unregisterCallback(idA, "valA"),
            runtime.registerAsyncCallback(idA, "acb") { _, _ -> },
            runtime.unregisterAsyncCallback(idA, "asyncA"),
            runtime.completeAsyncCallback(idA, pendingReqId.get() ?: "req", true, "null"),
            runtime.cancelEvaluation(idA, "shutdown-eval-a"),
            runtime.destroyContext(idA),
            runtime.listContexts(),
            runtime.evaluateAsync(idA, "1"),
            runtime.executeFile(idA, "/x.js"),
        )
        postOps.forEach { fut ->
            assertTrue(expectFailure(fut) is IllegalStateException)
        }
    }
}
