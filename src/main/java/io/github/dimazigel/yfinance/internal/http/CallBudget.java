package io.github.dimazigel.yfinance.internal.http;

import java.io.InterruptedIOException;
import java.time.Duration;
import java.util.IdentityHashMap;
import okhttp3.Interceptor;
import okhttp3.Request;

/**
 * Keeps the waits the interceptors impose (rate-limit pacing, 5xx backoff) inside the call's
 * {@code callTimeout}. OkHttp's call timeout only <em>cancels</em> the call when it fires; a thread
 * asleep in an interceptor is not woken, so a wait longer than what is left of the budget would run
 * its full length and then fail with "timeout" anyway, having sent nothing. Deciding before the wait
 * keeps the budget the caller configured honest: the limiter fails fast, and the 5xx retry returns
 * the server error it already has (a better answer than the timeout it would end in). Waits are also
 * sliced (at most {@link #SLICE}) with a cancellation check between slices, so a cancelled call
 * stops promptly.
 *
 * <p>The call timeout runs from {@code execute()}, so the time spent counts from an interceptor's
 * <em>first</em> entry for the call. An interceptor upstream that sends the request again
 * ({@link AuthRetryInterceptor} after a 401) re-enters the ones below it; it tags the request with
 * {@link #rounds(Request)}'s {@link Rounds}, where each interceptor keeps its first entry on its own
 * clock, so a re-issued request's waits still fit what the earlier round left.
 */
final class CallBudget {

    /** Longest single sleep an interceptor takes before re-checking cancellation. */
    static final Duration SLICE = Duration.ofSeconds(1);

    private CallBudget() {}

    /**
     * Each budget-keeping interceptor's first entry for one call, on that interceptor's clock. A
     * request carries one as a tag when something upstream may send it more than once; a call runs
     * on one thread at a time, so the map needs no locking.
     */
    static final class Rounds {
        private final IdentityHashMap<Object, Long> firstEntry = new IdentityHashMap<>();

        private long enteredNanos(Object interceptor, long nowNanos) {
            return firstEntry.computeIfAbsent(interceptor, k -> nowNanos);
        }
    }

    /** {@code request} tagged with a {@link Rounds}, unless it already carries one. */
    static Request rounds(Request request) {
        return request.tag(Rounds.class) != null ? request : request.newBuilder().tag(Rounds.class, new Rounds()).build();
    }

    /**
     * When {@code interceptor} was first entered for this call, on its own clock: the stamp kept in the
     * request's {@link Rounds} when it carries one, otherwise {@code nowNanos} (this entry is the first).
     */
    static long enteredNanos(Interceptor.Chain chain, Object interceptor, long nowNanos) {
        Rounds rounds = chain.request().tag(Rounds.class);
        return rounds == null ? nowNanos : rounds.enteredNanos(interceptor, nowNanos);
    }

    /**
     * Whether {@code wait} fits in what remains of the call's timeout. {@code enteredNanos} is when
     * the interceptor was first entered for the call ({@link #enteredNanos}) and {@code nowNanos} the
     * current time, both on the same clock; a
     * call without a timeout ({@code timeoutNanos() == 0}) always fits.
     */
    static boolean fits(Interceptor.Chain chain, long enteredNanos, long nowNanos, Duration wait) {
        long budgetNanos = chain.call().timeout().timeoutNanos();
        if (budgetNanos == 0L) {
            return true;
        }
        return wait.toNanos() <= budgetNanos - (nowNanos - enteredNanos);
    }

    /** Throws {@code InterruptedIOException("Canceled")} once the call has been cancelled (by the caller or the call timeout). */
    static void checkNotCanceled(Interceptor.Chain chain) throws InterruptedIOException {
        if (chain.call().isCanceled()) {
            throw new InterruptedIOException("Canceled");
        }
    }

    /** {@code wait} capped to one {@link #SLICE}. */
    static Duration slice(Duration wait) {
        return wait.compareTo(SLICE) > 0 ? SLICE : wait;
    }
}
