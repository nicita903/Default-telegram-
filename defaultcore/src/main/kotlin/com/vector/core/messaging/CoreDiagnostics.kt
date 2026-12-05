package com.vector.core.messaging

import com.vector.core.identity.ProviderId
import com.vector.core.provider.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** Counts/timings only. No account IDs, content, paths, credentials or raw provider errors. */
class CoreDiagnostics {
    private val subscriptions = AtomicInteger()
    private val projections = AtomicLong()
    private val nanos = AtomicLong()
    private val errors = AtomicLong()
    private val lastError = AtomicInteger(-1)
    private val canceledProjections = AtomicLong()
    data class Snapshot(val subscriptions: Int, val projections: Long, val lastProjectionNanos: Long,
        val routingErrors: Long, val lastError: ProviderError?, val canceledProjections: Long = 0)
    fun snapshot() = Snapshot(subscriptions.get(), projections.get(), nanos.get(), errors.get(),
        lastError.get().takeIf { it >= 0 }?.let { ProviderError.entries[it] }, canceledProjections.get())
    fun projectionCanceled() { canceledProjections.incrementAndGet() }
    fun projected(started: Long) { nanos.set((System.nanoTime() - started).coerceAtLeast(0)); projections.incrementAndGet() }
    fun error(error: ProviderError) { errors.incrementAndGet(); lastError.set(error.ordinal) }
    fun <T> observe(source: Flow<T>): Flow<T> = flow {
        subscriptions.incrementAndGet()
        try { source.collect { emit(it) } } finally { subscriptions.decrementAndGet() }
    }
}
