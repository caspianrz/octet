package com.caspianrz.octet

import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.caspianrz.octet.data.local.OctetDatabase
import com.caspianrz.octet.data.preferences.OctetPreferences
import com.caspianrz.octet.data.repository.DownloadRepository
import com.caspianrz.octet.data.storage.DownloadExporter
import org.json.JSONArray
import com.caspianrz.octet.engine.NativeDownloadEngine
import com.caspianrz.octet.engine.NativeEngine
import com.caspianrz.octet.model.DownloadSource
import com.caspianrz.octet.model.DownloadState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.EOFException
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.security.auth.x500.X500Principal
import kotlin.concurrent.thread

@RunWith(AndroidJUnit4::class)
class NativeEngineTest {
    @Test
    fun readsVersionFromPackagedNativeLibrary() {
        assertTrue(NativeEngine.version().matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+")))
    }

    @Test
    fun downloadsThroughTheRepositoryAndRecordsCompletedHistory() {
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        withFixture(server) { directory, payload ->
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val url = "http://127.0.0.1:${server.localPort}/fixture"
            val database = Room.inMemoryDatabaseBuilder(context, OctetDatabase::class.java).build()
            try {
                runBlocking {
                    val scope = CoroutineScope(SupervisorJob())
                    val preferences = OctetPreferences(context)
                    val previousDestination = preferences.destinationTree.first()
                    try {
                        preferences.setDestination(null)
                        val repository = DownloadRepository(
                            database, preferences, NativeDownloadEngine(directory), scope,
                            exporter = DownloadExporter(context), stagingDirectory = directory,
                        )
                        repository.enqueue(requireNotNull(DownloadSource.fromLink(url)).copy(name = "é.bin"))
                        val transfer = withTimeout(15_000) {
                            repository.downloads.first { rows -> rows.singleOrNull()?.let {
                                it.state == DownloadState.FAILED || it.exportStatus in setOf("SAVED", "FAILED")
                            } == true }.single()
                        }
                        assertEquals(transfer.error, DownloadState.COMPLETED, transfer.state)
                        assertEquals(payload.size.toLong(), transfer.downloadedBytes)
                        assertEquals("é.bin", transfer.displayName)
                        assertArrayEquals(payload, File(requireNotNull(transfer.destination)).readBytes())
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            assertEquals(transfer.exportError, "SAVED", transfer.exportStatus)
                            val uri = Uri.parse(JSONArray(transfer.exportUris).getString(0))
                            try {
                                assertArrayEquals(payload, context.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
                            } finally {
                                context.contentResolver.delete(uri, null, null)
                            }
                        } else {
                            assertEquals("FAILED", transfer.exportStatus) // SAF folder is required on Android 8–9.
                        }
                    } finally {
                        scope.coroutineContext[Job]?.cancelAndJoin()
                        preferences.setDestination(previousDestination)
                    }
                }
            } finally {
                database.close()
            }
        }
    }

    @Test
    fun downloadsOverTlsWithCertificateAndHostnameVerification() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val trust = Files.createTempDirectory(context.cacheDir.toPath(), "tls-fixture-").toFile()
        try {
            val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            val certificate = localhostCertificate(keys)
            File(trust, "localhost.der").writeBytes(certificate.encoded)
            val password = charArrayOf()
            val store = KeyStore.getInstance("PKCS12").apply {
                load(null)
                setKeyEntry("localhost", keys.private, password, arrayOf(certificate))
            }
            val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
                init(store, password)
            }
            val tls = SSLContext.getInstance("TLS").apply { init(managers.keyManagers, null, null) }
            val server = tls.serverSocketFactory.createServerSocket(
                0, 8, InetAddress.getByName("127.0.0.1"),
            ) as SSLServerSocket
            withFixture(server) { directory, payload ->
                NativeEngine.initialize(directory.absolutePath.encodeToByteArray(), trust.absolutePath.encodeToByteArray())
                val url = "https://localhost:${server.localPort}/fixture"
                assertTrue(NativeEngine.add("fixture".encodeToByteArray(), url.encodeToByteArray(), "é.bin".encodeToByteArray()))
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
                var snapshot = emptyList<String>()
                while (System.nanoTime() < deadline) {
                    snapshot = NativeEngine.transfers(false).map { it.decodeToString() }
                    if (snapshot.getOrNull(1) in setOf("COMPLETED", "FAILED")) break
                    Thread.sleep(25)
                }
                assertEquals(snapshot.toString(), "COMPLETED", snapshot.getOrNull(1))
                assertEquals(payload.size.toString(), snapshot[4])
                assertArrayEquals(payload, File(snapshot[8]).readBytes())
            }
        } finally {
            trust.deleteRecursively()
        }
    }

    private fun localhostCertificate(keys: KeyPair): X509Certificate {
        // Java exposes signing and certificate parsing, and the fixture needs
        // only a self-signed, short-lived X.509 certificate with a local name.
        val subject = X500Principal("CN=localhost").encoded
        val sha256WithRsa = byteArrayOf(0x30, 0x0d, 0x06, 0x09, 0x2a, 0x86.toByte(), 0x48,
            0x86.toByte(), 0xf7.toByte(), 0x0d, 0x01, 0x01, 0x0b, 0x05, 0x00)
        val day = TimeUnit.DAYS.toMillis(1)
        val now = System.currentTimeMillis()
        val utc = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.ROOT).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val validity = der(0x30,
            der(0x17, utc.format(Date(now - day)).encodeToByteArray()) +
                der(0x17, utc.format(Date(now + day)).encodeToByteArray()))
        val body = der(0x30, der(0x02, byteArrayOf(1)) + sha256WithRsa + subject +
            validity + subject + keys.public.encoded)
        val signature = Signature.getInstance("SHA256withRSA").apply {
            initSign(keys.private)
            update(body)
        }.sign()
        val encoded = der(0x30, body + sha256WithRsa + der(0x03, byteArrayOf(0) + signature))
        return CertificateFactory.getInstance("X.509").generateCertificate(encoded.inputStream()) as X509Certificate
    }

    private fun der(tag: Int, bytes: ByteArray): ByteArray {
        val size = bytes.size
        val length = when {
            size < 128 -> byteArrayOf(size.toByte())
            size < 256 -> byteArrayOf(0x81.toByte(), size.toByte())
            else -> byteArrayOf(0x82.toByte(), (size shr 8).toByte(), size.toByte())
        }
        return byteArrayOf(tag.toByte()) + length + bytes
    }

    private fun withFixture(server: ServerSocket, check: (File, ByteArray) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "native-test-").toFile()
        val payload = ByteArray(72_115) { (it * 17 + 3).toByte() }
        server.soTimeout = 10_000
        val serverError = AtomicReference<Throwable>()
        val worker = thread {
            try {
                // Both the bounded probe and the full request receive a 200.
                repeat(2) { request ->
                    server.accept().use { socket ->
                        socket.soTimeout = 5_000
                        val input = socket.getInputStream().bufferedReader()
                        do {
                            val line = input.readLine() ?: throw EOFException()
                        } while (line.isNotEmpty())
                        val headers = "HTTP/1.1 200 OK\r\n" +
                            "Content-Length: ${payload.size}\r\nConnection: close\r\n\r\n"
                        socket.getOutputStream().apply {
                            write(headers.encodeToByteArray())
                            write(if (request == 0) payload.copyOf(1) else payload)
                            flush()
                        }
                    }
                }
            } catch (error: Throwable) {
                serverError.set(error)
            }
        }

        try {
            check(directory, payload)
            worker.join(1_000)
            serverError.get()?.let { throw AssertionError("Fixture server failed", it) }
        } finally {
            NativeEngine.shutdown()
            server.close()
            worker.join(6_000)
            directory.deleteRecursively()
        }
    }
}
