"""QuickJS Python bridge for Chaquopy 17.2.0 on Android.

Milestone scope:
    Provides context creation, global JavaScript evaluation, context listing,
    synchronous and asynchronous host callbacks, Promise-aware asynchronous
    evaluation, bounded pending-job draining, evaluation cancellation, and
    idempotent context destruction using the installed ``quickjs`` 1.19.4
    Python package directly. File execution and CPU time limits remain out of
    scope.

Threading contract:
    This module creates no threads, event loops, or timers. All calls into the
    bridge and underlying QuickJS contexts must be serialized on a single
    dedicated background thread owned by the Kotlin runtime adapter.

Global state:
    The only mutable global state is the active context registry
    (``_contexts``), per-context callback and async state registries
    (``_callbacks``, ``_callback_handles``, ``_async_callbacks``,
    ``_async_handles``, ``_pending_requests``, ``_cancelled_requests``,
    ``_active_evaluations``, ``_current_eval_context``), and the lazily bound
    owner thread ID (``_owner_thread_id``). Importing this package does not
    bind an owner thread, import ``quickjs``, create contexts, or perform
    runtime initialization.

Thread ownership:
    The first public bridge operation binds ownership to the calling thread's
    identifier via Python's ``threading.get_ident()``. Subsequent calls from
    any other thread fail explicitly with ``RUNTIME_ERROR`` (or raise
    ``RuntimeError`` in ``list_contexts``) without touching any registry.
    Ownership is not reset when contexts are destroyed.

Callback naming policy:
    Synchronous and asynchronous callback names share the same identifier
    policy: valid ASCII identifiers matching ``^[A-Za-z_][A-Za-z0-9_]*$`` (at
    most 128 characters). Names starting with reserved internal prefixes
    (``__ansimuz_``, ``__qjs_``, ``__py_``), JavaScript syntax
    keywords/literals, and dangerous object/prototype property names (such as
    ``__proto__``, ``constructor``, ``prototype``, ``toString``) are rejected
    with ``INVALID_ARGUMENT``. Names colliding with an already-registered
    callback of the same kind return ``CALLBACK_ALREADY_EXISTS``. Names
    colliding with a callback of the other kind or an existing ``globalThis``
    property (own or inherited) return ``CALLBACK_NAME_CONFLICT``. Names,
    request IDs, and evaluation IDs are never interpolated into executable
    JavaScript source.

    Note: ECMAScript top-level ``let``/``const``/``class`` declarations live in
    the global lexical environment rather than as properties on ``globalThis``.
    They are not observable via ``name in globalThis`` without evaluating
    dynamic code, which this bridge intentionally avoids.

QuickJS 1.19.4 binding notes (verified on ARM64 Android device):
    - ``Context.set_time_limit`` is never called because the binding rejects
      JS-to-Python calls when a CPU time limit is set.
    - ``js_python_function_call`` in ``module.c`` does not call
      ``PyErr_Clear()`` when a Python callable raises. If JS catches the
      resulting ``InternalError`` (including inside ``new Promise`` or
      ``.then``), a dangling ``PyErr`` causes ``SystemError`` on primitive
      returns and a native ``SIGSEGV`` at ``object->runtime_data`` (+0x10) on
      object/Promise returns. Every Python callable exposed to QuickJS via
      ``add_callable`` therefore catches ``BaseException`` and never raises
      back into C.
    - ``python_to_quickjs`` truncates integers outside 32-bit signed range;
      values cross the Python/JS boundary as strings (JSON text, IDs, names).
    - ``Context.execute_pending_job()`` runs at most one microtask job per
      call, returning ``bool``. Draining is bounded by
      ``MAX_PENDING_JOBS_PER_DRAIN``. Neither QuickJS's C API nor the Python
      binding provides a way to clear queued jobs after hitting the limit.

JavaScript value representation:
    Successful evaluations return ``resultJson`` as RFC 8259 JSON text.
    - ``undefined`` and ``null``: both serialize as ``"null"``.
    - ``boolean``: ``"true"`` or ``"false"``.
    - finite ``number``: JSON number string.
    - ``NaN``, ``Infinity``, ``-Infinity``: rejected with
      ``SERIALIZATION_ERROR`` (top-level only; inside objects/arrays ECMAScript
      ``JSON.stringify`` emits ``null``).
    - ``BigInt``: top-level values serialize as exact JSON integer text;
      objects/arrays containing ``BigInt`` fail with ``SERIALIZATION_ERROR``.
    - ``string``: JSON string (``ensure_ascii=False``).
    - objects and arrays: serialized via ``Object.json()`` (sync) or
      ``JSON.stringify()`` (Promise fulfillment), honoring ECMAScript rules.
    - top-level functions, symbols, and modules: ``SERIALIZATION_ERROR``.
    - circular objects: ``SERIALIZATION_ERROR``.
    - Promise rejections containing ``Error`` (or error-like) objects extract
      ``name``, ``message``, and ``stack`` instead of ``JSON.stringify(err)``
      (which produces ``"{}"``).

Result envelopes (plain JSON-compatible dicts with no raw QuickJS objects):
    - ``create_context``: ``{"ok": True, "contextId": str}``
    - ``evaluate``: ``{"ok": True, "contextId": str, "resultJson": str}``
    - ``register_callback`` / ``register_async_callback``:
      ``{"ok": True, "contextId": str, "name": str}``
    - ``unregister_callback`` / ``unregister_async_callback``:
      ``{"ok": True, "contextId": str, "name": str, "unregistered": bool}``
    - ``start_async_eval``:
      ``{"ok": True, "contextId": str, "evaluationId": str, "settled": bool,
        "jobsExecuted": int, "settledEvaluation": dict | None}``
    - ``complete_async_callback``:
      ``{"ok": True, "contextId": str, "requestId": str, "completed": True,
        "jobsExecuted": int, "settledEvaluation": dict | None}``
    - ``cancel_async_eval``:
      ``{"ok": True, "contextId": str, "evaluationId": str, "cancelled": True,
        "cancelledRequests": int, "jobsExecuted": int,
        "drainErrorCode": str | None, "drainError": str | None}``
    - ``destroy_context``: ``{"ok": True, "contextId": str, "destroyed": bool}``
    - ``destroy_all_contexts``: ``{"ok": True, "destroyedCount": int}``
    - Error (any operation):
      ``{"ok": False, "errorCode": str, "error": str, "contextId": str | None}``
"""

from __future__ import annotations

import importlib
import json
import re
import threading
import uuid
from typing import Any

ERROR_INVALID_ARGUMENT = "INVALID_ARGUMENT"
ERROR_CONTEXT_ALREADY_EXISTS = "CONTEXT_ALREADY_EXISTS"
ERROR_CONTEXT_NOT_FOUND = "CONTEXT_NOT_FOUND"
ERROR_CALLBACK_ALREADY_EXISTS = "CALLBACK_ALREADY_EXISTS"
ERROR_CALLBACK_NOT_FOUND = "CALLBACK_NOT_FOUND"
ERROR_CALLBACK_NAME_CONFLICT = "CALLBACK_NAME_CONFLICT"
ERROR_REQUEST_NOT_FOUND = "REQUEST_NOT_FOUND"
ERROR_REQUEST_CANCELLED = "REQUEST_CANCELLED"
ERROR_EVALUATION_ALREADY_EXISTS = "EVALUATION_ALREADY_EXISTS"
ERROR_EVALUATION_BUSY = "EVALUATION_BUSY"
ERROR_EVALUATION_NOT_FOUND = "EVALUATION_NOT_FOUND"
ERROR_JOB_LIMIT_EXCEEDED = "JOB_LIMIT_EXCEEDED"
ERROR_JS_ERROR = "JS_ERROR"
ERROR_JS_STACK_OVERFLOW = "JS_STACK_OVERFLOW"
ERROR_SERIALIZATION_ERROR = "SERIALIZATION_ERROR"
ERROR_RUNTIME_ERROR = "RUNTIME_ERROR"

MAX_CALLBACK_NAME_LENGTH = 128
MAX_PENDING_JOBS_PER_DRAIN = 10_000
_MAX_CANCELLED_REQUEST_HISTORY = 1024
_CALLBACK_NAME_RE = re.compile(r"^[A-Za-z_][A-Za-z0-9_]*$")
_RESERVED_CALLBACK_PREFIXES = ("__ansimuz_", "__qjs_", "__py_")
_RESERVED_CALLBACK_NAMES = frozenset(
    {
        # JavaScript keywords, future reserved words, and literals
        "async",
        "await",
        "break",
        "case",
        "catch",
        "class",
        "const",
        "continue",
        "debugger",
        "default",
        "delete",
        "do",
        "else",
        "enum",
        "eval",
        "export",
        "extends",
        "false",
        "finally",
        "for",
        "function",
        "globalThis",
        "if",
        "implements",
        "import",
        "in",
        "Infinity",
        "instanceof",
        "interface",
        "let",
        "NaN",
        "new",
        "null",
        "package",
        "private",
        "protected",
        "public",
        "return",
        "static",
        "super",
        "switch",
        "this",
        "throw",
        "true",
        "try",
        "typeof",
        "undefined",
        "var",
        "void",
        "while",
        "with",
        "yield",
        # Dangerous Object.prototype / global property names
        "__defineGetter__",
        "__defineSetter__",
        "__lookupGetter__",
        "__lookupSetter__",
        "__proto__",
        "constructor",
        "hasOwnProperty",
        "isPrototypeOf",
        "propertyIsEnumerable",
        "prototype",
        "toLocaleString",
        "toString",
        "valueOf",
    }
)

