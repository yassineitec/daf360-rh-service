package com.daf360.rh.payslip;

import com.daf360.rh.service.payslip.PayslipNameMatcher;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PayslipNameMatcherTest {

    /** Shape of real Tesseract output on an ARX payslip header (2026-11-28). */
    private static final String OCR = "07 Avenue de Paris MATRICULE 206\nMme ESSAYEM ABIR\n18 Rue Abou el Alaa El Maari";

    @Test
    void allNameWordsOnThePage_inAnyOrderAndCase_matches() {
        assertThat(PayslipNameMatcher.nameAppearsIn("Abir ESSAYEM", OCR)).isTrue();
    }

    @Test
    void sameFirstNameButOtherSurname_doesNotMatch() {
        // A misread matricule pointing to another « Abir » must not pass.
        assertThat(PayslipNameMatcher.nameAppearsIn("Abir AYACHI", OCR)).isFalse();
    }

    @Test
    void accentsAndExtraSpacesAreIgnored() {
        assertThat(PayslipNameMatcher.nameAppearsIn("  Abîr   Essayem ", OCR)).isTrue();
    }

    @Test
    void aWordOnlyContainedInsideAnotherWord_doesNotCount() {
        assertThat(PayslipNameMatcher.nameAppearsIn("Abir ESSAY", OCR)).isFalse();
    }

    @Test
    void missingNameOrText_neverMatches() {
        assertThat(PayslipNameMatcher.nameAppearsIn(null, OCR)).isFalse();
        assertThat(PayslipNameMatcher.nameAppearsIn("Abir ESSAYEM", null)).isFalse();
        assertThat(PayslipNameMatcher.nameAppearsIn(" ", OCR)).isFalse();
    }
}
