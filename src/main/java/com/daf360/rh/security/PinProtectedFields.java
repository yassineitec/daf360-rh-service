package com.daf360.rh.security;

import com.daf360.rh.dto.profile.EmployeeProfileResponseDto;

import java.util.Set;

/**
 * Bank and social numbers behind the employee's document PIN (shell « Mon profil »,
 * 2026-12-11). The profile answer carries them masked — « TN59 •••• •••• 5678 », « •••• 0123 » —
 * and POST /profiles/{id}/document-pin/reveal returns them in clear once the PIN is typed.
 *
 * Masked for the employee reading their own record without the sensitive right (always: the
 * value never reaches the browser), and on « Mon profil » (?view=self) for everyone.
 */
public final class PinProtectedFields {

    /** Field names as in the profile DTO and in the Activité change list. */
    public static final Set<String> FIELDS = Set.of(
            "iban", "bankAccountNumber", "rib", "socialSecurityNumber", "taxId", "cnssNumber");

    private static final String DOTS = "••••";

    private PinProtectedFields() {}

    public static void mask(EmployeeProfileResponseDto dto) {
        dto.setIban(maskIban(dto.getIban()));
        dto.setBankAccountNumber(maskTail(dto.getBankAccountNumber()));
        dto.setRib(maskTail(dto.getRib()));
        dto.setSocialSecurityNumber(maskTail(dto.getSocialSecurityNumber()));
        dto.setTaxId(maskTail(dto.getTaxId()));
        dto.setCnssNumber(maskTail(dto.getCnssNumber()));
        dto.setSensitiveMasked(true);
    }

    /** Country + check digits and the last 4: enough to recognise the account. */
    public static String maskIban(String v) {
        String s = compact(v);
        if (s == null) return null;
        if (s.length() <= 8) return DOTS;
        return s.substring(0, 4) + " " + DOTS + " " + DOTS + " " + s.substring(s.length() - 4);
    }

    /** The last 4 characters only. */
    public static String maskTail(String v) {
        String s = compact(v);
        if (s == null) return null;
        if (s.length() <= 4) return DOTS;
        return DOTS + " " + s.substring(s.length() - 4);
    }

    private static String compact(String v) {
        if (v == null) return null;
        String s = v.replaceAll("\\s+", "");
        return s.isEmpty() ? null : s;
    }
}
