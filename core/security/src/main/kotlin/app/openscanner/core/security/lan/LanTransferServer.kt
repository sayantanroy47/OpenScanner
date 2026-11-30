// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security.lan

import app.openscanner.core.common.OsLog
import app.openscanner.core.security.EgressAuditLog
import app.openscanner.core.security.EgressEntry
import app.openscanner.core.security.EgressOutcome
import app.openscanner.core.security.EgressPurpose
import kotlinx.coroutines.runBlocking
import java.io.BufferedInputStream
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Why a transfer server stopped (FR-SND-016). The screen says each one in its own words. */
enum class LanStopReason {
    /** The person pressed Stop, or the screen that started it left. */
    STOPPED,

    /** Ten minutes passed with no request and no download running. */
    IDLE,

    /** An hour passed since it started, whatever was happening. */
    TIME_LIMIT,

    /** Five wrong PINs were typed: someone may be guessing. */
    TOO_MANY_PINS,
}

/** What a running server tells the screen that started it. Both are called on the server's own threads. */
interface LanServerEvents {
    /** [offer] finished downloading; [downloads] is how many downloads have finished since the server started. */
    fun onDownloaded(offer: LanOffer, downloads: Int) {}

    /** The server stopped and will answer nothing more. Called once. */
    fun onStopped(reason: LanStopReason) {}
}

/** Where a started server can be reached, the PIN that opens it, and the certificate the browser should be shown. */
class LanEndpoint(
    /** `https://<Wi-Fi address>:<port>/`, the address the phone shows and puts in the QR code. */
    val url: String,
    val port: Int,
    /** Six digits, made with [SecureRandom]. */
    val pin: String,
    /**
     * The SHA-256 fingerprint of this session's certificate, as browsers show it: 32 upper-case hex pairs joined by colons
     * (`3F:9A:...`). The phone shows it so the person can compare it with the browser's certificate viewer before typing the PIN.
     */
    val fingerprint: String,
)

/**
 * The phone's local file server for "Send to a computer" (FR-SND-016, M7 decision D9).
 *
 * It exists for one screen: the transfer screen starts it with the files the person chose and stops it when the person presses
 * Stop or the screen leaves. Everything about it is chosen so that, while it runs, only the computer the person is sitting at
 * can take those files, and only those files:
 *
 * - **It speaks HTTPS only** (A10-101). Each session makes a new P-256 key and a self-signed certificate for the Wi-Fi address
 *   ([LanCertificate]), held in memory and gone when the server stops. The PIN, the session cookie and the files travel inside
 *   TLS 1.2 or 1.3, so someone who can see the Wi-Fi's frames (an open network, a shared password) sees none of them. There is no
 *   plain-HTTP port and no fallback: a browser that asks for `http://` gets no answer. The browser warns once per session that no
 *   authority vouches for the certificate; the phone shows the certificate's fingerprint so the person can check it before they
 *   go on (see [LanEndpoint.fingerprint]). The session cookie is `Secure`.
 * - **It listens on the Wi-Fi address alone**, on a random port. A loopback, unspecified or public address is refused, so it is
 *   never reachable from the mobile network or from another app through `localhost` (the debug-build [adbLoopback] listener
 *   aside, which exists only for the emulator).
 * - **It answers only its own subnet.** A peer outside the Wi-Fi's prefix (never wider than a /16, see [LanAddress.sameSubnet])
 *   is closed before a byte of its request is read, and before any TLS is spoken.
 * - **It asks for a PIN.** Six random digits shown on the phone; the browser posts them once and gets an `HttpOnly`,
 *   `SameSite=Strict` session cookie of 128 random bits. Five wrong PINs stop the server, and the screen says why.
 * - **It expires.** Ten minutes without a request (and with no download running), or an hour in all, stops it.
 * - **It is small.** At most [MAX_CONNECTIONS] connections are served at once, each read with a timeout, one request per
 *   connection, with the header, request-line and body limits of [LanHttp]. Only the PIN form has a body.
 * - **It names files by token.** Each offered file is reached as `/files/<32 hex digits>`; there is no path to traverse.
 * - **It records.** Every request it answers is a [EgressPurpose.LOCAL_TRANSFER] row in the egress ledger, with the peer's
 *   address and the bytes each way, written directly through [EgressAuditLog] because an inbound request does not pass through
 *   `EgressClient.request`. A peer refused for being outside the subnet is recorded once, as blocked, with its address hashed.
 *
 * Build one with [create]. The internal constructor's `loopbackForTests` exists for this module's tests, which open real
 * sockets on 127.0.0.1; production code cannot pass it.
 */
