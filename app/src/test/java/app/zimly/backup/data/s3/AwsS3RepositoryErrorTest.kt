package app.zimly.backup.data.s3

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

/**
 * [AwsS3Repository] maps S3 service errors to [S3RepositoryException], using canned responses.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AwsS3RepositoryErrorTest {

    private lateinit var server: MockWebServer
    private lateinit var repository: AwsS3Repository

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        repository = AwsS3Repository(server.url("/").toString(), "key", "secret", "bucket")
    }

    @After
    fun tearDown() {
        repository.close()
        server.shutdown()
    }

    private fun errorResponse(status: Int, code: String, message: String) = MockResponse()
        .setResponseCode(status)
        .addHeader("Content-Type", "application/xml")
        .setBody(
            """<?xml version="1.0" encoding="UTF-8"?>
               <Error><Code>$code</Code><Message>$message</Message><RequestId>1</RequestId></Error>"""
        )

    @Test
    fun accessDeniedIsMappedWithStatusAndCode() = runTest {
        server.enqueue(errorResponse(403, "AccessDenied", "Access Denied"))

        val e = assertFailsWith<S3RepositoryException> { repository.listObjects() }

        assertEquals(403, e.status)
        assertEquals("AccessDenied", e.errorCode)
    }

    @Test
    fun missingBucketIsMappedToNoSuchBucket() = runTest {
        server.enqueue(errorResponse(404, "NoSuchBucket", "The specified bucket does not exist"))

        val e = assertFailsWith<S3RepositoryException> { repository.listObjects() }

        assertEquals(404, e.status)
        assertEquals("NoSuchBucket", e.errorCode)
    }

    @Test
    fun statOnMissingKeyIsMappedTo404() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))

        val e = assertFailsWith<S3RepositoryException> { repository.stat("missing") }

        assertEquals(404, e.status)
    }

    @Test
    fun bucketExistsIsFalseForMissingBucket() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))

        assertFalse(repository.bucketExists())
    }

    @Test
    fun bucketExistsThrowsOnForbidden() = runTest {
        server.enqueue(MockResponse().setResponseCode(403))

        val e = assertFailsWith<S3RepositoryException> { repository.bucketExists() }

        assertEquals(403, e.status)
    }
}
