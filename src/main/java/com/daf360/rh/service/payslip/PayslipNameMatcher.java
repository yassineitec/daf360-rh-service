package com.daf360.rh.service.payslip;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Safety check for a page whose matricule was read by OCR: one misread digit would file a
 * payslip into ANOTHER employee's SharePoint folder. The matched employee's name must therefore
 * also be printed on the page.
 *
 * <p>Rule: every word of {@code Users.fullName} (2 letters or more, accents and case ignored)
 * must appear as a word in the OCR text. All words, not just one: two employees can share a
 * first name (real case: two « Abir » in the same Tunisian batch), so a first-name hit alone
 * proves nothing. When the rule fails the page is not uploaded — it is reported « à vérifier »,
 * which costs a manual check, never a payslip in the wrong folder.
 */
public final class PayslipNameMatcher {

    private PayslipNameMatcher() {}

    public static boolean nameAppearsIn(String fullName, String pageText) {
        if (fullName == null || fullName.isBlank() || pageText == null || pageText.isBlank()) return false;
        List<String> nameWords = words(fullName).stream().filter(w -> w.length() >= 2).toList();
        if (nameWords.isEmpty()) return false;
        Set<String> pageWords = new HashSet<>(words(pageText));
        return pageWords.containsAll(nameWords);
    }

    private static List<String> words(String s) {
        String plain = Normalizer.normalize(s, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .toUpperCase(Locale.ROOT);
        return Arrays.stream(plain.split("[^A-Z0-9]+")).filter(w -> !w.isEmpty()).toList();
    }
}
