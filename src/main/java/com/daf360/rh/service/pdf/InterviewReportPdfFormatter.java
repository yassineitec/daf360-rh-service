package com.daf360.rh.service.pdf;

import com.daf360.rh.dto.interview.InterviewAnswerDto;
import com.daf360.rh.dto.interview.InterviewReportPdfSource;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Turns one PV into the variables of pdf-service's « compte-rendu-entretien » template
 * (ARX Word model 03). Everything is formatted here: the template only places strings.
 *
 * The Word's fixed grids (métier / potentiel / motivation) are replaced by the questions of
 * the interview type, in the Word's three columns: a rating goes to SCORE, a free text or the
 * picked options to OBSERVATIONS.
 */
public final class InterviewReportPdfFormatter {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    private static final String DASH = "—";

    private InterviewReportPdfFormatter() {}

    public static Map<String, Object> toData(InterviewReportPdfSource s, String signatoryName, String signatoryTitle) {
        Map<String, Object> d = new HashMap<>();
        int year = s.scheduledAt() != null ? s.scheduledAt().getYear() : LocalDate.now().getYear();
        d.put("documentRef", "ARX-RH-REC-" + year + "-" + String.format("%03d", s.interviewId()) + "-" + s.reportRank());
        d.put("year", String.valueOf(year));
        d.put("candidateName", orDash(s.candidateName()));
        String poste = orDash(s.appliedPosition());
        d.put("posteVise", isBlank(s.gradeLabel()) ? poste : poste + " — Niveau : " + s.gradeLabel().trim());
        d.put("interviewType", orDash(s.interviewTypeName()));
        d.put("evaluators", s.evaluatorNames() == null || s.evaluatorNames().isEmpty()
                ? DASH : String.join(", ", s.evaluatorNames()));
        d.put("dateLieu", dateLieu(s));

        List<Map<String, String>> rows = new ArrayList<>();
        BigDecimal sum = BigDecimal.ZERO;
        BigDecimal max = BigDecimal.ZERO;
        boolean anyRating = false;
        for (InterviewAnswerDto a : s.answers() == null ? List.<InterviewAnswerDto>of() : s.answers()) {
            Map<String, String> row = new HashMap<>();
            row.put("label", orDash(a.label()));
            if ("RATING".equals(a.responseType())) {
                // Only answered ratings count in the global score — an unanswered optional
                // question must not drag it down.
                if (a.number() != null && a.ratingMax() != null) {
                    row.put("score", num(a.number()) + " / " + a.ratingMax());
                    sum = sum.add(a.number());
                    max = max.add(BigDecimal.valueOf(a.ratingMax()));
                    anyRating = true;
                } else {
                    row.put("score", DASH);
                }
                row.put("observations", "");
            } else if ("TEXT".equals(a.responseType())) {
                row.put("score", DASH);
                row.put("observations", isBlank(a.text()) ? DASH : a.text().trim());
            } else {
                row.put("score", DASH);
                row.put("observations", a.options() == null || a.options().isEmpty()
                        ? DASH : String.join(", ", a.options()));
            }
            rows.add(row);
        }
        d.put("rows", rows);
        d.put("hasRows", !rows.isEmpty());
        d.put("hasGlobalScore", anyRating);
        d.put("globalScore", anyRating ? num(sum) + " / " + num(max) : "");

        d.put("opinionRetenir", "FAVORABLE".equals(s.opinion()));
        d.put("opinionAttente", "RESERVED".equals(s.opinion()));
        d.put("opinionNonRetenu", "UNFAVORABLE".equals(s.opinion()));
        d.put("summary", s.summary() == null ? "" : s.summary().trim());
        d.put("authorName", orDash(s.authorName()));

        d.put("signatoryName", signatoryName);
        d.put("signatoryTitle", signatoryTitle);
        boolean validated = s.result() != null;
        d.put("validated", validated);
        d.put("validationLine", validated
                ? "Décision : " + ("PASS".equals(s.result()) ? "Validé" : "Non validé")
                  + (s.validatedOn() != null ? " — le " + DATE.format(s.validatedOn()) : "")
                : "");
        d.put("validationComment", validated && !isBlank(s.validationComment()) ? s.validationComment().trim() : "");
        return d;
    }

