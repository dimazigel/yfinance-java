package io.github.dimazigel.yfinance.internal.service;

import io.github.dimazigel.yfinance.exception.YFHttpException;
import io.github.dimazigel.yfinance.internal.api.OptionsApi;
import io.github.dimazigel.yfinance.internal.dto.YahooErrorCodes;
import io.github.dimazigel.yfinance.internal.dto.options.OptionChainResponse;
import io.github.dimazigel.yfinance.internal.mapper.NotFound;
import io.github.dimazigel.yfinance.internal.mapper.OptionsMapper;
import io.github.dimazigel.yfinance.logging.LogContext;
import io.github.dimazigel.yfinance.market.OptionChain;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** Retrieves option chains. */
public final class OptionsService {

    private final OptionsApi api;

    public OptionsService(OptionsApi api) {
        this.api = Objects.requireNonNull(api, "api");
    }

    /** The nearest expiration's chain, or empty when the underlying has no listed options. */
    public Optional<OptionChain> getOptionChain(Symbol symbol) {
        return getOptionChain(symbol, null);
    }

    /**
     * The chain for a specific expiration, or the nearest one when {@code expiration} is null.
     * Empty when the underlying has no listed options at all.
     */
    public Optional<OptionChain> getOptionChain(Symbol symbol, @Nullable Instant expiration) {
        try (var ignored = LogContext.scope("options", symbol)) {
            Long date = expiration != null ? expiration.getEpochSecond() : null;
            OptionChainResponse response;
            try {
                response = api.options(symbol.value(), date);
            } catch (YFHttpException e) {
                if (YahooErrorCodes.notFoundUnder(e, YahooErrorCodes.OPTION_CHAIN)) {
                    throw NotFound.skipped(symbol, e.yahooDescription().orElse(YahooErrorCodes.NOT_FOUND), e);
                }
                throw e;
            }
            return OptionsMapper.toOptionChain(response, symbol);
        }
    }

    /** All available expiration dates for the underlying, or empty when it has no listed options. */
    public List<Instant> getExpirationDates(Symbol symbol) {
        return getOptionChain(symbol).map(OptionChain::expirationDates).orElseGet(List::of);
    }
}
