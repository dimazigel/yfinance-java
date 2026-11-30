/** A consumer of the library on the module path; see {@code ModulePathSmoke}. */
module io.github.dimazigel.yfinance.moduletest {
    requires io.github.dimazigel.yfinance;
    requires jdk.httpserver;
    requires tools.jackson.databind;
}
