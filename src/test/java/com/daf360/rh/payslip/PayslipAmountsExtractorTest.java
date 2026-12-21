package com.daf360.rh.payslip;

import com.daf360.rh.service.payslip.PayslipAmountsExtractor;
import com.daf360.rh.service.payslip.PayslipAmountsExtractor.Amounts;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Gross / total contributions / net read off one page's position-sorted text.
 *
 * <p>The first fixtures mirror the Tunisian ARX slip (Nov 2026 screenshot): « Total Brut » and
 * « Total Cotisations » total lines, and a recap table at the bottom whose last column is
 * « NET A PAYER ». On that slip brut − cotisations ≠ net (restaurant tickets 198,000 and a
 * 0,798 rounding), and « SALAIRE IMPOSABLE » sits in the Retenue column — every amount must
 * come from its own total, never be recomputed.
 */
class PayslipAmountsExtractorTest {

    private static final String TUNISIA_ARX = """
            MATRICULE   22
            100 SALAIRE DE BASE 1,000 1476,563 1476,563
            200 PRIME DE PRESENCE 1,000 2,080 2,080
            300 PRIME DE TRANSPORT 1,000 36,112 36,112
            430 PRIME D'OBJECTIF 1,000 0,000 0,000
            600 TICKETS RESTAURANTS 1,000 236,719 236,719
            Total Brut 1751,474
            3000 C.N.S.S 1514,755 146,628
            3500 SALAIRE IMPOSABLE 1604,846
            3600 RETENUE IMPOT 200,453 200,453
            3800 CONTRIBUTION SOCIALE SOLIDAIRE 7,191
            Total Cotisations 354,272
            800 TICKETS RESTAURANTS 198,000
            6000 NET AVANT ARRONDI 1199,202
            6100 ARRONDI 0,798
            Salaire Brut Ret. CNSS Salaire Imposable I.R.P.P NET A PAYER
            1751,474 146,628 1604,846 200,453 1200,000
            Emargement & Cachet Employeur Emargement Employé
            """;

    @Test
    void tunisianArxSlip_readsTheThreeTotals() {
        Amounts a = PayslipAmountsExtractor.extract(TUNISIA_ARX);
        assertThat(a.grossSalary()).isEqualByComparingTo("1751.474");
        assertThat(a.totalContributions()).isEqualByComparingTo("354.272");
        assertThat(a.netPay()).isEqualByComparingTo("1200.000");
    }

    @Test
    void tunisianArxSlip_netPrintedOnALineOfItsOwn_belowTheOtherRecapValues() {
        // The net is bold and a little lower in its box: position sorting may put it alone.
        String text = TUNISIA_ARX.replace(
                "1751,474 146,628 1604,846 200,453 1200,000",
                "1751,474 146,628 1604,846 200,453\n1200,000");
        assertThat(PayslipAmountsExtractor.extract(text).netPay()).isEqualByComparingTo("1200.000");
    }

    @Test
    void totalLineValueOnTheNextLine_isTakenOnlyWhenItIsTheOnlyNumber() {
        String text = """
                Total Cotisations
                354,272
                """;
        assertThat(PayslipAmountsExtractor.extract(text).totalContributions()).isEqualByComparingTo("354.272");

        String ambiguous = """
                Total Cotisations
                146,628 200,453
                """;
        assertThat(PayslipAmountsExtractor.extract(ambiguous).totalContributions()).isNull();
    }

    /** Test PDF « seed-profil-bulletin-2026-11.pdf »: dotted leaders, space thousands, currency. */
    @Test
    void dottedLeaders_spaceThousands_currencySuffix() {
        String text = """
                Salaire de base ............ 3 200,000 TND
                Salaire brut ............... 3 280,000 TND
                CNSS (9,18 %) .............. -301,104 TND
                NET A PAYER ................ 2 512,400 TND
                """;
        Amounts a = PayslipAmountsExtractor.extract(text);
        assertThat(a.grossSalary()).isEqualByComparingTo("3280.000");
        assertThat(a.totalContributions()).isNull();   // no total line on that slip: never guessed
        assertThat(a.netPay()).isEqualByComparingTo("2512.400");
    }

    /** DAF360's own « Bulletin de paie » export: recap headings, then signed values. */
    @Test
    void recapHeadingsWithSignedValues() {
        String text = """
                SALAIRE BRUT CHARGES SALARIALES (CNSS) IRPP NET À PAYER
                1250,00 - 110,16 - 180,00 959,84
                Détail par rubrique LIBELLÉ STRATE NATURE ASSIETTE MONTANT MODE
                """;
        Amounts a = PayslipAmountsExtractor.extract(text);
        assertThat(a.grossSalary()).isEqualByComparingTo("1250.00");
        assertThat(a.netPay()).isEqualByComparingTo("959.84");
    }

    @Test
    void englishLabels_twoColumnsOnOneLine() {
        String text = """
                Total Incomes 12,500.00 EGP Total Deductions 1,830.25 EGP
                Net Salary 10,669.75 EGP
                """;
        Amounts a = PayslipAmountsExtractor.extract(text);
        assertThat(a.grossSalary()).isEqualByComparingTo("12500.00");
        assertThat(a.totalContributions()).isEqualByComparingTo("1830.25");
        assertThat(a.netPay()).isEqualByComparingTo("10669.75");
    }

    @Test
    void netAvantArrondi_isNotTheNetToPay() {
        assertThat(PayslipAmountsExtractor.extract("6000 NET AVANT ARRONDI 1199,202").netPay()).isNull();
    }

    @Test
    void headingFollowedByText_isNotRead() {
        String text = """
                NET A PAYER
                Emargement Employé
                """;
        assertThat(PayslipAmountsExtractor.extract(text).netPay()).isNull();
    }

    @Test
    void toleratesMissingInput() {
        assertThat(PayslipAmountsExtractor.extract(null).isEmpty()).isTrue();
        assertThat(PayslipAmountsExtractor.extract("   ").isEmpty()).isTrue();
    }

    @Test
    void amountFormats() {
        assertThat(parse("1751,474")).isEqualByComparingTo("1751.474");
        assertThat(parse("10,500.00")).isEqualByComparingTo("10500.00");
        assertThat(parse("1.234,567")).isEqualByComparingTo("1234.567");
        assertThat(parse("1 234 567,890")).isEqualByComparingTo("1234567.890");
        assertThat(parse("- 110,16")).isEqualByComparingTo("-110.16");
        assertThat(parse("1200")).isEqualByComparingTo("1200");
    }

    private static BigDecimal parse(String s) {
        return PayslipAmountsExtractor.extract("NET A PAYER " + s).netPay();
    }
}
