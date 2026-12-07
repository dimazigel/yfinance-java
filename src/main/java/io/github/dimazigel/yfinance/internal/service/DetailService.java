package io.github.dimazigel.yfinance.internal.service;

import io.github.dimazigel.yfinance.batch.Batch;
import io.github.dimazigel.yfinance.batch.Outcome;
import io.github.dimazigel.yfinance.batch.SkipReason;
import io.github.dimazigel.yfinance.detail.CryptoDetail;
import io.github.dimazigel.yfinance.detail.EquityDetail;
import io.github.dimazigel.yfinance.detail.EtfDetail;
import io.github.dimazigel.yfinance.detail.MutualFundDetail;
import io.github.dimazigel.yfinance.enums.EpsMethodology;
import io.github.dimazigel.yfinance.exception.YFDataException;
import io.github.dimazigel.yfinance.exception.YFinanceException;
import io.github.dimazigel.yfinance.instrument.AssetClass;
import io.github.dimazigel.yfinance.instrument.Crypto;
import io.github.dimazigel.yfinance.instrument.Equity;
import io.github.dimazigel.yfinance.instrument.Etf;
import io.github.dimazigel.yfinance.instrument.Instrument;
import io.github.dimazigel.yfinance.instrument.MutualFund;
import io.github.dimazigel.yfinance.internal.assembly.Payload;
import io.github.dimazigel.yfinance.internal.assembly.Resolved;
import io.github.dimazigel.yfinance.internal.assembly.Resolver;
import io.github.dimazigel.yfinance.internal.assembly.build.CryptoDetailBuilder;
import io.github.dimazigel.yfinance.internal.assembly.build.EquityDetailBuilder;
import io.github.dimazigel.yfinance.internal.assembly.build.FundDetailBuilder;
import io.github.dimazigel.yfinance.internal.assembly.specs.DetailSpecs;
import io.github.dimazigel.yfinance.internal.batch.FanOut;
import io.github.dimazigel.yfinance.internal.http.RawQuoteClient;
import io.github.dimazigel.yfinance.logging.LogContext;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import tools.jackson.databind.JsonNode;

/**
 * Detail-depth instruments: for each already-classified instrument, one quoteSummary request
 * against its class's module set (see {@link DetailSpecs#modules(AssetClass)}), resolved into the
 * class's detail record. A symbol Yahoo no longer answers on quoteSummary — possible even for a
 * symbol just classified at snapshot depth, since quoteSummary and v7 are independent endpoints —
 * is {@link SkipReason#UNKNOWN_SYMBOL}; a symbol whose response is missing a field the class
 * guarantees is {@link SkipReason#MODULE_ABSENT}. Fan-out runs through {@link FanOut} (virtual
 * threads, fixed concurrency bound); results come back in input order, one per input instrument
 * including duplicates.
 */
public final class DetailService {

    private static final Logger LOG = LoggerFactory.getLogger(DetailService.class);

    private final RawQuoteClient client;
    private final Clock clock;
    private final int concurrency;

    /** {@code concurrency} bounds how many quoteSummary requests are in flight at once. */
    public DetailService(RawQuoteClient client, Clock clock, int concurrency) {
        if (concurrency < 1) {
            throw new IllegalArgumentException("concurrency must be >= 1");
        }
        this.client = client;
        this.clock = clock;
        this.concurrency = concurrency;
    }

    /** Fetches detail for a single equity; see {@link #equities(List)}. */
    public Outcome<EquityDetail> equity(Equity equity) {
        return equities(List.of(equity)).outcomes().getFirst();
    }

    /** One quoteSummary request per equity, each resolved against the equity detail module set. */
    public Batch<EquityDetail> equities(List<Equity> equities) {
        return fanOut(equities, AssetClass.EQUITY, EquityDetailBuilder::build);
    }

    /** Fetches detail for a single equity with EPS on the given basis; see {@link #equities(List, EpsMethodology)}. */
    public Outcome<EquityDetail> equity(Equity equity, EpsMethodology methodology) {
        return equities(List.of(equity), methodology).outcomes().getFirst();
    }

    /**
     * As {@link #equities(List)}, with the EPS modules swapped for their {@code methodology} variants
     * in the same one request per equity ({@link DetailSpecs#equityModules(EpsMethodology)}).
     */
    public Batch<EquityDetail> equities(List<Equity> equities, EpsMethodology methodology) {
        return fanOut(equities, AssetClass.EQUITY, DetailSpecs.equityModules(methodology),
                modules -> DetailSpecs.asDefaultEpsModules(modules, methodology),
                (r, modules, symbol, fetchedAt) -> EquityDetailBuilder.build(r, modules, symbol, fetchedAt, Optional.of(methodology)));
    }

    /** Fetches detail for a single ETF; see {@link #etfs(List)}. */
    public Outcome<EtfDetail> etf(Etf etf) {
        return etfs(List.of(etf)).outcomes().getFirst();
    }

