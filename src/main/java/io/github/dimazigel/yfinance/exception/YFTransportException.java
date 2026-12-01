package io.github.dimazigel.yfinance.exception;

import java.io.IOException;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * The call failed on the wire before Yahoo's answer could be read in full: a connection failure, a
 * timeout (the client's or the call's whole budget), a body cut off while it streamed, or an
 * interrupt of the calling thread. Nothing is known about the data, so the same call may succeed
 * when repeated. The cause is the {@link IOException} the transport raised.
 *
 * <p>An interrupt of the calling thread that ends in this exception leaves the thread's interrupt
 * flag set, so {@link Thread#isInterrupted()} is the reliable way to tell one apart from any other
 * transport failure. The exception is retryable like the rest. Its cause is an {@link IOException},
 * usually an {@link java.io.InterruptedIOException}, but the type and message depend on the
 * protocol the connection speaks, the kind of thread and what the call was doing, so do not branch
 * on them. Over HTTP/1.1 a read already blocked on the socket when the interrupt arrives may
 * instead end with a {@link java.net.SocketException}, or not until the read timeout fires, with a
 * {@link java.net.SocketTimeoutException} as any timeout would.
 */
public final class YFTransportException extends YFinanceException {

    private static final long serialVersionUID = 1L;

    private final @Nullable String path;

    /**
     * @param message what failed, e.g. {@code I/O error calling Yahoo Finance for /v8/finance/chart/AAPL}
     * @param path the decoded request path, or {@code null} when no data request is in hand (an
     *     interrupted batch, the crumb handshake)
     * @param cause the transport's failure
     */
    public YFTransportException(String message, @Nullable String path, IOException cause) {
        super(message, cause);
        this.path = path;
    }

    /**
     * Rebuilds a transport failure from its {@link YFError}: the message verbatim, no cause.
     *
     * @param message the stored message
     * @param path the stored request path, or {@code null}
     */
    YFTransportException(String message, @Nullable String path) {
        super(message);
        this.path = path;
    }

    /**
     * The decoded request path, e.g. {@code /v8/finance/chart/AAPL}; empty when no data request is in
     * hand (an interrupted batch, the crumb handshake).
     */
    public Optional<String> path() {
        return Optional.ofNullable(path);
    }

    /** Always {@code true}: the request never got a usable answer, so repeating it may succeed. */
    @Override
    public boolean isRetryable() {
        return true;
    }
}
