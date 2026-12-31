package app.zimly.backup.sync

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [withSmoothedSpeed] relies on the monotonic clock, hence these tests use real (short) delays.
 */
class SmoothedSpeedTest {

    private fun progress(bytes: Long, speed: Long? = 12345L) =
        SyncProgress(bytes, 1, 0.5f, speed, 2, 1000)

    @Test
    fun firstEmissionHasNoSpeed() = runBlocking {
        val result = flow { emit(progress(100)) }.withSmoothedSpeed().toList()

        assertEquals(1, result.size)
        assertNull(result.single().bytesPerSecond)
    }

    @Test
    fun emptyFlowEmitsNothing() = runBlocking {
        assertTrue(emptyFlow<SyncProgress>().withSmoothedSpeed().toList().isEmpty())
    }

    @Test
    fun speedIsBytesOverElapsedTime() = runBlocking {
        val result = flow {
            emit(progress(0))
            delay(250)
            emit(progress(1000))
        }.withSmoothedSpeed().toList()

        val speed = assertNotNull(result.last().bytesPerSecond)
        // 1000 bytes in at least 250ms: At most 4000 B/s
        assertTrue(speed in 1..4000, "speed was $speed")
    }

    @Test
    fun emissionsCloserThanMinWindowAreMerged() = runBlocking {
        val result = flow {
            emit(progress(0))
            emit(progress(500))
            emit(progress(1000))
        }.withSmoothedSpeed().toList()

        // No window elapsed yet, so no speed is computed
        assertTrue(result.all { it.bytesPerSecond == null })
    }

    @Test
    fun otherFieldsPassThroughUnchanged() = runBlocking {
        val input = progress(100)
        val result = flow { emit(input) }.withSmoothedSpeed().toList().single()

        assertEquals(input.copy(bytesPerSecond = null), result)
    }

    @Test
    fun suddenDropMovesAverageByThirtyPercent() = runBlocking {
        val result = flow {
            emit(progress(0))
            delay(250)
            emit(progress(250_000)) // first measurement is taken as is
            delay(250)
            emit(progress(250_000)) // nothing transferred: instant speed 0
        }.withSmoothedSpeed().toList()

        val first = assertNotNull(result[1].bytesPerSecond)
        val second = assertNotNull(result[2].bytesPerSecond)
        // 0.3 * 0 + 0.7 * first
        assertTrue(second > 0 && second < first, "first $first, second $second")
        assertEquals(first * 0.7, second.toDouble(), 2.0)
    }

    @Test
    fun transferredBytesGoingBackwardsResetsAverage() = runBlocking {
        val result = flow {
            emit(progress(0))
            delay(250)
            emit(progress(5000))
            emit(SyncProgress.EMPTY) // new run
        }.withSmoothedSpeed().toList()

        assertNotNull(result[1].bytesPerSecond)
        assertNull(result[2].bytesPerSecond)
    }
}
