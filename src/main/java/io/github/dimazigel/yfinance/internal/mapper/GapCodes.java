package io.github.dimazigel.yfinance.internal.mapper;

import static java.util.Map.entry;

import io.github.dimazigel.yfinance.enums.Frequency;
import io.github.dimazigel.yfinance.enums.LineItem;
import io.github.dimazigel.yfinance.enums.StatementType;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The coded series requested beside a named line item to fill the periods Yahoo leaves out of the named
 * one (yfinance#3147). Since December 2026 the named series of a company that has just reported stop a
 * period early (MU, ORCL, COST, AVGO, NVDA and WMT on 2026-12-31) and some miss a quarter in the middle
 * (BAC, DUK, GS and BA lacked 2026-06-30), while the codes finance.yahoo.com's statement pages read have
 * them. Unlike {@link CodedSeries}, whose six named keys answer nothing and are replaced, here the named
 * value always wins.
 *
 * <p>The codes carry no name, so each was matched to its line item by value: every code of five
 * companies' statement pages against every named key, at every frequency, for 32 companies of all sectors
 * and ten exchanges, then checked on 24 others (2027-01-01). Left out are the line items whose best code
 * is something else for some companies ({@code RepurchaseOfCapitalStock}, {@code SpecialIncomeCharges}, …) and
 * those with no code found ({@code EBIT}, {@code NormalizedIncome}, …). A named expense is positive and its
 * code negative, and a few items are the sum of several codes: those are {@link #FORMULAS}, checked on the same
 * 56 companies.
 *
 * <p>A code can still differ from the named item for one company (BAC's {@code EQWXW} is some 3 % below
 * its {@code CashAndCashEquivalents} at every date), so a series fills only where it {@linkplain #trusted agrees}
 * with the company's own named values. Hiding each known value in turn and filling it that way gave another
 * figure for 0.2 % of some 40,000 values, against 0.9 % without the check; most of those are restatements.
 */
public final class GapCodes {

    /** Line item → the {@code dataIdV2} of its coded series; several items can share one. */
    private static final Map<LineItem, String> DATA_IDS = Map.ofEntries(
            entry(LineItem.GROSS_PROFIT, "EQ46Q"),
            entry(LineItem.OPERATING_INCOME, "EQIEA"),
            entry(LineItem.NET_NON_OPERATING_INTEREST, "EQLTG"),
            entry(LineItem.PRETAX_INCOME, "EQHE5"),
            entry(LineItem.NET_INCOME, "EQ7WE"),
            entry(LineItem.NET_INCOME_COMMON_STOCKHOLDERS, "EQUVT"),
            entry(LineItem.DILUTED_NI_AVAIL_TO_COM_STOCKHOLDERS, "EQEO0"),
            entry(LineItem.RECONCILED_DEPRECIATION, "EQV3R"),
            entry(LineItem.NET_INTEREST_INCOME, "EQLTG"),
            entry(LineItem.INTEREST_INCOME, "EQTCY"),
            entry(LineItem.NET_INCOME_FROM_CONTINUING_AND_DISCONTINUED_OPERATION, "EQ7WE"),
            entry(LineItem.TOTAL_OPERATING_INCOME_AS_REPORTED, "EQ9HN"),
            entry(LineItem.AVERAGE_DILUTION_EARNINGS, "EQVF1"),
            entry(LineItem.MINORITY_INTERESTS, "EQL8B"),
            entry(LineItem.NET_INCOME_INCLUDING_NONCONTROLLING_INTERESTS, "EQGH5"),
            entry(LineItem.NET_INCOME_DISCONTINUOUS_OPERATIONS, "EQCB1"),
            entry(LineItem.NET_INCOME_CONTINUOUS_OPERATIONS, "EQVHZ"),
            entry(LineItem.GAIN_ON_SALE_OF_PPE, "EQXJD"),
            entry(LineItem.EARNINGS_FROM_EQUITY_INTEREST, "EQZU4"),
            entry(LineItem.INTEREST_INCOME_NON_OPERATING, "EQTCY"),
            entry(LineItem.TOTAL_ASSETS, "EQYZU"),
            entry(LineItem.CURRENT_ASSETS, "EQGNO"),
            entry(LineItem.CASH_AND_CASH_EQUIVALENTS, "EQWXW"),
            entry(LineItem.CASH_CASH_EQUIVALENTS_AND_SHORT_TERM_INVESTMENTS, "EQCAM"),
            entry(LineItem.RECEIVABLES, "EQM4V"),
            entry(LineItem.INVENTORY, "EQF4K"),
            entry(LineItem.TOTAL_LIABILITIES_NET_MINORITY_INTEREST, "EQRG7"),
            entry(LineItem.CURRENT_LIABILITIES, "EQVQ9"),
            entry(LineItem.ACCOUNTS_PAYABLE, "EQNFD"),
            entry(LineItem.LONG_TERM_DEBT, "EQW4W"),
            entry(LineItem.STOCKHOLDERS_EQUITY, "EQTCA"),
            entry(LineItem.RETAINED_EARNINGS, "EQ20R"),
            entry(LineItem.COMMON_STOCK, "EQT8F"),
            entry(LineItem.TREASURY_SHARES_NUMBER, "EQYA3"),
            entry(LineItem.WORKING_CAPITAL, "EQZSD"),
            entry(LineItem.PREFERRED_SHARES_NUMBER, "EQYZ2"),
            entry(LineItem.ORDINARY_SHARES_NUMBER, "EQIZJ"),
            entry(LineItem.PREFERRED_STOCK_EQUITY, "EQ5U6"),
            entry(LineItem.TOTAL_EQUITY_GROSS_MINORITY_INTEREST, "EQE13"),
            entry(LineItem.MINORITY_INTEREST, "EQVX1"),
            entry(LineItem.OTHER_EQUITY_INTEREST, "EQX8Q"),
            entry(LineItem.GAINS_LOSSES_NOT_AFFECTING_RETAINED_EARNINGS, "EQJAT"),
            entry(LineItem.OTHER_EQUITY_ADJUSTMENTS, "EQ85K"),
            entry(LineItem.FOREIGN_CURRENCY_TRANSLATION_ADJUSTMENTS, "EQWJ6"),
            entry(LineItem.UNREALIZED_GAIN_LOSS, "EQLUX"),
            entry(LineItem.ADDITIONAL_PAID_IN_CAPITAL, "EQMRM"),
            entry(LineItem.PREFERRED_STOCK, "EQ5U6"),
            entry(LineItem.TOTAL_NON_CURRENT_LIABILITIES_NET_MINORITY_INTEREST, "EQ7SO"),
            entry(LineItem.DERIVATIVE_PRODUCT_LIABILITIES, "EQZ8V"),
            entry(LineItem.EMPLOYEE_BENEFITS, "EQBPW"),
            entry(LineItem.NON_CURRENT_PENSION_AND_OTHER_POSTRETIREMENT_BENEFIT_PLANS, "EQWLA"),
            entry(LineItem.TRADE_AND_OTHER_PAYABLES_NON_CURRENT, "EQINB"),
            entry(LineItem.NON_CURRENT_DEFERRED_REVENUE, "EQZQ6"),
            entry(LineItem.NON_CURRENT_DEFERRED_TAXES_LIABILITIES, "EQJVS"),
            entry(LineItem.LONG_TERM_DEBT_AND_CAPITAL_LEASE_OBLIGATION, "EQJFA"),
            entry(LineItem.LONG_TERM_CAPITAL_LEASE_OBLIGATION, "EQJFL"),
            entry(LineItem.CURRENT_DEFERRED_LIABILITIES, "EQL3T"),
            entry(LineItem.CURRENT_DEFERRED_REVENUE, "EQY7Q"),
            entry(LineItem.CURRENT_DEBT_AND_CAPITAL_LEASE_OBLIGATION, "EQKHU"),
            entry(LineItem.CURRENT_CAPITAL_LEASE_OBLIGATION, "EQWRT"),
            entry(LineItem.COMMERCIAL_PAPER, "EQ4UT"),
            entry(LineItem.PENSION_AND_OTHER_POST_RETIREMENT_BENEFIT_PLANS_CURRENT, "EQIQX"),
            entry(LineItem.CURRENT_PROVISIONS, "EQHEG"),
            entry(LineItem.PAYABLES_AND_ACCRUED_EXPENSES, "EQD9A"),
            entry(LineItem.INTEREST_PAYABLE, "EQWWY"),
            entry(LineItem.PAYABLES, "EQW53"),
            entry(LineItem.OTHER_PAYABLE, "EQOME"),
            entry(LineItem.TOTAL_TAX_PAYABLE, "EQID1"),
            entry(LineItem.INCOME_TAX_PAYABLE, "EQZA8"),
            entry(LineItem.TOTAL_NON_CURRENT_ASSETS, "EQLPU"),
            entry(LineItem.OTHER_NON_CURRENT_ASSETS, "EQULO"),
            entry(LineItem.NON_CURRENT_PREPAID_ASSETS, "EQVSY"),
            entry(LineItem.NON_CURRENT_DEFERRED_TAXES_ASSETS, "EQ32V"),
            entry(LineItem.FINANCIAL_ASSETS, "EQN21"),
            entry(LineItem.INVESTMENTS_AND_ADVANCES, "EQB10"),
            entry(LineItem.OTHER_INVESTMENTS, "EQ4BA"),
            entry(LineItem.INVESTMENT_IN_FINANCIAL_ASSETS, "EQH7T"),
            entry(LineItem.LONG_TERM_EQUITY_INVESTMENT, "EQXEK"),
            entry(LineItem.INVESTMENTS_IN_ASSOCIATES_AT_COST, "EQ01U"),
            entry(LineItem.GOODWILL_AND_OTHER_INTANGIBLE_ASSETS, "EQMUN"),
            entry(LineItem.ACCUMULATED_DEPRECIATION, "EQUGP"),
            entry(LineItem.GROSS_PPE, "EQEJG"),
            entry(LineItem.LEASES, "EQS7U"),
            entry(LineItem.CONSTRUCTION_IN_PROGRESS, "EQ5CM"),
            entry(LineItem.MACHINERY_FURNITURE_EQUIPMENT, "EQVEI"),
            entry(LineItem.BUILDINGS_AND_IMPROVEMENTS, "EQHJS"),
            entry(LineItem.LAND_AND_IMPROVEMENTS, "EQ10M"),
            entry(LineItem.ASSETS_HELD_FOR_SALE_CURRENT, "EQ9Y5"),
            entry(LineItem.RESTRICTED_CASH, "EQCLG"),
            entry(LineItem.PREPAID_ASSETS, "EQK1H"),
            entry(LineItem.FINISHED_GOODS, "EQS5O"),
            entry(LineItem.WORK_IN_PROCESS, "EQJ6F"),
            entry(LineItem.RAW_MATERIALS, "EQOYZ"),
            entry(LineItem.TAXES_RECEIVABLE, "EQK2X"),
            entry(LineItem.ACCOUNTS_RECEIVABLE, "EQHUP"),
            entry(LineItem.ALLOWANCE_FOR_DOUBTFUL_ACCOUNTS_RECEIVABLE, "EQ6PE"),
            entry(LineItem.GROSS_ACCOUNTS_RECEIVABLE, "EQ1TK"),
            entry(LineItem.OTHER_SHORT_TERM_INVESTMENTS, "EQ568"),
            entry(LineItem.CASH_EQUIVALENTS, "EQDXT"),
            entry(LineItem.CASH_FINANCIAL, "EQ4S1"),
            entry(LineItem.OPERATING_CASH_FLOW, "EQ9RO"),
            entry(LineItem.INVESTING_CASH_FLOW, "EQ1HW"),
            entry(LineItem.FINANCING_CASH_FLOW, "EQZNP"),
            entry(LineItem.BEGINNING_CASH_POSITION, "EQECK"),
            entry(LineItem.CHANGES_IN_CASH, "EQHH0"),
            entry(LineItem.DEPRECIATION_AND_AMORTIZATION, "EQV3R"),
            entry(LineItem.STOCK_BASED_COMPENSATION, "EQ2LG"),
            entry(LineItem.NET_INCOME_FROM_CONTINUING_OPERATIONS, "EQ42O"),
            entry(LineItem.CASH_DIVIDENDS_PAID, "EQQUA"),
            entry(LineItem.CHANGE_IN_WORKING_CAPITAL, "EQXNQ"),
            entry(LineItem.EFFECT_OF_EXCHANGE_RATE_CHANGES, "EQ3UP"),
            entry(LineItem.OTHER_CASH_ADJUSTMENT_OUTSIDE_CHANGE_IN_CASH, "EQREN"),
            entry(LineItem.CASH_FLOW_FROM_CONTINUING_FINANCING_ACTIVITIES, "EQPNK"),
            entry(LineItem.PROCEEDS_FROM_STOCK_OPTION_EXERCISED, "EQXD6"),
            entry(LineItem.PREFERRED_STOCK_DIVIDEND_PAID, "EQTGZ"),
            entry(LineItem.COMMON_STOCK_DIVIDEND_PAID, "EQ3FF"),
            entry(LineItem.NET_PREFERRED_STOCK_ISSUANCE, "EQGBN"),
            entry(LineItem.PREFERRED_STOCK_PAYMENTS, "EQ7F8"),
            entry(LineItem.PREFERRED_STOCK_ISSUANCE, "EQ7MZ"),
            entry(LineItem.NET_COMMON_STOCK_ISSUANCE, "EQYUI"),
            entry(LineItem.COMMON_STOCK_PAYMENTS, "EQ8PF"),
            entry(LineItem.COMMON_STOCK_ISSUANCE, "EQQC8"),
            entry(LineItem.SHORT_TERM_DEBT_PAYMENTS, "EQDKW"),
            entry(LineItem.SHORT_TERM_DEBT_ISSUANCE, "EQ40D"),
            entry(LineItem.LONG_TERM_DEBT_ISSUANCE, "EQ5E9"),
            entry(LineItem.CASH_FLOW_FROM_CONTINUING_INVESTING_ACTIVITIES, "EQBDY"),
            entry(LineItem.NET_INVESTMENT_PURCHASE_AND_SALE, "EQ8SR"),
            entry(LineItem.SALE_OF_INVESTMENT, "EQKDV"),
            entry(LineItem.PURCHASE_OF_INVESTMENT, "EQEFP"),
            entry(LineItem.NET_INTANGIBLES_PURCHASE_AND_SALE, "EQMQF"),
            entry(LineItem.PURCHASE_OF_INTANGIBLES, "EQF89"),
            entry(LineItem.SALE_OF_PPE, "EQS42"),
            entry(LineItem.PURCHASE_OF_PPE, "EQW10"),
            entry(LineItem.CAPITAL_EXPENDITURE_REPORTED, "EQ77V"),
            entry(LineItem.CASH_FLOW_FROM_CONTINUING_OPERATING_ACTIVITIES, "EQ7Q1"),
            entry(LineItem.TAXES_REFUND_PAID, "EQJVQ"),
            entry(LineItem.INTEREST_PAID_CFO, "EQVGT"),
            entry(LineItem.DIVIDEND_RECEIVED_CFO, "EQI1Q"),
            entry(LineItem.CHANGE_IN_OTHER_CURRENT_LIABILITIES, "EQQTU"),
            entry(LineItem.CHANGE_IN_PAYABLES_AND_ACCRUED_EXPENSE, "EQQKI"),
            entry(LineItem.CHANGE_IN_PAYABLE, "EQ0EO"),
            entry(LineItem.CHANGE_IN_ACCOUNT_PAYABLE, "EQX5S"),
            entry(LineItem.CHANGE_IN_TAX_PAYABLE, "EQP8J"),
            entry(LineItem.CHANGE_IN_INCOME_TAX_PAYABLE, "EQP8J"),
            entry(LineItem.CHANGE_IN_PREPAID_ASSETS, "EQIG8"),
            entry(LineItem.CHANGE_IN_INVENTORY, "EQTEL"),
            entry(LineItem.CHANGE_IN_RECEIVABLES, "EQP24"),
            entry(LineItem.CHANGES_IN_ACCOUNT_RECEIVABLES, "EQ4KP"),
            entry(LineItem.PROVISION_AND_WRITE_OFF_OF_ASSETS, "EQJ65"),
            entry(LineItem.DEFERRED_TAX, "EQL53"),
            entry(LineItem.DEFERRED_INCOME_TAX, "EQL53"),
            entry(LineItem.DEPRECIATION_AMORTIZATION_DEPLETION, "EQV3R"),
            entry(LineItem.AMORTIZATION_CASH_FLOW, "EQWSZ"),
            entry(LineItem.AMORTIZATION_OF_INTANGIBLES, "EQWSZ"),
            entry(LineItem.DEPRECIATION, "EQFIR"),
            entry(LineItem.EARNINGS_LOSSES_FROM_EQUITY_INVESTMENTS, "EQNTP"),
            entry(LineItem.NET_FOREIGN_CURRENCY_EXCHANGE_GAIN_LOSS, "EQ7WB"));

    /**
     * The line items that are not one code as it stands: a code with the sign turned, a sum of codes, or several
     * of these in the order they are tried, where the first has the exact figure but few companies, or few dates.
     */
    private static final Map<LineItem, List<Formula>> FORMULAS = Map.ofEntries(
            entry(LineItem.COST_OF_REVENUE, Formula.of("-EQ8Y4")),
            entry(LineItem.OPERATING_EXPENSE, Formula.of("-EQNIG")),
            entry(LineItem.TOTAL_EXPENSES, Formula.of("-EQ8Y4-EQNIG-EQWMI")),
            entry(LineItem.TAX_PROVISION, Formula.of("-EQYDI")),
            entry(LineItem.RESEARCH_AND_DEVELOPMENT, Formula.of("-EQWH1")),
            entry(LineItem.SELLING_GENERAL_AND_ADMINISTRATION, Formula.of("-EQYWG")),
            entry(LineItem.INTEREST_EXPENSE, Formula.of("-EQC28")),
            entry(LineItem.OPERATING_REVENUE, Formula.of("EQX1P", "EQT07")),
            entry(LineItem.NET_PPE, Formula.of("EQ4VM+EQPE4")),
            entry(LineItem.GOODWILL, Formula.of("EQCVA+EQK7E+EQBSX")),
            entry(LineItem.COMMON_STOCK_EQUITY, Formula.of("EQE13-EQVX1-EQ5U6")),
            entry(LineItem.TOTAL_DEBT, Formula.of("EQIPG", "EQRIO")),
            entry(LineItem.FREE_CASH_FLOW, Formula.of("EQ9RO-EQUZ0")),
            entry(LineItem.CAPITAL_EXPENDITURE, Formula.of("EQ77V", "-EQUZ0")),
            entry(LineItem.END_CASH_POSITION, Formula.of("EQU9Z")));

    /** How far apart two values may be and still be one figure: the named series are sometimes rounded. */
    private static final BigDecimal TOLERANCE = new BigDecimal("0.001");

    /** From one quarter end to the third after it, in days: nine months, and some for a 52-week fiscal year. */
    private static final int FOUR_QUARTERS = 300;

    private GapCodes() {}

    /** A line item as a signed sum of codes, such as {@code EQ9RO-EQUZ0}. */
    private record Formula(List<Term> terms) {

        private static final Pattern TERM = Pattern.compile("([+-]?)([A-Z][A-Z0-9]{4})");

        private record Term(String code, boolean negative) {}

        static List<Formula> of(String... formulas) {
            return Stream.of(formulas)
                    .map(formula -> new Formula(TERM.matcher(formula).results()
                            .map(term -> new Term(term.group(2), term.group(1).equals("-"))).toList()))
                    .toList();
        }

        Stream<String> wireKeys(Frequency frequency) {
            return terms.stream().map(term -> wireKey(term.code(), frequency));
        }

        /**
         * The sum at each date that has every term the company reports. A term without any value is one it does
         * not have (most companies have no preferred stock) and counts as 0; one that only lacks this date is
         * unknown, and so is the sum.
         */
        Map<LocalDate, BigDecimal> values(Frequency frequency, Map<String, Map<LocalDate, BigDecimal>> series) {
            var sums = new TreeMap<LocalDate, BigDecimal>();
            boolean first = true;
            for (Term term : terms) {
                Map<LocalDate, BigDecimal> values = series.getOrDefault(wireKey(term.code(), frequency), Map.of());
                if (values.isEmpty()) {
                    continue;
                }
                if (first) {
                    values.keySet().forEach(date -> sums.put(date, BigDecimal.ZERO));
                    first = false;
                }
                sums.keySet().retainAll(values.keySet());
                sums.replaceAll((date, sum) -> term.negative()
                        ? sum.subtract(values.get(date)) : sum.add(values.get(date)));
            }
            return sums;
        }
    }

    /**
     * The wire keys to request beside the named ones of {@code type} at {@code frequency}, each once: the
     * codes, and for trailing figures, of which Yahoo sends one date per series, the quarters that vouch
     * for them, named and coded.
     */
    public static List<String> wireKeys(StatementType type, Frequency frequency) {
        List<LineItem> items = items(type);
        Stream<String> keys = codes(items, frequency);
        if (frequency == Frequency.TRAILING) {
            keys = Stream.of(keys,
                            items.stream().map(item -> Frequency.QUARTERLY.wireValue() + item.key()),
                            codes(items, Frequency.QUARTERLY))
                    .flatMap(Function.identity());
        }
        return keys.distinct().toList();
    }

    private static Stream<String> codes(List<LineItem> items, Frequency frequency) {
        return items.stream().flatMap(item -> formulas(item).stream()).flatMap(formula -> formula.wireKeys(frequency));
    }

    private static List<Formula> formulas(LineItem item) {
        List<Formula> formulas = FORMULAS.get(item);
        return formulas != null ? formulas : Formula.of(Objects.requireNonNull(DATA_IDS.get(item)));
    }

    /** The line items of {@code type} that have a code. */
    static List<LineItem> items(StatementType type) {
        return LineItem.forStatement(type).stream().filter(item -> DATA_IDS.containsKey(item) || FORMULAS.containsKey(item)).toList();
    }

    /**
     * What the coded series of {@code item} can add to its named one at {@code frequency}, from
     * {@code series}, the values of every wire key answered: all its values when the two agree, and for
     * trailing figures those that are the sum of the four quarters they cover, when the quarterly series
     * agree. Empty when nothing vouches for the code. Of several formulas each is judged for itself, and the
     * value of the one that differs at the fewest dates counts, or of the first where they are equal: Shell's
     * {@code EQX1P} is its operating revenue in every quarter but the fourth, its {@code EQT07} in all.
     */
    static Map<LocalDate, BigDecimal> trusted(
            LineItem item, Frequency frequency, Map<String, Map<LocalDate, BigDecimal>> series) {
        var trusted = new TreeMap<LocalDate, BigDecimal>();
        formulas(item).stream()
                .sorted(Comparator.comparingLong(formula -> differences(item, formula, frequency, series)))
                .forEach(formula -> trusted(item, formula, frequency, series).forEach(trusted::putIfAbsent));
        return Collections.unmodifiableMap(trusted);
    }

    /** At how many dates {@code formula} is another figure than the named series that vouches for it. */
    private static long differences(
            LineItem item, Formula formula, Frequency frequency, Map<String, Map<LocalDate, BigDecimal>> series) {
        Frequency proof = frequency == Frequency.TRAILING ? Frequency.QUARTERLY : frequency;
        Map<LocalDate, BigDecimal> beside = formula.values(proof, series);
        return series.getOrDefault(proof.wireValue() + item.key(), Map.of()).entrySet().stream()
                .filter(named -> beside.containsKey(named.getKey()) && !isSame(named.getValue(), beside.get(named.getKey())))
                .count();
    }

    private static Map<LocalDate, BigDecimal> trusted(
            LineItem item, Formula formula, Frequency frequency, Map<String, Map<LocalDate, BigDecimal>> series) {
        Map<LocalDate, BigDecimal> coded = formula.values(frequency, series);
        Frequency proof = frequency == Frequency.TRAILING ? Frequency.QUARTERLY : frequency;
        Map<LocalDate, BigDecimal> named = series.getOrDefault(proof.wireValue() + item.key(), Map.of());
        Map<LocalDate, BigDecimal> beside = formula.values(proof, series);
        if (coded.isEmpty() || !agrees(named, beside)) {
            return Map.of();
        }
        if (frequency != Frequency.TRAILING) {
            return Collections.unmodifiableMap(coded);
        }
        // A restated quarter differs between the two, and a coded year is the sum of the coded quarters;
        // the named ones stand in for quarters the code lacks.
        var codedQuarters = new TreeMap<>(beside);
        var quarters = new TreeMap<>(beside);
        quarters.putAll(named);
        var sums = new TreeMap<>(coded);
        sums.entrySet().removeIf(point -> !isYear(codedQuarters, point.getKey(), point.getValue())
                && !isYear(quarters, point.getKey(), point.getValue()));
        return Collections.unmodifiableMap(sums);
    }

    /**
     * Whether {@code coded} is the same figure as {@code named} for this company: equal at the newest date
     * both have, and at more than half of the dates both have. Without a common date nothing vouches for
     * the code, and the answer is no.
     */
    static boolean agrees(Map<LocalDate, BigDecimal> named, Map<LocalDate, BigDecimal> coded) {
        NavigableMap<LocalDate, Boolean> same = new TreeMap<>();
        named.forEach((date, value) -> {
            BigDecimal other = coded.get(date);
            if (other != null) {
                same.put(date, isSame(value, other));
            }
        });
        long equal = same.values().stream().filter(Boolean::booleanValue).count();
        return !same.isEmpty() && same.lastEntry().getValue() && equal * 2 > same.size();
    }

    /** Whether {@code value} is the sum of the four consecutive {@code quarters} that end at {@code end}. */
    private static boolean isYear(NavigableMap<LocalDate, BigDecimal> quarters, LocalDate end, BigDecimal value) {
        var year = quarters.subMap(end.minusDays(FOUR_QUARTERS), true, end, true);
        return year.containsKey(end) && year.size() == 4
                && isSame(year.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add), value);
    }

    private static String wireKey(String code, Frequency frequency) {
        return code + "_" + CodedSeries.suffix(frequency);
    }

    private static boolean isSame(BigDecimal a, BigDecimal b) {
        return a.subtract(b).abs().compareTo(a.abs().max(b.abs()).multiply(TOLERANCE)) <= 0;
    }
}
