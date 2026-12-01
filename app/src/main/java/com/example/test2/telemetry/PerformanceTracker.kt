package com.example.test2.telemetry

import com.google.firebase.perf.FirebasePerformance
import com.google.firebase.perf.metrics.Trace

/**
 * Safe trace handle exposing only sanitized attributes and numeric metrics.
 */
interface TraceHandle {
    fun putAttribute(name: String, value: String)
    fun putMetric(name: String, value: Long)
}

object NoOpTraceHandle : TraceHandle {
    override fun putAttribute(name: String, value: String) = Unit
    override fun putMetric(name: String, value: Long) = Unit
}

/**
 * Clean Architecture boundary for Firebase Performance Monitoring traces.
 */
interface PerformanceTracker {
    suspend fun <T> traceSuspend(
        name: String,
        attributes: Map<String, String> = emptyMap(),
        block: suspend (TraceHandle) -> T
    ): T

    fun <T> traceBlocking(
        name: String,
        attributes: Map<String, String> = emptyMap(),
        block: (TraceHandle) -> T
    ): T
}

object NoOpPerformanceTracker : PerformanceTracker {
    override suspend fun <T> traceSuspend(
        name: String,
        attributes: Map<String, String>,
        block: suspend (TraceHandle) -> T
    ): T = block(NoOpTraceHandle)

    override fun <T> traceBlocking(
        name: String,
        attributes: Map<String, String>,
        block: (TraceHandle) -> T
    ): T = block(NoOpTraceHandle)
}

object PerformanceHolder {
    @Volatile
    private var tracker: PerformanceTracker = NoOpPerformanceTracker

    fun install(newTracker: PerformanceTracker) {
        tracker = newTracker
    }

    fun getTracker(): PerformanceTracker = tracker
}

class FirebasePerformanceTracker(
    private val perfProvider: () -> FirebasePerformance? = {
        try {
            FirebasePerformance.getInstance()
        } catch (_: Throwable) {
            null
        }
    }
) : PerformanceTracker {

    private class SafeTraceHandle(private val trace: Trace) : TraceHandle {
        override fun putAttribute(name: String, value: String) {
            try {
                trace.putAttribute(
                    TelemetrySanitizer.sanitize(name).take(40),
                    TelemetrySanitizer.sanitize(value).take(100)
                )
            } catch (_: Throwable) {
            }
        }

        override fun putMetric(name: String, value: Long) {
            try {
                trace.putMetric(TelemetrySanitizer.sanitize(name).take(100), value)
            } catch (_: Throwable) {
            }
        }
    }

    override suspend fun <T> traceSuspend(
        name: String,
        attributes: Map<String, String>,
        block: suspend (TraceHandle) -> T
    ): T {
        val trace = startTraceSafely(name, attributes) ?: return block(NoOpTraceHandle)
        val handle = SafeTraceHandle(trace)
        return try {
            block(handle)
        } finally {
            stopTraceSafely(trace)
        }
    }

    override fun <T> traceBlocking(
        name: String,
        attributes: Map<String, String>,
        block: (TraceHandle) -> T
    ): T {
        val trace = startTraceSafely(name, attributes) ?: return block(NoOpTraceHandle)
        val handle = SafeTraceHandle(trace)
        return try {
            block(handle)
        } finally {
            stopTraceSafely(trace)
        }
    }

    private fun startTraceSafely(name: String, attributes: Map<String, String>): Trace? {
        val perf = perfProvider() ?: return null
        return try {
            val trace = perf.newTrace(TelemetrySanitizer.sanitize(name).take(100))
            for ((k, v) in attributes) {
                trace.putAttribute(
                    TelemetrySanitizer.sanitize(k).take(40),
                    TelemetrySanitizer.sanitize(v).take(100)
                )
            }
            trace.start()
            trace
        } catch (_: Throwable) {
            null
        }
    }

    private fun stopTraceSafely(trace: Trace) {
        try {
            trace.stop()
        } catch (_: Throwable) {
        }
    }
}
