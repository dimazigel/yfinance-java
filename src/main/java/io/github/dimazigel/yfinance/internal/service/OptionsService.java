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
import java.util.function.Supplier;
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
            return OptionsMapper.toOptionChain(fetch(symbol, () -> api.options(symbol.value(), date)), symbol);
        }
    }

    /** Every expiration's chain in one request, in Yahoo's order (nearest first); empty without listed options. */
    public List<OptionChain> getAllOptionChains(Symbol symbol) {
        try (var ignored = LogContext.scope("options", symbol)) {
            return OptionsMapper.toOptionChains(fetch(symbol, () -> api.allOptions(symbol.value())), symbol);
        }
    }

    private static OptionChainResponse fetch(Symbol symbol, Supplier<OptionChainResponse> request) {
        try {
            return request.get();
        } catch (YFHttpException e) {
            throw NotFound.fromHttp(e, symbol, YahooErrorCodes.OPTION_CHAIN);
        }
    }

    /** All available expiration dates for the underlying, or empty when it has no listed options. */
    public List<Instant> getExpirationDates(Symbol symbol) {
        return getOptionChain(symbol).map(OptionChain::expirationDates).orElseGet(List::of);
    }
}
