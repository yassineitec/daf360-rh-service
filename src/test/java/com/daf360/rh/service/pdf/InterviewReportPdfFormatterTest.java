package com.daf360.rh.service.pdf;

import com.daf360.rh.dto.interview.InterviewAnswerDto;
import com.daf360.rh.dto.interview.InterviewReportPdfSource;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class InterviewReportPdfFormatterTest {

    private static InterviewAnswerDto rating(String label, String v, int max) {
        return new InterviewAnswerDto(1L, label, null, "RATING", 1, max, 0, null,
                v != null ? new BigDecimal(v) : null, List.of());
    }

    private static InterviewAnswerDto text(String label, String t) {
        return new InterviewAnswerDto(2L, label, null, "TEXT", null, null, 1, t, null, List.of());
    }

    private static InterviewAnswerDto multi(String label, List<String> o) {
        return new InterviewAnswerDto(3L, label, null, "MULTI_SELECT", null, null, 2, null, null, o);
    }

    private static InterviewReportPdfSource source(List<InterviewAnswerDto> answers, String opinion,
                                                   String result, String location, boolean visio, String grade) {
        return new InterviewReportPdfSource(179L, 42L, 2, "Candidat Test", "Ingénieur structure", grade,
                "Entretien RH", List.of("Évaluateur A", "Évaluateur B"),
                LocalDateTime.of(2026, 12, 10, 9, 30), location, visio,
                "Évaluateur B", "Bon profil", opinion, answers,
                result, result != null ? LocalDate.of(2026, 12, 11) : null, result != null ? "OK" : null);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, String>> rows(Map<String, Object> d) {
        return (List<Map<String, String>>) d.get("rows");
    }

    @Test
    void header_info_andRows() {
        Map<String, Object> d = InterviewReportPdfFormatter.toData(
                source(List.of(rating("Communication", "4", 5), text("Points forts", "Rigueur"),
                        multi("Langues", List.of("Français", "Anglais"))), "FAVORABLE", null, "Tunis", false, "Confirmé"),
                "Signataire Test", "Responsable RH");

        assertThat(d.get("documentRef")).isEqualTo("ARX-RH-REC-2026-042-2");
        assertThat(d.get("year")).isEqualTo("2026");
        assertThat(d.get("candidateName")).isEqualTo("Candidat Test");
        assertThat(d.get("posteVise")).isEqualTo("Ingénieur structure — Niveau : Confirmé");
        assertThat(d.get("interviewType")).isEqualTo("Entretien RH");
        assertThat(d.get("evaluators")).isEqualTo("Évaluateur A, Évaluateur B");
        assertThat(d.get("dateLieu")).isEqualTo("Le 10/12/2026 à 09:30 — Tunis");
        assertThat(rows(d)).extracting(r -> r.get("label")).containsExactly("Communication", "Points forts", "Langues");
        assertThat(rows(d)).extracting(r -> r.get("score")).containsExactly("4 / 5", "—", "—");
        assertThat(rows(d)).extracting(r -> r.get("observations")).containsExactly("", "Rigueur", "Français, Anglais");
        assertThat(d.get("hasRows")).isEqualTo(true);
        assertThat(d.get("opinionRetenir")).isEqualTo(true);
        assertThat(d.get("opinionAttente")).isEqualTo(false);
        assertThat(d.get("opinionNonRetenu")).isEqualTo(false);
        assertThat(d.get("hasGlobalScore")).isEqualTo(true);
        assertThat(d.get("globalScore")).isEqualTo("4 / 5");
        assertThat(d.get("summary")).isEqualTo("Bon profil");
        assertThat(d.get("authorName")).isEqualTo("Évaluateur B");
        assertThat(d.get("validated")).isEqualTo(false);
        assertThat(d.get("validationLine")).isEqualTo("");
        assertThat(d.get("signatoryName")).isEqualTo("Signataire Test");
        assertThat(d.get("signatoryTitle")).isEqualTo("Responsable RH");
    }

    @Test
    void globalScore_sumsAnsweredRatings_withOneDecimalWhenNeeded() {
        Map<String, Object> d = InterviewReportPdfFormatter.toData(
                source(List.of(rating("A", "3.5", 5), rating("B", "4", 5), rating("C", null, 5)),
                        "RESERVED", null, null, true, null), "S", "T");

        assertThat(d.get("globalScore")).isEqualTo("7,5 / 10");
        assertThat(rows(d)).extracting(r -> r.get("score")).containsExactly("3,5 / 5", "4 / 5", "—");
        assertThat(d.get("opinionAttente")).isEqualTo(true);
        assertThat(d.get("posteVise")).isEqualTo("Ingénieur structure");
        assertThat(d.get("dateLieu")).isEqualTo("Le 10/12/2026 à 09:30 — Visioconférence");
    }

    @Test
    void noRating_hidesGlobalScore_noAnswers_hasNoRows_validatedShowsDecision() {
        Map<String, Object> d = InterviewReportPdfFormatter.toData(
                source(List.of(), "UNFAVORABLE", "FAIL", null, false, null), "S", "T");

        assertThat(d.get("hasGlobalScore")).isEqualTo(false);
        assertThat(d.get("hasRows")).isEqualTo(false);
        assertThat(d.get("opinionNonRetenu")).isEqualTo(true);
        assertThat(d.get("validated")).isEqualTo(true);
        assertThat(d.get("validationLine")).isEqualTo("Décision : Non validé — le 11/12/2026");
        assertThat(d.get("validationComment")).isEqualTo("OK");
        assertThat(d.get("dateLieu")).isEqualTo("Le 10/12/2026 à 09:30");
    }

    @Test
    void passDecision_readsValide() {
        Map<String, Object> d = InterviewReportPdfFormatter.toData(
                source(List.of(), "FAVORABLE", "PASS", "Tunis", false, null), "S", "T");
        assertThat(d.get("validationLine")).isEqualTo("Décision : Validé — le 11/12/2026");
    }

    @Test
    void templateVars_preRenderRowsAndBoxes_andEscapeHtml() {
        Map<String, String> v = InterviewReportPdfFormatter.toTemplateVars(
                source(List.of(rating("Note <b>", "4", 5), text("Avis", "a & b\nligne 2")),
                        "RESERVED", "PASS", "Tunis", false, null), "Signataire", "Titre");

        assertThat(v.get("interview.reference")).isEqualTo("ARX-RH-REC-2026-042-2");
        assertThat(v.get("interview.rows"))
                .contains("<td class=\"c1\"><b>Note &lt;b&gt;</b></td><td class=\"c2\">4 / 5</td>")
                .contains("<td class=\"c3\">a &amp; b<br>ligne 2</td>");
        assertThat(v.get("interview.avis")).isEqualTo(
                "<span class=\"box\"></span>Retenir<span class=\"box on\"></span>Dossier en attente<span class=\"box\"></span>Non retenu");
        assertThat(v.get("interview.globalScore")).isEqualTo("SCORE GLOBAL : 4 / 5");
        assertThat(v.get("interview.validation")).contains("Décision : Validé — le 11/12/2026").contains("class=\"muted\">OK");
        assertThat(v.get("company.dgName")).isEqualTo("Signataire");
    }

    @Test
    void templateVars_withoutAnswers_noScore_notValidated() {
        Map<String, String> v = InterviewReportPdfFormatter.toTemplateVars(
                source(List.of(), "FAVORABLE", null, "Tunis", false, null), "S", "T");
        assertThat(v.get("interview.rows")).contains("colspan=\"3\"").contains("Aucune question");
        assertThat(v.get("interview.globalScore")).isEmpty();
        assertThat(v.get("interview.validation")).isEmpty();
    }

    @Test
    void emptyAnswers_areDashes() {
        Map<String, Object> d = InterviewReportPdfFormatter.toData(
                source(List.of(text("Q", "  "), multi("M", List.of())), "FAVORABLE", null, "Tunis", false, null), "S", "T");
        assertThat(rows(d)).extracting(r -> r.get("observations")).containsExactly("—", "—");
    }
}
