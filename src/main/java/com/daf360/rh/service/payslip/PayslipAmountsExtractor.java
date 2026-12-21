package com.daf360.rh.service.payslip;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the three headline amounts of ONE payslip page — gross salary, total contributions,
 * net to pay — off the page's position-sorted text (same input as
 * {@link PayslipMatriculeExtractor}).
 *
 * <p>Display only: the amounts are shown in the batch report, nothing is computed or paid from
 * them. Same rule as the matricule all the same: never guess. An amount whose label is not on
 * the page, or whose value can't be tied to the label, comes back null — the report then shows
 * « — » instead of a wrong figure.
 *
 * <p>Two layouts are handled:
 * <ul>
 *   <li><b>Value on the label's line</b> — « Total Brut 1751,474 », « Total Cotisations 354,272 »,
 *       « NET A PAYER ...... 2 512,400 TND » — the first number AFTER the label is taken.</li>
 *   <li><b>Recap table</b> — a line of column headings (« Salaire Brut  Ret. CNSS  Salaire
 *       Imposable  I.R.P.P  NET A PAYER ») with the values on the line(s) below. Gross is the
 *       first column, net the last: the first number of the first value line for gross, the
 *       last number of the last consecutive value line for net (the net is often printed bold,
 *       a little lower, and can land on a line of its own).</li>
 * </ul>
 *
 * <p>Note on the Tunisian ARX slip: « SALAIRE IMPOSABLE » is printed in the Retenue column
 * but is not a deduction, and brut − cotisations ≠ net (restaurant tickets, rounding). That is
 * why each amount is read from its own total line rather than recomputed.
 */
public final class PayslipAmountsExtractor {

    private PayslipAmountsExtractor() {}

    /** The three amounts of one page; any of them may be null (not found). */
    public record Amounts(BigDecimal grossSalary, BigDecimal totalContributions, BigDecimal netPay) {
        public static final Amounts NONE = new Amounts(null, null, null);

        public boolean isEmpty() {
            return grossSalary == null && totalContributions == null && netPay == null;
        }

        /** Each amount from this page when found, else from {@code other}. */
        public Amounts orElse(Amounts other) {
            return new Amounts(
                    grossSalary != null ? grossSalary : other.grossSalary,
                    totalContributions != null ? totalContributions : other.totalContributions,
                    netPay != null ? netPay : other.netPay);
        }
    }

    /** Where a recap-table value sits under its heading. */
    private enum Column { FIRST, LAST, ONLY }

    /** Labels are matched on an upper-cased, accent-free copy of each line. Most specific first:
     *  « TOTAL BRUT » (the total line) wins over « SALAIRE BRUT » (the recap heading). */
    private static final List<Pattern> GROSS = labels(
            "TOTAL\\s+BRUT", "SALAIRE\\s+BRUT", "TOTAL\\s+INCOMES?", "TOTAL\\s+EARNINGS",
            "GROSS\\s+SALARY", "GROSS\\s+PAY", "TOTAL\\s+GROSS");
    private static final List<Pattern> CONTRIBUTIONS = labels(
            "TOTAL\\s+COTISATIONS?", "TOTAL\\s+RETENUES?", "TOTAL\\s+DEDUCTIONS?");
    private static final List<Pattern> NET = labels(
            "NET\\s+A\\s+PAYER", "NET\\s+SALARY", "NET\\s+PAY(?:ABLE)?", "NET\\s+TO\\s+PAY");

    /**
     * One amount token. Separators are told apart at parse time ({@link #parse}), not here.
     * <ol>
     *   <li>Space as thousands separator, only when decimals follow — « 3 280,000 », « 2 512,400 ».
     *       Requiring the decimals keeps two neighbouring columns (« 1,000 236,719 ») apart.</li>
     *   <li>Everything else — « 1751,474 », « 10,500.00 », « 1.234,567 », « 0,798 ».</li>
     * </ol>
     * Never starts in the middle of a number, never stops before its last digit.
     */
    private static final Pattern NUMBER = Pattern.compile(
            "(?<![\\d.,])-?\\s?(?:\\d{1,3}(?:[ \\u00A0\\u202F]\\d{3})+[.,]\\d{1,3}|\\d+(?:[.,]\\d+)*)(?![\\d])");

    /** A line made of amounts only (recap values), currency codes tolerated. */
    private static final Pattern NON_AMOUNT_WORD = Pattern.compile("[A-Z]{2,}");
    private static final Pattern CURRENCY = Pattern.compile("\\b(?:TND|DT|EGP|LE|EUR|USD|SAR|AED|MAD)\\b");

