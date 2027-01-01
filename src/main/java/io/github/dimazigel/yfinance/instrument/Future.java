package io.github.dimazigel.yfinance.instrument;

import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;

/**
 * A futures contract (Yahoo {@code quoteType} FUTURE), with its contract details.
 *
 * <p>Since 2026-12-31 Yahoo quotes the contracts of CME Group's exchanges ({@code ES=F}, {@code GC=F},
 * {@code CL=F}) with the last price only: {@code session}, {@code book} and the open interest are empty for them,
 * and present for others ({@code KC=F}). A future is therefore not {@link IntradayTraded}, whose session is
 * guaranteed.
 */
public record Future(
        Core core,
        Optional<Session> session,
        Optional<TopOfBook> book,
        Contract contract,
        Instant fetchedAt) implements Instrument, Quoted {

    @Override
    public AssetClass assetClass() {
        return AssetClass.FUTURE;
    }

    /** Contract details for a futures instrument. {@code underlyingSymbol} is the front-month contract (e.g. {@code ESZ26.CME}); {@code headSymbol} is the continuous root (e.g. {@code ES=F}). */
    public record Contract(
            boolean isSpecificContract,
            LocalDate expireDate,
            Optional<Long> openInterest,
            Symbol underlyingSymbol,
            String underlyingExchangeSymbol,
            Symbol headSymbol) {}
}
