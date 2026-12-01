package io.github.dimazigel.yfinance.internal.http;

import io.github.dimazigel.yfinance.http.RetryConfig;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.time.Duration;
import java.util.function.LongSupplier;
import okhttp3.Interceptor;
import okhttp3.Response;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Retries transient server errors ({@link TransientStatus}: HTTP 500, 502, 503, 504) up to
 * {@link RetryConfig#maxAttempts()} times with exponential backoff, honouring a {@code Retry-After}
 * header when present. Yahoo's lookup endpoint in particular answers an HTML 500 page now and then;
 * one retry is nearly always enough. The final response, whatever it is, goes back to the caller.
 * So does a server error whose backoff would not fit in what is left of the call's
 * {@code callTimeout}: it is returned open, before any wait, so the caller sees that status and
 * Yahoo's body instead of a timeout. A backoff that fits is slept in slices with a cancellation
 * check between them (see {@link CallBudget}).
 *
 * <p>Rate limiting (429) is deliberately not handled here: that belongs to
 * {@link AdaptiveRateLimitInterceptor}, which must sit <em>downstream</em> of this interceptor so
 * the retried request is paced like any other.
 */
public final class TransientErrorRetryInterceptor implements Interceptor {

    @FunctionalInterface
    interface Sleeper {
        void sleep(Duration delay) throws InterruptedException;
    }

    private static final Logger LOG = LoggerFactory.getLogger(TransientErrorRetryInterceptor.class);

    private final RetryConfig config;
    private final Sleeper sleeper;
    private final LongSupplier nanoTime;

    public TransientErrorRetryInterceptor(RetryConfig config) {
        this(config, delay -> Thread.sleep(delay.toMillis()));
    }

    TransientErrorRetryInterceptor(RetryConfig config, Sleeper sleeper) {
        this(config, sleeper, System::nanoTime);
    }

    TransientErrorRetryInterceptor(RetryConfig config, Sleeper sleeper, LongSupplier nanoTime) {
        this.config = config;
        this.sleeper = sleeper;
        this.nanoTime = nanoTime;
    }

    @Override
    public Response intercept(Chain chain) throws IOException {
        long enteredNanos = CallBudget.enteredNanos(chain, this, nanoTime.getAsLong());
        Duration waited = Duration.ZERO;
        for (int attempt = 1; ; attempt++) {
            Response response = chain.proceed(chain.request());
            if (!TransientStatus.isTransient(response.code())) {
                return response;
            }
            if (attempt >= config.maxAttempts()) {
                if (config.maxAttempts() > 1) { // an opted-out caller gets the exception, not a lecture
                    giveUp(response, attempt, waited);
                }
                return response;
            }
            Duration delay = delayBefore(attempt + 1, response.header("Retry-After"));
            if (!CallBudget.fits(chain, enteredNanos, nanoTime.getAsLong(), delay)) {
                giveUp(response, attempt, waited); // the wait would end in a timeout: this 5xx is the better answer
                return response;
            }
            waited = waited.plus(delay);
            LOG.atDebug()
                    .addKeyValue("status", response.code())
                    .addKeyValue("attempt", attempt + 1)
                    .addKeyValue("maxAttempts", config.maxAttempts())
                    .addKeyValue("delayMs", delay.toMillis())
                    .log("HTTP {} from Yahoo; retrying in {} ms (attempt {} of {})",
                            response.code(), delay.toMillis(), attempt + 1, config.maxAttempts());
            response.close();
            sleepInSlices(chain, delay);
        }
    }

    /** The one WARN for both exits that hand a server error back: attempts exhausted, or a backoff over budget. */
    private static void giveUp(Response response, int attempt, Duration waited) {
        LOG.atWarn()
                .addKeyValue("status", response.code())
                .addKeyValue("attempts", attempt)
                .addKeyValue("waitedMs", waited.toMillis())
                .log("Giving up on {} after {} attempts (last HTTP {}, waited {} ms in total)",
                        response.request().url().encodedPath(), attempt, response.code(), waited.toMillis());
    }

    /**
     * The backoff, in {@link CallBudget#SLICE}s with a cancellation check before each. The budget was
     * checked once, for the whole delay, before the response was closed; there is nothing left to
     * return after that, so only a cancel (or an interrupt) stops the wait.
     */
    private void sleepInSlices(Chain chain, Duration delay) throws InterruptedIOException {
        Duration remaining = delay;
        while (remaining.compareTo(Duration.ZERO) > 0) {
            CallBudget.checkNotCanceled(chain);
            Duration slice = CallBudget.slice(remaining);
            try {
                sleeper.sleep(slice);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("Interrupted while waiting to retry a server error");
            }
            remaining = remaining.minus(slice);
        }
    }

    /** The server's {@code Retry-After} (whole seconds) if given, else exponential backoff; capped. */
    private Duration delayBefore(int attempt, @Nullable String retryAfter) {
        Duration delay = parseRetryAfter(retryAfter);
        if (delay == null) {
            long factor = 1L << Math.min(attempt - 2, 30); // 1, 2, 4, ... for attempts 2, 3, 4, ...
            delay = config.initialDelay().multipliedBy(factor);
        }
        return delay.compareTo(config.maxDelay()) > 0 ? config.maxDelay() : delay;
    }

    private static @Nullable Duration parseRetryAfter(@Nullable String header) {
        if (header == null || header.isBlank()) {
            return null;
        }
        try {
            long seconds = Long.parseLong(header.strip());
            return seconds > 0 ? Duration.ofSeconds(seconds) : null;
        } catch (NumberFormatException e) {
            return null; // HTTP-date form: fall back to backoff
        }
    }
}