_SYNC_DISPATCH_GLOBAL = "__ansimuz_sync_dispatch"
_SYNC_INIT_GLOBAL = "__ansimuz_sync_init"

_SYNC_BOOTSTRAP_JS = """
(() => {
    const dispatch = globalThis.__ansimuz_sync_dispatch;
    const init = globalThis.__ansimuz_sync_init;
    delete globalThis.__ansimuz_sync_dispatch;
    delete globalThis.__ansimuz_sync_init;

    const installed = new Set();
    const hasOwn = Object.prototype.hasOwnProperty;

    const isPresent = (name) => hasOwn.call(globalThis, name) || (name in globalThis);

    const install = (name) => {
        if (installed.has(name)) {
            return "CALLBACK_ALREADY_EXISTS";
        }
        if (isPresent(name)) {
            return "CALLBACK_NAME_CONFLICT";
        }
        const wrapper = function(...args) {
            if (!installed.has(name)) {
                throw new Error("Callback is no longer registered: " + name);
            }
            let argsJson;
            try {
                argsJson = JSON.stringify(args);
            } catch (err) {
                const msg = err && err.message ? String(err.message) : String(err);
                throw new TypeError("Failed to serialize arguments for callback '" + name + "': " + msg);
            }
            if (argsJson === undefined) {
                argsJson = "[]";
            }
            const responseJson = dispatch(name, argsJson);
            let response;
            try {
                response = JSON.parse(responseJson);
            } catch (err) {
                const msg = err && err.message ? String(err.message) : String(err);
                throw new Error("Invalid callback bridge response for '" + name + "': " + msg);
            }
            if (!response || response.ok !== true) {
                const message = response && typeof response.error === "string"
                    ? response.error
                    : "Callback failed: " + name;
                throw new Error(message);
            }
            if (!hasOwn.call(response, "valueJson")) {
                throw new Error("Invalid callback bridge response for '" + name + "': missing valueJson.");
            }
            try {
                return JSON.parse(response.valueJson);
            } catch (err) {
                const msg = err && err.message ? String(err.message) : String(err);
                throw new Error("Invalid JSON return value from callback '" + name + "': " + msg);
            }
        };
        Object.defineProperty(wrapper, "name", { value: name, configurable: true });
        Object.defineProperty(globalThis, name, {
            value: wrapper,
            writable: false,
            enumerable: false,
            configurable: true,
        });
        installed.add(name);
        return "OK";
    };

    const remove = (name) => {
        if (!installed.has(name)) {
            return false;
        }
        installed.delete(name);
        if (hasOwn.call(globalThis, name)) {
            delete globalThis[name];
        }
        return true;
    };

    const clearAll = () => {
        for (const name of Array.from(installed)) {
            remove(name);
        }
    };

    init(install, remove, clearAll);
})();
"""

_ASYNC_DISPATCH_GLOBAL = "__ansimuz_async_dispatch"
_ASYNC_SETTLE_GLOBAL = "__ansimuz_async_settle"
_ASYNC_INIT_GLOBAL = "__ansimuz_async_init"

_ASYNC_BOOTSTRAP_JS = """
(() => {
    const dispatch = globalThis.__ansimuz_async_dispatch;
    const onEvalSettled = globalThis.__ansimuz_async_settle;
    const init = globalThis.__ansimuz_async_init;
    delete globalThis.__ansimuz_async_dispatch;
    delete globalThis.__ansimuz_async_settle;
    delete globalThis.__ansimuz_async_init;

    const installed = new Set();
    const pending = new Map();
    const observedEvals = new Set();
    const hasOwn = Object.prototype.hasOwnProperty;

    const isPresent = (name) => hasOwn.call(globalThis, name) || (name in globalThis);

    const serializeValue = (value) => {
        if (value === undefined || value === null) {
            return { ok: true, valueJson: "null" };
        }
        const t = typeof value;
        if (t === "number") {
            if (!Number.isFinite(value)) {
                return {
                    ok: false,
                    errorCode: "SERIALIZATION_ERROR",
                    error: "JavaScript result is not JSON-serializable: non-finite number (" + String(value) + ").",
                };
            }
            return { ok: true, valueJson: JSON.stringify(value) };
        }
        if (t === "bigint") {
            return { ok: true, valueJson: value.toString() };
        }
        if (t === "function" || t === "symbol") {
            return {
                ok: false,
                errorCode: "SERIALIZATION_ERROR",
                error: "JavaScript result is not JSON-serializable (for example, a function, symbol, or module).",
            };
        }
        try {
            const json = JSON.stringify(value);
            if (json === undefined) {
                return {
                    ok: false,
                    errorCode: "SERIALIZATION_ERROR",
                    error: "JavaScript result is not JSON-serializable.",
                };
            }
            return { ok: true, valueJson: json };
        } catch (err) {
            const msg = err && err.message ? String(err.message) : String(err);
            return {
                ok: false,
                errorCode: "SERIALIZATION_ERROR",
                error: "Failed to serialize JavaScript result: " + msg,
            };
        }
    };

    const formatRejection = (reason) => {
        if (reason instanceof Error) {
            const name = typeof reason.name === "string" && reason.name ? reason.name : "Error";
            const message = typeof reason.message === "string" ? reason.message : "";
            const header = message ? (name + ": " + message) : name;
            const stack = typeof reason.stack === "string" && reason.stack ? ("\\n" + reason.stack) : "";
            return header + stack;
        }
        if (reason !== null && typeof reason === "object") {
            if (typeof reason.name === "string" || typeof reason.message === "string") {
                const name = typeof reason.name === "string" && reason.name ? reason.name : "Error";
                const message = typeof reason.message === "string" ? reason.message : "";
                const header = message ? (name + ": " + message) : name;
                const stack = typeof reason.stack === "string" && reason.stack ? ("\\n" + reason.stack) : "";
                return header + stack;
            }
            try {
                const json = JSON.stringify(reason);
                if (json !== undefined) {
                    return "Promise rejected with: " + json;
                }
            } catch (_) {
                // Fall through to String(reason).
            }
        }
        if (typeof reason === "string") {
            return reason;
        }
        if (reason === undefined) {
            return "Promise rejected with undefined";
        }
        if (reason === null) {
            return "Promise rejected with null";
        }
        if (typeof reason === "bigint") {
            return "Promise rejected with: " + reason.toString() + "n";
        }
        try {
            return "Promise rejected with: " + String(reason);
        } catch (_) {
            return "Promise rejected with unprintable value";
        }
    };

    const isThenable = (value) => {
        if (value === null || (typeof value !== "object" && typeof value !== "function")) {
            return false;
        }
        return typeof value.then === "function";
    };

    const install = (name) => {
        if (installed.has(name)) {
            return "CALLBACK_ALREADY_EXISTS";
        }
        if (isPresent(name)) {
            return "CALLBACK_NAME_CONFLICT";
        }
        const wrapper = function(...args) {
            if (!installed.has(name)) {
                return Promise.reject(new Error("Async callback is no longer registered: " + name));
            }
            let argsJson;
            try {
                argsJson = JSON.stringify(args);
            } catch (err) {
                const msg = err && err.message ? String(err.message) : String(err);
                return Promise.reject(
                    new TypeError("Failed to serialize arguments for async callback '" + name + "': " + msg)
                );
            }
            if (argsJson === undefined) {
                argsJson = "[]";
            }

            let resolveRef;
            let rejectRef;
            const promise = new Promise((resolve, reject) => {
                resolveRef = resolve;
                rejectRef = reject;
            });

            let responseJson;
            try {
                responseJson = dispatch(name, argsJson);
            } catch (err) {
                const msg = err && err.message ? String(err.message) : String(err);
                rejectRef(new Error(msg));
                return promise;
            }

            let response;
            try {
                response = JSON.parse(responseJson);
            } catch (err) {
                const msg = err && err.message ? String(err.message) : String(err);
                rejectRef(new Error("Invalid async callback bridge response for '" + name + "': " + msg));
                return promise;
            }

            if (!response || response.ok !== true) {
                const message = response && typeof response.error === "string"
                    ? response.error
                    : "Async callback failed: " + name;
                rejectRef(new Error(message));
                return promise;
            }

            const requestId = response.requestId;
            if (typeof requestId !== "string" || !requestId) {
                rejectRef(new Error("Invalid async callback bridge response for '" + name + "': missing requestId."));
                return promise;
            }

            pending.set(requestId, { resolve: resolveRef, reject: rejectRef });
            return promise;
        };
        Object.defineProperty(wrapper, "name", { value: name, configurable: true });
        Object.defineProperty(globalThis, name, {
            value: wrapper,
            writable: false,
            enumerable: false,
            configurable: true,
        });
        installed.add(name);
        return "OK";
    };

    const remove = (name) => {
        if (!installed.has(name)) {
            return false;
        }
        installed.delete(name);
        if (hasOwn.call(globalThis, name)) {
            delete globalThis[name];
        }
        return true;
    };

    const settlePending = (requestId, success, payloadJson) => {
        const entry = pending.get(requestId);
        if (!entry) {
            return "REQUEST_NOT_FOUND";
        }
        let parsed;
        try {
            parsed = JSON.parse(payloadJson);
        } catch (err) {
            const msg = err && err.message ? String(err.message) : String(err);
            return "INVALID_JSON:" + msg;
        }
        pending.delete(requestId);
        if (success) {
            entry.resolve(parsed);
        } else {
            if (
                parsed !== null &&
                typeof parsed === "object" &&
                !Array.isArray(parsed) &&
                typeof parsed.message === "string"
            ) {
                const err = new Error(parsed.message);
                if (typeof parsed.name === "string" && parsed.name) {
                    err.name = parsed.name;
                }
                entry.reject(err);
            } else if (typeof parsed === "string") {
                entry.reject(new Error(parsed));
            } else {
                entry.reject(parsed);
            }
        }
        return "OK";
    };

    const rejectPending = (requestId, message) => {
        const entry = pending.get(requestId);
        if (!entry) {
            return false;
        }
        pending.delete(requestId);
        entry.reject(new Error(message));
        return true;
    };

    const observePromise = (value, evaluationId) => {
        observedEvals.add(evaluationId);
        let promise;
        try {
            promise = Promise.resolve(value);
        } catch (err) {
            observedEvals.delete(evaluationId);
            const isStack = err instanceof RangeError && /stack/i.test(String(err.message));
            onEvalSettled(
                evaluationId,
                false,
                isStack ? "JS_STACK_OVERFLOW" : "JS_ERROR",
                formatRejection(err)
            );
            return;
        }
        promise.then(
            (resolved) => {
                if (!observedEvals.delete(evaluationId)) {
                    return;
                }
                const ser = serializeValue(resolved);
                if (ser.ok) {
                    onEvalSettled(evaluationId, true, "", ser.valueJson);
                } else {
                    onEvalSettled(evaluationId, false, ser.errorCode, ser.error);
                }
            },
            (reason) => {
                if (!observedEvals.delete(evaluationId)) {
                    return;
                }
                onEvalSettled(evaluationId, false, "JS_ERROR", formatRejection(reason));
            }
        );
    };

    const detachEval = (evaluationId) => observedEvals.delete(evaluationId);

    const clearAll = () => {
        for (const name of Array.from(installed)) {
            remove(name);
        }
        observedEvals.clear();
        pending.clear();
    };

    init(install, remove, settlePending, rejectPending, isThenable, observePromise, detachEval, clearAll);
})();
"""

