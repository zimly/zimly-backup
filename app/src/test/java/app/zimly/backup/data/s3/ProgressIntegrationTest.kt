package app.zimly.backup.data.s3

import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import android.util.Log
import io.mockk.every
import io.mockk.mockkStatic
import junit.framework.TestCase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import okio.buffer
import org.hamcrest.CoreMatchers.`is`
import org.hamcrest.MatcherAssert.assertThat
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import kotlin.random.Random


@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ProgressTest {

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.v(any(), any()) } returns 0
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.isLoggable(any(), any()) } returns false
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun download() = runTest {

        val server = MockWebServer()

        val size = 1024 * 5
        val rndBytes = Random.Default.nextBytes(size)

        val enqueuedResponse = MockResponse()
            .setResponseCode(200)
            .setBody(Buffer().write(rndBytes))
            .addHeader("Content-Type", "application/octet-stream")

        server.enqueue(enqueuedResponse)

        // Start the server.
        server.start()

        val baseUrl = server.url("/")

        val totalSize = size.toLong()
        val progress = ProgressTracker(totalSize)

        val client = OkHttpClient()

        val request: Request = Request.Builder()
            .url(baseUrl)
            .build()

        val res = mutableListOf<Progress>()

        // https://developer.android.com/kotlin/flow/test
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {

            progress.observe()
                .onEach { println("$it") }
                .toList(res)

        }

        val response = client.newCall(request).execute()

        // Ensure we read the body!
        response.body?.source()?.use { source ->
            val countedSource = source.counted(progress).buffer()
            while (!countedSource.exhausted()) {
                countedSource.readByteArray()
            }
        }
        // First entry is null
        TestCase.assertTrue(res.first().bytesPerSec == null)

        // Totals add up
        assertThat(res.last().totalReadBytes, `is`(totalSize))
        assertThat(res.last().percentage, `is`(1F))
        assertThat(response.code, `is`(200))
    }

    @Test
    fun upload() = runTest {

        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).addHeader("ETag", "\"abc\""))
        server.start()

        val size = 1024 * 100
        val rndBytes = Random.Default.nextBytes(size)

        val repository = AwsS3Repository(server.url("/").toString(), "key", "secret", "bucket")

        try {
            val res = repository
                .put(ByteArrayInputStream(rndBytes), "obj", "application/octet-stream", size.toLong())
                .onEach { println("$it") }
                .toList()

            // First entry is null
            TestCase.assertTrue(res.first().bytesPerSec == null)

            // Never more than the object size, and totals add up
            res.forEach { TestCase.assertTrue(it.totalReadBytes <= size) }
            assertThat(res.last().totalReadBytes, `is`(size.toLong()))
            assertThat(res.last().percentage, `is`(1F))

            val request = server.takeRequest()
            assertThat(request.method, `is`("PUT"))
        } finally {
            repository.close()
            server.shutdown()
        }
    }
}