    /** One quoteSummary request per ETF, each resolved against the fund detail module set. */
    public Batch<EtfDetail> etfs(List<Etf> etfs) {
        return fanOut(etfs, AssetClass.ETF, (r, modules, symbol, fetchedAt) -> FundDetailBuilder.etf(r, symbol, fetchedAt));
    }

    /** Fetches detail for a single mutual fund; see {@link #mutualFunds(List)}. */
    public Outcome<MutualFundDetail> mutualFund(MutualFund fund) {
        return mutualFunds(List.of(fund)).outcomes().getFirst();
    }

    /** One quoteSummary request per mutual fund, each resolved against the fund detail module set. */
    public Batch<MutualFundDetail> mutualFunds(List<MutualFund> funds) {
        return fanOut(funds, AssetClass.MUTUAL_FUND,
                (r, modules, symbol, fetchedAt) -> FundDetailBuilder.mutualFund(r, symbol, fetchedAt));
    }

    /** Fetches detail for a single cryptocurrency; see {@link #cryptos(List)}. */
    public Outcome<CryptoDetail> crypto(Crypto crypto) {
        return cryptos(List.of(crypto)).outcomes().getFirst();
    }

    /** One quoteSummary request per cryptocurrency, each resolved against the crypto detail module set. */
    public Batch<CryptoDetail> cryptos(List<Crypto> cryptos) {
        return fanOut(cryptos, AssetClass.CRYPTO, (r, modules, symbol, fetchedAt) -> CryptoDetailBuilder.build(r, symbol, fetchedAt));
    }

    private <D> Batch<D> fanOut(List<? extends Instrument> instruments, AssetClass expected, Assembler<D> assemble) {
        return fanOut(instruments, expected, DetailSpecs.modules(expected), UnaryOperator.identity(), assemble);
    }

    /**
     * {@code moduleNames} is what each request asks for; {@code normalise} maps the answered modules
     * to the names the class's specs read.
     */
    private <D> Batch<D> fanOut(List<? extends Instrument> instruments, AssetClass expected, List<String> moduleNames,
            UnaryOperator<Map<String, JsonNode>> normalise, Assembler<D> assemble) {
        if (instruments.isEmpty()) {
            return new Batch<>(List.of());
        }
        List<Symbol> symbols = instruments.stream().map(Instrument::symbol).toList();
        try (var ignored = LogContext.scope("details", symbols)) {
            Instant fetchedAt = clock.instant();
            return summarised(FanOut.run(symbols, concurrency, symbol -> one(symbol, expected, moduleNames, normalise, fetchedAt, assemble)));
        }
    }

    /**
     * Runs on the {@link FanOut} worker thread, so the per-symbol {@link LogContext} scope is
     * opened here (not just around the batch on the calling thread): MDC is thread-local, and this
     * symbol's HTTP calls and skip logging happen on this thread.
     */
    private <D> Outcome<D> one(Symbol symbol, AssetClass expected, List<String> moduleNames,
            UnaryOperator<Map<String, JsonNode>> normalise, Instant fetchedAt, Assembler<D> assemble) {
        try (var ignored = LogContext.scope("details", symbol)) {
            Optional<Map<String, JsonNode>> answered = client.modules(symbol, moduleNames);
            if (answered.isEmpty()) {   // quoteSummary's Not Found 404, or a 200 whose result is null or empty
                return Outcome.skipped(symbol, SkipReason.UNKNOWN_SYMBOL, "quoteSummary has no result");
            }
            Map<String, JsonNode> modules = normalise.apply(answered.get());
            Resolved r = Resolver.resolve(new Payload(symbol, Optional.empty(), modules), DetailSpecs.forClass(expected));
            if (!r.missingRequired().isEmpty()) {
                LOG.atDebug().addKeyValue("missing", r.missingRequired())
                        .log("{} detail skipped: missing {}", symbol, r.missingRequired());
                return Outcome.skipped(symbol, SkipReason.MODULE_ABSENT, String.join(",", r.missingRequired()));
            }
            return Outcome.ok(symbol, assemble.build(r, modules, symbol, fetchedAt));
        } catch (YFinanceException e) {
            return Outcome.failed(symbol, e);
        } catch (RuntimeException e) {
            return Outcome.failed(symbol, new YFDataException("Failed to assemble " + symbol, e));
        }
    }

    /** INFO once per batch; a single-instrument lookup ({@code Ticker.detail(...)}) is per-symbol detail, so DEBUG. */
    private static <D> Batch<D> summarised(Batch<D> batch) {
        LOG.atLevel(batch.size() > 1 ? Level.INFO : Level.DEBUG).log("details: {}", batch.summary());
        return batch;
    }

    /** Builds the detail record for one instrument from its resolved fields and raw modules. */
    @FunctionalInterface
    private interface Assembler<D> {
        D build(Resolved resolved, Map<String, JsonNode> modules, Symbol symbol, Instant fetchedAt);
    }
}