# Active context registry. Access must be serialized by the caller's single thread.
_contexts: dict[str, Any] = {}
# Per-context synchronous callback registries (context_id -> {name -> callback}).
_callbacks: dict[str, dict[str, Any]] = {}
# Per-context JS installer/remover handles ({install, remove, clearAll}).
_callback_handles: dict[str, dict[str, Any]] = {}
# Per-context asynchronous callback registries (context_id -> {name -> callback}).
_async_callbacks: dict[str, dict[str, Any]] = {}
# Per-context async JS handles ({install, remove, settlePending, rejectPending,
# isThenable, observePromise, detachEval, clearAll}).
_async_handles: dict[str, dict[str, Any]] = {}
# Per-context pending async callback requests:
# context_id -> {request_id -> {"callbackName": str, "evaluationId": str | None}}.
_pending_requests: dict[str, dict[str, dict[str, Any]]] = {}
# Bounded insertion-ordered history of cancelled request IDs per context.
_cancelled_requests: dict[str, dict[str, None]] = {}
# Per-context active top-level async evaluation (one at a time per context).
_active_evaluations: dict[str, dict[str, Any]] = {}
# Active evaluation ID scoped to the currently running eval/drain on each context.
_current_eval_context: dict[str, str | None] = {}

# Lazily bound on the first public bridge call; never reset on context destruction.
_owner_lock = threading.Lock()
_owner_thread_id: int | None = None


def _check_owner_thread() -> str | None:
    global _owner_thread_id
    current_id = threading.get_ident()
    owner_id = _owner_thread_id
    if owner_id is None:
        with _owner_lock:
            if _owner_thread_id is None:
                _owner_thread_id = current_id
                return None
            owner_id = _owner_thread_id
    if current_id != owner_id:
        current_name = threading.current_thread().name
        return (
            f"QuickJS bridge accessed from thread {current_id} ({current_name}); "
            f"owned by thread {owner_id}."
        )
    return None


def _load_quickjs() -> Any:
    return importlib.import_module("quickjs")


def _safe_context_id(context_id: Any) -> str | None:
    return context_id if isinstance(context_id, str) else None


def _error(
    error_code: str,
    message: str,
    context_id: Any = None,
) -> dict[str, Any]:
    return {
        "ok": False,
        "errorCode": error_code,
        "error": message,
        "contextId": _safe_context_id(context_id),
    }


def _validate_identifier(value: Any, field_name: str) -> str | None:
    if not isinstance(value, str):
        return f"{field_name} must be a string."
    if not value.strip():
        return f"{field_name} must not be empty or whitespace-only."
    if value != value.strip():
        return f"{field_name} must not have leading or trailing whitespace."
    if "\x00" in value:
        return f"{field_name} must not contain null characters."
    return None


def _validate_context_id(context_id: Any) -> str | None:
    return _validate_identifier(context_id, "context_id")


def _validate_json_payload(payload_json: Any, field_name: str) -> str | None:
    if type(payload_json) is not str:
        return f"{field_name} must be a JSON string, got {type(payload_json).__name__}."
    if "\x00" in payload_json:
        return f"{field_name} must not contain null characters."
    try:
        json.loads(payload_json, parse_constant=_reject_non_finite_json)
    except (ValueError, TypeError) as exc:
        return f"{field_name} is invalid JSON: {_format_exception_message(exc)}"
    return None


def _validate_positive_int_limit(value: Any, name: str) -> str | None:
    if value is None:
        return None
    if isinstance(value, bool) or not isinstance(value, int):
        return f"{name} must be a positive integer or None."
    if value <= 0:
        return f"{name} must be greater than zero."
    return None


def _validate_source(source: Any) -> str | None:
    if not isinstance(source, str):
        return "source must be a string."
    if "\x00" in source:
        return "source must not contain null characters."
    return None


def _validate_callback_name(name: Any) -> str | None:
    if not isinstance(name, str):
        return "callback name must be a string."
    if not name:
        return "callback name must not be empty."
    if len(name) > MAX_CALLBACK_NAME_LENGTH:
        return f"callback name must not exceed {MAX_CALLBACK_NAME_LENGTH} characters."
    if _CALLBACK_NAME_RE.match(name) is None:
        return "callback name must match ^[A-Za-z_][A-Za-z0-9_]*$."
    if any(name.startswith(prefix) for prefix in _RESERVED_CALLBACK_PREFIXES):
        return f"callback name uses a reserved internal prefix: {name}"
    if name in _RESERVED_CALLBACK_NAMES:
        return f"callback name is reserved: {name}"
    return None


def _reject_non_finite_json(token: str) -> Any:
    raise ValueError(f"Non-finite JSON constant is not allowed: {token}")


def _dispatch_error_json(message: str) -> str:
    return json.dumps(
        {"ok": False, "error": message},
        ensure_ascii=False,
        allow_nan=False,
    )


def _dispatch_sync_callback(
    context_id: str,
    name: Any,
    arguments_json: Any,
) -> str:
    try:
        thread_error = _check_owner_thread()
        if thread_error is not None:
            return _dispatch_error_json(thread_error)

        if not isinstance(name, str):
            return _dispatch_error_json("Callback name must be a string.")
        if not isinstance(arguments_json, str):
            return _dispatch_error_json(
                f"Callback '{name}' received non-string arguments payload."
            )

        context_callbacks = _callbacks.get(context_id)
        callback = context_callbacks.get(name) if context_callbacks is not None else None
        if callback is None:
            return _dispatch_error_json(f"Callback is not registered: {name}")

        try:
            parsed_args = json.loads(arguments_json, parse_constant=_reject_non_finite_json)
        except (ValueError, TypeError) as exc:
            return _dispatch_error_json(
                f"Invalid JSON arguments for callback '{name}': {_format_exception_message(exc)}"
            )
        if not isinstance(parsed_args, list):
            return _dispatch_error_json(
                f"Arguments for callback '{name}' must be a JSON array."
            )

        try:
            result_json = callback.invoke(arguments_json)
        except Exception as exc:
            return _dispatch_error_json(_format_exception_message(exc))

        if type(result_json) is not str:
            return _dispatch_error_json(
                f"Callback '{name}' must return a JSON string, got {type(result_json).__name__}."
            )
        try:
            json.loads(result_json, parse_constant=_reject_non_finite_json)
        except (ValueError, TypeError) as exc:
            return _dispatch_error_json(
                f"Callback '{name}' returned invalid JSON: {_format_exception_message(exc)}"
            )

        return json.dumps(
            {"ok": True, "valueJson": result_json},
            ensure_ascii=False,
            allow_nan=False,
        )
    except BaseException as exc:
        # Never allow a Python exception to escape js_python_function_call:
        # quickjs-android module.c omits PyErr_Clear(), which can cause
        # SystemError or a native SIGSEGV if JS catches the exception.
        return _dispatch_error_json(_format_base_exception_message(exc))


