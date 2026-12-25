package app.zimly.backup.data.s3

import android.util.Log
import aws.sdk.kotlin.services.s3.S3Client
import aws.sdk.kotlin.services.s3.model.BucketAlreadyOwnedByYou
import aws.sdk.kotlin.services.s3.model.CreateBucketRequest
import aws.sdk.kotlin.services.s3.model.Delete
import aws.sdk.kotlin.services.s3.model.DeleteObjectRequest
import aws.sdk.kotlin.services.s3.model.DeleteObjectsRequest
import aws.sdk.kotlin.services.s3.model.GetObjectRequest
import aws.sdk.kotlin.services.s3.model.HeadBucketRequest
import aws.sdk.kotlin.services.s3.model.HeadObjectRequest
import aws.sdk.kotlin.services.s3.model.ListObjectsV2Request
import aws.sdk.kotlin.services.s3.model.NotFound
import aws.sdk.kotlin.services.s3.model.ObjectIdentifier
import aws.sdk.kotlin.services.s3.model.PutObjectRequest
import aws.sdk.kotlin.services.s3.model.S3Exception
import aws.smithy.kotlin.runtime.auth.awscredentials.Credentials
import aws.smithy.kotlin.runtime.auth.awscredentials.CredentialsProvider
import aws.smithy.kotlin.runtime.InternalApi
import aws.smithy.kotlin.runtime.ServiceErrorMetadata
import aws.smithy.kotlin.runtime.client.config.RequestHttpChecksumConfig
import aws.smithy.kotlin.runtime.client.config.ResponseHttpChecksumConfig
import aws.smithy.kotlin.runtime.content.asByteStream
import aws.smithy.kotlin.runtime.content.toFlow
import aws.smithy.kotlin.runtime.http.response.HttpResponse
import aws.smithy.kotlin.runtime.net.url.Url
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlin.time.Duration.Companion.minutes

/**
 * [S3Repository] backed by the AWS SDK for Kotlin. Works with AWS and S3 compatible providers.
 *
 * The underlying [S3Client] is created lazily once and should be released using [close].
 */
