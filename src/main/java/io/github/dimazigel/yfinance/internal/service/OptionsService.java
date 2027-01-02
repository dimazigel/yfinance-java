package io.github.dimazigel.yfinance.internal.service;

import io.github.dimazigel.yfinance.exception.YFDataException;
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
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Retrieves option chains. */
public final class OptionsService {

    private static final Logger LOG = LoggerFactory.getLogger(OptionsService.class);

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

    /**
     * Every expiration's chain, nearest first; empty without listed options. One request, and one more for each
     * listed expiration its answer lacks: all but the nearest, should Yahoo stop honouring {@code getAllData}.
     */
    public List<OptionChain> getAllOptionChains(Symbol symbol) {
        try (var ignored = LogContext.scope("options", symbol)) {
            List<OptionChain> chains = OptionsMapper.toOptionChains(fetch(symbol, () -> api.allOptions(symbol.value())), symbol);
            if (chains.isEmpty()) {
                return chains;
            }
            var missing = new LinkedHashSet<>(chains.getFirst().expirationDates());
            chains.forEach(chain -> missing.remove(chain.expiration()));
            if (missing.isEmpty()) {
                return chains;
            }
            LOG.atDebug().addKeyValue("missing", missing.size())
                    .log("{} of {} listed expirations missing from the whole chain; asking for each", missing.size(),
                            chains.getFirst().expirationDates().size());
            return Stream.concat(chains.stream(), missing.stream().flatMap(expiration -> single(symbol, expiration).stream()))
                    .sorted(Comparator.comparing(OptionChain::expiration)).toList();
        }
    }

    /** One expiration's chain; empty when Yahoo lists the expiration but has no contracts for it. */
    private Optional<OptionChain> single(Symbol symbol, Instant expiration) {
        OptionChainResponse response = fetch(symbol, () -> api.options(symbol.value(), expiration.getEpochSecond()));
        try {
            return OptionsMapper.toOptionChains(response, symbol).stream()
                    .filter(chain -> chain.expiration().equals(expiration)).findFirst();
        } catch (YFDataException e) {
            LOG.atDebug().log("No chain for the listed expiration {}: {}", expiration, e.getMessage());
            return Optional.empty();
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
