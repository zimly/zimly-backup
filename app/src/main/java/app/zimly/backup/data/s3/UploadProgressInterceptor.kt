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

/**
 * SDK native upload progress tracking: A smithy [HttpInterceptor] that wraps the request body right
 * before it's handed to the HTTP engine and reports the bytes read to a [ProgressTracker].
 *
 * Register it for a single upload only, e.g. `client.withConfig { interceptors += interceptor }`.
 *
 * Caveats:
 * * The reported bytes are clamped to [size], signing/framing must not inflate the progress.
 * * Retries re-send the body: Only bytes beyond the highest reported position are emitted.
 */
@OptIn(InternalApi::class)
internal class UploadProgressInterceptor(
    private val tracker: ProgressTracker,
    private val size: Long
) : HttpInterceptor {

    private companion object {
        const val MIN_STEP = 256L * 1024
    }

    private var reported = 0L

    /**
     * Reports the [position] of the current attempt, only advancing, never exceeding [size].
     *
     * The body is read in small chunks. Steps are batched, the [ProgressTracker] buffer is
     * limited and drops values when the observer is slower than the producer.
     */
    @Synchronized
    private fun advanceTo(position: Long) {
        val target = minOf(position, size)
        if (target - reported >= MIN_STEP || (target == size && target > reported)) {
            tracker.stepBy(target - reported)
            reported = target
        }
    }

    /**
     * Aligns the progress with the object size, call after the upload succeeded.
     */
    fun complete() = advanceTo(size)

    /**
     * Unsigned payload: Otherwise the SDK hashes the payload for signing (e.g. over plain http) and
     * has to rewind the stream afterwards, which is not possible for one-shot input streams. This
     * also avoids aws-chunked framing in the counted bytes.
     */
    override suspend fun modifyBeforeSigning(
        context: ProtocolRequestInterceptorContext<Any, HttpRequest>
    ): HttpRequest {
        context.executionContext[AwsSigningAttributes.HashSpecification] = HashSpecification.UnsignedPayload
        return context.protocolRequest
    }

    override suspend fun modifyBeforeTransmit(
        context: ProtocolRequestInterceptorContext<Any, HttpRequest>
    ): HttpRequest {
        val builder = context.protocolRequest.toBuilder()
        var attempt = 0L // Every attempt starts from scratch
        val count: (Long) -> Unit = { read -> advanceTo(read.let { attempt += it; attempt }) }
        builder.body = when (val body = builder.body) {
            is HttpBody.SourceContent -> object : HttpBody.SourceContent() {
                override val contentLength = body.contentLength
                override val isOneShot = body.isOneShot
                override val isDuplex = body.isDuplex
                override fun readFrom(): SdkSource = CountingSource(body.readFrom(), count)
            }

            is HttpBody.ChannelContent -> object : HttpBody.ChannelContent() {
                override val contentLength = body.contentLength
                override val isOneShot = body.isOneShot
                override val isDuplex = body.isDuplex
                override fun readFrom(): SdkByteReadChannel = CountingChannel(body.readFrom(), count)
            }

            // Empty and in-memory bodies are small, covered by complete()
            else -> body
        }
        return builder.build()
    }
}

private class CountingSource(
    private val delegate: SdkSource,
    private val count: (Long) -> Unit
) : SdkSource by delegate {
    override fun read(sink: SdkBuffer, limit: Long): Long =
        delegate.read(sink, limit).also { if (it > 0) count(it) }
}

private class CountingChannel(
    private val delegate: SdkByteReadChannel,
    private val count: (Long) -> Unit
) : SdkByteReadChannel by delegate {
    override suspend fun read(sink: SdkBuffer, limit: Long): Long =
        delegate.read(sink, limit).also { if (it > 0) count(it) }
}