class AwsS3Repository(
    private val url: String,
    private val key: String,
    private val secret: String,
    private val bucket: String,
    private val region: String? = null,
    private val virtualHostedStyle: Boolean = false
) : S3Repository, AutoCloseable {

    companion object {
        private val TAG: String? = AwsS3Repository::class.simpleName
        private const val DEFAULT_REGION = "us-east-1"
        private const val MAX_DELETE_BATCH = 1000
        private const val BUFFER_SIZE = 64 * 1024
    }

    private val uploadProgress = UploadProgressInterceptor()

    private val clientDelegate = lazy { buildClient() }
    private val client: S3Client by clientDelegate

    private fun buildClient(): S3Client {
        try {
            return S3Client {
                region = this@AwsS3Repository.region?.takeIf { it.isNotBlank() } ?: DEFAULT_REGION
                endpointUrl = Url.parse(url)
                credentialsProvider = object : CredentialsProvider {
                    override suspend fun resolve(attributes: aws.smithy.kotlin.runtime.collections.Attributes): Credentials =
                        Credentials(key, secret)
                }
                forcePathStyle = !virtualHostedStyle
                interceptors += uploadProgress
                requestChecksumCalculation = RequestHttpChecksumConfig.WHEN_REQUIRED
                responseChecksumValidation = ResponseHttpChecksumConfig.WHEN_REQUIRED
                httpClient {
                    connectTimeout = 5.minutes
                    socketReadTimeout = 5.minutes
                    socketWriteTimeout = 5.minutes
                }
            }
        } catch (e: Exception) {
            throw Exception("Failed to initialize S3 client: ${e.message}", e)
        }
    }

    override fun close() {
        if (clientDelegate.isInitialized()) client.close()
    }

    /**
     * Maps SDK exceptions to the SDK agnostic [S3RepositoryException].
     */
    @OptIn(InternalApi::class)
    private fun Throwable.toRepositoryException(): Throwable {
        if (this !is S3Exception) return this
        val response = sdkErrorMetadata.attributes.getOrNull(ServiceErrorMetadata.ProtocolResponse) as? HttpResponse
        return S3RepositoryException(
            response?.status?.value,
            sdkErrorMetadata.errorCode,
            message,
            this
        )
    }

    private suspend inline fun <T> mapErrors(block: () -> T): T {
        try {
            return block()
        } catch (e: S3Exception) {
            throw e.toRepositoryException()
        }
    }

    override suspend fun bucketExists(): Boolean = mapErrors {
        try {
            client.headBucket(HeadBucketRequest { bucket = this@AwsS3Repository.bucket })
            true
        } catch (_: NotFound) {
            false
        }
    }

    override suspend fun createBucket(bucket: String) = mapErrors {
        try {
            client.createBucket(CreateBucketRequest { this.bucket = bucket })
            Unit
        } catch (_: BucketAlreadyOwnedByYou) {
            Unit
        }
    }

    override suspend fun listObjects(): List<S3Object> = mapErrors {
        val result = mutableListOf<S3Object>()
        var token: String? = null
        do {
            val response = client.listObjectsV2(ListObjectsV2Request {
                bucket = this@AwsS3Repository.bucket
                continuationToken = token
            })
            response.contents?.forEach {
                val modified = it.lastModified?.let { instant ->
                    ZonedDateTime.ofInstant(
                        java.time.Instant.ofEpochSecond(instant.epochSeconds, instant.nanosecondsOfSecond.toLong()),
                        ZoneOffset.UTC
                    )
                } ?: ZonedDateTime.now(ZoneOffset.UTC)
                result.add(S3Object(it.key!!, it.size ?: 0L, it.eTag ?: "", modified))
            }
            token = if (response.isTruncated == true) response.nextContinuationToken else null
        } while (token != null)
        result
    }

    override suspend fun stat(name: String): S3ObjectMetadata = mapErrors {
        val response = client.headObject(HeadObjectRequest {
            bucket = this@AwsS3Repository.bucket
            key = name
        })
        S3ObjectMetadata(
            name = name,
            size = response.contentLength ?: 0L,
            contentType = response.contentType,
            etag = response.eTag,
            modified = response.lastModified?.let {
                ZonedDateTime.ofInstant(
                    java.time.Instant.ofEpochSecond(it.epochSeconds, it.nanosecondsOfSecond.toLong()),
                    ZoneOffset.UTC
                )
            }
        )
    }

    /**
     * Downloads a file from S3 and tracks the [Progress] while writing to the [OutputStream].
     *
     * It's important to close the passed stream here.
     */
    override suspend fun get(name: String, size: Long, outputStream: OutputStream): Flow<Progress> =
        channelFlow {
            val progressTracker = ProgressTracker(size)

            val progressJob = launch {
                progressTracker.observe().collect { send(it) }
            }

            try {
                mapErrors {
                    client.getObject(GetObjectRequest {
                        this.bucket = this@AwsS3Repository.bucket
                        this.key = name
                    }) { response ->
                        outputStream.use { os ->
                            response.body?.toFlow(BUFFER_SIZE.toLong())?.collect { chunk ->
                                withContext(Dispatchers.IO) { os.write(chunk) }
                                progressTracker.stepBy(chunk.size.toLong())
                            }
                            os.flush()
                        }
                    }
                }
            } catch (e: Exception) {
                progressJob.cancel()
                throw e
            }

            // Wait for progress to finish naturally (progressTracker.observe completes on 100%)
            progressJob.join()
        }

    override suspend fun remove(name: String): Unit = mapErrors {
        client.deleteObject(DeleteObjectRequest {
            bucket = this@AwsS3Repository.bucket
            key = name
        })
        Unit
    }

    suspend fun removeAll() = mapErrors {
        listObjects().map { it.name }.chunked(MAX_DELETE_BATCH).forEach { batch ->
            val response = client.deleteObjects(DeleteObjectsRequest {
                bucket = this@AwsS3Repository.bucket
                delete = Delete {
                    objects = batch.map { name -> ObjectIdentifier { key = name } }
                    quiet = true
                }
            })
            response.errors?.forEach {
                Log.e(TAG, "Error deleting ${it.key}: ${it.message}")
            }
        }
    }

    override suspend fun put(
        stream: InputStream,
        name: String,
        contentType: String,
        size: Long
    ): Flow<Progress> = channelFlow {

        val progressTracker = ProgressTracker(size)
        launch {
            progressTracker.observe().collect { send(it) }
        }
        try {
            val request = PutObjectRequest {
                this.bucket = this@AwsS3Repository.bucket
                this.key = name
                this.contentType = contentType
                this.contentLength = size
                this.body = stream.asByteStream(size)
            }
            uploadProgress.track(request, progressTracker, size).use { handle ->
                mapErrors { client.putObject(request) }
                // Aligns the progress with the object size, regardless of encoding overhead
                handle.complete()
            }
        } finally {
            stream.close()
        }
    }
}
