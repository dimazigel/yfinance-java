package io.github.dimazigel.yfinance.internal.http;

import feign.Response;
import feign.codec.ErrorDecoder;
import io.github.dimazigel.yfinance.exception.YFHttpException;
import io.github.dimazigel.yfinance.exception.YFRateLimitException;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collection;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Maps every non-2xx response to the library's exceptions: 429 → {@link YFRateLimitException} with
 * {@code Retry-After}; anything else → {@link YFHttpException}. The message names the endpoint (path)
 * and appends Yahoo's error {@code description} when the body is its JSON envelope, a size summary
 * when it is an HTML error page, or the raw text otherwise. A {@link YFHttpException} also keeps the
 * envelope's key, {@code error.code} and {@code error.description}; an HTML or non-JSON body has none.
 */
final class YahooErrorDecoder implements ErrorDecoder {

    private final JsonMapper mapper;

    YahooErrorDecoder(JsonMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Exception decode(String methodKey, Response response) {
        String path = YahooDecoder.path(response);
        String text = bodyText(response);
        boolean html = text.startsWith("<");
        EnvelopeError error = html ? EnvelopeError.NONE : envelopeError(text);
        String detail = text.isEmpty() ? ""
                : html ? ": HTML error page (" + text.length() + " bytes)" // Yahoo's 5xx pages; markup is noise
                : ": " + (error.description() != null ? error.description() : text);
        if (response.status() == 429) {
            return new YFRateLimitException(
                    "Yahoo Finance rate limit hit (HTTP 429) for " + path + detail,
                    parseRetryAfter(first(response.headers().get("Retry-After"))));
        }
        return new YFHttpException(response.status(), path,
                "Yahoo Finance returned HTTP " + response.status() + " for " + path + detail,
                error.envelope(), error.code(), error.description(), null);
    }

    /** The stripped body, read once; empty when there is none or it cannot be read. */
    private static String bodyText(Response response) {
        Response.Body body = response.body();
        if (body == null) {
            return "";
        }
        Charset charset = response.charset() != null ? response.charset() : StandardCharsets.UTF_8;
        try (var in = body.asInputStream()) {
            return new String(in.readAllBytes(), charset).strip();
        } catch (IOException e) {
            return "";
        }
    }

    /**
     * The first top-level property of an envelope like {@code {"chart":{"error":{...}}}} whose
     * {@code error.code} or {@code error.description} is non-blank; {@link EnvelopeError#NONE} for any
     * other body, JSON or not.
     */
    private EnvelopeError envelopeError(String text) {
        if (text.isEmpty()) {
            return EnvelopeError.NONE;
        }
        try {
            for (Map.Entry<String, JsonNode> envelope : mapper.readTree(text).properties()) {
                JsonNode error = envelope.getValue().path("error");
                String code = nonBlank(error.path("code").asString(""));
                String description = nonBlank(error.path("description").asString(""));
                if (code != null || description != null) {
                    return new EnvelopeError(envelope.getKey(), code, description);
                }
            }
        } catch (JacksonException e) {
            // Not JSON: no envelope; the message carries the raw body.
        }
        return EnvelopeError.NONE;
    }

    private static @Nullable String nonBlank(String value) {
        return value.isBlank() ? null : value;
    }

    /** What Yahoo's error envelope said: its top-level key, {@code error.code} and {@code error.description}. */
    private record EnvelopeError(@Nullable String envelope, @Nullable String code, @Nullable String description) {
        static final EnvelopeError NONE = new EnvelopeError(null, null, null);
    }

    private static @Nullable String first(@Nullable Collection<String> values) {
        return values == null || values.isEmpty() ? null : values.iterator().next();
    }

    /** Parses a {@code Retry-After} header expressed as a whole number of seconds. */
    private static @Nullable Duration parseRetryAfter(@Nullable String headerValue) {
        if (headerValue == null) {
            return null;
        }
        try {
            return Duration.ofSeconds(Long.parseLong(headerValue.strip()));
        } catch (NumberFormatException e) {
            return null; // HTTP-date form is not supported; treat as absent
        }
    }
}
