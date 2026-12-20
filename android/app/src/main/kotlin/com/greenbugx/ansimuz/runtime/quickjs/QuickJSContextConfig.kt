package com.greenbugx.ansimuz.runtime.quickjs

/**
 * Resource limits for a QuickJS execution context.
 *
 * Known QuickJS Python binding constraint: when [cpuTimeLimitSeconds] is set,
 * the binding rejects calls from JavaScript into Python with an internal error.
 * Leave [cpuTimeLimitSeconds] as `null` for any context that registers Python
 * or Android host callbacks.
 *
 * [memoryLimitBytes] bounds QuickJS allocations only, not total Android, JVM,
 * or Python process memory.
 */
data class QuickJSContextConfig(
    val memoryLimitBytes: Long? = null,
    val maxStackBytes: Long? = null,
    val cpuTimeLimitSeconds: Double? = null,
) {
    init {
        require(memoryLimitBytes == null || memoryLimitBytes > 0L) {
            "memoryLimitBytes must be positive"
        }
        require(maxStackBytes == null || maxStackBytes > 0L) {
            "maxStackBytes must be positive"
        }
        require(
            cpuTimeLimitSeconds == null ||
                (cpuTimeLimitSeconds.isFinite() && cpuTimeLimitSeconds > 0.0),
        ) {
            "cpuTimeLimitSeconds must be finite and positive"
        }
    }
}