def _allocate_request_id(context_id: str) -> str:
    pending = _pending_requests.get(context_id)
    cancelled = _cancelled_requests.get(context_id)
    while True:
        candidate = uuid.uuid4().hex
        if pending is not None and candidate in pending:
            continue
        if cancelled is not None and candidate in cancelled:
            continue
        return candidate


def _record_cancelled_request(context_id: str, request_id: str) -> None:
    history = _cancelled_requests.get(context_id)
    if history is None:
        history = {}
        _cancelled_requests[context_id] = history
    history[request_id] = None
    while len(history) > _MAX_CANCELLED_REQUEST_HISTORY:
        oldest = next(iter(history))
        history.pop(oldest, None)


def _detach_eval_requests(context_id: str, evaluation_id: str) -> None:
    pending = _pending_requests.get(context_id)
    if pending is None:
        return
    for entry in pending.values():
        if entry.get("evaluationId") == evaluation_id:
            entry["evaluationId"] = None


def _dispatch_async_callback(
    context_id: str,
    name: Any,
    arguments_json: Any,
) -> str:
    request_id: str | None = None
    try:
        thread_error = _check_owner_thread()
        if thread_error is not None:
            return _dispatch_error_json(thread_error)

        if not isinstance(name, str):
            return _dispatch_error_json("Async callback name must be a string.")
        if not isinstance(arguments_json, str):
            return _dispatch_error_json(
                f"Async callback '{name}' received non-string arguments payload."
            )

        context_callbacks = _async_callbacks.get(context_id)
        callback = context_callbacks.get(name) if context_callbacks is not None else None
        if callback is None:
            return _dispatch_error_json(f"Async callback is not registered: {name}")

        try:
            parsed_args = json.loads(arguments_json, parse_constant=_reject_non_finite_json)
        except (ValueError, TypeError) as exc:
            return _dispatch_error_json(
                f"Invalid JSON arguments for async callback '{name}': {_format_exception_message(exc)}"
            )
        if not isinstance(parsed_args, list):
            return _dispatch_error_json(
                f"Arguments for async callback '{name}' must be a JSON array."
            )

        request_id = _allocate_request_id(context_id)
        pending = _pending_requests.get(context_id)
        if pending is None:
            pending = {}
            _pending_requests[context_id] = pending
        eval_id = _current_eval_context.get(context_id)
        pending[request_id] = {
            "callbackName": name,
            "evaluationId": eval_id,
        }

        try:
            callback.invoke(request_id, arguments_json)
        except BaseException as exc:
            # Remove the pending record so failed invocations never leak state.
            pending_map = _pending_requests.get(context_id)
            if pending_map is not None:
                pending_map.pop(request_id, None)
                if not pending_map:
                    _pending_requests.pop(context_id, None)
            request_id = None
            return _dispatch_error_json(_format_base_exception_message(exc))

        return json.dumps(
            {"ok": True, "requestId": request_id},
            ensure_ascii=False,
            allow_nan=False,
        )
    except BaseException as exc:
        if request_id is not None:
            pending_map = _pending_requests.get(context_id)
            if pending_map is not None:
                pending_map.pop(request_id, None)
                if not pending_map:
                    _pending_requests.pop(context_id, None)
        return _dispatch_error_json(_format_base_exception_message(exc))


def _on_eval_settled(
    context_id: str,
    evaluation_id: Any,
    ok: Any,
    error_code: Any,
    payload: Any,
) -> None:
    try:
        if _check_owner_thread() is not None:
            return
        if not isinstance(evaluation_id, str):
            return
        active = _active_evaluations.get(context_id)
        if active is None:
            return
        if active.get("evaluationId") != evaluation_id:
            return
        if active.get("cancelled") or active.get("settled"):
            return

        if ok is True:
            if type(payload) is not str:
                active["settled"] = True
                active["result"] = {
                    "ok": False,
                    "errorCode": ERROR_SERIALIZATION_ERROR,
                    "error": "Promise fulfilled with non-string JSON payload.",
                    "contextId": context_id,
                    "evaluationId": evaluation_id,
                }
                return
            json_err = _validate_json_payload(payload, "resultJson")
            if json_err is not None:
                active["settled"] = True
                active["result"] = {
                    "ok": False,
                    "errorCode": ERROR_SERIALIZATION_ERROR,
                    "error": json_err,
                    "contextId": context_id,
                    "evaluationId": evaluation_id,
                }
                return
            active["settled"] = True
            active["result"] = {
                "ok": True,
                "contextId": context_id,
                "evaluationId": evaluation_id,
                "resultJson": payload,
            }
        else:
            code = error_code if isinstance(error_code, str) and error_code else ERROR_JS_ERROR
            message = payload if isinstance(payload, str) and payload else "Promise rejected."
            active["settled"] = True
            active["result"] = {
                "ok": False,
                "errorCode": code,
                "error": message,
                "contextId": context_id,
                "evaluationId": evaluation_id,
            }
    except BaseException:
        # Never escape js_python_function_call (see module docstring).
        return


def _ensure_callback_handles(context_id: str, context: Any) -> dict[str, Any]:
    existing = _callback_handles.get(context_id)
    if existing is not None:
        return existing

    captured: dict[str, Any] = {}

    def _capture(install_fn: Any, remove_fn: Any, clear_all_fn: Any) -> None:
        try:
            captured["install"] = install_fn
            captured["remove"] = remove_fn
            captured["clearAll"] = clear_all_fn
        except BaseException:
            return

    def _dispatcher(name: Any, arguments_json: Any) -> str:
        return _dispatch_sync_callback(context_id, name, arguments_json)

    context.add_callable(_SYNC_DISPATCH_GLOBAL, _dispatcher)
    context.add_callable(_SYNC_INIT_GLOBAL, _capture)
    try:
        context.eval(_SYNC_BOOTSTRAP_JS)
    except Exception:
        captured.clear()
        raise

    if not {"install", "remove", "clearAll"}.issubset(captured.keys()):
        captured.clear()
        raise RuntimeError("Failed to initialize synchronous callback dispatcher.")

    _callback_handles[context_id] = captured
    return captured


def _ensure_async_handles(context_id: str, context: Any) -> dict[str, Any]:
    existing = _async_handles.get(context_id)
    if existing is not None:
        return existing

    captured: dict[str, Any] = {}
    required_keys = {
        "install",
        "remove",
        "settlePending",
        "rejectPending",
        "isThenable",
        "observePromise",
        "detachEval",
        "clearAll",
    }

    def _capture(
        install_fn: Any,
        remove_fn: Any,
        settle_pending_fn: Any,
        reject_pending_fn: Any,
        is_thenable_fn: Any,
        observe_promise_fn: Any,
        detach_eval_fn: Any,
        clear_all_fn: Any,
    ) -> None:
        try:
            captured["install"] = install_fn
            captured["remove"] = remove_fn
            captured["settlePending"] = settle_pending_fn
            captured["rejectPending"] = reject_pending_fn
            captured["isThenable"] = is_thenable_fn
            captured["observePromise"] = observe_promise_fn
            captured["detachEval"] = detach_eval_fn
            captured["clearAll"] = clear_all_fn
        except BaseException:
            return

    def _dispatcher(name: Any, arguments_json: Any) -> str:
        return _dispatch_async_callback(context_id, name, arguments_json)

    def _settle(evaluation_id: Any, ok: Any, error_code: Any, payload: Any) -> None:
        _on_eval_settled(context_id, evaluation_id, ok, error_code, payload)

    context.add_callable(_ASYNC_DISPATCH_GLOBAL, _dispatcher)
    context.add_callable(_ASYNC_SETTLE_GLOBAL, _settle)
    context.add_callable(_ASYNC_INIT_GLOBAL, _capture)
    try:
        context.eval(_ASYNC_BOOTSTRAP_JS)
    except Exception:
        captured.clear()
        raise

    if not required_keys.issubset(captured.keys()):
        captured.clear()
        raise RuntimeError("Failed to initialize asynchronous callback dispatcher.")

    _async_handles[context_id] = captured
    return captured


def _format_exception_message(exc: Exception) -> str:
    text = str(exc).strip()
    if text:
        return text
    return type(exc).__name__


def _format_base_exception_message(exc: BaseException) -> str:
    text = str(exc).strip()
    if text:
        return text
    return type(exc).__name__


