package com.greenbugx.ansimuz.runtime.quickjs

import android.os.Handler
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.chaquo.python.Python
import com.greenbugx.ansimuz.app.AnsimuzApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Permanent instrumentation regression tests for the synchronous QuickJS
 * runtime, singleton ownership, serialization, errors, and lifecycle limits.
 *
 * These tests share the process-wide [AnsimuzApplication.quickJsRuntime] and
 * intentionally never call `closeAsync()`; shutdown coverage lives in
 * [ChaquopyQuickJSShutdownTest].
 */
@RunWith(AndroidJUnit4::class)
class ChaquopyQuickJSRuntimeTest {

    private val application: AnsimuzApplication
        get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AnsimuzApplication

    private val runtime: ChaquopyQuickJSRuntime
        get() = application.quickJsRuntime as ChaquopyQuickJSRuntime

    private fun uniqueId(prefix: String): String = "$prefix-${UUID.randomUUID()}"

    private fun <T> await(future: CompletableFuture<T>, timeoutSec: Long = TIMEOUT_SEC): T =
        future.get(timeoutSec, TimeUnit.SECONDS)

    private fun expectFailure(future: CompletableFuture<*>): Throwable {
        return try {
            future.get(TIMEOUT_SEC, TimeUnit.SECONDS)
            fail("Expected CompletableFuture to fail, but it succeeded.")
            error("unreachable")
        } catch (e: ExecutionException) {
            e.cause ?: e
        }
    }

    private fun withContext(
        prefix: String,
        config: QuickJSContextConfig = QuickJSContextConfig(),
        block: (contextId: String) -> Unit,
    ) {
        val id = uniqueId(prefix)
        await(runtime.createContext(id, config))
        try {
            block(id)
        } finally {
            try {
                await(runtime.destroyContext(id))
            } catch (_: Throwable) {
            }
        }
    }

    @Test
    fun applicationOwnsSingletonAndInitializesChaquopyOnce() {
        assertTrue("Chaquopy must be started by AnsimuzApplication", Python.isStarted())
        val pyBefore = Python.getInstance()

        val appRuntime1 = application.quickJsRuntime
        val appRuntime2 = application.quickJsRuntime
        val singleton = ChaquopyQuickJSRuntime.getInstance()
        assertSame(appRuntime1, appRuntime2)
        assertSame(appRuntime1, singleton)

        withContext("owner") { id ->
            assertEquals("42", await(runtime.evaluate(id, "20 + 22")))
        }

        assertTrue(Python.isStarted())
        assertSame("Runtime must reuse the existing Chaquopy instance", pyBefore, Python.getInstance())
    }

    @Test
    fun operationsRunOnSingleExecutorThreadAndDoNotBlockMainThread() {
        val id = uniqueId("thread")
        val submitElapsedMs = AtomicLong(-1L)
        val completedImmediately = AtomicBoolean(true)
        val submitFutureRef = AtomicReference<CompletableFuture<Unit>?>()
        val posted = CountDownLatch(1)

        Handler(Looper.getMainLooper()).post {
            val start = System.nanoTime()
            val fut = runtime.createContext(id)
            submitElapsedMs.set((System.nanoTime() - start) / 1_000_000L)
            completedImmediately.set(fut.isDone)
            submitFutureRef.set(fut)
            posted.countDown()
        }

        try {
            assertTrue("Main-thread post timed out", posted.await(TIMEOUT_SEC, TimeUnit.SECONDS))
            val createFuture = submitFutureRef.get()!!
            val createThread = await(createFuture.thenApply { Thread.currentThread().name })
            assertEquals("ansimuz-quickjs", createThread)
            assertFalse("Submit should return asynchronously", completedImmediately.get())
            assertTrue("Submit took unexpectedly long on main thread: ${submitElapsedMs.get()}ms", submitElapsedMs.get() < 500L)

            val observed = linkedSetOf<String>()
            val evalFutures = (1..10).map { i ->
                runtime.evaluate(id, "$i * 3").thenApply { value ->
                    synchronized(observed) { observed.add(Thread.currentThread().name) }
                    value
                }
            }
            assertEquals((1..10).map { (it * 3).toString() }, evalFutures.map { await(it) })
            assertEquals(setOf("ansimuz-quickjs"), observed)
        } finally {
            await(runtime.destroyContext(id))
        }
    }

    @Test
    fun persistentGlobalsContextIsolationAndListSnapshot() {
        val idA = uniqueId("iso-a")
        val idB = uniqueId("iso-b")
        try {
            await(runtime.createContext(idA))
            await(runtime.createContext(idB))

            val snapshot = await(runtime.listContexts())
            assertTrue(snapshot.contains(idA))
            assertTrue(snapshot.contains(idB))

            assertEquals("10", await(runtime.evaluate(idA, "let count = 10; var g = 'a'; count")))
            assertEquals("15", await(runtime.evaluate(idA, "count += 5; count")))
            assertEquals("\"undefined,undefined\"", await(runtime.evaluate(idB, "typeof count + ',' + typeof g")))
            assertEquals("99", await(runtime.evaluate(idB, "let count = 99; count")))
            assertEquals("15", await(runtime.evaluate(idA, "count")))

            await(runtime.destroyContext(idA))
            assertTrue("Previously captured snapshot must not mutate", snapshot.contains(idA))
            assertFalse(await(runtime.listContexts()).contains(idA))
            assertTrue(await(runtime.listContexts()).contains(idB))
        } finally {
            await(runtime.destroyContext(idA))
            await(runtime.destroyContext(idB))
        }
    }

