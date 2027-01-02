package io.github.dimazigel.yfinance.internal.mapper;

import io.github.dimazigel.yfinance.enums.OptionType;
import io.github.dimazigel.yfinance.exception.YFDataException;
import io.github.dimazigel.yfinance.instrument.QuoteCurrency;
import io.github.dimazigel.yfinance.internal.dto.options.OptionChainResponse;
import io.github.dimazigel.yfinance.internal.dto.options.OptionChainResponse.Contract;
import io.github.dimazigel.yfinance.internal.dto.options.OptionChainResponse.OptionsByExpiration;
import io.github.dimazigel.yfinance.internal.dto.options.OptionChainResponse.Result;
import io.github.dimazigel.yfinance.market.OptionChain;
import io.github.dimazigel.yfinance.market.OptionContract;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Maps the raw options response into the {@link OptionChain} model. */
public final class OptionsMapper {

    private static final Logger LOG = LoggerFactory.getLogger(OptionsMapper.class);
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private OptionsMapper() {}

    /**
     * Empty when the underlying has no listed options at all ({@code expirationDates} is empty).
     *
     * @throws io.github.dimazigel.yfinance.exception.YFSkippedException with
     *     {@code SkipReason.NO_DATA} when Yahoo answers {@code Not Found} or no result at all, as it
     *     does for an unknown symbol (capture C8: a 200 with an empty {@code result})
     */
    public static Optional<OptionChain> toOptionChain(OptionChainResponse response, Symbol requested) {
        Result result = result(response, requested);
        List<Instant> expirationDates = expirationDates(result);
        if (expirationDates.isEmpty()) {
            return Optional.empty();
        }
        // expirationDates is non-empty, so a chain is promised; a missing bucket for it is drift.
        return Optional.of(toChains(result, expirationDates, buckets(result, requested).subList(0, 1), requested).getFirst());
    }

    /**
     * Every chain of an answer to {@code getAllData=true}, in Yahoo's order; empty when the underlying has no
     * listed options. An expiration listed without contracts is left out (DEBUG), but a single chain
     * for several expirations means Yahoo ignored the request for all of them, which must not pass for
     * the whole list.
     *
     * @throws io.github.dimazigel.yfinance.exception.YFSkippedException as {@link #toOptionChain}
     */
    public static List<OptionChain> toOptionChains(OptionChainResponse response, Symbol requested) {
        Result result = result(response, requested);
        List<Instant> expirationDates = expirationDates(result);
        if (expirationDates.isEmpty()) {
            return List.of();
        }
        List<OptionsByExpiration> buckets = buckets(result, requested);
        if (buckets.size() == 1 && expirationDates.size() > 1) {
            throw new YFDataException("Options data incomplete for " + requested + ": 1 of "
                    + expirationDates.size() + " expirations");
        }
        int missing = expirationDates.size() - buckets.size();
        if (missing > 0) {
            LOG.atDebug().addKeyValue("missing", missing)
                    .log("{} of {} listed expirations came without contracts", missing, expirationDates.size());
        }
        return toChains(result, expirationDates, buckets, requested);
    }

    private static Result result(OptionChainResponse response, Symbol requested) {
        var oc = response.optionChain();
        if (oc == null) {
            throw new YFDataException("Malformed options response for " + requested);
        }
        NotFound.throwIfNotFound(oc.error(), requested);
        if (oc.error() == null && (oc.result() == null || oc.result().isEmpty())) {
            throw NotFound.skipped(requested, "Yahoo returned no option chain", null);
        }
        return MapperSupport.firstResult(oc.result(), oc.error(), "options data", requested);
    }

    private static List<Instant> expirationDates(Result result) {
        return result.expirationDates() == null
                ? List.of()
                : result.expirationDates().stream().map(Instant::ofEpochSecond).toList();
    }

    private static List<OptionsByExpiration> buckets(Result result, Symbol requested) {
        List<OptionsByExpiration> buckets = result.options() == null
                ? List.of()
                : result.options().stream().filter(Objects::nonNull).toList();
        if (buckets.isEmpty()) {
            throw new YFDataException("Options data incomplete for " + requested + ": no contracts for a listed expiration");
        }
        return buckets;
    }