    /**
     * The same PV as {{interview.*}} variables for an admin-editable « Maquettes documents »
     * template (category ENTRETIEN). The simple string-replace engine has no loops nor
     * conditions, so the two dynamic parts arrive pre-rendered: {@code interview.rows} (the
     * table rows) and {@code interview.avis} (the three boxes). Everything is HTML-escaped.
     */
    @SuppressWarnings("unchecked")
    public static Map<String, String> toTemplateVars(InterviewReportPdfSource s, String signatoryName, String signatoryTitle) {
        Map<String, Object> d = toData(s, signatoryName, signatoryTitle);
        Map<String, String> v = new HashMap<>();
        v.put("interview.reference", esc(d.get("documentRef")));
        v.put("interview.year", esc(d.get("year")));
        v.put("interview.candidate", esc(d.get("candidateName")));
        v.put("interview.posteVise", esc(d.get("posteVise")));
        v.put("interview.type", esc(d.get("interviewType")));
        v.put("interview.evaluators", esc(d.get("evaluators")));
        v.put("interview.dateLieu", esc(d.get("dateLieu")));

        StringBuilder rows = new StringBuilder();
        List<Map<String, String>> list = (List<Map<String, String>>) d.get("rows");
        if (list.isEmpty()) {
            rows.append("<tr><td colspan=\"3\" class=\"empty\">Aucune question n’a été renseignée pour cet entretien.</td></tr>");
        }
        for (Map<String, String> r : list) {
            rows.append("<tr><td class=\"c1\"><b>").append(esc(r.get("label"))).append("</b></td>")
                .append("<td class=\"c2\">").append(esc(r.get("score"))).append("</td>")
                .append("<td class=\"c3\">").append(br(esc(r.get("observations")))).append("</td></tr>");
        }
        v.put("interview.rows", rows.toString());
        v.put("interview.avis",
                box((Boolean) d.get("opinionRetenir")) + "Retenir"
                + box((Boolean) d.get("opinionAttente")) + "Dossier en attente"
                + box((Boolean) d.get("opinionNonRetenu")) + "Non retenu");
        v.put("interview.globalScore", (Boolean) d.get("hasGlobalScore") ? "SCORE GLOBAL : " + esc(d.get("globalScore")) : "");
        v.put("interview.summary", br(esc(d.get("summary"))));
        v.put("interview.author", esc(d.get("authorName")));
        String validation = "";
        if ((Boolean) d.get("validated")) {
            validation = "<div class=\"dec\">" + esc(d.get("validationLine")) + "</div>";
            String comment = (String) d.get("validationComment");
            if (!comment.isEmpty()) validation += "<div class=\"muted\">" + br(esc(comment)) + "</div>";
        }
        v.put("interview.validation", validation);
        v.put("company.dgName", esc(signatoryName));
        v.put("company.dgTitle", esc(signatoryTitle));
        return v;
    }

    private static String box(boolean on) {
        return on ? "<span class=\"box on\"></span>" : "<span class=\"box\"></span>";
    }

    private static String br(String s) {
        return s.replace("\n", "<br>");
    }

    static String esc(Object o) {
        if (o == null) return "";
        return o.toString().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static String dateLieu(InterviewReportPdfSource s) {
        String when = s.scheduledAt() != null
                ? "Le " + DATE.format(s.scheduledAt()) + " à " + TIME.format(s.scheduledAt()) : null;
        String where = !isBlank(s.location()) ? s.location().trim() : (s.visio() ? "Visioconférence" : null);
        if (when == null && where == null) return DASH;
        if (when == null) return where;
        return where == null ? when : when + " — " + where;
    }

    /** 4 → « 4 », 3.5 → « 3,5 » (one decimal at most, French comma). */
    static String num(BigDecimal v) {
        BigDecimal r = v.setScale(1, RoundingMode.HALF_UP).stripTrailingZeros();
        if (r.scale() < 0) r = r.setScale(0);
        return r.toPlainString().replace('.', ',');
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static String orDash(String s) {
        return isBlank(s) ? DASH : s.trim();
    }
}