def _drain_pending_jobs(
    qjs: Any,
    context: Any,
    context_id: str,
    max_jobs: int = MAX_PENDING_JOBS_PER_DRAIN,
) -> dict[str, Any]:
    """Execute queued QuickJS Promise jobs until empty or ``max_jobs`` is reached."""
    jobs = 0
    while True:
        if jobs >= max_jobs:
            return {
                "ok": False,
                "errorCode": ERROR_JOB_LIMIT_EXCEEDED,
                "error": (
                    f"Pending JavaScript job limit exceeded ({max_jobs} jobs) "
                    f"in context '{context_id}'."
                ),
                "jobsExecuted": jobs,
            }
        try:
            ran = context.execute_pending_job()
        except qjs.StackOverflow as exc:
            return {
                "ok": False,
                "errorCode": ERROR_JS_STACK_OVERFLOW,
                "error": _format_exception_message(exc),
                "jobsExecuted": jobs,
            }
        except qjs.JSException as exc:
            return {
                "ok": False,
                "errorCode": ERROR_JS_ERROR,
                "error": _format_exception_message(exc),
                "jobsExecuted": jobs,
            }
        except Exception as exc:
            return {
                "ok": False,
                "errorCode": ERROR_RUNTIME_ERROR,
                "error": f"Unexpected pending job error: {_format_exception_message(exc)}",
                "jobsExecuted": jobs,
            }
        if not ran:
            return {
                "ok": True,
                "jobsExecuted": jobs,
            }
        jobs += 1


def _release_context(context: Any) -> None:
    # _quickjs.Context has no close() method
    # resources are released in runtime_dealloc once Python drops
    # the final reference. Running gc()  first breaks QuickJS-internal
    # cycles before releasing the reference.
    try:
        context.gc()
    except Exception:
        pass


def _serialize_result(
    qjs: Any,
    result: Any,
    context_id: str,
) -> dict[str, Any]:
    if isinstance(result, qjs.Object):
        try:
            serialized = result.json()
        except qjs.StackOverflow as exc:
            return _error(
                ERROR_JS_STACK_OVERFLOW,
                _format_exception_message(exc),
                context_id,
            )
        except qjs.JSException as exc:
            return _error(
                ERROR_SERIALIZATION_ERROR,
                f"Failed to serialize JavaScript result: {_format_exception_message(exc)}",
                context_id,
            )
        except Exception as exc:
            return _error(
                ERROR_RUNTIME_ERROR,
                f"Unexpected error serializing JavaScript result: {_format_exception_message(exc)}",
                context_id,
            )

        if serialized is None:
            return _error(
                ERROR_SERIALIZATION_ERROR,
                "JavaScript result is not JSON-serializable (for example, a function, symbol, or module).",
                context_id,
            )
        if not isinstance(serialized, str):
            return _error(
                ERROR_SERIALIZATION_ERROR,
                f"Unexpected JSON serialization result type: {type(serialized).__name__}.",
                context_id,
            )
        return {
            "ok": True,
            "contextId": context_id,
            "resultJson": serialized,
        }

    if result is None or isinstance(result, (bool, int, float, str)):
        try:
            serialized = json.dumps(result, ensure_ascii=False, allow_nan=False)
        except (ValueError, TypeError) as exc:
            return _error(
                ERROR_SERIALIZATION_ERROR,
                f"JavaScript result is not JSON-serializable: {_format_exception_message(exc)}",
                context_id,
            )
        return {
            "ok": True,
            "contextId": context_id,
            "resultJson": serialized,
        }

    return _error(
        ERROR_SERIALIZATION_ERROR,
        f"Unsupported QuickJS return type: {type(result).__name__}.",
        context_id,
    )


def create_context(
    context_id: str,
    memory_limit_bytes: int | None = None,
    max_stack_bytes: int | None = None,
) -> dict[str, Any]:
    """Create and register an isolated QuickJS context.

    Never enables CPU time limits (``set_time_limit``) due to the binding's
    restriction on JS-to-Python callbacks when a time limit is active.
    """
    thread_error = _check_owner_thread()
    if thread_error is not None:
        return _error(ERROR_RUNTIME_ERROR, thread_error, context_id)

    id_error = _validate_context_id(context_id)
    if id_error is not None:
        return _error(ERROR_INVALID_ARGUMENT, id_error, context_id)

    mem_error = _validate_positive_int_limit(memory_limit_bytes, "memory_limit_bytes")
    if mem_error is not None:
        return _error(ERROR_INVALID_ARGUMENT, mem_error, context_id)

    stack_error = _validate_positive_int_limit(max_stack_bytes, "max_stack_bytes")
    if stack_error is not None:
        return _error(ERROR_INVALID_ARGUMENT, stack_error, context_id)

    if context_id in _contexts:
        return _error(
            ERROR_CONTEXT_ALREADY_EXISTS,
            f"Context already exists: {context_id}",
            context_id,
        )

    try:
        qjs = _load_quickjs()
    except Exception as exc:
        return _error(
            ERROR_RUNTIME_ERROR,
            f"Failed to import quickjs: {_format_exception_message(exc)}",
            context_id,
        )

    context: Any = None
    try:
        context = qjs.Context()
        if memory_limit_bytes is not None:
            context.set_memory_limit(memory_limit_bytes)
        if max_stack_bytes is not None:
            context.set_max_stack_size(max_stack_bytes)
    except Exception as exc:
        if context is not None:
            _release_context(context)
            del context
        return _error(
            ERROR_RUNTIME_ERROR,
            f"Failed to create QuickJS context: {_format_exception_message(exc)}",
            context_id,
        )

    _contexts[context_id] = context
    return {
        "ok": True,
        "contextId": context_id,
    }


def evaluate(context_id: str, source: str) -> dict[str, Any]:
    """Evaluate JavaScript source in the global scope of a registered context."""
    thread_error = _check_owner_thread()
    if thread_error is not None:
        return _error(ERROR_RUNTIME_ERROR, thread_error, context_id)

    id_error = _validate_context_id(context_id)
    if id_error is not None:
        return _error(ERROR_INVALID_ARGUMENT, id_error, context_id)

    source_error = _validate_source(source)
    if source_error is not None:
        return _error(ERROR_INVALID_ARGUMENT, source_error, context_id)

    context = _contexts.get(context_id)
    if context is None:
        return _error(
            ERROR_CONTEXT_NOT_FOUND,
            f"Context not found: {context_id}",
            context_id,
        )

    try:
        qjs = _load_quickjs()
    except Exception as exc:
        return _error(
            ERROR_RUNTIME_ERROR,
            f"Failed to import quickjs: {_format_exception_message(exc)}",
            context_id,
        )

    result: Any = None
    try:
        result = context.eval(source)
    except qjs.StackOverflow as exc:
        return _error(
            ERROR_JS_STACK_OVERFLOW,
            _format_exception_message(exc),
            context_id,
        )
    except qjs.JSException as exc:
        return _error(
            ERROR_JS_ERROR,
            _format_exception_message(exc),
            context_id,
        )
    except Exception as exc:
        return _error(
            ERROR_RUNTIME_ERROR,
            f"Unexpected QuickJS evaluation error: {_format_exception_message(exc)}",
            context_id,
        )

    try:
        return _serialize_result(qjs, result, context_id)
    finally:
        # Ensure any _quickjs.Object reference is dropped before returning.
        del result


def _release_context_state(context_id: str, context: Any) -> None:
    # Clear evaluation and request tracking state first.
    _current_eval_context.pop(context_id, None)
    active = _active_evaluations.pop(context_id, None)
    if active is not None:
        active.clear()
        del active

    pending = _pending_requests.pop(context_id, None)
    if pending is not None:
        pending.clear()
        del pending

    cancelled = _cancelled_requests.pop(context_id, None)
    if cancelled is not None:
        cancelled.clear()
        del cancelled

    # Clear retained Kotlin callback references before releasing the context.
    callbacks = _callbacks.pop(context_id, None)
    if callbacks is not None:
        callbacks.clear()
        del callbacks

    async_callbacks = _async_callbacks.pop(context_id, None)
    if async_callbacks is not None:
        async_callbacks.clear()
        del async_callbacks

    # Clear installed JS wrappers and Promise resolvers and drop all
    # _quickjs.Object handle refs before running gc() and releasing the
    # final Context reference.
    handles = _callback_handles.pop(context_id, None)
    if handles is not None:
        clear_all = handles.get("clearAll")
        if clear_all is not None:
            try:
                clear_all()
            except Exception:
                pass
        handles.clear()
        del handles

    async_handles = _async_handles.pop(context_id, None)
    if async_handles is not None:
        clear_all = async_handles.get("clearAll")
        if clear_all is not None:
            try:
                clear_all()
            except Exception:
                pass
        async_handles.clear()
        del async_handles

    _release_context(context)


