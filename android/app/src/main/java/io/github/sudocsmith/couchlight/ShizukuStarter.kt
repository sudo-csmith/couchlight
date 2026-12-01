package io.github.sudocsmith.couchlight

import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Keeps Shizuku running, so that Aurora (its installer set to Shizuku) installs app updates without
 * asking. Shizuku's service has to be started over adb, and it stops when the Shield restarts; without
 * root it cannot start itself. The Shield keeps its network adb on across restarts (Developer options,
 * Network debugging, port 5555), so Couchlight connects to its own adb at 127.0.0.1 and runs Shizuku's
 * starter, the command a computer would run. Nothing leaves the Shield.
 *
 * The first connection makes the TV ask "Allow network debugging?" for Couchlight's key ("Always
 * allow"). The key is made in the Android keystore and cannot be read out of it. Android forgets an
 * approved key that goes unused for 7 days, so the check runs whenever the home screen shows (at most
 * once an hour), which keeps the key in use and restarts Shizuku if it ever stops.
 */
object ShizukuStarter {
    private const val SHIZUKU = "moe.shizuku.privileged.api"
    private const val ADB_PORT = 5555
    private const val CHECK_EVERY_MS = 60 * 60_000L
    private const val ASK_EVERY_MS = 24 * 60 * 60_000L

    // After a restart adb may not be listening yet: try again a few times.
    private val RETRY_AFTER_S = longArrayOf(0, 15, 30, 60, 120, 300)

    // Runs on the Shield as adb's shell user. Prints nothing if Shizuku is running or not installed.
    private const val START =
        "p=\$(pm path $SHIZUKU | head -1 | cut -d: -f2); [ -n \"\$p\" ] || exit 0; " +
            "pidof shizuku_server >/dev/null && exit 0; " +
            "\$(ls \$(dirname \$p)/lib/*/libshizuku.so | head -1) 2>&1"

    private val busy = AtomicBoolean(false)
    @Volatile private var lastOk = 0L
    @Volatile private var lastAsked = 0L

    /** Called when the home screen shows. */
    fun check(ctx: Context) {
        if (lastOk != 0L && SystemClock.elapsedRealtime() - lastOk < CHECK_EVERY_MS) return
        if (!installed(ctx)) return
        if (!busy.compareAndSet(false, true)) return
        thread(name = "shizuku-check", isDaemon = true) {
            try {
                for (wait in RETRY_AFTER_S) {
                    Thread.sleep(wait * 1000)
                    val mayAsk = lastAsked == 0L || SystemClock.elapsedRealtime() - lastAsked > ASK_EVERY_MS
                    try {
                        val said = Adb.connect(ADB_PORT, mayAsk).use { it.shell(START) }.trim()
                        if (said.isNotEmpty()) Log.i("Couchlight", "Shizuku was not running: started it (${said.lines().last()})")
                        lastOk = SystemClock.elapsedRealtime()
                        return@thread
                    } catch (e: Adb.NotAllowed) {
                        if (mayAsk) lastAsked = SystemClock.elapsedRealtime()
                        Log.w("Couchlight", "Shizuku check: the Shield's adb has not approved Couchlight's key")
                        return@thread
                    } catch (e: Exception) {
                        Log.w("Couchlight", "Shizuku check failed: $e")
                    }
                }
            } finally {
                busy.set(false)
            }
        }
    }

    private fun installed(ctx: Context) =
        try { ctx.packageManager.getPackageInfo(SHIZUKU, 0); true } catch (e: PackageManager.NameNotFoundException) { false }

    /** The smallest adb client that runs one shell command: connect, prove the key, open "shell:". */
    private class Adb private constructor(private val socket: Socket) : Closeable {
        class NotAllowed : IOException()

        private class Message(val command: Int, val arg0: Int, val arg1: Int, val data: ByteArray)

        private val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
        private val output = socket.getOutputStream()

        companion object {
            private const val CNXN = 0x4e584e43
            private const val AUTH = 0x48545541
            private const val OPEN = 0x4e45504f
            private const val OKAY = 0x59414b4f
            private const val CLSE = 0x45534c43
            private const val WRTE = 0x45545257
            private const val VERSION = 0x01000001
            private const val MAX_DATA = 1024 * 1024
            private const val AUTH_TOKEN = 1
            private const val AUTH_SIGNATURE = 2
            private const val AUTH_PUBLIC_KEY = 3

            fun connect(port: Int, mayAsk: Boolean): Adb {
                val socket = Socket()
                try {
                    socket.connect(InetSocketAddress("127.0.0.1", port), 3000)
                    socket.soTimeout = 10_000
                    return Adb(socket).also { it.handshake(mayAsk) }
                } catch (e: Throwable) {
                    socket.close()
                    throw e
                }
            }
        }

