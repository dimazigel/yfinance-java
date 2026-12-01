package io.github.dimazigel.yfinance.internal.http;

import feign.Client;
import feign.Request;
import feign.Response;
import io.github.dimazigel.yfinance.exception.YFRateLimitException;
import io.github.dimazigel.yfinance.exception.YFTransportException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import org.jspecify.annotations.Nullable;

/**
 * Runs Feign requests on the library's OkHttp client and turns every transport failure (a
 * connection failure, the client's or the call's timeout, OkHttp's {@code "Canceled"} included, or
 * an interrupt of the calling thread) into a retryable {@link YFTransportException} naming the
 * decoded request path. The one exception is the limiter's fail-fast
 * ({@link RateLimitBudgetExceeded}: the paced wait could not fit the call timeout), which is a
 * rate-limit condition and surfaces as a {@link YFRateLimitException} whose {@code retryAfter} is
 * the wait the limiter wanted. Feign's method handler only catches {@link IOException} (to consult its retryer), so the unchecked
 * exceptions thrown here reach the caller untouched — which is what keeps the OkHttp interceptors
 * the single retry path.
 *
 * <p>OkHttp's Kotlin code can also throw a checked exception it does not declare. The one known is
 * an interrupt pending when a call needs a new connection, or arriving while OkHttp 5 waits for
 * that connection's TCP connect: a bare {@link InterruptedException} that has cleared the flag. It
 * becomes the same {@link YFTransportException}, with the flag set again and an
 * {@link InterruptedIOException} wrapping it as the cause; any other undeclared checked exception
 * is wrapped in a plain {@link IOException}. Left alone, the Feign proxy would turn either into an
 * {@link java.lang.reflect.UndeclaredThrowableException}.
 *
 * <p>OkHttp also reports one interrupt unchecked: a thread interrupted while it waits for another
 * thread's first load of the public suffix list (needed to parse a {@code Set-Cookie}) gets an
 * {@link IllegalStateException} with the flag set again. An {@code IllegalStateException} that
 * leaves the flag set therefore becomes the same {@link YFTransportException}, with an
 * {@link InterruptedIOException} wrapping it as the cause and the flag left set; without the flag
 * it is a bug and passes through untouched.
 */
final class YahooFeignClient implements Client {

    private final Client delegate;

    YahooFeignClient(okhttp3.OkHttpClient client) {
        this.delegate = new feign.okhttp.OkHttpClient(client);
    }

    @Override
    public Response execute(Request request, Request.Options options) {
        try {
            return delegate.execute(request, options);
        } catch (IOException e) {
            String path = URI.create(request.url()).getPath();
            RateLimitBudgetExceeded budget = budgetExceeded(e);
            if (budget != null) {
                throw new YFRateLimitException("Rate-limit pacing of " + budget.pendingWait().toMillis()
                        + " ms exceeds the remaining call timeout for " + path,
                        budget.pendingWait());
            }
            throw transportFailure(path, e);
        } catch (IllegalStateException e) {
            if (!Thread.currentThread().isInterrupted()) {
                throw e;
            }
            // OkHttp's BasePublicSuffixList.ensureLoaded (see the class comment): an interrupt, not a bug
            throw transportFailure(URI.create(request.url()).getPath(), interrupted(e));
        } catch (RuntimeException e) {
            throw e;   // the library's own exceptions (a crumb rejection, a rate limit) pass through as they are
        } catch (Exception e) {
            // Thrown undeclared by OkHttp's Kotlin code (see the class comment): the fast-fallback connect waits for
            // the TCP connect in LinkedBlockingDeque.poll, whose InterruptedException clears the flag.
            String path = URI.create(request.url()).getPath();
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
                throw transportFailure(path, interrupted(e));
            }
            throw transportFailure(path, new IOException(e));
        }
    }

    private static InterruptedIOException interrupted(Exception cause) {
        var interrupted = new InterruptedIOException("Interrupted calling Yahoo Finance");
        interrupted.initCause(cause);
        return interrupted;
    }

    private static YFTransportException transportFailure(String path, IOException cause) {
        return new YFTransportException("I/O error calling Yahoo Finance for " + path, path, cause);
    }

    /** The limiter's fail-fast, if it is what {@code e} is or wraps (OkHttp may re-wrap on the way out). */
    private static @Nullable RateLimitBudgetExceeded budgetExceeded(Throwable e) {
        Throwable current = e;
        for (int depth = 0; current != null && depth < 8; depth++) {
            if (current instanceof RateLimitBudgetExceeded budget) {
                return budget;
            }
            current = current.getCause();
        }
        return null;
    }
}
