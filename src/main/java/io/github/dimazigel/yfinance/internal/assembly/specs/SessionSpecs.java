package io.github.dimazigel.yfinance.internal.assembly.specs;

import static io.github.dimazigel.yfinance.internal.assembly.FieldSpec.optional;
import static io.github.dimazigel.yfinance.internal.assembly.FieldSpec.required;
import static io.github.dimazigel.yfinance.internal.assembly.Unit.RAW;

import io.github.dimazigel.yfinance.internal.assembly.FieldSpec;
import java.util.List;

/** Regular intraday session: open, dayLow, dayHigh, and the optional volume. */
public final class SessionSpecs {

    private SessionSpecs() {}

    public static final List<FieldSpec> SESSION = List.of(
            required("open", RAW, "v7:regularMarketOpen", "qs:price.regularMarketOpen", "qs:summaryDetail.open"),
            required("dayLow", RAW, "v7:regularMarketDayLow", "qs:price.regularMarketDayLow", "qs:summaryDetail.dayLow"),
            required("dayHigh", RAW, "v7:regularMarketDayHigh", "qs:price.regularMarketDayHigh", "qs:summaryDetail.dayHigh"),
            optional("volume", RAW, "v7:regularMarketVolume", "qs:price.regularMarketVolume", "qs:summaryDetail.volume"));
}