        private fun handshake(mayAsk: Boolean) {
            send(CNXN, VERSION, MAX_DATA, "host::\u0000".toByteArray())
            var signed = false
            while (true) {
                val m = read()
                if (m.command == CNXN) return
                if (m.command != AUTH || m.arg0 != AUTH_TOKEN) throw IOException("unexpected adb message ${m.command}")
                if (!signed) {
                    send(AUTH, AUTH_SIGNATURE, 0, Key.sign(m.data))
                    signed = true
                    continue
                }
                // The key is not approved (yet): offering it makes the TV ask.
                if (!mayAsk) throw NotAllowed()
                send(AUTH, AUTH_PUBLIC_KEY, 0, Key.public())
                socket.soTimeout = 60_000
                val answer = try { read() } catch (e: IOException) { throw NotAllowed() }
                if (answer.command != CNXN) throw NotAllowed()
                socket.soTimeout = 10_000
                return
            }
        }

        fun shell(command: String): String {
            socket.soTimeout = 30_000
            send(OPEN, 1, 0, "shell:$command\u0000".toByteArray())
            val out = ByteArrayOutputStream()
            while (true) {
                val m = read()
                when (m.command) {
                    WRTE -> { out.write(m.data); send(OKAY, 1, m.arg0, ByteArray(0)) }
                    CLSE -> return out.toString("UTF-8")
                }
            }
        }

        private fun send(command: Int, arg0: Int, arg1: Int, data: ByteArray) {
            val b = ByteBuffer.allocate(24 + data.size).order(ByteOrder.LITTLE_ENDIAN)
            b.putInt(command).putInt(arg0).putInt(arg1).putInt(data.size)
                .putInt(data.sumOf { it.toInt() and 0xff }).putInt(command.inv()).put(data)
            output.write(b.array())
            output.flush()
        }

        private fun read(): Message {
            val header = ByteArray(24).also { input.readFully(it) }
            val b = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            val command = b.int
            val arg0 = b.int
            val arg1 = b.int
            val length = b.int
            if (length !in 0..MAX_DATA) throw IOException("bad adb message length $length")
            return Message(command, arg0, arg1, ByteArray(length).also { input.readFully(it) })
        }

        override fun close() = socket.close()
    }

    /** Couchlight's adb key: RSA 2048 in the Android keystore. */
    private object Key {
        private const val ALIAS = "couchlight_adb"

        // DER start of a SHA-1 DigestInfo: adb signs its 20-byte token as if it were a SHA-1 digest.
        private val SHA1_INFO = byteArrayOf(0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14)

        private fun entry(): KeyStore.PrivateKeyEntry {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (!store.containsAlias(ALIAS)) {
                KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").run {
                    initialize(
                        KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                            .setKeySize(2048)
                            .setDigests(KeyProperties.DIGEST_NONE)
                            .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                            .build()
                    )
                    generateKeyPair()
                }
            }
            return store.getEntry(ALIAS, null) as KeyStore.PrivateKeyEntry
        }

        fun sign(token: ByteArray): ByteArray = Signature.getInstance("NONEwithRSA").run {
            initSign(entry().privateKey)
            update(SHA1_INFO)
            update(token)
            sign()
        }

        /** The public key in adb's format: base64 of its RSAPublicKey struct, a space, a name. */
        fun public(): ByteArray {
            val key = entry().certificate.publicKey as RSAPublicKey
            val n = key.modulus
            val r32 = BigInteger.ONE.shiftLeft(32)
            val struct = ByteBuffer.allocate(4 + 4 + 256 + 256 + 4).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(64) // modulus length in 32-bit words
                .putInt(r32.subtract(n.mod(r32).modInverse(r32)).toInt()) // -1 / n[0] mod 2^32
                .put(littleEndian(n))
                .put(littleEndian(BigInteger.ONE.shiftLeft(4096).mod(n))) // (2^2048)^2 mod n
                .putInt(key.publicExponent.toInt())
            return (Base64.encodeToString(struct.array(), Base64.NO_WRAP) + " couchlight@shield\u0000").toByteArray()
        }

        private fun littleEndian(v: BigInteger) = ByteArray(256).also { out ->
            val be = v.toByteArray()
            for (i in 0 until minOf(256, be.size)) out[i] = be[be.size - 1 - i]
        }
    }
}
