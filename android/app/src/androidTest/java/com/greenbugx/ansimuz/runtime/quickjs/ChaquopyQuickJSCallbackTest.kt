package com.greenbugx.ansimuz.runtime.quickjs

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenbugx.ansimuz.app.AnsimuzApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Permanent instrumentation tests verifying synchronous JavaScript-to-Kotlin
 * host callbacks end-to-end across QuickJS 1.19.4, Python, Chaquopy 17.2.0,
 * and [ChaquopyQuickJSRuntime].
 */
@RunWith(AndroidJUnit4::class)
class ChaquopyQuickJSCallbackTest {

    private val runtime: ChaquopyQuickJSRuntime
        get() = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AnsimuzApplication)
            .quickJsRuntime as ChaquopyQuickJSRuntime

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
    fun basicCallbackInvocationAndJsonBoundary() {
        withContext("cb-basic") { id ->
            val seenArgs = mutableListOf<String>()
            await(
                runtime.registerCallback(id, "echoArgs") { argsJson ->
                    seenArgs.add(argsJson)
                    """{"received":$argsJson,"label":"héllo 🎵","empty":null}"""
                },
            )
            await(
                runtime.registerCallback(id, "returnNull") { "null" },
            )
            await(
                runtime.registerCallback(id, "returnPrimitive") { "42" },
            )

            val result = await(
                runtime.evaluate(
                    id,
                    "echoArgs(1, true, null, undefined, 'héllo 🎵', {nested: [2, 3]})",
                ),
            )
            assertEquals(
                listOf("""[1,true,null,null,"héllo 🎵",{"nested":[2,3]}]"""),
                seenArgs,
            )
            assertEquals(
                """{"received":[1,true,null,null,"héllo 🎵",{"nested":[2,3]}],"label":"héllo 🎵","empty":null}""",
                result,
            )
            assertEquals("null", await(runtime.evaluate(id, "returnNull()")))
            assertEquals("42", await(runtime.evaluate(id, "returnPrimitive()")))

            // Unserializable JS arguments must fail in JS without invoking Kotlin.
            val invoked = AtomicBoolean(false)
            await(
                runtime.registerCallback(id, "noBadArg") {
                    invoked.set(true)
                    "null"
                },
            )
            val bigIntArgErr = expectFailure(runtime.evaluate(id, "noBadArg(1n)")) as QuickJSException
            assertEquals("JS_ERROR", bigIntArgErr.errorCode)
            assertFalse("Callback must not run for BigInt arg", invoked.get())

            val circularArgErr = expectFailure(
                runtime.evaluate(id, "const c = {}; c.self = c; noBadArg(c);"),
            ) as QuickJSException
            assertEquals("JS_ERROR", circularArgErr.errorCode)
            assertFalse("Callback must not run for circular arg", invoked.get())

            // Zero arguments serialize as empty JSON array.
            val zeroArgs = AtomicReference<String>()
            await(
                runtime.registerCallback(id, "noArgs") { argsJson ->
                    zeroArgs.set(argsJson)
                    "\"ok\""
                },
            )
            assertEquals("\"ok\"", await(runtime.evaluate(id, "noArgs()")))
            assertEquals("[]", zeroArgs.get())
        }
    }

    @Test
    fun invalidCallbackReturnJsonIsRejectedAndContextRemainsUsable() {
        withContext("cb-bad-ret") { id ->
            val nextReturn = AtomicReference("")
            await(runtime.registerCallback(id, "badReturn") { nextReturn.get() })

            for (badJson in listOf("", "{bad", "undefined", "NaN", "Infinity", "-Infinity")) {
                nextReturn.set(badJson)
                val err = expectFailure(runtime.evaluate(id, "badReturn()")) as QuickJSException
                assertEquals("Expected JS_ERROR for bad return '$badJson'", "JS_ERROR", err.errorCode)
                assertTrue("Error should mention invalid JSON for '$badJson': ${err.message}", err.bridgeMessage.contains("invalid JSON"))
            }

            // Context must remain usable and callback recovers with valid JSON.
            nextReturn.set("""{"ok":true}""")
            assertEquals("""{"ok":true}""", await(runtime.evaluate(id, "badReturn()")))
        }
    }

    @Test
    fun callbackContextIsolationAndIndependentSameName() {
        val idA = uniqueId("cb-iso-a")
        val idB = uniqueId("cb-iso-b")
        try {
            await(runtime.createContext(idA))
            await(runtime.createContext(idB))

            await(runtime.registerCallback(idA, "whoAmI") { "\"A\"" })
            assertEquals("\"A\"", await(runtime.evaluate(idA, "whoAmI()")))

            val missingInB = expectFailure(runtime.evaluate(idB, "whoAmI()")) as QuickJSException
            assertEquals("JS_ERROR", missingInB.errorCode)
            assertTrue(missingInB.bridgeMessage.contains("ReferenceError"))

            // Same callback name registered independently in context B.
            await(runtime.registerCallback(idB, "whoAmI") { "\"B\"" })
            assertEquals("\"A\"", await(runtime.evaluate(idA, "whoAmI()")))
            assertEquals("\"B\"", await(runtime.evaluate(idB, "whoAmI()")))

            await(runtime.unregisterCallback(idA, "whoAmI"))
            assertEquals("\"B\"", await(runtime.evaluate(idB, "whoAmI()")))
        } finally {
            await(runtime.destroyContext(idA))
            await(runtime.destroyContext(idB))
        }
    }

    @Test
    fun registrationValidationConflictsAndLifecycle() {
        val id = uniqueId("cb-reg")
        await(runtime.createContext(id))
        try {
            // Invalid names rejected.
            val invalidNames = listOf(
                "",
                "1startsWithDigit",
                "has-dash",
                "has space",
                "__ansimuz_internal",
                "__qjs_internal",
                "__py_internal",
                "function",
                "return",
                "eval",
                "globalThis",
                "__proto__",
                "constructor",
                "prototype",
                "toString",
                "a".repeat(129),
            )
            for (badName in invalidNames) {
                val err = expectFailure(runtime.registerCallback(id, badName) { "null" }) as QuickJSException
                assertEquals("Expected INVALID_ARGUMENT for '$badName'", "INVALID_ARGUMENT", err.errorCode)
            }

            // Internal dispatcher globals must not be exposed.
            assertEquals(
                "\"undefined,undefined\"",
                await(runtime.evaluate(id, "typeof __ansimuz_sync_dispatch + ',' + typeof __ansimuz_sync_init")),
            )

            // Existing JS global conflict rejected without overwriting it.
            val mathConflict = expectFailure(runtime.registerCallback(id, "Math") { "null" }) as QuickJSException
            assertEquals("CALLBACK_NAME_CONFLICT", mathConflict.errorCode)
            assertEquals("4", await(runtime.evaluate(id, "Math.sqrt(16)")))

            await(runtime.evaluate(id, "var userGlobal = 123;"))
            val userConflict = expectFailure(runtime.registerCallback(id, "userGlobal") { "null" }) as QuickJSException
            assertEquals("CALLBACK_NAME_CONFLICT", userConflict.errorCode)
            assertEquals("123", await(runtime.evaluate(id, "userGlobal")))

            // Duplicate registration rejected.
            await(runtime.registerCallback(id, "dupCb") { "1" })
            val dupErr = expectFailure(runtime.registerCallback(id, "dupCb") { "2" }) as QuickJSException
            assertEquals("CALLBACK_ALREADY_EXISTS", dupErr.errorCode)
            assertEquals("1", await(runtime.evaluate(id, "dupCb()")))

            // Saved stale reference throws after unregister.
            await(runtime.evaluate(id, "var savedRef = dupCb;"))
            await(runtime.unregisterCallback(id, "dupCb"))

            val afterUnreg = expectFailure(runtime.evaluate(id, "dupCb()")) as QuickJSException
            assertEquals("JS_ERROR", afterUnreg.errorCode)
            assertTrue(afterUnreg.bridgeMessage.contains("ReferenceError"))

            val staleRefErr = expectFailure(runtime.evaluate(id, "savedRef()")) as QuickJSException
            assertEquals("JS_ERROR", staleRefErr.errorCode)
            assertTrue(staleRefErr.bridgeMessage.contains("no longer registered"))

            // Unregistering unknown callback rejected.
            val unknownUnreg = expectFailure(runtime.unregisterCallback(id, "dupCb")) as QuickJSException
            assertEquals("CALLBACK_NOT_FOUND", unknownUnreg.errorCode)
        } finally {
            await(runtime.destroyContext(id))
        }

        // Nonexistent/destroyed context rejected.
        val regMissing = expectFailure(runtime.registerCallback(id, "afterDestroy") { "null" }) as QuickJSException
        assertEquals("CONTEXT_NOT_FOUND", regMissing.errorCode)
        val unregMissing = expectFailure(runtime.unregisterCallback(id, "afterDestroy")) as QuickJSException
        assertEquals("CONTEXT_NOT_FOUND", unregMissing.errorCode)

        // Recreated context can register the previously used callback name.
        withContext("cb-recreate") { freshId ->
            await(runtime.registerCallback(freshId, "dupCb") { "\"fresh\"" })
            assertEquals("\"fresh\"", await(runtime.evaluate(freshId, "dupCb()")))
        }
    }

    @Test
    fun unregisterAndDestroyReleaseRetainedCallbackReferences() {
        val id = uniqueId("cb-gc")
        await(runtime.createContext(id))
        try {
            var unregRef: WeakReference<QuickJSCallback>
            fun registerTemp(): WeakReference<QuickJSCallback> {
                val payload = ByteArray(1024) { 1 }
                val cb = object : QuickJSCallback {
                    private val marker = payload
                    override fun invoke(argumentsJson: String): String = "\"temp-${marker.size}\""
                }
                await(runtime.registerCallback(id, "tempCb", cb))
                assertEquals("\"temp-1024\"", await(runtime.evaluate(id, "tempCb()")))
                return WeakReference(cb)
            }
            unregRef = registerTemp()
            await(runtime.unregisterCallback(id, "tempCb"))
            awaitCleared(unregRef, "unregistered QuickJSCallback")

            fun registerForDestroy(): WeakReference<QuickJSCallback> {
                val payload = ByteArray(1024) { 2 }
                val cb = object : QuickJSCallback {
                    private val marker = payload
                    override fun invoke(argumentsJson: String): String = "\"ctx-${marker.size}\""
                }
                await(runtime.registerCallback(id, "ctxCb", cb))
                assertEquals("\"ctx-1024\"", await(runtime.evaluate(id, "ctxCb()")))
                return WeakReference(cb)
            }
            val destroyRef = registerForDestroy()
            await(runtime.destroyContext(id))
            awaitCleared(destroyRef, "QuickJSCallback on destroyed context")
        } finally {
            await(runtime.destroyContext(id))
        }
    }

    @Test
    fun callbackExceptionsPropagateCauseAndKeepContextUsable() {
        withContext("cb-err") { id ->
            val boom = IllegalArgumentException("bad-input-42")
            await(
                runtime.registerCallback(id, "failCb") {
                    throw boom
                },
            )

            // Catchable inside JavaScript with useful message.
            val caught = await(
                runtime.evaluate(id, "try { failCb(); 'nope'; } catch (e) { e.message; }"),
            )
            assertTrue("Expected JS-caught error message to include detail, got $caught", caught.contains("bad-input-42"))

            // Uncaught callback error retains original Kotlin cause.
            val uncaught = expectFailure(runtime.evaluate(id, "failCb()")) as QuickJSException
            assertEquals("JS_ERROR", uncaught.errorCode)
            assertTrue(uncaught.bridgeMessage.contains("IllegalArgumentException: bad-input-42"))
            assertEquals("[JS_ERROR] ${uncaught.bridgeMessage}", uncaught.message)
            assertSame("Original Kotlin cause should be preserved", boom, uncaught.cause)

            // Caught callback error followed by unrelated JS error must not attach stale cause.
            val unrelated = expectFailure(
                runtime.evaluate(id, "try { failCb(); } catch (e) {} definitelyNotDefined;"),
            ) as QuickJSException
            assertEquals("JS_ERROR", unrelated.errorCode)
            assertTrue(unrelated.bridgeMessage.contains("ReferenceError"))
            assertNull("Unrelated JS error must not carry stale callback cause", unrelated.cause)

            // Context stays usable.
            assertEquals("99", await(runtime.evaluate(id, "100 - 1")))
        }
    }

    @Test
    fun callbacksExecuteOnQuickJsThreadInQueueOrder() {
        withContext("cb-thread") { id ->
            val callbackThreads = mutableListOf<String>()
            val onMainThread = AtomicBoolean(false)
            val events = mutableListOf<String>()

            // Queue register -> evaluate -> unregister -> evaluate without awaiting between steps.
            val regFut = runtime.registerCallback(id, "recordThread") { argsJson ->
                callbackThreads.add(Thread.currentThread().name)
                if (Looper.getMainLooper().isCurrentThread) {
                    onMainThread.set(true)
                }
                events.add("cb:$argsJson")
                "\"recorded\""
            }
            val eval1Fut = runtime.evaluate(id, "recordThread('first')")
            val unregFut = runtime.unregisterCallback(id, "recordThread")
            val eval2Fut = runtime.evaluate(id, "typeof recordThread")

            await(regFut)
            assertEquals("\"recorded\"", await(eval1Fut))
            await(unregFut)
            assertEquals("\"undefined\"", await(eval2Fut))

            assertNotNull(callbackThreads.firstOrNull())
            assertEquals(listOf("ansimuz-quickjs"), callbackThreads)
            assertFalse("Callback must never execute on Android main thread", onMainThread.get())
            assertEquals(listOf("cb:[\"first\"]"), events)
        }
    }

    companion object {
        private const val TIMEOUT_SEC = 10L
    }
}
