package io.github.dimazigel.yfinance.internal.auth;

import io.github.dimazigel.yfinance.exception.YFAuthException;
import io.github.dimazigel.yfinance.exception.YFRateLimitException;
import io.github.dimazigel.yfinance.exception.YFTransportException;
import io.github.dimazigel.yfinance.http.EndpointConfig;
import java.io.IOException;
import java.time.Duration;
import java.util.Optional;
import java.util.function.LongSupplier;
import okhttp3.FormBody;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Performs and caches Yahoo's cookie + crumb handshake.
 *
 * <p>The handshake is: (1) hit {@code fc.yahoo.com} to let Yahoo set a session cookie, then
 * (2) request a crumb from {@code /v1/test/getcrumb} (sent with that cookie). The crumb is then
 * attached to every authenticated data request. The result is cached until
 * {@link #invalidate(String)}.
 *
 * <p>The cookie is best-effort: a failure to reach {@code fc.yahoo.com} (common behind SOCKS5 or
 * corporate proxies) does not abort the handshake. Use {@link #tryGetCrumb()} to also degrade on
 * transient crumb failures, since some endpoints (e.g. chart) work without a crumb.
 *
 * <p>Any failed handshake starts a <em>cooldown</em> during which {@link #tryGetCrumb()} returns
 * empty without touching the network: {@value #INITIAL_BACKOFF_SECONDS} s, doubling per
 * consecutive failure up to {@value #MAX_BACKOFF_MINUTES} min, or longer when a 429 carried a
 * {@code Retry-After}; a successful handshake resets it. A transient failure (HTTP 429 as a
 * {@link YFRateLimitException}, or an I/O error as a {@link YFTransportException}) is swallowed by
 * {@code tryGetCrumb()} on the call that meets it; a rejection (another error
 * status, a blank or HTML body — the "blocked" state) still throws {@link YFAuthException} from that
 * call, and only the calls during the cooldown come back empty. {@link #getCrumb()} always attempts.
 * Without the cooldown, every data request made while the crumb endpoint is rate-limiting or
 * blocking would re-run the two-request handshake against it.
 *
 * <p><strong>Consent fallback</strong> (Python yfinance's "csrf" cookie strategy): where Yahoo
 * requires cookie consent (the EU), the {@code fc.yahoo.com} cookie is not enough and the crumb
 * request is rejected. On a rejection — never on a transient failure — the store asks
 * {@link EndpointConfig#consentUrl()} once; if the page it lands on is the consent form (it has the
 * {@code csrfToken} and {@code sessionId} inputs), the store posts the acceptance back to that page,
 * calls {@code copyConsent}, and requests the crumb again with the cookies that set. Anywhere else
 * the entry point just redirects to Yahoo's home page, no form is found, and the original rejection
 * stands. The form path follows upstream and is covered by tests against a stub server; it has not
 * been exercised against Yahoo from a network that shows the consent wall.
 */
public final class CrumbStore {

    private static final Logger LOG = LoggerFactory.getLogger(CrumbStore.class);
    private static final long INITIAL_BACKOFF_SECONDS = 30;
    private static final long MAX_BACKOFF_MINUTES = 5;
    private static final Duration INITIAL_BACKOFF = Duration.ofSeconds(INITIAL_BACKOFF_SECONDS);
    private static final Duration MAX_BACKOFF = Duration.ofMinutes(MAX_BACKOFF_MINUTES);
    /** The consent page is small; where no consent is required the entry point lands on a home page of half a megabyte. */
    private static final long MAX_CONSENT_PAGE_BYTES = 1024 * 1024;

    private final OkHttpClient client;
    private final EndpointConfig config;
    private final LongSupplier nanoTime;
    private volatile @Nullable Crumb cached;
    /** Guarded by {@code this}: the cooldown deadline (not in the future when there is none). */
    private long cooldownUntilNanos;
    /** Guarded by {@code this}: failed handshakes since the last successful one. */
    private int consecutiveFailures;

    public CrumbStore(OkHttpClient client, EndpointConfig config) {
        this(client, config, System::nanoTime);
    }

    /** {@code nanoTime} is the monotonic clock the cooldown is measured on; injectable for tests. */
    CrumbStore(OkHttpClient client, EndpointConfig config, LongSupplier nanoTime) {
        this.client = client;
        this.config = config;
        this.nanoTime = nanoTime;
        this.cooldownUntilNanos = nanoTime.getAsLong();
    }

    /**
     * The cached crumb, or a fresh handshake: this form always attempts, cooldown or not.
     *
     * @throws YFRateLimitException the crumb endpoint answered HTTP 429 (with its {@code Retry-After})
     * @throws YFTransportException an I/O error while obtaining the crumb
     * @throws YFAuthException Yahoo rejected the crumb request, after the consent fallback
     */
    public Crumb getCrumb() {
        Crumb local = cached;
        if (local != null) {
            return local;
        }
        synchronized (this) {
            Crumb current = cached;
            if (current == null) {
                current = handshake();
                cached = current;
            }
            return current;
        }
    }

    /**
     * Like {@link #getCrumb()}, but returns empty instead of throwing when the crumb endpoint fails
     * transiently (HTTP 429 or an I/O error), so the caller can proceed without a crumb and let the
     * target endpoint decide, and returns empty without a network call for the whole cooldown that
     * any failed handshake starts (see the class comment). A crumb Yahoo actually rejects (non-429
     * error status, blank or HTML body) still throws on the call that meets it.
     */
    public Optional<Crumb> tryGetCrumb() {
        Crumb local = cached;
        if (local != null) {
            return Optional.of(local);
        }
        synchronized (this) {
            Crumb current = cached;
            if (current != null) {
                return Optional.of(current);
            }
            long remainingMs = Duration.ofNanos(cooldownUntilNanos - nanoTime.getAsLong()).toMillis();
            if (remainingMs > 0) {
                LOG.atDebug()
                        .addKeyValue("cooldownMs", remainingMs)
                        .log("Crumb endpoint cooling down for another {} ms; continuing without a crumb", remainingMs);
                return Optional.empty();
            }
            try {
                current = handshake();
                cached = current;
                return Optional.of(current);
            } catch (YFRateLimitException | YFTransportException e) {
                return Optional.empty();
            }
        }
    }

    /**
     * Drops the cached crumb only if it is still {@code rejected}, the crumb Yahoo just answered
     * HTTP 401/403 to. When several requests are rejected at once, the first one's handshake
     * replaces the crumb and the others find it already refreshed instead of discarding it and
     * repeating the handshake each. {@code null} (the rejected request carried no crumb) never
     * invalidates: whatever is cached was fetched since.
     */
    public void invalidate(@Nullable String rejected) {
        synchronized (this) {
            Crumb current = cached;
            if (current == null || !current.value().equals(rejected)) {
                LOG.atDebug().log("Crumb already refreshed or none cached; keeping the current state");
                return;
            }
            cached = null;
            LOG.atDebug().log("Crumb invalidated; next request will repeat the handshake");
        }
    }

    /**
     * Runs the handshake and, when it fails for any reason, starts the cooldown (WARN once, here,
     * with its length) before rethrowing. Called under the store lock.
     */
    private Crumb handshake() {
        try {
            Crumb crumb = fetch();
            consecutiveFailures = 0;
            cooldownUntilNanos = nanoTime.getAsLong();
            return crumb;
        } catch (YFRateLimitException e) {
            coolDownAfterTransientFailure(e, e.retryAfter().orElse(null));
            throw e;
        } catch (YFTransportException e) {
            coolDownAfterTransientFailure(e, null);
            throw e;
        } catch (YFAuthException e) {
            long cooldownMs = startCooldown(null);
            LOG.atWarn()
                    .addKeyValue("cooldownMs", cooldownMs)
                    .log("Entering handshake cooldown for {} ms after: {}", cooldownMs, e.getMessage());
            throw e;
        }
    }

    /** Starts the cooldown after a rate-limited or I/O-failed crumb request and logs it (WARN, once). */
    private void coolDownAfterTransientFailure(RuntimeException failure, @Nullable Duration retryAfter) {
        long cooldownMs = startCooldown(retryAfter);
        LOG.atWarn()
                .addKeyValue("cooldownMs", cooldownMs)
                .log("Entering handshake cooldown for {} ms after: {}; continuing without a crumb", cooldownMs, failure.getMessage());
    }

    /** Rate-limit and transport failures pass through untouched: only a rejection tries the consent flow. */
    private Crumb fetch() {
        seedCookie();
        try {
            return requestCrumb();
        } catch (YFAuthException rejected) {
            if (!acceptConsent()) {
                throw rejected;
            }
        }
        try {
            return requestCrumb();
        } catch (YFAuthException stillRejected) {
            throw new YFAuthException(stillRejected.getMessage() + " after accepting Yahoo's consent form", stillRejected);
        }
    }

    /**
     * Accepts Yahoo's cookie-consent form if {@link EndpointConfig#consentUrl()} leads to one.
     *
     * @return whether a form was found and submitted; {@code false} when the entry point leads
     *     elsewhere (no consent required here) or the flow failed with an I/O error
     */
    private boolean acceptConsent() {
        try {
            ConsentForm form;
            HttpUrl formUrl;
            try (Response page = client.newCall(new Request.Builder().url(config.consentUrl()).get().build()).execute()) {
                Optional<ConsentForm> parsed = ConsentForm.parse(page.peekBody(MAX_CONSENT_PAGE_BYTES).string());
                if (parsed.isEmpty()) {
                    LOG.atDebug().log("No consent form behind {}; not a consent wall", config.consentUrl());
                    return false;
                }
                form = parsed.get();
                formUrl = page.request().url();   // after redirects: the page the form is served from and posts to
            }
            var acceptance = new FormBody.Builder()
                    .add("agree", "agree")
                    .add("agree", "agree")
                    .add("consentUUID", "default")
                    .add("sessionId", form.sessionId())
                    .add("csrfToken", form.csrfToken())
                    .add("originalDoneUrl", "https://finance.yahoo.com/")
                    .add("namespace", "yahoo")
                    .build();
            try (Response posted = client.newCall(new Request.Builder().url(formUrl).post(acceptance).build()).execute()) {
                posted.body(); // the Set-Cookie matters, not the page
            }
            HttpUrl copyConsent = config.consentUrl().newBuilder()
                    .encodedPath("/copyConsent")
                    .query(null)
                    .addQueryParameter("sessionId", form.sessionId())
                    .build();
            try (Response copied = client.newCall(new Request.Builder().url(copyConsent).get().build()).execute()) {
                copied.body();
            }
            LOG.atInfo().log("Accepted Yahoo's cookie-consent form; requesting the crumb again");
            return true;
        } catch (IOException e) {
            LOG.atDebug().addKeyValue("cause", e.toString()).log("Consent flow failed; keeping the crumb rejection");
            return false;
        }
    }

    private Crumb requestCrumb() {
        var request = new Request.Builder().url(config.crumbUrl()).get().build();
        try (Response response = client.newCall(request).execute()) {
            if (response.code() == 429) {
                throw new YFRateLimitException("Failed to obtain crumb: HTTP 429 from " + config.crumbUrl(),
                        retryAfterSeconds(response.header("Retry-After")));
            }
            if (!response.isSuccessful()) {
                throw new YFAuthException(
                        "Failed to obtain crumb: HTTP " + response.code() + " from " + config.crumbUrl());
            }
            var body = response.body();
            String crumb = body == null ? null : body.string();
            if (crumb == null || crumb.isBlank() || crumb.contains("<html")) {
                throw new YFAuthException("Yahoo returned an empty or invalid crumb");
            }
            LOG.atDebug().log("Obtained Yahoo crumb");
            return Crumb.of(crumb.strip());
        } catch (IOException e) {
            throw new YFTransportException("I/O error while obtaining crumb", null, e);
        }
    }

    /** Records one more failed handshake and extends the cooldown accordingly; returns its length in ms. */
    private long startCooldown(@Nullable Duration retryAfter) {
        consecutiveFailures++;
        long backoffNanos = Math.min(MAX_BACKOFF.toNanos(), INITIAL_BACKOFF.toNanos() << Math.min(consecutiveFailures - 1, 10));
        long cooldownNanos = Math.max(backoffNanos, retryAfter == null ? 0L : retryAfter.toNanos());
        cooldownUntilNanos = nanoTime.getAsLong() + cooldownNanos;
        return Duration.ofNanos(cooldownNanos).toMillis();
    }

    private static @Nullable Duration retryAfterSeconds(@Nullable String header) {
        if (header == null || header.isBlank()) {
            return null;
        }
        try {
            long seconds = Long.parseLong(header.strip());
            return seconds > 0 ? Duration.ofSeconds(seconds) : null;
        } catch (NumberFormatException e) {
            return null; // HTTP-date form: the backoff alone applies
        }
    }

    /** Hits {@code fc.yahoo.com} purely so Yahoo sets the session cookie; failures are tolerated. */
    private void seedCookie() {
        var request = new Request.Builder().url(config.cookieUrl()).get().build();
        try (Response response = client.newCall(request).execute()) {
            response.body(); // drain; status (often 404) is irrelevant, the Set-Cookie matters
        } catch (IOException e) {
            // Non-critical: the crumb (and chart API) can still work without this cookie.
            LOG.atWarn()
                    .addKeyValue("cause", e.toString())
                    .log("Cookie fetch from {} failed; continuing without it", config.cookieUrl());
        }
    }
}
