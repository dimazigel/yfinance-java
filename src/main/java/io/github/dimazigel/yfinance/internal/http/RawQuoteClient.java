package io.github.dimazigel.yfinance.internal.http;

import io.github.dimazigel.yfinance.exception.YFHttpException;
import io.github.dimazigel.yfinance.internal.api.QuoteApi;
import io.github.dimazigel.yfinance.internal.api.QuoteSummaryApi;
import io.github.dimazigel.yfinance.internal.dto.YahooErrorCodes;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;

/**
 * Fetches the raw JSON the assembler works on: batched v7 rows and per-symbol quoteSummary modules.
 *
 * <p><strong>Internal to the library — not API; may change without notice.</strong> {@code public}
 * only because the services live in another package; it exposes Jackson's {@code JsonNode}.
 */
public final class RawQuoteClient {

    /** Verified in the field survey: Yahoo accepts 100 symbols per v7 request; {@link #quoteRows} takes at most this many. */
    public static final int CHUNK = 100;
    private static final String CORS_DOMAIN = "finance.yahoo.com";

    private final QuoteApi quoteApi;
    private final QuoteSummaryApi quoteSummaryApi;

    public RawQuoteClient(QuoteApi quoteApi, QuoteSummaryApi quoteSummaryApi) {
        this.quoteApi = quoteApi;
        this.quoteSummaryApi = quoteSummaryApi;
    }

    /**
     * One v7 request for up to {@link #CHUNK} distinct symbols: one row per known symbol, keyed by
     * the requested {@link Symbol}; unknown symbols are simply absent. Rows are matched by the
     * symbol Yahoo echoes, upper-cased, so a request for {@code aapl} finds the {@code AAPL} row.
     * That is enough: Yahoo has no aliases on this endpoint. Probed live on 2026-10-01 over 32
     * spellings, it either echoed the request as spelled ({@code BRK.B} and {@code BRK-B} are both
     * answered, each under its own spelling) or returned no row ({@code BF.B}, {@code BTCUSD=X},
     * {@code AAPL.US}), never a row under another symbol. Chunking a longer list — and isolating a
     * failed chunk — is the caller's job (see {@code InstrumentService}).
     *
     * @throws IllegalArgumentException for more than {@link #CHUNK} distinct symbols
     */
    public Map<Symbol, JsonNode> quoteRows(List<Symbol> symbols) {
        List<Symbol> distinct = symbols.stream().distinct().toList();
        if (distinct.size() > CHUNK) {
            throw new IllegalArgumentException("at most " + CHUNK + " symbols per v7 request, got " + distinct.size());
        }
        var rows = new LinkedHashMap<Symbol, JsonNode>();
        if (distinct.isEmpty()) {
            return rows;
        }
        String joined = distinct.stream().map(Symbol::value).collect(Collectors.joining(","));
        JsonNode result = quoteApi.quoteRows(joined, false).path("quoteResponse").path("result");
        for (JsonNode row : result) {
            String reported = row.path("symbol").asString("");
            if (!reported.isBlank()) {
                rows.put(Symbol.of(reported), row); // Symbol.of upper-cases, matching the requested key
            }
        }
        return rows;
    }

    /**
     * The requested modules for one symbol (module name → object), or empty when Yahoo has no
     * result for it: a 404 whose {@code Not Found} code sits under the {@code quoteSummary} envelope
     * (Yahoo's answer for a symbol it does not know, capture C9), or a 2xx whose {@code result} is
     * null or empty. The two are not distinguished.
     *
     * @throws YFHttpException for any other error status, any other 404 included (an HTML page, a
     *     body with no envelope, or another envelope such as {@code finance}): a misrouted or
     *     retired path is not "no result" (D9)
     */
    public Optional<Map<String, JsonNode>> modules(Symbol symbol, Collection<String> moduleNames) {
        String joined = String.join(",", moduleNames);
        JsonNode response;
        try {
            response = quoteSummaryApi.modules(symbol.value(), joined, false, CORS_DOMAIN);
        } catch (YFHttpException e) {
            if (YahooErrorCodes.notFoundUnder(e, YahooErrorCodes.QUOTE_SUMMARY)) {
                return Optional.empty();
            }
            throw e;
        }
        JsonNode first = response.path("quoteSummary").path("result").path(0);
        if (first.isMissingNode() || !first.isObject()) {
            return Optional.empty();
        }
        var modules = new LinkedHashMap<String, JsonNode>();
        first.properties().forEach(entry -> modules.put(entry.getKey(), entry.getValue()));
        return Optional.of(modules);
    }
}
