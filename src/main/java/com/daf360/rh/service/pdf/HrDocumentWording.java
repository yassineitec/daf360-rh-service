package com.daf360.rh.service.pdf;

import java.util.Map;

/**
 * French wording rules shared by the DB templates ({@code DocumentTemplateService}) and the
 * built-in pdf-service templates ({@code PdfDocumentService}), so that both render the bracketed
 * fields of the ARX Word models the same way (« [de / d’] », « [Monsieur / Madame] »,
 * « contrat à durée [indéterminée / déterminée] », signataire du certificat de travail).
 */
public final class HrDocumentWording {

    private HrDocumentWording() {}

    public static final String BLANK = "________";

    /** Vowels (with accents) and h — h is treated as mute, which is the case of the job titles in use. */
    private static final String ELIDING_INITIALS = "aeiouyhàâäéèêëîïôöùûüœæ";

    /**
     * « de Chef de projet » / « d’Ingénieur » — the « [de / d’] » field of the Word models, with
     * the typographic apostrophe the models use.
     */
    public static String dePosition(String title) {
        if (title == null || title.isBlank()) return "de " + BLANK;
        String t = title.trim();
        char first = Character.toLowerCase(t.charAt(0));
        return ELIDING_INITIALS.indexOf(first) >= 0 ? "d’" + t : "de " + t;
    }

    /**
     * « indéterminée » for a CDI (and when the type is unknown, the default of the existing
     * {@code contractDuration} variable), « déterminée » for every fixed-term kind (CDD, CIVP,
     * détachement, stage). English: indefinite / fixed.
     */
    public static String contractDurationLabel(String contractType, boolean english) {
        boolean fixed = contractType != null && switch (contractType.trim().toUpperCase()) {
            case "FIXED_TERM", "CDD", "CIVP", "DETACHEMENT", "INTERN", "STAGE" -> true;
            default -> false;
        };
        if (english) return fixed ? "fixed" : "indefinite";
        return fixed ? "déterminée" : "indéterminée";
    }

    /** « Monsieur » / « Madame » (EN: Mr / Ms) — the long form the Word models print. */
    public static String civiliteLongue(String gender, boolean english) {
        boolean female = "FEMALE".equalsIgnoreCase(gender);
        if (english) return female ? "Ms" : "Mr";
        return female ? "Madame" : "Monsieur";
    }

    /** One signatory of a document, as read from the per-country parameter_sets keys. */
    public record Signatory(String name, String cin, String cinCity, String cinDate, String title) {}

    /**
     * The certificat de travail's signatory: the GERANT_* keys, each one falling back to its DG_*
     * counterpart when blank or absent (the V152 script creates the GERANT_* keys empty), then to
     * the « ________ » placeholder. One exception: when the gérant's name is filled but not his
     * title, the title is « Gérant » rather than the DG's — a gérant's name above the DG's title
     * would misstate who signs.
     */
    public static Signatory gerantSignatory(Map<String, String> params) {
        String gerantName = trimToNull(params.get("GERANT_NAME"));
        String title = trimToNull(params.get("GERANT_TITLE"));
        if (title == null) {
            title = gerantName != null ? "Gérant" : orBlank(params.get("DG_TITLE"));
        }
        return new Signatory(
            pick(params, "GERANT_NAME", "DG_NAME"),
            pick(params, "GERANT_CIN", "DG_CIN"),
            pick(params, "GERANT_CIN_CITY", "DG_CIN_CITY"),
            pick(params, "GERANT_CIN_DATE", "DG_CIN_DATE"),
            title);
    }

    private static String pick(Map<String, String> params, String primary, String fallback) {
        String v = trimToNull(params.get(primary));
        return v != null ? v : orBlank(params.get(fallback));
    }

    private static String orBlank(String v) {
        String t = trimToNull(v);
        return t != null ? t : BLANK;
    }

    private static String trimToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }
}
