package io.github.dimazigel.yfinance.apiconsumer;

import com.fasterxml.jackson.annotation.JsonTypeInfo;
import io.github.dimazigel.yfinance.batch.Outcome;
import io.github.dimazigel.yfinance.instrument.Instrument;
import io.github.dimazigel.yfinance.valueobject.Symbol;

/**
 * Compiled, never run: the consumer-side proof of D12 (the Jackson annotations are a public
 * dependency). The module requires only the library and compiles against the library jar plus its
 * {@code api} dependencies, which is what the POM gives a consumer at compile scope (no databind, no
 * Feign), with {@code -Xlint:all -Werror}.
 *
 * <ul>
 *   <li>{@link #declaresTypeInfo} names a Jackson annotation type. It compiles only while
 *       {@code module-info.java} declares {@code requires transitive com.fasterxml.jackson.annotation}
 *       (otherwise the package is not visible) and the jar is an {@code api} dependency (otherwise the
 *       package does not exist).
 *   <li>The other methods use annotated public model types. Should the annotations jar ever be missing
 *       from a consumer's compile path, javac warns "Cannot find annotation method" for each annotation
 *       on them, and {@code -Werror} turns that into a failure.
 * </ul>
 */
final class ApiConsumer {

    private ApiConsumer() {}

    static boolean declaresTypeInfo(Class<?> type) {
        return type.isAnnotationPresent(JsonTypeInfo.class);
    }

    static String assetClass(Instrument instrument) {
        return instrument.assetClass().name();
    }

    static String symbol(Outcome<Instrument> outcome) {
        Symbol symbol = outcome.symbol();
        return symbol.value();
    }
}
