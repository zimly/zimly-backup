package app.zimly.backup.data.s3

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class S3RepositoryExceptionTest {

    @Test
    fun describeContainsStatusMessageAndErrorCode() {
        val e = S3RepositoryException(403, "AccessDenied", "Access Denied")

        val description = e.describe()

        assertTrue(description.contains("status: 403"), description)
        assertTrue(description.contains("Access Denied"), description)
        assertTrue(description.contains("errorCode: AccessDenied"), description)
    }

    @Test
    fun describeDoesNotFailWithoutStatusAndCode() {
        val e = S3RepositoryException(null, null, null)

        assertEquals("status: null, message: null, errorCode: null", e.describe())
    }

    @Test
    fun keepsCause() {
        val cause = RuntimeException("sdk")

        val e = S3RepositoryException(500, "InternalError", "boom", cause)

        assertSame(cause, e.cause)
        assertEquals("boom", e.message)
    }
}
