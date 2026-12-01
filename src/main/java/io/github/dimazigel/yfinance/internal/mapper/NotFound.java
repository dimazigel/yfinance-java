package io.github.dimazigel.yfinance.internal.mapper;

import io.github.dimazigel.yfinance.batch.SkipReason;
import io.github.dimazigel.yfinance.exception.YFHttpException;
import io.github.dimazigel.yfinance.exception.YFSkippedException;
import io.github.dimazigel.yfinance.exception.YFinanceException;
import io.github.dimazigel.yfinance.internal.dto.YahooError;
import io.github.dimazigel.yfinance.internal.dto.YahooErrorCodes;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import org.jspecify.annotations.Nullable;

/**
 * Yahoo's "no data for this symbol" answer on chart and options, as a
 * {@link SkipReason#NO_DATA} skip (D9). The services build it from a 404 under the endpoint's own
 * envelope; the mappers from the same envelope at 2xx.
 */
public final class NotFound {

    private NotFound() {}

    /**
     * The skip for {@code symbol}.
     *
     * @param yahooDescription Yahoo's explanation, or its code when it gave none
     * @param cause the {@code YFHttpException} the not-found came in, or {@code null} at 2xx
     */
    public static YFSkippedException skipped(Symbol symbol, String yahooDescription, @Nullable Throwable cause) {
        return new YFSkippedException(symbol, SkipReason.NO_DATA, yahooDescription, cause);
    }

    /**
     * What a service throws for an HTTP error on {@code envelope}'s endpoint: the skip when {@code e}
     * is a 404 whose {@link YahooErrorCodes#NOT_FOUND} sat under {@code envelope}, with Yahoo's
     * description or, when it gave none, its code; otherwise {@code e} itself.
     */
    public static YFinanceException fromHttp(YFHttpException e, Symbol symbol, String envelope) {
        if (YahooErrorCodes.notFoundUnder(e, envelope)) {
            return skipped(symbol, e.yahooDescription().orElse(YahooErrorCodes.NOT_FOUND), e);
        }
        return e;
    }

    /**
     * Throws the skip when a 2xx envelope's {@code error} carries {@link YahooErrorCodes#NOT_FOUND};
     * any other error is left to {@link MapperSupport#firstResult}.
     */
    static void throwIfNotFound(@Nullable YahooError error, Symbol requested) {
        if (error != null && YahooErrorCodes.NOT_FOUND.equals(error.code())) {
            throw skipped(requested, MapperSupport.describe(error), null);
        }
    }
}
