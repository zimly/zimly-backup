package app.zimly.backup.sync

import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

/**
 * [withSmoothedSpeed] gets a [TestTimeSource], so the elapsed time is fully controlled by the test.
 */
class SmoothedSpeedTest {

    private val time = TestTimeSource()

    private fun progress(bytes: Long, speed: Long? = 12345L) =
        SyncProgress(bytes, 1, 0.5f, speed, 2, 1000)

    @Test
    fun firstEmissionHasNoSpeed() = runTest {
        val result = flow { emit(progress(100)) }.withSmoothedSpeed(time).toList()

        assertEquals(1, result.size)
        assertNull(result.single().bytesPerSecond)
    }

    @Test
    fun emptyFlowEmitsNothing() = runTest {
        assertTrue(emptyFlow<SyncProgress>().withSmoothedSpeed(time).toList().isEmpty())
    }

    @Test
    fun speedIsBytesOverElapsedTime() = runTest {
        val result = flow {
            emit(progress(0))
            time += 500.milliseconds
            emit(progress(1000))
        }.withSmoothedSpeed(time).toList()

        assertEquals(2000L, result.last().bytesPerSecond)
    }

    @Test
    fun emissionsCloserThanMinWindowAreMerged() = runTest {
        val result = flow {
            emit(progress(0))
            time += 100.milliseconds
            emit(progress(500))
            time += 99.milliseconds
            emit(progress(1000))
        }.withSmoothedSpeed(time).toList()

        // No window of 200ms elapsed yet, so no speed is computed
        assertTrue(result.all { it.bytesPerSecond == null })
    }

    @Test
    fun mergedEmissionsAreMeasuredOverTheWholeWindow() = runTest {
        val result = flow {
            emit(progress(0))
            time += 100.milliseconds
            emit(progress(500)) // merged
            time += 100.milliseconds
            emit(progress(1000)) // 1000 bytes in 200ms
        }.withSmoothedSpeed(time).toList()

        assertNull(result[1].bytesPerSecond)
        assertEquals(5000L, result[2].bytesPerSecond)
    }

    @Test
    fun otherFieldsPassThroughUnchanged() = runTest {
        val input = progress(100)
        val result = flow { emit(input) }.withSmoothedSpeed(time).toList().single()

        assertEquals(input.copy(bytesPerSecond = null), result)
    }

    @Test
    fun suddenDropMovesAverageByThirtyPercent() = runTest {
        val result = flow {
            emit(progress(0))
            time += 500.milliseconds
            emit(progress(250_000)) // first measurement is taken as is
            time += 500.milliseconds
            emit(progress(250_000)) // nothing transferred: instant speed 0
        }.withSmoothedSpeed(time).toList()

        assertEquals(500_000L, result[1].bytesPerSecond)
        // 0.3 * 0 + 0.7 * 500_000
        assertEquals(350_000.0, assertNotNull(result[2].bytesPerSecond).toDouble(), 1.0)
    }

    @Test
    fun steadyRateConverges() = runTest {
        val result = flow {
            emit(progress(0))
            repeat(10) {
                time += 500.milliseconds
                emit(progress((it + 1) * 50_000L))
            }
        }.withSmoothedSpeed(time).toList()

        result.drop(1).forEach {
            assertEquals(100_000.0, assertNotNull(it.bytesPerSecond).toDouble(), 1.0)
        }
    }

    @Test
    fun transferredBytesGoingBackwardsResetsAverage() = runTest {
        val result = flow {
            emit(progress(0))
            time += 500.milliseconds
            emit(progress(5000))
            emit(SyncProgress.EMPTY) // new run
        }.withSmoothedSpeed(time).toList()

        assertNotNull(result[1].bytesPerSecond)
        assertNull(result[2].bytesPerSecond)
    }
}