class LanTransferServer internal constructor(
    private val address: LanAddress,
    offers: List<LanOffer>,
    private val strings: LanPageStrings,
    private val auditLog: EgressAuditLog,
    private val events: LanServerEvents,
    /**
     * Debug builds only: also listen on 127.0.0.1 at the same port, so `adb forward tcp:<port> tcp:<port>` reaches the server from
     * the computer the emulator runs on. A loopback peer cannot be on the Wi-Fi subnet, so without this an `adb forward` connection
     * would find nothing listening.
     */
    private val adbLoopback: Boolean,
    private val clock: () -> Long,
    /**
     * The calendar time, for the certificate's validity only. Every timer (idle, one hour, request deadline, write stall) runs on
     * [clock], which must not move when the person sets the calendar: a clock set back would otherwise extend the hour.
     */
    private val wallClock: () -> Long = clock,
    private val random: SecureRandom,
    private val tickMillis: Long,
    private val loopbackForTests: Boolean,
) {
    private enum class State { NEW, RUNNING, STOPPED }

    private class Listener(val socket: ServerSocket, val accepts: (ByteArray) -> Boolean)

    /** This session's TLS, made in [start]: the socket factory that wraps each accepted connection. */
    @Volatile
    private var tls: SSLSocketFactory? = null

    private val state = AtomicReference(State.NEW)
    private val listeners = Collections.synchronizedList(mutableListOf<Listener>())
    private val active: MutableSet<Socket> = Collections.synchronizedSet(mutableSetOf<Socket>())

    /**
     * When each connection's current write began, while it is blocked in one. A socket has no write timeout, so a peer that
     * stops reading a download would hold its connection, one of [MAX_CONNECTIONS], until the hour runs out, and keep the
     * idle limit from ever firing; [checkExpiry] closes a write stalled for [WRITE_STALL_MILLIS].
     */
    private val writingSince = ConcurrentHashMap<Socket, Long>()
    private val sessions = Collections.synchronizedSet(LinkedHashSet<String>())
    private val blockedPeers = Collections.synchronizedSet(mutableSetOf<String>())
    private val loginLock = Any()
    private val stopLock = Any()
    private val wrongPins = AtomicInteger(0)
    private val downloadCount = AtomicInteger(0)
    private val serving = AtomicInteger(0)
    private val startedAt = AtomicLong(0)
    private val lastActivity = AtomicLong(0)
    private val stopReason = AtomicReference<LanStopReason?>(null)

    @Volatile
    private var allowedHosts: Set<String> = emptySet()

    /** The six digits the browser must post. */
    val pin: String = random.nextInt(PIN_SPACE).toString().padStart(PIN_DIGITS, '0')

    /** Each offered file under its own random token, in the order the person chose them. */
    private val tokens: Map<String, LanOffer> = LinkedHashMap<String, LanOffer>().apply {
        offers.forEach { offer -> put(randomHex(TOKEN_BYTES), offer) }
    }

    private val pool = ThreadPoolExecutor(
        MAX_CONNECTIONS,
        MAX_CONNECTIONS,
        KEEP_ALIVE_SECONDS,
        TimeUnit.SECONDS,
        SynchronousQueue<Runnable>(),
        ThreadFactory { task -> Thread(task, "lan-transfer").apply { isDaemon = true } },
    ).apply { allowCoreThreadTimeOut(true) }

    private val ticker: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "lan-transfer-clock").apply { isDaemon = true } }

    /** True from [start] until the server stops for any reason. */
    val isRunning: Boolean get() = state.get() == State.RUNNING

    /** Why it stopped, or null while it runs. */
    val stoppedBecause: LanStopReason? get() = stopReason.get()

    /** How many downloads have finished. */
    val downloads: Int get() = downloadCount.get()

    /**
     * Binds and starts serving.
     *
     * @throws IllegalStateException when the server was already started or stopped: a server runs once.
     * @throws IOException when the address cannot be bound (the Wi-Fi went away, or the build has no INTERNET permission).
     */
    fun start(): LanEndpoint {
        check(state.compareAndSet(State.NEW, State.RUNNING)) { "A transfer server runs once" }
        try {
            val inet = InetAddress.getByAddress(address.octets)
            require(!inet.isAnyLocalAddress && !inet.isMulticastAddress) { "Not a unicast address" }
            require(loopbackForTests || (!inet.isLoopbackAddress && !address.isLoopback)) { "Loopback is never served" }

            // The key and certificate first: a phone that cannot make them serves nothing rather than serving in the clear.
            val certificate = LanCertificate.create(
                commonName = "OpenScanner ${address.dotted}",
                ipAddresses = if (adbLoopback && !address.isLoopback) listOf(address.octets, LOOPBACK) else listOf(address.octets),
                dnsNames = if (adbLoopback) listOf("localhost") else emptyList(),
                now = wallClock(),
                random = random,
            )
            tls = tlsContext(certificate).socketFactory

            // The listener is a plain socket: TLS is started on the pool thread that serves each connection, so a peer that is slow
            // to finish its handshake holds one of the MAX_CONNECTIONS slots, never the accept loop.
            val main = ServerSocket()
            main.reuseAddress = false
            main.bind(InetSocketAddress(inet, 0), BACKLOG)
            val port = main.localPort
            listeners += Listener(main) { peer -> address.sameSubnet(peer) }

            val hosts = mutableSetOf(address.dotted, "${address.dotted}:$port")
            if (adbLoopback) {
                // The emulator's `adb forward` arrives on the guest's loopback; so does a `redir` from the emulator console, with
                // `localhost` as the browser's Host. Both only in a debug build.
                hosts += setOf("127.0.0.1", "127.0.0.1:$port", "localhost", "localhost:$port")
                try {
                    val loopback = ServerSocket()
                    loopback.bind(InetSocketAddress(InetAddress.getByAddress(LOOPBACK), port), BACKLOG)
                    listeners += Listener(loopback) { peer -> peer.size == LanAddress.IPV4_BYTES && peer[0] == LOOPBACK[0] }
                } catch (busy: IOException) {
                    OsLog.w(TAG, "No loopback listener for adb: ${busy.javaClass.simpleName}")
                }
            }
            allowedHosts = hosts

            val now = clock()
            startedAt.set(now)
            lastActivity.set(now)
            listeners.toList().forEach { listener ->
                Thread({ acceptLoop(listener) }, "lan-transfer-accept").apply { isDaemon = true }.start()
            }
            ticker.scheduleWithFixedDelay({ checkExpiry() }, tickMillis, tickMillis, TimeUnit.MILLISECONDS)
            OsLog.i(TAG, "Serving ${tokens.size} files on port $port")
            return LanEndpoint(
                url = "https://${address.dotted}:$port/",
                port = port,
                pin = pin,
                fingerprint = LanCertificate.hexPairs(certificate.fingerprint),
            )
        } catch (failure: Exception) {
            shutDown()
            state.set(State.STOPPED)
            throw failure
        }
    }

    /** True while any listening socket is still open; false once [stop] has closed them all (for the tests). */
    internal val listening: Boolean get() = synchronized(listeners) { listeners.any { !it.socket.isClosed } }

    /** Stops serving: closes the listening sockets and every open connection. Safe to call more than once, and before [start]. */
    fun stop() {
        stop(LanStopReason.STOPPED)
    }

    internal fun stop(reason: LanStopReason) {
        // The reason is recorded in the same step that flips the state, so a reader that sees isRunning false also sees why.
        val previous = synchronized(stopLock) {
            val before = state.get()
            if (before == State.RUNNING) stopReason.set(reason)
            if (before != State.STOPPED) state.set(State.STOPPED)
            before
        }
        if (previous == State.STOPPED) return
        if (previous == State.RUNNING) {
            OsLog.i(TAG, "Stopped: $reason")
            // Told before the sockets close: a browser that sees its connection end finds the stop already announced.
            runCatching { events.onStopped(reason) }
        }
        shutDown()
    }

    private fun shutDown() {
        // A synchronized collection guards each call, not a walk over it: the copies are taken under the collection's own lock, or a
        // connection that ends on another thread while this copies fails the stop with a NoSuchElementException.
        val listening = synchronized(listeners) { listeners.toList() }
        val open = synchronized(active) { active.toList() }
        listening.forEach { runCatching { it.socket.close() } }
        open.forEach { runCatching { it.close() } }
        sessions.clear()
        pool.shutdown()
        ticker.shutdownNow()
    }

    /** Stops the server when it has been idle too long or has run for the hour. The clock thread calls it; tests call it directly. */
    internal fun checkExpiry() {
        if (state.get() != State.RUNNING) return
        val now = clock()
        // Closing the socket ends the blocked write with an exception, and the connection is let go as any failed one is.
        writingSince.forEach { (socket, since) ->
            if (now - since >= WRITE_STALL_MILLIS) runCatching { socket.close() }
        }
        when {
            now - startedAt.get() >= HARD_LIMIT_MILLIS -> stop(LanStopReason.TIME_LIMIT)
            serving.get() == 0 && now - lastActivity.get() >= IDLE_LIMIT_MILLIS -> stop(LanStopReason.IDLE)
        }
    }

    /** The port the Wi-Fi listener is bound to, or -1 before [start]. For tests. */
    internal val boundPort: Int get() = listeners.firstOrNull()?.socket?.localPort ?: -1

    // ---------------------------------------------------------------- connections

    private fun acceptLoop(listener: Listener) {
        while (state.get() == State.RUNNING) {
            val socket = try {
                listener.socket.accept()
            } catch (closed: IOException) {
                break
            }
            val peer = socket.inetAddress?.address ?: ByteArray(0)
            if (!listener.accepts(peer)) {
                // Refused before anything is read: a peer off the subnet learns only that the port closed.
                runCatching { socket.close() }
                recordBlocked(peer)
                continue
            }
            if (state.get() != State.RUNNING) {
                runCatching { socket.close() }
                break
            }
            try {
                pool.execute { serve(socket, peer) }
            } catch (full: RejectedExecutionException) {
                // A 503 would need a TLS handshake first, and doing one here would let a slow peer stall the accept loop. The fifth
                // connection is closed instead; the browser shows it as a failed request, as it showed the 503 before.
                runCatching { socket.close() }
            }
        }
    }

    /**
     * Serves one connection. [socket] is the accepted TCP socket: it is what the stop sweep and the stall check close, because
     * closing it ends a blocked TLS read or write at once, where closing the TLS layer would first try to send its own goodbye.
     */
    private fun serve(socket: Socket, peer: ByteArray) {
        active += socket
        // A stop that came after the accept but before this connection was registered closed the connections it knew about, not this
        // one. The state is set before the sweep, so a connection registered after the sweep sees the stop here and is closed.
        if (state.get() != State.RUNNING) {
            active -= socket
            runCatching { socket.close() }
            return
        }
        serving.incrementAndGet()
        var outcome = Outcome(stopAfter = null)
        var secure: SSLSocket? = null
        var counted: CountingOutputStream? = null
        var received = 0L
        var errorKey: String? = null
        try {
            socket.soTimeout = READ_TIMEOUT_MILLIS
            socket.tcpNoDelay = true
            val channel = handshake(socket)
            secure = channel
            val out = CountingOutputStream(StallWatch(socket, NoCloseOutputStream(channel)))
            counted = out
            val input = BufferedInputStream(
                DeadlineInputStream(channel.getInputStream(), clock, clock() + REQUEST_DEADLINE_MILLIS),
                INPUT_BUFFER_BYTES,
            )
            val request = try {
                LanHttp.read(input) { method, path -> method == "POST" && path == LOGIN_PATH }
            } catch (refused: LanHttpException) {
                received = refused.bytesRead
                errorKey = ERROR_BAD_REQUEST
                respondText(out, refused.status)
                out.flush()
                // The rest of an oversized request is still unread. Closing on it would reset the connection and the browser could
                // lose the error it was just sent, so the reply is finished first and a bounded remainder is read and dropped. A TLS
                // stack that cannot half-close (Android's Conscrypt says so with an exception) skips the first step; the drain runs.
                runCatching { channel.shutdownOutput() }
                socket.soTimeout = DISCARD_TIMEOUT_MILLIS
                discard(input)
                null
            }
            if (request != null) {
                received = request.bytesRead
                lastActivity.set(clock())
                outcome = handle(request, out)
            }
            out.flush()
        } catch (failure: IOException) {
            // A timeout, a reset, a browser's speculative connection that never sent anything, a browser that turned the certificate
            // down (it ends the handshake and asks the person first): nothing more to answer.
            errorKey = ERROR_IO
        } catch (failure: RuntimeException) {
            // A TLS stack that refuses a setting or a malformed handshake with an unchecked exception: on a pool thread it would
            // otherwise end the process, so it ends this connection instead.
            OsLog.w(TAG, "Connection failed: ${failure.javaClass.simpleName}")
            errorKey = ERROR_IO
        } finally {
            lastActivity.set(clock())
            serving.decrementAndGet()
            val sent = counted?.count ?: 0L
            // The row is written, and a lockout takes effect, before the connection closes: a browser that has read the whole reply
            // finds the ledger and the server's state already as the reply left them.
            if (received > 0 || sent > 0) record(peer, sent, received, errorKey)
            outcome.stopAfter?.let { stop(it) }
            writingSince.remove(socket)
            active -= socket
            // The TLS layer first, so a browser that read the whole reply also gets TLS's close_notify; then the socket, always.
            runCatching { secure?.close() }
            runCatching { socket.close() }
        }
    }

    /**
     * Wraps [socket] in this session's TLS as the server side and completes the handshake. The handshake is watched like a write,
     * so a peer that starts one and never finishes it is closed by [checkExpiry] after [WRITE_STALL_MILLIS]; each of its reads is
     * also bounded by the socket's read timeout.
     */
    private fun handshake(socket: Socket): SSLSocket {
        val factory = tls ?: throw IOException("The server has no certificate")
        val secure = factory.createSocket(socket, address.dotted, socket.port, true) as SSLSocket
        secure.useClientMode = false
        secure.enabledProtocols = secure.supportedProtocols.filter { it in TLS_PROTOCOLS }.toTypedArray()
        writingSince[socket] = clock()
        try {
            secure.startHandshake()
        } finally {
            writingSince.remove(socket)
        }
        return secure
    }

    /** An SSLContext that presents [certificate] with its key, from a key store that exists only in memory. */
    private fun tlsContext(certificate: LanCertificate): SSLContext {
        val password = CharArray(0)
        val store = KeyStore.getInstance(KeyStore.getDefaultType())
        store.load(null, null)
        store.setKeyEntry(KEY_ALIAS, certificate.keyPair.private, password, arrayOf(certificate.certificate))
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        keys.init(store, password)
        return SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, random) }
    }

    private class Outcome(val stopAfter: LanStopReason?)

    /** Marks [socket] as writing for as long as each write to [delegate] blocks, for the stall check in [checkExpiry]. */
    private inner class StallWatch(private val socket: Socket, private val delegate: OutputStream) : OutputStream() {
        override fun write(b: Int) = watched { delegate.write(b) }

        override fun write(b: ByteArray, off: Int, len: Int) = watched { delegate.write(b, off, len) }

        override fun flush() = watched { delegate.flush() }

        override fun close() = delegate.close()

        private inline fun watched(block: () -> Unit) {
            writingSince[socket] = clock()
            try {
                block()
            } finally {
                writingSince.remove(socket)
            }
        }
    }

    /**
     * Fails a read once [deadline] has passed. Each read has its own timeout, so without this a peer could send one byte
     * every few seconds and hold a connection for as long as it liked; with it, the request must arrive whole within
     * [REQUEST_DEADLINE_MILLIS].
     */
    private class DeadlineInputStream(
        private val delegate: InputStream,
        private val clock: () -> Long,
        private val deadline: Long,
    ) : InputStream() {
        override fun read(): Int {
            checkDeadline()
            return delegate.read()
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            checkDeadline()
            return delegate.read(b, off, len)
        }

        private fun checkDeadline() {
            if (clock() > deadline) throw IOException("The request took longer than the server allows")
        }
    }

    private fun discard(input: InputStream) {
        val buffer = ByteArray(INPUT_BUFFER_BYTES)
        var left = DISCARD_LIMIT_BYTES
        try {
            while (left > 0) {
                val read = input.read(buffer, 0, minOf(buffer.size, left))
                if (read < 0) break
                left -= read
            }
        } catch (stopped: IOException) {
            // The peer went away, or kept sending past the limit until the read timed out: either way, done.
        }
    }

    private fun handle(request: LanRequest, out: OutputStream): Outcome {
        val host = request.header("host")?.lowercase()
        if (host == null || host !in allowedHosts) {
            // A page on another site that resolved its own name to this address (DNS rebinding) carries its own name here.
            respondText(out, LanHttp.MISDIRECTED)
            return Outcome(null)
        }
        val signedIn = request.cookie(COOKIE)?.let { it in sessions } == true
        return when {
            request.method == "GET" && request.path == "/" -> {
                if (signedIn) {
                    respondHtml(out, LanHttp.OK, LanPages.list(strings, tokens.entries.map { it.key to it.value }))
                } else {
                    respondHtml(out, LanHttp.OK, LanPages.login(strings, wrongPin = false, signedOut = false))
                }
                Outcome(null)
            }

            request.method == "POST" && request.path == LOGIN_PATH -> {
                login(request, out, host)
            }

            request.method == "GET" && request.path.startsWith(FILES_PREFIX) -> {
                if (!signedIn) {
                    redirectHome(out)
                } else {
                    download(request.path.removePrefix(FILES_PREFIX), out)
                }
                Outcome(null)
            }

            request.method == "GET" && request.path == LOGOUT_PATH -> {
                request.cookie(COOKIE)?.let { sessions -= it }
                respondHtml(
                    out,
                    LanHttp.OK,
                    LanPages.login(strings, wrongPin = false, signedOut = true),
                    extra = listOf("Set-Cookie" to "$COOKIE=; Path=/; Max-Age=0; Secure; HttpOnly; SameSite=Strict"),
                )
                Outcome(null)
            }

            request.method != "GET" && request.method != "POST" -> {
                respondText(out, LanHttp.METHOD_NOT_ALLOWED, extra = listOf("Allow" to "GET, POST"))
                Outcome(null)
            }

            else -> {
                respondText(out, LanHttp.NOT_FOUND)
                Outcome(null)
            }
        }
    }

    private fun login(request: LanRequest, out: OutputStream, host: String): Outcome {
        val origin = request.header("origin")
        if (origin != null && origin.lowercase() != "https://$host") {
            respondText(out, LanHttp.FORBIDDEN)
            return Outcome(null)
        }
        val typed = request.form()["pin"]?.trim().orEmpty()
        // A malformed entry (empty, letters, five digits) is not a guess at the PIN, so it does not count towards the lockout.
        if (typed.length != PIN_DIGITS || !typed.all { it in '0'..'9' }) {
            respondHtml(out, LanHttp.UNAUTHORIZED, LanPages.login(strings, wrongPin = true, signedOut = false))
            return Outcome(null)
        }
        // The verdict is decided under the lock: the counter and the session change there. The reply is written after the lock is
        // left, so a peer that stops reading cannot hold every other PIN attempt back for the length of a stalled write (A10-201).
        val verdict = synchronized(loginLock) {
            if (wrongPins.get() >= MAX_WRONG_PINS) return@synchronized PinVerdict.LockedOut
            val right = MessageDigest.isEqual(typed.toByteArray(Charsets.US_ASCII), pin.toByteArray(Charsets.US_ASCII))
            if (!right) return@synchronized PinVerdict.Wrong(wrongPins.incrementAndGet())
            val session = randomHex(SESSION_BYTES)
            synchronized(sessions) {
                // The oldest sign-in makes way: a person who signed in on eight browsers is not locked out of a ninth.
                if (sessions.size >= MAX_SESSIONS) sessions.firstOrNull()?.let { oldest -> sessions.remove(oldest) }
                sessions += session
            }
            PinVerdict.Right(session)
        }
        return when (verdict) {
            PinVerdict.LockedOut -> {
                respondText(out, LanHttp.FORBIDDEN)
                Outcome(LanStopReason.TOO_MANY_PINS)
            }

            is PinVerdict.Wrong -> {
                respondHtml(out, LanHttp.UNAUTHORIZED, LanPages.login(strings, wrongPin = true, signedOut = false))
                Outcome(if (verdict.count >= MAX_WRONG_PINS) LanStopReason.TOO_MANY_PINS else null)
            }

            is PinVerdict.Right -> {
                LanHttp.writeHead(
                    out,
                    LanHttp.SEE_OTHER,
                    commonHeaders() + listOf(
                        "Location" to "/",
                        "Set-Cookie" to "$COOKIE=${verdict.session}; Path=/; Secure; HttpOnly; SameSite=Strict",
                        "Content-Length" to "0",
                    ),
                )
                Outcome(null)
            }
        }
    }

    private fun download(token: String, out: OutputStream) {
        // The token is matched whole against the server's own; `..`, `%2e`, a slash or a name is simply not one of them.
        val offer = if (TOKEN_PATTERN.matches(token)) tokens[token] else null
        if (offer == null) {
            respondHtml(out, LanHttp.NOT_FOUND, LanPages.message(strings, strings.nothingOffered))
            return
        }
        val file = offer.file
        if (!file.isFile) {
            respondText(out, LanHttp.GONE)
            return
        }
        val length = file.length()
        LanHttp.writeHead(
            out,
            LanHttp.OK,
            commonHeaders() + listOf(
                "Content-Type" to offer.mimeType,
                "Content-Length" to length.toString(),
                "Content-Disposition" to LanPages.contentDisposition(offer.fileName),
            ),
        )
        FileInputStream(file).use { input ->
            val buffer = ByteArray(FILE_BUFFER_BYTES)
            var left = length
            while (left > 0) {
                val read = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                if (read < 0) throw IOException("The file shrank while it was sent")
                out.write(buffer, 0, read)
                left -= read
                lastActivity.set(clock())
            }
        }
        out.flush()
        val count = downloadCount.incrementAndGet()
        OsLog.i(TAG, "Download finished: $length bytes")
        runCatching { events.onDownloaded(offer, count) }
    }

    private fun redirectHome(out: OutputStream) {
        LanHttp.writeHead(out, LanHttp.SEE_OTHER, commonHeaders() + listOf("Location" to "/", "Content-Length" to "0"))
    }

    private fun respondHtml(
        out: OutputStream,
        status: Int,
        html: String,
        extra: List<Pair<String, String>> = emptyList(),
    ) {
        val bytes = html.toByteArray(Charsets.UTF_8)
        LanHttp.writeHead(
            out,
            status,
            commonHeaders() + extra + listOf(
                "Content-Type" to "text/html; charset=utf-8",
                "Content-Security-Policy" to LanPages.CONTENT_SECURITY_POLICY,
                "Content-Length" to bytes.size.toString(),
            ),
        )
        out.write(bytes)
    }

    private fun respondText(out: OutputStream, status: Int, extra: List<Pair<String, String>> = emptyList()) {
        val bytes = "$status ${LanHttp.reason(status)}\n".toByteArray(Charsets.US_ASCII)
        LanHttp.writeHead(
            out,
            status,
            commonHeaders() + extra + listOf(
                "Content-Type" to "text/plain; charset=utf-8",
                "Content-Length" to bytes.size.toString(),
            ),
        )
        out.write(bytes)
    }

    private fun commonHeaders(): List<Pair<String, String>> = listOf(
        "Connection" to "close",
        "Cache-Control" to "no-store",
        "X-Content-Type-Options" to "nosniff",
        "X-Frame-Options" to "DENY",
        "Referrer-Policy" to "no-referrer",
    )

    // ---------------------------------------------------------------- the ledger

    private fun record(peer: ByteArray, sent: Long, received: Long, errorKey: String?) {
        write(
            EgressEntry(
                purpose = EgressPurpose.LOCAL_TRANSFER,
                destination = "lan:" + dotted(peer),
                outcome = if (errorKey == null) EgressOutcome.ALLOWED else EgressOutcome.FAILED,
                bytesSent = sent,
                bytesReceived = received,
                errorKey = errorKey,
            ),
        )
    }

    private fun recordBlocked(peer: ByteArray) {
        val key = dotted(peer)
        // Once per peer: a scanner knocking a thousand times is one fact, not a thousand rows.
        if (!blockedPeers.add(key)) return
        write(
            EgressEntry(
                purpose = EgressPurpose.LOCAL_TRANSFER,
                destination = "blocked:" + sha256(key).take(BLOCKED_DIGEST_CHARS),
                outcome = EgressOutcome.BLOCKED,
                bytesSent = 0,
                bytesReceived = 0,
            ),
        )
    }

    private fun write(entry: EgressEntry) {
        // The server's threads are plain threads; the ledger is a suspend API backed by the database. A failed write is logged rather
        // than thrown, so a full disk cannot turn into a stuck download.
        runCatching { runBlocking { auditLog.record(entry) } }
            .onFailure { OsLog.w(TAG, "Ledger write failed: ${it.javaClass.simpleName}") }
    }

    private fun dotted(peer: ByteArray): String =
        if (peer.size == LanAddress.IPV4_BYTES) peer.joinToString(".") { (it.toInt() and 0xFF).toString() } else "unknown"

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private fun randomHex(bytes: Int): String {
        val raw = ByteArray(bytes)
        random.nextBytes(raw)
        return raw.joinToString("") { "%02x".format(it) }
    }

    /** Counts what goes out, so the ledger's "sent" is the bytes the socket took. */
    private class CountingOutputStream(private val delegate: OutputStream) : OutputStream() {
        var count: Long = 0
            private set

        override fun write(b: Int) {
            delegate.write(b)
            count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            delegate.write(b, off, len)
            count += len
        }

        override fun flush() = delegate.flush()

        override fun close() = delegate.close()
    }

    /** The TLS socket's stream, fetched once; closing the socket is [serve]'s job, so a close here does nothing. */
    private class NoCloseOutputStream(socket: SSLSocket) : OutputStream() {
        private val delegate = socket.getOutputStream()

        override fun write(b: Int) = delegate.write(b)

        override fun write(b: ByteArray, off: Int, len: Int) = delegate.write(b, off, len)

        override fun flush() = delegate.flush()

        override fun close() = Unit
    }

    companion object {
        /** Connections served at once. A fifth waits for none: it is told 503 and closed. */
        const val MAX_CONNECTIONS = 4
        const val MAX_WRONG_PINS = 5
        const val IDLE_LIMIT_MILLIS = 10L * 60 * 1000
        const val HARD_LIMIT_MILLIS = 60L * 60 * 1000
        const val READ_TIMEOUT_MILLIS = 15_000

        /** How long one write may block before the connection is closed: a peer that has stopped reading. */
        const val WRITE_STALL_MILLIS = 60_000L
        const val PIN_DIGITS = 6

        private const val TAG = "LanTransfer"
        private const val PIN_SPACE = 1_000_000
        private const val TOKEN_BYTES = 16
        private const val SESSION_BYTES = 16
        private const val MAX_SESSIONS = 8
        private const val BACKLOG = 8
        private const val KEEP_ALIVE_SECONDS = 30L
        private const val TICK_MILLIS = 1_000L
        private const val INPUT_BUFFER_BYTES = 1024
        private const val DISCARD_LIMIT_BYTES = 64 * 1024
        private const val DISCARD_TIMEOUT_MILLIS = 1_000
        private const val FILE_BUFFER_BYTES = 64 * 1024
        private const val BLOCKED_DIGEST_CHARS = 12
        private const val REQUEST_DEADLINE_MILLIS = 30_000L
        private const val COOKIE = "os_session"
        private const val LOGIN_PATH = "/login"
        private const val LOGOUT_PATH = "/logout"
        private const val FILES_PREFIX = "/files/"
        private const val ERROR_BAD_REQUEST = "error_lan_bad_request"
        private const val ERROR_IO = "error_lan_connection"
        private const val KEY_ALIAS = "session"
        private val TLS_PROTOCOLS = setOf("TLSv1.3", "TLSv1.2")
        private val TOKEN_PATTERN = Regex("[0-9a-f]{32}")
        private val LOOPBACK = byteArrayOf(127, 0, 0, 1)

        /**
         * A server for [offers] on [address], which must come from [LanAddress.lanOrNull]. Not started: call [LanTransferServer.start].
         *
         * @param adbLoopback true in a debug build only, for the emulator (see the class's KDoc and phase 7.4's notes).
         */
        fun create(
            address: LanAddress,
            offers: List<LanOffer>,
            strings: LanPageStrings,
            auditLog: EgressAuditLog,
            events: LanServerEvents,
            adbLoopback: Boolean = false,
        ): LanTransferServer = LanTransferServer(
            address = address,
            offers = offers,
            strings = strings,
            auditLog = auditLog,
            events = events,
            adbLoopback = adbLoopback,
            // Monotonic for every timer (a calendar change must not move the limits); the calendar only dates the certificate.
            clock = { System.nanoTime() / 1_000_000L },
            wallClock = System::currentTimeMillis,
            random = SecureRandom(),
            tickMillis = TICK_MILLIS,
            loopbackForTests = false,
        )
    }
}

/** The decision a PIN attempt reaches under the login lock; the reply to it is written once the lock is left. */
private sealed interface PinVerdict {
    data object LockedOut : PinVerdict

    data class Wrong(val count: Int) : PinVerdict

    data class Right(val session: String) : PinVerdict
}
