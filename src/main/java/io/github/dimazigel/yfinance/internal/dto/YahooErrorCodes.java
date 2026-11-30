package io.github.dimazigel.yfinance.internal.dto;

import io.github.dimazigel.yfinance.exception.YFHttpException;
import java.util.Optional;

/**
 * Yahoo's error codes and envelope keys the library classifies on, in one place (D9). A not-found
 * counts as "no data" only under the endpoint's own envelope key; a {@code Not Found} under the
 * generic {@code finance} envelope, or any other 404, stays an HTTP error.
 */
public final class YahooErrorCodes {

    /** The {@code error.code} Yahoo answers for a symbol it has no data for (captures C5, C7, C9). */
    public static final String NOT_FOUND = "Not Found";

    /** The chart endpoint's envelope key. */
    public static final String CHART = "chart";

    /** The options endpoint's envelope key. */
    public static final String OPTION_CHAIN = "optionChain";

    /** The quoteSummary endpoint's envelope key. */
    public static final String QUOTE_SUMMARY = "quoteSummary";

    private YahooErrorCodes() {}

    /** Whether {@code e} is a 404 whose {@code NOT_FOUND} code sat under {@code envelope}. */
    public static boolean notFoundUnder(YFHttpException e, String envelope) {
        return e.status() == 404
                && e.yahooEnvelope().equals(Optional.of(envelope))
                && e.yahooCode().equals(Optional.of(NOT_FOUND));
    }
}
