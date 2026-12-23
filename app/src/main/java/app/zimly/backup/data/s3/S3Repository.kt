package app.zimly.backup.data.s3

import kotlinx.coroutines.flow.Flow
import okio.Buffer
import okio.ForwardingSource
import okio.Source
import okio.buffer
import java.io.InputStream
import java.io.OutputStream
import java.time.ZonedDateTime


data class S3Object(
    /**
     * S3 object name is the path.
     */
    var name: String,
    var size: Long,
    var checksum: String,
    var modified: ZonedDateTime,
)

/**
 * Metadata of a single S3 object as returned by [S3Repository.stat].
 */
data class S3ObjectMetadata(
    val name: String,
    val size: Long,
    val contentType: String?,
    val etag: String?,
    val modified: ZonedDateTime?,
)

/**
 * Error raised by an [S3Repository] when the S3 service responds with an error. Decouples callers
 * from the underlying SDK exceptions.
 */
class S3RepositoryException(
    val status: Int?,
    val errorCode: String?,
    message: String?,
    cause: Throwable? = null
) : Exception(message, cause) {

    /**
     * Human readable description containing status and error code (if known).
     */
    fun describe(): String = "status: $status, message: $message, errorCode: $errorCode"
}

interface S3Repository {
    suspend fun listObjects(): List<S3Object>
    suspend fun put(
        stream: InputStream,
        name: String,
        contentType: String,
        size: Long
    ): Flow<Progress>

    suspend fun createBucket(bucket: String)
    suspend fun bucketExists(): Boolean
    suspend fun stat(name: String): S3ObjectMetadata
    suspend fun get(name: String, size: Long, outputStream: OutputStream): Flow<Progress>
    suspend fun remove(name: String)
}

/**
 * Wraps the [Source] in a [ForwardingSource] that emits the bytes read to the passed [ProgressTracker].
 */
fun Source.counted(tracker: ProgressTracker): Source {
    return object : ForwardingSource(this) {
        override fun read(sink: Buffer, byteCount: Long): Long {
            val bytesRead = super.read(sink, byteCount)
            if (bytesRead > 0) {
                tracker.stepBy(bytesRead)
            }
            return bytesRead
        }
    }.buffer()
}
