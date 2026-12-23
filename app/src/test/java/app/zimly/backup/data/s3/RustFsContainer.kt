package app.zimly.backup.data.s3

import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.utility.DockerImageName

/**
 * [RustFS](https://rustfs.com) S3 compatible server for tests, the successor of the Minio server.
 */
class RustFsContainer(
    image: String = IMAGE,
    private val accessKey: String = "test",
    private val secretKey: String = "testtest",
) : GenericContainer<RustFsContainer>(DockerImageName.parse(image)) {

    companion object {
        const val IMAGE = "rustfs/rustfs:1.0.0"
        const val PORT = 9000
    }

    init {
        withEnv("RUSTFS_ACCESS_KEY", accessKey)
        withEnv("RUSTFS_SECRET_KEY", secretKey)
        withExposedPorts(PORT)
        waitingFor(Wait.forHttp("/health").forPort(PORT).forStatusCode(200))
    }

    val s3URL: String
        get() = "http://$host:${getMappedPort(PORT)}"

    val user: String get() = accessKey
    val password: String get() = secretKey
}