def register_callback(
    context_id: str,
    name: str,
    callback: Any,
) -> dict[str, Any]:
    """Register a synchronous host callback on a single QuickJS context."""
    thread_error = _check_owner_thread()
    if thread_error is not None:
        return _error(ERROR_RUNTIME_ERROR, thread_error, context_id)

    id_error = _validate_context_id(context_id)
    if id_error is not None:
        return _error(ERROR_INVALID_ARGUMENT, id_error, context_id)

    name_error = _validate_callback_name(name)
    if name_error is not None:
        return _error(ERROR_INVALID_ARGUMENT, name_error, context_id)

    if callback is None or not callable(getattr(callback, "invoke", None)):
        return _error(
            ERROR_INVALID_ARGUMENT,
            "callback must provide a callable invoke(arguments_json) method.",
            context_id,
        )

    context = _contexts.get(context_id)
    if context is None:
        return _error(
            ERROR_CONTEXT_NOT_FOUND,
            f"Context not found: {context_id}",
            context_id,
        )

    context_callbacks = _callbacks.get(context_id)
    if context_callbacks is not None and name in context_callbacks:
        return _error(
            ERROR_CALLBACK_ALREADY_EXISTS,
            f"Callback already registered in context '{context_id}': {name}",
            context_id,
        )

    async_callbacks = _async_callbacks.get(context_id)
    if async_callbacks is not None and name in async_callbacks:
        return _error(
            ERROR_CALLBACK_NAME_CONFLICT,
            f"Callback name conflicts with an existing async callback in context '{context_id}': {name}",
            context_id,
        )

    try:
        handles = _ensure_callback_handles(context_id, context)
        status = handles["install"](name)
    except Exception as exc:
        return _error(
            ERROR_RUNTIME_ERROR,
            f"Failed to register callback '{name}': {_format_exception_message(exc)}",
            context_id,
        )

    if status == "CALLBACK_ALREADY_EXISTS":
        return _error(
            ERROR_CALLBACK_ALREADY_EXISTS,
            f"Callback already registered in context '{context_id}': {name}",
            context_id,
        )
    if status == "CALLBACK_NAME_CONFLICT":
        return _error(
            ERROR_CALLBACK_NAME_CONFLICT,
            f"Callback name conflicts with an existing JavaScript global: {name}",
            context_id,
        )
    if status != "OK":
        return _error(
            ERROR_RUNTIME_ERROR,
            f"Unexpected callback install status for '{name}': {status}",
            context_id,
        )

    if context_callbacks is None:
        context_callbacks = {}
        _callbacks[context_id] = context_callbacks
    context_callbacks[name] = callback
    return {
        "ok": True,
        "contextId": context_id,
        "name": name,
    }


def unregister_callback(
    context_id: str,
    name: str,
) -> dict[str, Any]:
    """Unregister a synchronous host callback and release its reference."""
    thread_error = _check_owner_thread()
    if thread_error is not None:
        return _error(ERROR_RUNTIME_ERROR, thread_error, context_id)

    id_error = _validate_context_id(context_id)
    if id_error is not None:
        return _error(ERROR_INVALID_ARGUMENT, id_error, context_id)

    name_error = _validate_callback_name(name)
    if name_error is not None:
        return _error(ERROR_INVALID_ARGUMENT, name_error, context_id)

    context = _contexts.get(context_id)
    if context is None:
        return _error(
            ERROR_CONTEXT_NOT_FOUND,
            f"Context not found: {context_id}",
            context_id,
        )

    context_callbacks = _callbacks.get(context_id)
    callback = context_callbacks.pop(name, None) if context_callbacks is not None else None
    if callback is None:
        return _error(
            ERROR_CALLBACK_NOT_FOUND,
            f"Callback is not registered in context '{context_id}': {name}",
            context_id,
        )
    if context_callbacks is not None and not context_callbacks:
        _callbacks.pop(context_id, None)

    handles = _callback_handles.get(context_id)
    if handles is not None:
        remove_fn = handles.get("remove")
        if remove_fn is not None:
            try:
                remove_fn(name)
            except Exception as exc:
                del callback
                return _error(
                    ERROR_RUNTIME_ERROR,
                    f"Failed to remove JavaScript wrapper for callback '{name}': {_format_exception_message(exc)}",
                    context_id,
                )

    del callback
    return {
        "ok": True,
        "contextId": context_id,
        "name": name,
        "unregistered": True,
    }


def register_async_callback(
    context_id: str,
    name: str,
    callback: Any,
) -> dict[str, Any]:
    """Register an asynchronous host callback on a single QuickJS context."""
    thread_error = _check_owner_thread()
    if thread_error is not None:
        return _error(ERROR_RUNTIME_ERROR, thread_error, context_id)

    id_error = _validate_context_id(context_id)
    if id_error is not None:
        return _error(ERROR_INVALID_ARGUMENT, id_error, context_id)

    name_error = _validate_callback_name(name)
    if name_error is not None:
        return _error(ERROR_INVALID_ARGUMENT, name_error, context_id)

    if callback is None or not callable(getattr(callback, "invoke", None)):
        return _error(
            ERROR_INVALID_ARGUMENT,
            "callback must provide a callable invoke(request_id, arguments_json) method.",
            context_id,
        )

    context = _contexts.get(context_id)
    if context is None:
        return _error(
            ERROR_CONTEXT_NOT_FOUND,
            f"Context not found: {context_id}",
            context_id,
        )

    async_callbacks = _async_callbacks.get(context_id)
    if async_callbacks is not None and name in async_callbacks:
        return _error(
            ERROR_CALLBACK_ALREADY_EXISTS,
            f"Async callback already registered in context '{context_id}': {name}",
            context_id,
        )

    sync_callbacks = _callbacks.get(context_id)
    if sync_callbacks is not None and name in sync_callbacks:
        return _error(
            ERROR_CALLBACK_NAME_CONFLICT,
            f"Callback name conflicts with an existing sync callback in context '{context_id}': {name}",
            context_id,
        )

    try:
        handles = _ensure_async_handles(context_id, context)
        status = handles["install"](name)
    except Exception as exc:
        return _error(
            ERROR_RUNTIME_ERROR,
            f"Failed to register async callback '{name}': {_format_exception_message(exc)}",
            context_id,
        )

    if status == "CALLBACK_ALREADY_EXISTS":
        return _error(
            ERROR_CALLBACK_ALREADY_EXISTS,
            f"Async callback already registered in context '{context_id}': {name}",
            context_id,
        )
    if status == "CALLBACK_NAME_CONFLICT":
        return _error(
            ERROR_CALLBACK_NAME_CONFLICT,
            f"Callback name conflicts with an existing JavaScript global: {name}",
            context_id,
        )
    if status != "OK":
        return _error(
            ERROR_RUNTIME_ERROR,
            f"Unexpected async callback install status for '{name}': {status}",
            context_id,
        )

    if async_callbacks is None:
        async_callbacks = {}
        _async_callbacks[context_id] = async_callbacks
    async_callbacks[name] = callback
    return {
        "ok": True,
        "contextId": context_id,
        "name": name,
    }


def unregister_async_callback(
    context_id: str,
    name: str,
) -> dict[str, Any]:
    """Unregister an asynchronous host callback and release its reference.

    Already-pending requests previously started by this callback remain tracked
    (without retaining any reference to the callback object) so in-flight host
    work can still complete cleanly or be cancelled / cleared on destroy.
    """
    thread_error = _check_owner_thread()
    if thread_error is not None:
        return _error(ERROR_RUNTIME_ERROR, thread_error, context_id)

    id_error = _validate_context_id(context_id)
    if id_error is not None:
        return _error(ERROR_INVALID_ARGUMENT, id_error, context_id)

    name_error = _validate_callback_name(name)
    if name_error is not None:
        return _error(ERROR_INVALID_ARGUMENT, name_error, context_id)

    context = _contexts.get(context_id)
    if context is None:
        return _error(
            ERROR_CONTEXT_NOT_FOUND,
            f"Context not found: {context_id}",
            context_id,
        )

    async_callbacks = _async_callbacks.get(context_id)
    callback = async_callbacks.pop(name, None) if async_callbacks is not None else None
    if callback is None:
        return _error(
            ERROR_CALLBACK_NOT_FOUND,
            f"Async callback is not registered in context '{context_id}': {name}",
            context_id,
        )
    if async_callbacks is not None and not async_callbacks:
        _async_callbacks.pop(context_id, None)

    handles = _async_handles.get(context_id)
    if handles is not None:
        remove_fn = handles.get("remove")
        if remove_fn is not None:
            try:
                remove_fn(name)
            except Exception as exc:
                del callback
                return _error(
                    ERROR_RUNTIME_ERROR,
                    f"Failed to remove JavaScript wrapper for async callback '{name}': {_format_exception_message(exc)}",
                    context_id,
                )

    del callback
    return {
        "ok": True,
        "contextId": context_id,
        "name": name,
        "unregistered": True,
    }