    @Test
    fun destroyPreventsFurtherEvaluationAndRepeatedDestroyIsIdempotent() {
        val id = uniqueId("life")
        await(runtime.createContext(id))
        assertEquals("7", await(runtime.evaluate(id, "3 + 4")))

        await(runtime.destroyContext(id))
        await(runtime.destroyContext(id))
        await(runtime.destroyContext(uniqueId("never-created")))

        val err = expectFailure(runtime.evaluate(id, "1")) as QuickJSException
        assertEquals("CONTEXT_NOT_FOUND", err.errorCode)
        assertEquals("[CONTEXT_NOT_FOUND] ${err.bridgeMessage}", err.message)
    }

    @Test
    fun serializationPrimitivesObjectsArraysUnicodeUndefinedNullAndBigInt() {
        withContext("json") { id ->
            assertEquals("null", await(runtime.evaluate(id, "")))
            assertEquals("null", await(runtime.evaluate(id, "undefined")))
            assertEquals("null", await(runtime.evaluate(id, "null")))
            assertEquals("true", await(runtime.evaluate(id, "true")))
            assertEquals("false", await(runtime.evaluate(id, "false")))
            assertEquals("42", await(runtime.evaluate(id, "42")))
            assertEquals("-0.0", await(runtime.evaluate(id, "-0")))
            assertEquals("3.5", await(runtime.evaluate(id, "3.5")))
            assertEquals("\"héllo 🎵\"", await(runtime.evaluate(id, "'héllo 🎵'")))
            assertEquals("9007199254740993", await(runtime.evaluate(id, "9007199254740993n")))
            assertEquals(
                "-123456789012345678901234567890",
                await(runtime.evaluate(id, "-123456789012345678901234567890n")),
            )
            assertEquals(
                """{"a":1,"b":[true,null,"héllo 🎵"]}""",
                await(runtime.evaluate(id, "({a: 1, u: undefined, b: [true, undefined, 'héllo 🎵']})")),
            )
            assertEquals(
                """{"nested":{"ok":true}}""",
                await(runtime.evaluate(id, "({nested: {ok: true}})")),
            )
        }
    }

    @Test
    fun errorsInvalidIdsDuplicateIdAndLimits() {
        val id = uniqueId("errs")
        await(runtime.createContext(id))
        try {
            val dup = expectFailure(runtime.createContext(id)) as QuickJSException
            assertEquals("CONTEXT_ALREADY_EXISTS", dup.errorCode)
            assertEquals("[CONTEXT_ALREADY_EXISTS] Context already exists: $id", dup.message)
            assertEquals("Context already exists: $id", dup.bridgeMessage)

            val syntax = expectFailure(runtime.evaluate(id, "function ( {")) as QuickJSException
            assertEquals("JS_ERROR", syntax.errorCode)
            assertTrue(syntax.bridgeMessage.contains("SyntaxError"))
            assertEquals("[JS_ERROR] ${syntax.bridgeMessage}", syntax.message)

            val refErr = expectFailure(runtime.evaluate(id, "missingName")) as QuickJSException
            assertEquals("JS_ERROR", refErr.errorCode)
            assertTrue(refErr.bridgeMessage.contains("ReferenceError"))

            for (expr in listOf("NaN", "Infinity", "(function(){})", "Symbol('x')", "const c={}; c.s=c; c;", "({n: 1n})")) {
                val ser = expectFailure(runtime.evaluate(id, expr)) as QuickJSException
                assertEquals("Expected SERIALIZATION_ERROR for $expr", "SERIALIZATION_ERROR", ser.errorCode)
            }

            // Context remains usable after all errors.
            assertEquals("42", await(runtime.evaluate(id, "6 * 7")))
        } finally {
            await(runtime.destroyContext(id))
        }

        for (bad in listOf("", "   ", " padded", "a\u0000b")) {
            val e1 = expectFailure(runtime.createContext(bad)) as QuickJSException
            val e2 = expectFailure(runtime.evaluate(bad, "1")) as QuickJSException
            val e3 = expectFailure(runtime.destroyContext(bad)) as QuickJSException
            assertEquals("INVALID_ARGUMENT", e1.errorCode)
            assertEquals("INVALID_ARGUMENT", e2.errorCode)
            assertEquals("INVALID_ARGUMENT", e3.errorCode)
        }

        val missing = expectFailure(runtime.evaluate(uniqueId("missing"), "1")) as QuickJSException
        assertEquals("CONTEXT_NOT_FOUND", missing.errorCode)

        val cpuErr = expectFailure(
            runtime.createContext(uniqueId("cpu"), QuickJSContextConfig(cpuTimeLimitSeconds = 1.0)),
        )
        assertTrue(cpuErr is UnsupportedOperationException)

        withContext(
            "limits",
            QuickJSContextConfig(memoryLimitBytes = 512L * 1024L, maxStackBytes = 64L * 1024L),
        ) { limId ->
            val oom = expectFailure(
                runtime.evaluate(limId, "let s = 'a'; for (let i = 0; i < 25; i++) { s += s; } s.length"),
            ) as QuickJSException
            assertEquals("JS_ERROR", oom.errorCode)

            val so = expectFailure(runtime.evaluate(limId, "(function r() { return 1 + r(); })()")) as QuickJSException
            assertEquals("JS_STACK_OVERFLOW", so.errorCode)
        }
    }

    @Test
    fun unsupportedFutureMethodsFailExplicitly() {
        val id = uniqueId("unsupported")
        val err = expectFailure(runtime.executeFile(id, "/nonexistent.js"))
        assertTrue("executeFile should throw UnsupportedOperationException, got $err", err is UnsupportedOperationException)
    }

    companion object {
        private const val TIMEOUT_SEC = 10L
    }
}
