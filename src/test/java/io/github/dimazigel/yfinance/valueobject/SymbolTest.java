package io.github.dimazigel.yfinance.valueobject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimazigel.yfinance.testsupport.JsonMappers;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JacksonException;

class SymbolTest {

    @Test
    void upperCasesAndTrims() {
        assertThat(Symbol.of("  aapl ").value()).isEqualTo("AAPL");
    }

    @Test
    void preservesYahooSpecialCharacters() {
        assertThat(Symbol.of("^gspc").value()).isEqualTo("^GSPC");
        assertThat(Symbol.of("brk-b").value()).isEqualTo("BRK-B");
        assertThat(Symbol.of("es=f").value()).isEqualTo("ES=F");
        assertThat(Symbol.of("bmw.de").value()).isEqualTo("BMW.DE");
    }

    @Test
    void toStringReturnsRawValue() {
        assertThat(Symbol.of("msft")).hasToString("MSFT");
    }

    @Test
    void rejectsBlank() {
        assertThatThrownBy(() -> Symbol.of("  ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Symbol.of(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void jsonReadRevalidates() {   // Review Focus 4: a plain string, read back through Symbol.of
        assertThat(JsonMappers.DEFAULT.writeValueAsString(Symbol.of("brk-b"))).isEqualTo("\"BRK-B\"");
        assertThat(JsonMappers.STRICT.readValue("\" aapl \"", Symbol.class)).isEqualTo(Symbol.of("AAPL"));
        assertThatThrownBy(() -> JsonMappers.STRICT.readValue("\"  \"", Symbol.class)).isInstanceOf(JacksonException.class);
    }
}
