package app.zimly.backup.data.s3

import aws.smithy.kotlin.runtime.InternalApi
import aws.smithy.kotlin.runtime.auth.awssigning.AwsSigningAttributes
import aws.smithy.kotlin.runtime.auth.awssigning.HashSpecification
import aws.smithy.kotlin.runtime.client.ProtocolRequestInterceptorContext
import aws.smithy.kotlin.runtime.http.HttpBody
import aws.smithy.kotlin.runtime.http.interceptors.HttpInterceptor
import aws.smithy.kotlin.runtime.http.request.HttpRequest
import aws.smithy.kotlin.runtime.http.request.toBuilder
import aws.smithy.kotlin.runtime.io.SdkBuffer
import aws.smithy.kotlin.runtime.io.SdkByteReadChannel
import aws.smithy.kotlin.runtime.io.SdkSource
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * SDK native upload progress tracking: A smithy [HttpInterceptor] that wraps the request body right
 * before it's handed to the HTTP engine and reports the bytes read to a [ProgressTracker].
 *
 * The interceptor is registered once on the shared S3 client. Individual uploads opt in by
 * calling [track] with the very same request instance that is passed to the client. This keeps the
 * client reusable, no per-upload client or configuration is needed.
 *
 * Caveats:
 * * Request signing (e.g. aws-chunked) can add framing bytes to the body, hence the reported
 *   bytes are clamped to the object size.
 * * Retries re-send the body: Only bytes beyond the highest reported position are emitted.
 */
@OptIn(InternalApi::class)
internal class UploadProgressInterceptor : HttpInterceptor {

    private class Upload(val tracker: ProgressTracker, val size: Long) {
        private var reported = 0L

        /**
         * Reports the position of the current attempt, only advancing, never exceeding [size].
         *
         * The body is read in small chunks. Steps are batched, the [ProgressTracker] buffer is
         * limited and drops values when the observer is slower than the producer.
         */
        @Synchronized
        fun advanceTo(position: Long) {
            val target = minOf(position, size)
            if (target - reported >= MIN_STEP || (target == size && target > reported)) {
                tracker.stepBy(target - reported)
                reported = target
            }
        }

        @Synchronized
        fun complete() = advanceTo(size)
    }

    private companion object {
        const val MIN_STEP = 256L * 1024
    }

    private val uploads: MutableMap<Any, Upload> = Collections.synchronizedMap(IdentityHashMap())

    /**
     * Starts tracking the [request] (identity based). Close the returned handle once the call is done.
     * Completes the progress when [Handle.complete] is called.
     */
    fun track(request: Any, tracker: ProgressTracker, size: Long): Handle {
        val upload = Upload(tracker, size)
        uploads[request] = upload
        return Handle(request, upload)
    }

    inner class Handle internal constructor(private val request: Any, private val upload: Any) : AutoCloseable {
        fun complete() = (upload as Upload).complete()
        override fun close() {
            uploads.remove(request)
        }
    }

    /**
     * Tracked uploads are sent with an unsigned payload: Otherwise the SDK hashes the payload for
     * signing (e.g. over plain http) and has to rewind the stream afterwards, which is not possible
     * for one-shot input streams. This also avoids aws-chunked framing in the counted bytes.
     */
    override suspend fun modifyBeforeSigning(
        context: ProtocolRequestInterceptorContext<Any, HttpRequest>
    ): HttpRequest {
        if (uploads.containsKey(context.request)) {
            context.executionContext[AwsSigningAttributes.HashSpecification] = HashSpecification.UnsignedPayload
        }
        return context.protocolRequest
    }

    override suspend fun modifyBeforeTransmit(
        context: ProtocolRequestInterceptorContext<Any, HttpRequest>
    ): HttpRequest {
        val upload = uploads[context.request] ?: return context.protocolRequest
        val request = context.protocolRequest.toBuilder()
        // Every attempt starts from scratch
        val attempt = AtomicLong(0)
        val count: (Long) -> Unit = { read -> upload.advanceTo(attempt.addAndGet(read)) }
        request.body = request.body.counted(count)
        return request.build()
    }
}

private fun HttpBody.counted(count: (Long) -> Unit): HttpBody {
    val delegate = this
    return when (delegate) {
        is HttpBody.Empty -> delegate
        is HttpBody.Bytes -> object : HttpBody.Bytes() {
            override val contentLength = delegate.contentLength
            override fun bytes(): ByteArray = delegate.bytes().also { count(it.size.toLong()) }
        }

        is HttpBody.SourceContent -> object : HttpBody.SourceContent() {
            override val contentLength = delegate.contentLength
            override val isOneShot = delegate.isOneShot
            override val isDuplex = delegate.isDuplex
            override fun readFrom(): SdkSource = CountingSource(delegate.readFrom(), count)
        }

        is HttpBody.ChannelContent -> object : HttpBody.ChannelContent() {
            override val contentLength = delegate.contentLength
            override val isOneShot = delegate.isOneShot
            override val isDuplex = delegate.isDuplex
            override fun readFrom(): SdkByteReadChannel = CountingChannel(delegate.readFrom(), count)
        }
    }
}

private class CountingSource(
    private val delegate: SdkSource,
    private val count: (Long) -> Unit
) : SdkSource by delegate {
    override fun read(sink: SdkBuffer, limit: Long): Long {
        val read = delegate.read(sink, limit)
        if (read > 0) count(read)
        return read
    }
}

private class CountingChannel(
    private val delegate: SdkByteReadChannel,
    private val count: (Long) -> Unit
) : SdkByteReadChannel by delegate {
    override suspend fun read(sink: SdkBuffer, limit: Long): Long {
        val read = delegate.read(sink, limit)
        if (read > 0) count(read)
        return read
    }
}
