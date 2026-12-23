package app.zimly.backup.data.s3

/**
 * The AWS SDK detects Android by the presence of the android.os.Build classes and reads
 * [android.os.Build.VERSION.RELEASE] reflectively for its user agent. In plain JVM unit tests it is
 * unset (null) in the mockable android jar, so provide a value here.
 *
 * SDK_INT is left alone on purpose: A positive value makes okhttp pick its Android platform, which
 * does not work on a JVM.
 *
 * The field is static final, hence the [sun.misc.Unsafe] detour.
 */
@Suppress("DEPRECATION", "removal")
object AndroidBuildStub {

    private val unsafe: sun.misc.Unsafe by lazy {
        val f = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        f.isAccessible = true
        f.get(null) as sun.misc.Unsafe
    }

    fun install() {
        val version = Class.forName("android.os.Build\$VERSION")
        val release = version.getDeclaredField("RELEASE")
        unsafe.putObject(unsafe.staticFieldBase(release), unsafe.staticFieldOffset(release), "14")
    }
}