    /** One chain per bucket, and one DEBUG line per response for the contracts and one for the counts dropped. */
    private static List<OptionChain> toChains(
            Result result, List<Instant> expirationDates, List<OptionsByExpiration> buckets, Symbol requested) {
        Symbol underlying = MapperSupport.symbolOr(result.underlyingSymbol(), requested);
        var chains = new ArrayList<OptionChain>(buckets.size());
        int dropped = 0;
        int total = 0;
        int droppedCounts = 0;
        int kept = 0;
        for (OptionsByExpiration bucket : buckets) {
            Instant expiration = MapperSupport.epochSecond(bucket.expirationDate());
            if (expiration == null) {
                throw new YFDataException("Options data incomplete for " + requested + ": expiration missing for a listed chain");
            }
            MappedContracts calls = mapContracts(bucket.calls(), OptionType.CALL);
            MappedContracts puts = mapContracts(bucket.puts(), OptionType.PUT);
            dropped += calls.dropped() + puts.dropped();
            total += calls.total() + puts.total();
            droppedCounts += calls.droppedCounts() + puts.droppedCounts();
            kept += calls.contracts().size() + puts.contracts().size();
            chains.add(new OptionChain(underlying, expirationDates, expiration, calls.contracts(), puts.contracts()));
        }
        if (dropped > 0) {
            LOG.atDebug().addKeyValue("dropped", dropped).addKeyValue("total", total)
                    .log("Dropped {} of {} contracts without a complete required field", dropped, total);
        }
        if (droppedCounts > 0) {
            LOG.atDebug().addKeyValue("dropped", droppedCounts).addKeyValue("total", kept)
                    .log("Dropped {} volume or open-interest values of {} contracts: not a whole number in range",
                            droppedCounts, kept);
        }
        return List.copyOf(chains);
    }

    /**
     * One side of the chain: the kept contracts, how many Yahoo listed, how many were dropped, and
     * how many volume or open-interest values of the kept contracts were dropped.
     */
    private record MappedContracts(List<OptionContract> contracts, int total, int dropped, int droppedCounts) {}

    /** A contract and the number of its counts dropped; {@code contract} is {@code null} when the contract itself is dropped. */
    private record MappedContract(@Nullable OptionContract contract, int droppedCounts) {}

    private static MappedContracts mapContracts(@Nullable List<Contract> contracts, OptionType type) {
        if (contracts == null || contracts.isEmpty()) {
            return new MappedContracts(List.of(), 0, 0, 0);
        }
        var mapped = new ArrayList<OptionContract>(contracts.size());
        int dropped = 0;
        int droppedCounts = 0;
        for (Contract c : contracts) {
            MappedContract result = toContract(c, type);
            OptionContract contract = result.contract();
            if (contract == null) {
                dropped++;
            } else {
                mapped.add(contract);
                droppedCounts += result.droppedCounts();
            }
        }
        return new MappedContracts(List.copyOf(mapped), contracts.size(), dropped, droppedCounts);
    }

    /**
     * A {@code null} contract when a field the per-row survey found in 100 % of live contracts is
     * missing here; the caller drops the contract and counts it toward the chain's DEBUG summary. A
     * {@code volume} or {@code openInterest} that is not a whole non-negative {@code long} only
     * empties that field, and is counted toward the chain's second DEBUG line.
     */
    private static MappedContract toContract(Contract c, OptionType type) {
        String contractSymbol = c.contractSymbol();
        BigDecimal strike = c.strike();
        Instant expiration = MapperSupport.epochSecond(c.expiration());
        String currencyCode = c.currency();
        BigDecimal lastPrice = c.lastPrice();
        BigDecimal change = c.change();
        BigDecimal percentChange = c.percentChange();
        BigDecimal ask = c.ask();
        String contractSize = c.contractSize();
        Instant lastTradeDate = MapperSupport.epochSecond(c.lastTradeDate());
        BigDecimal impliedVolatility = c.impliedVolatility();
        Boolean inTheMoney = c.inTheMoney();

        if (contractSymbol == null || strike == null || expiration == null
                || currencyCode == null || currencyCode.isBlank()
                || lastPrice == null || change == null || percentChange == null || ask == null
                || contractSize == null || lastTradeDate == null || impliedVolatility == null
                || inTheMoney == null) {
            return new MappedContract(null, 0);
        }
        Long openInterest = MapperSupport.count(c.openInterest());
        Long volume = MapperSupport.count(c.volume());
        int droppedCounts = (c.openInterest() != null && openInterest == null ? 1 : 0)
                + (c.volume() != null && volume == null ? 1 : 0);

        // options percentChange is served as a percent, per AGENTS.md's percent-fields list; the
        // assembly pipeline's Unit.PERCENT does not cover this mapper, so it converts here instead.
        return new MappedContract(new OptionContract(
                contractSymbol, type, strike, expiration,
                QuoteCurrency.of(currencyCode), lastPrice, change, percentChange.divide(HUNDRED, MathContext.DECIMAL64), ask, contractSize,
                lastTradeDate, impliedVolatility, inTheMoney,
                Optional.ofNullable(c.bid()), Optional.ofNullable(openInterest), Optional.ofNullable(volume)),
                droppedCounts);
    }
}
