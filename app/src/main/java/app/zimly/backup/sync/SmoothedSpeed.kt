package app.zimly.backup.sync

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * Replaces the speed of the [SyncProgress] with a smoothed value: The bytes transferred between
 * two (sampled) emissions divided by the elapsed time, averaged exponentially. The speed of
 * individual chunks is far too volatile to be shown.
 *
 * Apply after sampling the flow, emissions closer than [MIN_WINDOW] to each other are merged into
 * the next measurement.
 *
 * The [timeSource] is only meant to be replaced in tests.
 */
fun Flow<SyncProgress>.withSmoothedSpeed(
    timeSource: TimeSource = TimeSource.Monotonic
): Flow<SyncProgress> = flow {
    var windowStart = timeSource.markNow()
    var windowBytes = 0L
    var average: Double? = null

    collect { progress ->
        val elapsed = windowStart.elapsedNow()
        if (progress.transferredBytes < windowBytes) {
            // New run (e.g. EMPTY): Start over
            windowStart = timeSource.markNow()
            windowBytes = progress.transferredBytes
            average = null
        } else if (elapsed >= MIN_WINDOW) {
            val instant = (progress.transferredBytes - windowBytes) * 1000.0 / elapsed.inWholeMilliseconds
            average = average?.let { SMOOTHING * instant + (1 - SMOOTHING) * it } ?: instant
            windowStart = timeSource.markNow()
            windowBytes = progress.transferredBytes
        }
        emit(progress.copy(bytesPerSecond = average?.toLong()))
    }
}

private val MIN_WINDOW = 200.milliseconds
private const val SMOOTHING = 0.3
