package app.zimly.backup.sync

import android.util.Log
import app.zimly.backup.data.media.LocalContentResolver
import app.zimly.backup.data.media.WriteableContentResolver
import app.zimly.backup.data.s3.S3Repository
import app.zimly.backup.data.s3.S3RepositoryException
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

/**
 * The sync services turn repository errors into a message containing status and error code.
 */
class SyncErrorMappingTest {

    private val s3Repository = mockk<S3Repository>()
    private val s3Error = S3RepositoryException(403, "AccessDenied", "Denied")

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.e(any(), any(), any()) } returns 0
    }

    private fun uploadService(): UploadSyncService {
        val resolver = mockk<LocalContentResolver>()
        every { resolver.listObjects() } returns emptyList()
        return UploadSyncService(s3Repository, resolver)
    }

    private fun downloadService(): DownloadSyncService {
        val resolver = mockk<WriteableContentResolver>()
        every { resolver.listObjects() } returns emptyList()
        return DownloadSyncService(s3Repository, resolver)
    }

    @Test
    fun uploadDiffContainsStatusAndErrorCode() = runTest {
        coEvery { s3Repository.listObjects() } throws s3Error

        val thrown = assertFailsWith<Exception> { uploadService().calculateDiff() }

        assertEquals(
            "Failed to create local diff: status: 403, message: Denied, errorCode: AccessDenied",
            thrown.message
        )
        assertSame(s3Error, thrown.cause)
    }

    @Test
    fun downloadDiffContainsStatusAndErrorCode() = runTest {
        coEvery { s3Repository.listObjects() } throws s3Error

        val thrown = assertFailsWith<Exception> { downloadService().calculateDiff() }

        assertEquals(
            "Failed to create remote diff: status: 403, message: Denied, errorCode: AccessDenied",
            thrown.message
        )
        assertSame(s3Error, thrown.cause)
    }

    @Test
    fun uploadDiffKeepsMessageOfOtherErrors() = runTest {
        coEvery { s3Repository.listObjects() } throws IOException("Connection refused")

        val thrown = assertFailsWith<Exception> { uploadService().calculateDiff() }

        assertEquals("Failed to create local diff: Connection refused", thrown.message)
    }

    @Test
    fun uploadSynchronizeSurfacesDiffError() = runTest {
        coEvery { s3Repository.listObjects() } throws s3Error

        val thrown = assertFailsWith<Exception> { uploadService().synchronize().collect {} }

        assertEquals(
            "Failed to create local diff: status: 403, message: Denied, errorCode: AccessDenied",
            thrown.message
        )
    }
}