def _cleanup_failed_active_eval(
    context_id: str,
    evaluation_id: str,
    handles: dict[str, Any] | None,
) -> int:
    _active_evaluations.pop(context_id, None)
    if handles is not None:
        detach_fn = handles.get("detachEval")
        if detach_fn is not None:
            try:
                detach_fn(evaluation_id)
            except Exception:
                pass
    cancelled_count = 0
    pending = _pending_requests.get(context_id)
    if pending is not None:
        matching = [
            req_id
            for req_id, entry in pending.items()
            if entry.get("evaluationId") == evaluation_id
        ]
        for req_id in matching:
            pending.pop(req_id, None)
            _record_cancelled_request(context_id, req_id)
            if handles is not None:
                reject_fn = handles.get("rejectPending")
                if reject_fn is not None:
                    try:
                        reject_fn(req_id, f"Evaluation failed: {evaluation_id}")
                    except Exception:
                        pass
            cancelled_count += 1
        if not pending:
            _pending_requests.pop(context_id, None)
    return cancelled_count


def start_async_eval(
    context_id: str,
    source: str,
    evaluation_id: str,
) -> dict[str, Any]:
    """Evaluate JavaScript source and observe its Promise if thenable.

    Never wraps ``source`` in a function so top-level ``let``/``const``/``class``
    declarations and global completion semantics match ``evaluate()``.
    Synchronous non-Promise results settle immediately without staying pending.
    """
    thread_error = _check_owner_thread()
    if thread_error is not None:
        return _error(ERROR_RUNTIME_ERROR, thread_error, context_id)

    id_error = _validate_context_id(context_id)
    if id_error is not None:
        return _error(ERROR_INVALID_ARGUMENT, id_error, context_id)

    source_error = _validate_source(source)
    if source_error is not None:
        return _error(ERROR_INVALID_ARGUMENT, source_error, context_id)

    eval_id_error = _validate_identifier(evaluation_id, "evaluation_id")
    if eval_id_error is not None:
        return _error(ERROR_INVALID_ARGUMENT, eval_id_error, context_id)

    context = _contexts.get(context_id)
    if context is None:
        return _error(
            ERROR_CONTEXT_NOT_FOUND,
            f"Context not found: {context_id}",
            context_id,
        )

    existing_eval = _active_evaluations.get(context_id)
    if existing_eval is not None:
        if existing_eval.get("evaluationId") == evaluation_id:
            return _error(
                ERROR_EVALUATION_ALREADY_EXISTS,
                f"Evaluation already active in context '{context_id}': {evaluation_id}",
                context_id,
            )
        return _error(
            ERROR_EVALUATION_BUSY,
            f"Context '{context_id}' already has an active asynchronous evaluation: {existing_eval.get('evaluationId')}",
            context_id,
        )

    try:
        qjs = _load_quickjs()
    except Exception as exc:
        return _error(
            ERROR_RUNTIME_ERROR,
            f"Failed to import quickjs: {_format_exception_message(exc)}",
            context_id,
        )

    try:
        handles = _ensure_async_handles(context_id, context)
    except Exception as exc:
        return _error(
            ERROR_RUNTIME_ERROR,
            f"Failed to initialize async runtime handles: {_format_exception_message(exc)}",
            context_id,
        )

    eval_record: dict[str, Any] = {
        "evaluationId": evaluation_id,
        "settled": False,
        "cancelled": False,
        "result": None,
    }
    _active_evaluations[context_id] = eval_record
    prev_eval_id = _current_eval_context.get(context_id)
    _current_eval_context[context_id] = evaluation_id

    result: Any = None
    try:
        try:
            result = context.eval(source)
        except qjs.StackOverflow as exc:
            _cleanup_failed_active_eval(context_id, evaluation_id, handles)
            return _error(
                ERROR_JS_STACK_OVERFLOW,
                _format_exception_message(exc),
                context_id,
            )
        except qjs.JSException as exc:
            _cleanup_failed_active_eval(context_id, evaluation_id, handles)
            return _error(
                ERROR_JS_ERROR,
                _format_exception_message(exc),
                context_id,
            )
        except Exception as exc:
            _cleanup_failed_active_eval(context_id, evaluation_id, handles)
            return _error(
                ERROR_RUNTIME_ERROR,
                f"Unexpected QuickJS evaluation error: {_format_exception_message(exc)}",
                context_id,
            )

        is_thenable = False
        if isinstance(result, qjs.Object):
            try:
                is_thenable = bool(handles["isThenable"](result))
            except qjs.StackOverflow as exc:
                _cleanup_failed_active_eval(context_id, evaluation_id, handles)
                return _error(
                    ERROR_JS_STACK_OVERFLOW,
                    _format_exception_message(exc),
                    context_id,
                )
            except qjs.JSException as exc:
                _cleanup_failed_active_eval(context_id, evaluation_id, handles)
                return _error(
                    ERROR_JS_ERROR,
                    _format_exception_message(exc),
                    context_id,
                )
            except Exception as exc:
                _cleanup_failed_active_eval(context_id, evaluation_id, handles)
                return _error(
                    ERROR_RUNTIME_ERROR,
                    f"Failed to inspect JavaScript result: {_format_exception_message(exc)}",
                    context_id,
                )

        if not is_thenable:
            # Drain any microtasks scheduled synchronously before returning the value.
            drain = _drain_pending_jobs(qjs, context, context_id)
            if not drain["ok"]:
                _cleanup_failed_active_eval(context_id, evaluation_id, handles)
                return _error(drain["errorCode"], drain["error"], context_id)

            serialized = _serialize_result(qjs, result, context_id)
            _active_evaluations.pop(context_id, None)
            _detach_eval_requests(context_id, evaluation_id)
            if serialized["ok"]:
                settled_eval = {
                    "ok": True,
                    "contextId": context_id,
                    "evaluationId": evaluation_id,
                    "resultJson": serialized["resultJson"],
                }
            else:
                settled_eval = {
                    "ok": False,
                    "errorCode": serialized["errorCode"],
                    "error": serialized["error"],
                    "contextId": context_id,
                    "evaluationId": evaluation_id,
                }
            return {
                "ok": True,
                "contextId": context_id,
                "evaluationId": evaluation_id,
                "settled": True,
                "jobsExecuted": drain["jobsExecuted"],
                "settledEvaluation": settled_eval,
            }

        # Value is a Promise or thenable
        # attach settlement observer and release
        # our local _quickjs.Object reference before draining pending jobs.
        try:
            handles["observePromise"](result, evaluation_id)
        except qjs.StackOverflow as exc:
            _cleanup_failed_active_eval(context_id, evaluation_id, handles)
            return _error(
                ERROR_JS_STACK_OVERFLOW,
                _format_exception_message(exc),
                context_id,
            )
        except qjs.JSException as exc:
            _cleanup_failed_active_eval(context_id, evaluation_id, handles)
            return _error(
                ERROR_JS_ERROR,
                _format_exception_message(exc),
                context_id,
            )
        except Exception as exc:
            _cleanup_failed_active_eval(context_id, evaluation_id, handles)
            return _error(
                ERROR_RUNTIME_ERROR,
                f"Failed to observe JavaScript Promise: {_format_exception_message(exc)}",
                context_id,
            )
        finally:
            result = None

        drain = _drain_pending_jobs(qjs, context, context_id)
        if not drain["ok"]:
            _cleanup_failed_active_eval(context_id, evaluation_id, handles)
            return _error(drain["errorCode"], drain["error"], context_id)

        if eval_record["settled"]:
            _active_evaluations.pop(context_id, None)
            _detach_eval_requests(context_id, evaluation_id)
            return {
                "ok": True,
                "contextId": context_id,
                "evaluationId": evaluation_id,
                "settled": True,
                "jobsExecuted": drain["jobsExecuted"],
                "settledEvaluation": eval_record["result"],
            }

        return {
            "ok": True,
            "contextId": context_id,
            "evaluationId": evaluation_id,
            "settled": False,
            "jobsExecuted": drain["jobsExecuted"],
            "settledEvaluation": None,
        }
    finally:
        del result
        if prev_eval_id is None:
            _current_eval_context.pop(context_id, None)
        else:
            _current_eval_context[context_id] = prev_eval_id


