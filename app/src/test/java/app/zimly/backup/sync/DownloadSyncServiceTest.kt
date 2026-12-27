package app.zimly.backup.sync

import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import android.net.Uri
import android.util.Log
import app.zimly.backup.data.media.ContentObject
import app.zimly.backup.data.media.WriteableContentResolver
import app.zimly.backup.data.s3.AwsS3Repository
import app.zimly.backup.data.s3.RustFsContainer
import app.zimly.backup.data.s3.S3Object
import io.mockk.every
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.mockkStatic
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.hamcrest.CoreMatchers
import org.hamcrest.MatcherAssert
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class DownloadSyncServiceTest {
    private lateinit var localContentResolver: WriteableContentResolver
    private lateinit var s3Repository: AwsS3Repository


    @get:Rule
    val rustFsContainer = RustFsContainer()

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.v(any(), any()) } returns 0
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        every { Log.isLoggable(any(), any()) } returns false

        this.localContentResolver = mockk()

        val bucket = "test-bucket"
        s3Repository = AwsS3Repository(rustFsContainer.s3URL, rustFsContainer.user, rustFsContainer.password, bucket)

        runBlocking { s3Repository.createBucket(bucket) }
    }

    @Test
    fun synchronize() = runTest {

        // GIVEN
        val image1 = "test_image.png"
        val image2 = "test_image2.png"

        val path1 = "/testdata/$image1"
        val path2 = "/testdata/$image2"
        val stream1 =
            javaClass.getResourceAsStream(path1) ?: throw Error("Could not open test resource.")
        val stream2 =
            javaClass.getResourceAsStream(path2) ?: throw Error("Could not open test resource.")
        val size1 = stream1.available().toLong()
        val size2 = stream2.available().toLong()
        val totalSize = size1 + size2

        s3Repository.put(stream1, image1, "image/png", stream1.available().toLong()).last()
        s3Repository.put(stream2, image2, "image/png", stream2.available().toLong()).last()

        every { localContentResolver.listObjects() } returns emptyList()
        val out1 = ByteArrayOutputStream()
        val out2 = ByteArrayOutputStream()
        every {
            localContentResolver.createOutputStream(
                any(),
                any(),
            )
        } returns out1 andThen out2

        val ss = DownloadSyncService(s3Repository, localContentResolver)

        // WHEN
        val res = ss.synchronize().toList().last()

        // THEN
        MatcherAssert.assertThat(res.transferredFiles, CoreMatchers.`is`(2))
        MatcherAssert.assertThat(res.transferredBytes, CoreMatchers.`is`(totalSize))
        MatcherAssert.assertThat(res.percentage, CoreMatchers.`is`(1f))

        assertEquals(out1.size(), size1.toInt())
        assertEquals(out2.size(), size2.toInt())

        // Cleanup
        s3Repository.remove(image1)
        s3Repository.remove(image2)
    }

    @Test
    fun fail() = runTest {

        // GIVEN
        s3Repository = mockk()
        every { localContentResolver.listObjects() } returns emptyList()
        coEvery { s3Repository.listObjects() } throws Exception("Boom")

        val ss = DownloadSyncService(s3Repository, localContentResolver)

        // WHEN
        val flow = ss.synchronize()

        // THEN
        val thrown = assertFailsWith<Exception> {
            flow.collect {} // will throw
        }
        assertEquals("Failed to create remote diff: Boom", thrown.message)
    }

    @Test
    fun onlyRemote() {
        val remotes = listOf(
            S3Object(
                name = "test/test_image.png",
                size = 123,
                checksum = "awd",
                modified = java.time.Instant.now(),
            )
        )
        val locales = emptyList<ContentObject>()
        val downloads = DownloadSyncService.calculateDownloads(remotes, locales)

        assertEquals(1, downloads.size)
    }

    @Test
    fun remoteOlder() {
        val earlier = ZonedDateTime.of(
            LocalDateTime.of(2025, 6, 18, 15, 0),
            ZoneId.of("Europe/Paris")
        )
        val later = earlier.plus(Duration.ofHours(2))
        val remotes = listOf(
            S3Object(
                name = "test/test_image.png",
                size = 123,
                checksum = "awd",
                modified = earlier.toInstant(),
            )
        )
        val locales = listOf(
            ContentObject(
                "/absolute/test/test_image.png",
                "test/test_image.png",
                123,
                "image/png",
                mockk<Uri>(),
                later.toInstant().toEpochMilli()
            )

        )
        val downloads = DownloadSyncService.calculateDownloads(remotes, locales)

        assertEquals(0, downloads.size)
    }

    @Test
    fun remoteNewer() {
        val earlier = ZonedDateTime.of(
            LocalDateTime.of(2025, 6, 18, 15, 0),
            ZoneId.of("Europe/Paris")
        )
        val later = earlier.plus(Duration.ofHours(2))
        val remotes = listOf(
            S3Object(
                name = "test/test_image.png",
                size = 123,
                checksum = "awd",
                modified = later.toInstant(),
            )
        )
        val locales = listOf(
            ContentObject(
                "/absolute/test/test_image.png",
                "test/test_image.png",
                123,
                "image/png",
                mockk<Uri>(),
                earlier.toInstant().toEpochMilli()
            )

        )
        val downloads = DownloadSyncService.calculateDownloads(remotes, locales)

        assertEquals(1, downloads.size)
    }

}
