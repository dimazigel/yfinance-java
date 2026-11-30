package io.github.dimazigel.yfinance.internal.http;

import feign.Response;
import feign.codec.Decoder;
import feign.jackson3.Jackson3Decoder;
import io.github.dimazigel.yfinance.exception.YFAuthException;
import io.github.dimazigel.yfinance.exception.YFDataException;
import io.github.dimazigel.yfinance.exception.YFTransportException;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;
import java.net.URI;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Jackson 3 decoding with the library's failure semantics: an empty 2xx body and malformed JSON are
 * {@link YFDataException}s; an I/O failure while the body is being read (headers already arrived, so
 * {@link YahooFeignClient} never sees it) is the same retryable {@link YFTransportException} the
 * client raises, with the same message; and an HTML page in place of JSON — Yahoo's EU
 * consent redirect or a block page, both served as 200 — is a {@link YFAuthException} that says so,
 * rather than a "malformed JSON" that sends the operator after Jackson. The body is read once into
 * memory for that check (Feign's OkHttp body is not repeatable), sniffed for a leading {@code <},
 * and handed to Jackson as bytes.
 * Feign wraps exceptions thrown here in a {@code DecodeException}; {@link YahooInvocationHandlerFactory}
 * unwraps them again at the proxy boundary.
 */
final class YahooDecoder implements Decoder {

    private final Decoder delegate;

    YahooDecoder(JsonMapper mapper) {
        this.delegate = new Jackson3Decoder(mapper);
    }

    @Override
    public Object decode(Response response, Type type) {
        byte[] bytes = readBody(response);
        if (bytes != null && looksLikeHtml(bytes)) {
            throw new YFAuthException("Yahoo returned an HTML page instead of JSON for " + path(response)
                    + " (consent required or access blocked)");
        }
        Response repeatable = bytes == null ? response : response.toBuilder().body(bytes).build();
        Object value;
        try {
            value = delegate.decode(repeatable, type); // null for a missing or zero-length body
        } catch (JacksonException e) {
            throw new YFDataException("Yahoo Finance returned malformed JSON for " + path(response), e);
        } catch (IOException e) {
            throw transportFailure(response, e);
        }
        if (value == null) {
            throw new YFDataException("Yahoo Finance returned an empty body");
        }
        return value;
    }

    /** The whole body, or {@code null} when there is none. */
    private static byte @Nullable [] readBody(Response response) {
        Response.Body body = response.body();
        if (body == null) {
            return null;
        }
        try (InputStream in = body.asInputStream()) {
            return in.readAllBytes();
        } catch (IOException e) {
            // A transport failure while the body streams (read timeout, reset, disconnect): headers
            // already arrived, so this happens here rather than in YahooFeignClient. Same exception either way.
            throw transportFailure(response, e);
        }
    }

    /** The exception {@link YahooFeignClient} raises for the same failure before the headers arrive. */
    private static YFTransportException transportFailure(Response response, IOException e) {
        String path = path(response);
        return new YFTransportException("I/O error calling Yahoo Finance for " + path, path, e);
    }

    /**
     * A body whose first non-whitespace character opens a tag. The body decides, not the
     * {@code Content-Type}: JSON cannot start with {@code <}, whereas a mislabelled header in either
     * direction has been seen.
     */
    private static boolean looksLikeHtml(byte[] bytes) {
        for (byte b : bytes) {
            if (!Character.isWhitespace(b)) {
                return b == '<';
            }
        }
        return false;
    }

    /**
     * The decoded request path (e.g. {@code /v8/finance/chart/EURUSD=X}), for messages and
     * {@link io.github.dimazigel.yfinance.exception.YFHttpException#path()}. Feign percent-encodes the
     * wire form (e.g. {@code EURUSD%3DX}); this undoes that for readability.
     */
    static String path(Response response) {
        return URI.create(response.request().url()).getPath();
    }
}