    public static Amounts extract(String sortedPageText) {
        if (sortedPageText == null || sortedPageText.isBlank()) return Amounts.NONE;
        String[] lines = sortedPageText.split("\\r?\\n");
        String[] norm = new String[lines.length];
        for (int i = 0; i < lines.length; i++) norm[i] = normalize(lines[i]);

        return new Amounts(
                find(norm, GROSS, Column.FIRST),
                find(norm, CONTRIBUTIONS, Column.ONLY),
                find(norm, NET, Column.LAST));
    }

    private static BigDecimal find(String[] lines, List<Pattern> labels, Column column) {
        for (Pattern label : labels) {
            for (int i = 0; i < lines.length; i++) {
                Matcher m = label.matcher(lines[i]);
                if (!m.find()) continue;

                // 1) A number after the label, on the same line.
                List<String> after = numbers(lines[i].substring(m.end()));
                if (!after.isEmpty()) {
                    BigDecimal v = parse(after.get(0));
                    if (v != null) return v;
                }

                // 2) Recap table: the value line(s) right below the heading line.
                BigDecimal below = below(lines, i, column);
                if (below != null) return below;
            }
        }
        return null;
    }

    /** Values printed under a heading line: up to two consecutive lines made of amounts only. */
    private static BigDecimal below(String[] lines, int headingIndex, Column column) {
        List<List<String>> valueLines = new ArrayList<>();
        for (int j = headingIndex + 1; j < lines.length && valueLines.size() < 2; j++) {
            if (lines[j].isBlank()) continue;
            if (!isAmountsOnly(lines[j])) break;
            valueLines.add(numbers(lines[j]));
        }
        if (valueLines.isEmpty()) return null;
        return switch (column) {
            case FIRST -> parse(valueLines.get(0).get(0));
            case LAST  -> {
                List<String> last = valueLines.get(valueLines.size() - 1);
                yield parse(last.get(last.size() - 1));
            }
            // A total under its own label: only when there is no doubt which number it is.
            case ONLY  -> valueLines.get(0).size() == 1 ? parse(valueLines.get(0).get(0)) : null;
        };
    }

    private static boolean isAmountsOnly(String line) {
        String rest = CURRENCY.matcher(line).replaceAll(" ");
        if (NON_AMOUNT_WORD.matcher(rest).find()) return false;
        return !numbers(line).isEmpty();
    }

    private static List<String> numbers(String text) {
        List<String> out = new ArrayList<>();
        Matcher m = NUMBER.matcher(text);
        while (m.find()) out.add(m.group());
        return out;
    }

    /**
     * « 1751,474 » → 1751.474 ; « 3 280,000 » → 3280.000 ; « 10,500.00 » → 10500.00 ;
     * « 1.234,567 » → 1234.567 ; « - 110,16 » → -110.16.
     * Both « , » and « . » present: the last one is the decimal mark. Only one of them, once:
     * it is the decimal mark (« 1751,474 » on a Tunisian slip has 3 decimals, not thousands).
     * The same one several times: thousands separators.
     */
    static BigDecimal parse(String token) {
        if (token == null) return null;
        String s = token.replaceAll("[\\s\\u00A0\\u202F]", "");
        boolean negative = s.startsWith("-");
        if (negative) s = s.substring(1);
        if (s.isEmpty()) return null;

        int lastComma = s.lastIndexOf(',');
        int lastDot = s.lastIndexOf('.');
        String digits;
        if (lastComma >= 0 && lastDot >= 0) {
            int dec = Math.max(lastComma, lastDot);
            digits = s.substring(0, dec).replaceAll("[.,]", "") + "." + s.substring(dec + 1);
        } else if (lastComma >= 0 || lastDot >= 0) {
            char sep = lastComma >= 0 ? ',' : '.';
            long count = s.chars().filter(c -> c == sep).count();
            digits = count == 1 ? s.replace(sep, '.') : s.replace(String.valueOf(sep), "");
        } else {
            digits = s;
        }
        try {
            BigDecimal v = new BigDecimal(digits);
            return negative ? v.negate() : v;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String normalize(String line) {
        return Normalizer.normalize(line, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .toUpperCase(Locale.ROOT);
    }

    private static List<Pattern> labels(String... regexes) {
        List<Pattern> out = new ArrayList<>();
        for (String r : regexes) out.add(Pattern.compile("\\b" + r + "\\b"));
        return out;
    }
}