def complete_async_callback(
    context_id: str,
    request_id: str,
    success: bool,
    payload_json: str,
) -> dict[str, Any]:
    """Settle a pending asynchronous callback Promise and drain microtasks."""
    thread_error = _check_owner_thread()
    if thread_error is not None:
        return _error(ERROR_RUNTIME_ERROR, thread_error, context_id)

    id_error = _validate_context_id(context_id)
    if id_error is not None:
        return _error(ERROR_INVALID_ARGUMENT, id_error, context_id)

    req_error = _validate_identifier(request_id, "request_id")
    if req_error is not None:
        return _error(ERROR_INVALID_ARGUMENT, req_error, context_id)

    if type(success) is not bool:
        return _error(
            ERROR_INVALID_ARGUMENT,
            f"success must be a bool, got {type(success).__name__}.",
            context_id,
        )

    payload_error = _validate_json_payload(payload_json, "payload_json")
    if payload_error is not None:
        return _error(ERROR_INVALID_ARGUMENT, payload_error, context_id)

    context = _contexts.get(context_id)
    if context is None:
        return _error(
            ERROR_CONTEXT_NOT_FOUND,
            f"Context not found: {context_id}",
            context_id,
        )

    pending = _pending_requests.get(context_id)
    req_entry = pending.get(request_id) if pending is not None else None
    if req_entry is None:
        cancelled = _cancelled_requests.get(context_id)
        if cancelled is not None and request_id in cancelled:
            return _error(
                ERROR_REQUEST_CANCELLED,
                f"Async callback request was cancelled in context '{context_id}': {request_id}",
                context_id,
            )
        return _error(
            ERROR_REQUEST_NOT_FOUND,
            f"Async callback request not found in context '{context_id}': {request_id}",
            context_id,
        )

    handles = _async_handles.get(context_id)
    if handles is None:
        return _error(
            ERROR_RUNTIME_ERROR,
            f"Async callback handles missing for context '{context_id}'.",
            context_id,
        )

    try:
        qjs = _load_quickjs()
    except Exception as exc:
        return _error(
            ERROR_RUNTIME_ERROR,
            f"Failed to import quickjs: {_format_exception_message(exc)}",
            context_id,
        )

    try:
        status = handles["settlePending"](request_id, success, payload_json)
    except Exception as exc:
        return _error(
            ERROR_RUNTIME_ERROR,
            f"Failed to settle async callback request '{request_id}': {_format_exception_message(exc)}",
            context_id,
        )

    if status == "REQUEST_NOT_FOUND":
        pending.pop(request_id, None)
        if not pending:
            _pending_requests.pop(context_id, None)
        return _error(
            ERROR_REQUEST_NOT_FOUND,
            f"Async callback request resolver not found in context '{context_id}': {request_id}",
            context_id,
        )
    if isinstance(status, str) and status.startswith("INVALID_JSON:"):
        return _error(
            ERROR_INVALID_ARGUMENT,
            f"payload_json is invalid JSON: {status[len('INVALID_JSON:'):]}",
            context_id,
        )
    if status != "OK":
        return _error(
            ERROR_RUNTIME_ERROR,
            f"Unexpected Promise settlement status for '{request_id}': {status}",
            context_id,
        )

    # Request is now settled in JS and removed from the pending registry.
    pending.pop(request_id, None)
    if not pending:
        _pending_requests.pop(context_id, None)

    req_eval_id = req_entry.get("evaluationId")
    active = _active_evaluations.get(context_id)
    matches_active = (
        active is not None
        and req_eval_id is not None
        and active.get("evaluationId") == req_eval_id
    )
    prev_eval_id = _current_eval_context.get(context_id)
    _current_eval_context[context_id] = req_eval_id if matches_active else None
    try:
        drain = _drain_pending_jobs(qjs, context, context_id)
    finally:
        if prev_eval_id is None:
            _current_eval_context.pop(context_id, None)
        else:
            _current_eval_context[context_id] = prev_eval_id

    if not drain["ok"]:
        settled_eval: dict[str, Any] | None = None
        if matches_active and active is not None:
            eval_id = active["evaluationId"]
            _cleanup_failed_active_eval(context_id, eval_id, handles)
            settled_eval = {
                "ok": False,
                "errorCode": drain["errorCode"],
                "error": drain["error"],
                "contextId": context_id,
                "evaluationId": eval_id,
            }
        err_envelope = _error(drain["errorCode"], drain["error"], context_id)
        err_envelope["settledEvaluation"] = settled_eval
        return err_envelope

    settled_eval_result: dict[str, Any] | None = None
    if active is not None and active.get("settled"):
        settled_id = active["evaluationId"]
        settled_eval_result = active["result"]
        _active_evaluations.pop(context_id, None)
        _detach_eval_requests(context_id, settled_id)

    return {
        "ok": True,
        "contextId": context_id,
        "requestId": request_id,
        "completed": True,
        "jobsExecuted": drain["jobsExecuted"],
        "settledEvaluation": settled_eval_result,
    }


def cancel_async_eval(
    context_id: str,
    evaluation_id: str,
) -> dict[str, Any]:
    """Cancel an active asynchronous evaluation and reject its pending Promises.

    Detaches the evaluation's settlement observer, rejects pending callback
    Promises associated with ``evaluation_id``, records them in the bounded
    cancelled-request history so late completions fail with
    ``REQUEST_CANCELLED``, and drains resulting microtasks up to
    ``MAX_PENDING_JOBS_PER_DRAIN``. Cannot cancel already-started external
    Android work or interrupt synchronous JavaScript currently executing.
    """
    thread_error = _check_owner_thread()
    if thread_error is not None:
        return _error(ERROR_RUNTIME_ERROR, thread_error, context_id)

    id_error = _validate_context_id(context_id)
    if id_error is not None:
        return _error(ERROR_INVALID_ARGUMENT, id_error, context_id)

    eval_id_error = _validate_identifier(evaluation_id, "evaluation_id")
    if eval_id_error is not None:
        return _error(ERROR_INVALID_ARGUMENT, eval_id_error, context_id)

    context = _contexts.get(context_id)
    if context is None:
        return _error(
            ERROR_CONTEXT_NOT_FOUND,
            f"Context not found: {context_id}",
            context_id,
        )

    active = _active_evaluations.get(context_id)
    if active is None or active.get("evaluationId") != evaluation_id:
        return _error(
            ERROR_EVALUATION_NOT_FOUND,
            f"Active evaluation not found in context '{context_id}': {evaluation_id}",
            context_id,
        )

    active["cancelled"] = True
    _active_evaluations.pop(context_id, None)

    handles = _async_handles.get(context_id)
    if handles is not None:
        detach_fn = handles.get("detachEval")
        if detach_fn is not None:
            try:
                detach_fn(evaluation_id)
            except Exception:
                pass

    cancelled_requests = 0
    pending = _pending_requests.get(context_id)
    if pending is not None:
        matching = [
            req_id
            for req_id, entry in pending.items()
            if entry.get("evaluationId") == evaluation_id
        ]
        for req_id in matching:
            pending.pop(req_id, None)
            _record_cancelled_request(context_id, req_id)
            if handles is not None:
                reject_fn = handles.get("rejectPending")
                if reject_fn is not None:
                    try:
                        reject_fn(req_id, f"Evaluation cancelled: {evaluation_id}")
                    except Exception:
                        pass
            cancelled_requests += 1
        if not pending:
            _pending_requests.pop(context_id, None)

    jobs_executed = 0
    drain_error_code: str | None = None
    drain_error: str | None = None
    try:
        qjs = _load_quickjs()
    except Exception as exc:
        drain_error_code = ERROR_RUNTIME_ERROR
        drain_error = f"Failed to import quickjs: {_format_exception_message(exc)}"
    else:
        prev_eval_id = _current_eval_context.get(context_id)
        _current_eval_context[context_id] = None
        try:
            drain = _drain_pending_jobs(qjs, context, context_id)
        finally:
            if prev_eval_id is None:
                _current_eval_context.pop(context_id, None)
            else:
                _current_eval_context[context_id] = prev_eval_id
        jobs_executed = drain["jobsExecuted"]
        if not drain["ok"]:
            drain_error_code = drain["errorCode"]
            drain_error = drain["error"]

    return {
        "ok": True,
        "contextId": context_id,
        "evaluationId": evaluation_id,
        "cancelled": True,
        "cancelledRequests": cancelled_requests,
        "jobsExecuted": jobs_executed,
        "drainErrorCode": drain_error_code,
        "drainError": drain_error,
    }


def destroy_context(context_id: str) -> dict[str, Any]:
    """Remove a context from the registry and release its resources.

    Idempotent for valid identifiers: destroying an unknown or already-destroyed
    context returns ``{"ok": True, "contextId": context_id, "destroyed": False}``.
    """
    thread_error = _check_owner_thread()
    if thread_error is not None:
        return _error(ERROR_RUNTIME_ERROR, thread_error, context_id)

    id_error = _validate_context_id(context_id)
    if id_error is not None:
        return _error(ERROR_INVALID_ARGUMENT, id_error, context_id)

    context = _contexts.pop(context_id, None)
    if context is None:
        return {
            "ok": True,
            "contextId": context_id,
            "destroyed": False,
        }

    _release_context_state(context_id, context)
    del context
    return {
        "ok": True,
        "contextId": context_id,
        "destroyed": True,
    }


def list_contexts() -> list[str]:
    """Return a snapshot list of active context identifiers."""
    thread_error = _check_owner_thread()
    if thread_error is not None:
        raise RuntimeError(thread_error)
    return list(_contexts.keys())


def destroy_all_contexts() -> dict[str, Any]:
    """Destroy all registered contexts and return how many were released."""
    thread_error = _check_owner_thread()
    if thread_error is not None:
        return _error(ERROR_RUNTIME_ERROR, thread_error)
    destroyed_count = 0
    for context_id in list(_contexts.keys()):
        outcome = destroy_context(context_id)
        if outcome.get("ok") and outcome.get("destroyed"):
            destroyed_count += 1
    return {
        "ok": True,
        "destroyedCount": destroyed_count,
    }
