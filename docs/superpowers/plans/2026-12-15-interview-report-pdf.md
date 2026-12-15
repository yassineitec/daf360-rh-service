# Compte rendu d'entretien PDF — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Télécharger, pour chaque PV d'entretien, un PDF « Compte-rendu d'entretien & grille d'évaluation » suivant la
structure du modèle Word ARX 03, rempli avec les questions/réponses du PV.

**Architecture:** rh-service rassemble les données du PV (contrôle d'accès dans `CandidateInterviewService`), les met en
forme dans un formateur pur (`InterviewReportPdfFormatter`) et appelle pdf-service (`PdfDocumentService` →
`PdfClientService.generatePdf("compte-rendu-entretien", data)`). pdf-service rend un modèle Handlebars avec la charte ARX
(`services/charte.js`). Le front télécharge le PDF (blob) depuis un bouton sur chaque PV. Pas d'archivage, pas de SQL.

**Tech Stack:** Spring Boot 4 / Java 21 / JUnit 5 + Mockito ; Node/Express + Handlebars + Puppeteer ; Angular 20 (signals).

Spec : `docs/superpowers/specs/2026-12-15-interview-report-pdf-design.md`.

**Règles du dépôt :** local uniquement (jamais de push) ; `git add` avec chemins explicites ; commits terminés par
`Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>` ; aucun nom de personne réel (le Word 03 en contient un dans le
bloc de validation : il est remplacé par le signataire `DG_*`) ; jamais `ng build` dans une MFE servie.

---

## Fichiers

| Dépôt / worktree | Fichier | Rôle |
|---|---|---|
| rh-service `C:\Temp\rh-tpl` | Create `src/main/java/com/daf360/rh/dto/interview/InterviewReportPdfSource.java` | données brutes d'un PV pour le PDF |
| | Modify `src/main/java/com/daf360/rh/service/CandidateInterviewService.java` | `reportPdfSource(...)` + contrôles d'accès |
| | Create `src/main/java/com/daf360/rh/service/pdf/InterviewReportPdfFormatter.java` | mise en forme pure → `Map` envoyée au modèle |
| | Modify `src/main/java/com/daf360/rh/service/pdf/PdfDocumentService.java` | `generateInterviewReportPdf(source)` (signataire DG + appel pdf-service) |
| | Modify `src/main/java/com/daf360/rh/controller/CandidateInterviewController.java` | `GET …/reports/{reportId}/pdf` |
| | Create `src/test/java/com/daf360/rh/interview/InterviewReportPdfSourceTest.java` | accès + assemblage |
| | Create `src/test/java/com/daf360/rh/service/pdf/InterviewReportPdfFormatterTest.java` | mise en forme |
| | Create `src/test/java/com/daf360/rh/service/pdf/PdfDocumentServiceInterviewReportTest.java` | signataire + slug |
| pdf-service `C:\Temp\pdf-tpl` | Create `templates/arx/compte-rendu-entretien.html` | modèle charte ARX |
| | Modify `routes/arx.js` | route `POST /compte-rendu-entretien` |
| rh-frontend `C:\Temp\rhf-tpl` | Modify `src/app/modules/candidates/interview.service.ts` | `downloadReportPdf(...)` |
| | Create `src/app/modules/candidates/interview.service.spec.ts` (ou compléter s'il existe) | test de l'URL / blob |
| | Modify `src/app/modules/candidates/candidate-interviews.component.ts` | bouton sur chaque PV |
| | Modify `public/assets/i18n/{fr,en,ar}.json` | `CANDIDATES.INTERVIEWS.PV.PDF*` |

---

### Task 0 : corriger la spec (code d'erreur)

Le comportement existant des documents RH (`PdfDocumentController.generateAndReturn`) renvoie **503** quand pdf-service
est indisponible, pas 502.

- [ ] Dans `docs/superpowers/specs/2026-12-15-interview-report-pdf-design.md`, section « Erreurs », remplacer
  `pdf-service indisponible → 502` par `pdf-service indisponible → 503`.
- [ ] Commit (rh-tpl) :
```bash
git add docs/superpowers/specs/2026-12-15-interview-report-pdf-design.md docs/superpowers/plans/2026-12-15-interview-report-pdf.md
git commit -m "docs(interviews): plan du compte rendu d'entretien PDF, 503 comme les autres documents" -m "Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 1 : source des données d'un PV (rh-service)

**Files:** Create `dto/interview/InterviewReportPdfSource.java` ; Modify `service/CandidateInterviewService.java` ;
Test `src/test/java/com/daf360/rh/interview/InterviewReportPdfSourceTest.java`.

- [ ] **Step 1 : le record**
```java
package com.daf360.rh.dto.interview;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Everything the « compte rendu d'entretien » PDF prints for ONE PV, as read from the
 * interview, its panel, the PV and its answers. Raw values: formatting lives in
 * InterviewReportPdfFormatter.
 *
 * @param reportRank   1-based position of the PV among the interview's PVs, by submission date
 * @param scheduledAt  wall-clock time of the interview in the country's zone (as entered)
 * @param visio        a Teams link exists
 * @param result       PASS / FAIL once RH validated, else null
 * @param validatedOn  date of the RH decision in the country's zone, else null
 */
public record InterviewReportPdfSource(
        Long paysId,
        Long interviewId,
        int reportRank,
        String candidateName,
        String appliedPosition,
        String gradeLabel,
        String interviewTypeName,
        List<String> evaluatorNames,
        LocalDateTime scheduledAt,
        String location,
        boolean visio,
        String authorName,
        String summary,
        String opinion,
        List<InterviewAnswerDto> answers,
        String result,
        LocalDate validatedOn,
        String validationComment
) {}
```

- [ ] **Step 2 : tests qui échouent** — `src/test/java/com/daf360/rh/interview/InterviewReportPdfSourceTest.java`,
même montage Mockito que `CandidateInterviewServiceTest` (`@ExtendWith(MockitoExtension.class)`, les 12 `@Mock` de ce
test, `@InjectMocks CandidateInterviewService service`). Données neutres uniquement (« Candidat Test », « Évaluateur A »).
```java
@ExtendWith(MockitoExtension.class)
class InterviewReportPdfSourceTest {

    @Mock CandidateInterviewRepository interviewRepo;
    @Mock CandidateInterviewInterviewerRepository panelRepo;
    @Mock InterviewTypeRepository typeRepo;
    @Mock CandidateRepository candidateRepo;
    @Mock TenantService tenantService;
    @Mock JdbcTemplate jdbcTemplate;
    @Mock GraphCalendarService graphCalendarService;
    @Mock CandidateInterviewReportRepository reportRepo;
    @Mock InterviewAccess access;
    @Mock InterviewNotifier notifier;
    @Mock PaysTimezoneService paysTimezoneService;
    @Mock InterviewQuestionnaireService questionnaire;
    @InjectMocks CandidateInterviewService service;

    static final long CAND = 7L, IV = 70L, R1 = 701L, R2 = 702L, AUTHOR1 = 11L, AUTHOR2 = 12L;

    CandidateInterviewReport r1, r2;

    @BeforeEach
    void setUp() {
        Candidate c = new Candidate();
        c.setId(CAND); c.setPaysId(179L); c.setFirstName("Candidat"); c.setLastName("Test");
        c.setAppliedPosition("Ingénieur structure");
        when(candidateRepo.findById(CAND)).thenReturn(Optional.of(c));
        when(tenantService.getEffectivePaysId()).thenReturn(179L);

        CandidateInterview iv = CandidateInterview.builder().id(IV).candidateId(CAND).interviewTypeId(3L)
                .scheduledAt(OffsetDateTime.of(2026, 12, 10, 9, 30, 0, 0, ZoneOffset.UTC))
                .location("Tunis").status(InterviewStatus.DONE).sequenceNumber(1).createdBy(1L).build();
        when(interviewRepo.findById(IV)).thenReturn(Optional.of(iv));

        r1 = CandidateInterviewReport.builder().id(R1).interviewId(IV).authorUserId(AUTHOR1)
                .summary("Bon profil").opinion(InterviewOpinion.FAVORABLE)
                .submittedAt(OffsetDateTime.of(2026, 12, 10, 11, 0, 0, 0, ZoneOffset.UTC)).build();
        r2 = CandidateInterviewReport.builder().id(R2).interviewId(IV).authorUserId(AUTHOR2)
                .summary("À revoir").opinion(InterviewOpinion.RESERVED)
                .submittedAt(OffsetDateTime.of(2026, 12, 10, 12, 0, 0, 0, ZoneOffset.UTC)).build();
        lenient().when(reportRepo.findByInterviewIdInOrderBySubmittedAtAsc(List.of(IV))).thenReturn(List.of(r1, r2));
    }

    private void stubDetails() {
        InterviewType type = InterviewType.builder().id(3L).paysId(179L).name("Entretien RH").build();
        when(typeRepo.findById(3L)).thenReturn(Optional.of(type));
        when(panelRepo.findByInterviewId(IV)).thenReturn(List.of(
                CandidateInterviewInterviewer.builder().interviewId(IV).userId(AUTHOR1).build(),
                CandidateInterviewInterviewer.builder().interviewId(IV).userId(AUTHOR2).build()));
        when(jdbcTemplate.query(anyString(), ArgumentMatchers.<RowMapper<UserPickerDto>>any(), any(Object[].class)))
                .thenReturn(List.of(new UserPickerDto(AUTHOR1, "Évaluateur A"), new UserPickerDto(AUTHOR2, "Évaluateur B")));
        when(questionnaire.answersByReport(List.of(R2))).thenReturn(Map.of(R2, List.of(
                new InterviewAnswerDto(1L, "Communication", null, "RATING", 1, 5, 0, null, new BigDecimal("4"), List.of()))));
    }

    @Test
    void author_getsHisPv_withRankPanelAndAnswers() {
        when(access.canReadAllReports()).thenReturn(false);
        when(access.currentUserId()).thenReturn(AUTHOR2);
        stubDetails();

        InterviewReportPdfSource s = service.reportPdfSource(CAND, IV, R2);

        assertThat(s.reportRank()).isEqualTo(2);
        assertThat(s.candidateName()).isEqualTo("Candidat Test");
        assertThat(s.interviewTypeName()).isEqualTo("Entretien RH");
        assertThat(s.evaluatorNames()).containsExactly("Évaluateur A", "Évaluateur B");
        assertThat(s.authorName()).isEqualTo("Évaluateur B");
        assertThat(s.opinion()).isEqualTo("RESERVED");
        assertThat(s.scheduledAt()).isEqualTo(LocalDateTime.of(2026, 12, 10, 9, 30));
        assertThat(s.answers()).hasSize(1);
        assertThat(s.result()).isNull();
    }

    @Test
    void hrReader_getsAnyPv() {
        when(access.canReadAllReports()).thenReturn(true);
        stubDetails();
        assertThat(service.reportPdfSource(CAND, IV, R2).authorName()).isEqualTo("Évaluateur B");
    }

    @Test
    void otherPanelMember_isRefused() {
        when(access.canReadAllReports()).thenReturn(false);
        when(access.currentUserId()).thenReturn(AUTHOR1);
        assertThatThrownBy(() -> service.reportPdfSource(CAND, IV, R2)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void reportOfAnotherInterview_isNotFound() {
        assertThatThrownBy(() -> service.reportPdfSource(CAND, IV, 999L)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void interviewOfAnotherCandidate_isNotFound() {
        assertThatThrownBy(() -> service.reportPdfSource(8L, IV, R1)).isInstanceOf(ResourceNotFoundException.class);
    }
}
```
Adapter les noms exacts si besoin en lisant `CandidateInterviewServiceTest` (imports, signature de
`panelRepo.findByInterviewId`, constructeur de `UserPickerDto` — s'il a plus de 2 composants, utiliser le constructeur
complet avec `null`). Ajouter `lenient()` sur les stubs du `setUp` non utilisés par certains tests si Mockito strict
le réclame.

- [ ] **Step 3 : lancer, vérifier l'échec** (méthode absente)
```
cd C:\Temp\rh-tpl ; mvn -q test -Dtest=InterviewReportPdfSourceTest
```
Attendu : erreur de compilation `reportPdfSource`.

- [ ] **Step 4 : implémenter** dans `CandidateInterviewService` (après `validate(...)`) :
```java
    /**
     * The data of ONE PV for its « compte rendu d'entretien » PDF. Same reading rule as the
     * screen: the PV's author, or an RH reader of every PV — another panel member must not
     * read a colleague's opinion here either.
     */
    @Transactional(readOnly = true)
    public InterviewReportPdfSource reportPdfSource(Long candidateId, Long interviewId, Long reportId) {
        CandidateInterview interview = interviewRepo.findById(interviewId)
                .orElseThrow(() -> new ResourceNotFoundException("CandidateInterview", interviewId));
        if (!interview.getCandidateId().equals(candidateId)) {
            throw new ResourceNotFoundException("CandidateInterview", interviewId);
        }
        Candidate candidate = loadCandidateWithTenantCheck(candidateId);
        List<CandidateInterviewReport> reports =
                reportsByInterview(List.of(interviewId)).getOrDefault(interviewId, List.of());
        CandidateInterviewReport report = reports.stream()
                .filter(r -> r.getId().equals(reportId)).findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("CandidateInterviewReport", reportId));
        Long me = access.currentUserId();
        if (!access.canReadAllReports() && (me == null || !me.equals(report.getAuthorUserId()))) {
            throw new AccessDeniedException("Seuls l'auteur du PV et les RH peuvent télécharger ce compte rendu");
        }

        InterviewType type = typeRepo.findById(interview.getInterviewTypeId()).orElse(null);
        List<Long> panel = effectivePanel(interview, panelOf(interviewId));
        Set<Long> ids = new LinkedHashSet<>(panel);
        ids.add(report.getAuthorUserId());
        Map<Long, String> names = userNames(ids);
        List<String> evaluators = panel.stream().map(names::get).filter(Objects::nonNull).toList();
        List<InterviewAnswerDto> answers = answersOf(List.of(report)).getOrDefault(report.getId(), List.of());

        // Stored as the wall-clock time in UTC form (see realStart): read it back as entered.
        LocalDateTime when = interview.getScheduledAt() != null
                ? interview.getScheduledAt().withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime() : null;
        ZoneId zone = paysTimezoneService.zoneFor(candidate.getPaysId());
        LocalDate validatedOn = interview.getValidatedAt() != null
                ? interview.getValidatedAt().atZoneSameInstant(zone != null ? zone : ZoneOffset.UTC).toLocalDate() : null;

        return new InterviewReportPdfSource(
                candidate.getPaysId(), interviewId, reports.indexOf(report) + 1,
                fullName(candidate), candidate.getAppliedPosition(),
                candidate.getAppliedGrade() != null ? candidate.getAppliedGrade().getLabelFr() : null,
                type != null ? type.getName() : null, evaluators,
                when, interview.getLocation(),
                interview.getGraphJoinUrl() != null && !interview.getGraphJoinUrl().isBlank(),
                names.get(report.getAuthorUserId()), report.getSummary(), report.getOpinion().name(),
                answers,
                interview.getResult() != null ? interview.getResult().name() : null,
                validatedOn, interview.getValidationComment());
    }
```
Imports à ajouter si absents : `InterviewReportPdfSource`, `java.time.{LocalDate,LocalDateTime,ZoneId,ZoneOffset}`,
`java.util.{LinkedHashSet,Objects,Set}`. `fullName(Candidate)`, `effectivePanel`, `panelOf`, `userNames`,
`reportsByInterview`, `answersOf` existent déjà (privés, même classe). Dans le test, `paysTimezoneService.zoneFor`
non stubbé renvoie `null` → repli UTC.

- [ ] **Step 5 : tests verts**
```
mvn -q test -Dtest=InterviewReportPdfSourceTest,CandidateInterviewServiceTest
```
Attendu : BUILD SUCCESS.

- [ ] **Step 6 : commit**
```bash
git add src/main/java/com/daf360/rh/dto/interview/InterviewReportPdfSource.java src/main/java/com/daf360/rh/service/CandidateInterviewService.java src/test/java/com/daf360/rh/interview/InterviewReportPdfSourceTest.java
git commit -m "feat(interviews): donnees d'un PV pour son compte rendu PDF (auteur ou RH)" -m "Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 2 : formateur (rh-service)

**Files:** Create `service/pdf/InterviewReportPdfFormatter.java` ; Test `src/test/java/com/daf360/rh/service/pdf/InterviewReportPdfFormatterTest.java`.

Clés produites (contrat avec le modèle pdf-service) :
`documentRef, year, candidateName, posteVise, interviewType, evaluators, dateLieu, rows[{label, score, observations}],
hasRows, opinionRetenir, opinionAttente, opinionNonRetenu, hasGlobalScore, globalScore, summary, authorName,
signatoryName, signatoryTitle, validated, validationLine, validationComment`.

- [ ] **Step 1 : tests qui échouent**
```java
package com.daf360.rh.service.pdf;

class InterviewReportPdfFormatterTest {

    private static InterviewAnswerDto rating(String label, String v, int max) {
        return new InterviewAnswerDto(1L, label, null, "RATING", 1, max, 0, null, v != null ? new BigDecimal(v) : null, List.of());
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

    @Test
    void header_info_andRows() {
        Map<String, Object> d = InterviewReportPdfFormatter.toData(
                source(List.of(rating("Communication", "4", 5), text("Points forts", "Rigueur"),
                        multi("Langues", List.of("Français", "Anglais"))), "FAVORABLE", null, "Tunis", false, "Confirmé"),
                "Signataire Test", "Responsable RH");

        assertThat(d.get("documentRef")).isEqualTo("ARX-RH-REC-2026-042-2");
        assertThat(d.get("year")).isEqualTo("2026");
        assertThat(d.get("posteVise")).isEqualTo("Ingénieur structure — Niveau : Confirmé");
        assertThat(d.get("evaluators")).isEqualTo("Évaluateur A, Évaluateur B");
        assertThat(d.get("dateLieu")).isEqualTo("Le 10/12/2026 à 09:30 — Tunis");
        @SuppressWarnings("unchecked")
        List<Map<String, String>> rows = (List<Map<String, String>>) d.get("rows");
        assertThat(rows).extracting(r -> r.get("score")).containsExactly("4 / 5", "—", "—");
        assertThat(rows).extracting(r -> r.get("observations")).containsExactly("", "Rigueur", "Français, Anglais");
        assertThat(d.get("hasRows")).isEqualTo(true);
        assertThat(d.get("opinionRetenir")).isEqualTo(true);
        assertThat(d.get("opinionAttente")).isEqualTo(false);
        assertThat(d.get("globalScore")).isEqualTo("4 / 5");
        assertThat(d.get("validated")).isEqualTo(false);
        assertThat(d.get("signatoryName")).isEqualTo("Signataire Test");
    }

    @Test
    void globalScore_sumsAnsweredRatings_withOneDecimalWhenNeeded() {
        Map<String, Object> d = InterviewReportPdfFormatter.toData(
                source(List.of(rating("A", "3.5", 5), rating("B", "4", 5), rating("C", null, 5)),
                        "RESERVED", null, null, true, null), "S", "T");
        assertThat(d.get("globalScore")).isEqualTo("7,5 / 10");
        assertThat(d.get("hasGlobalScore")).isEqualTo(true);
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
        assertThat(d.get("dateLieu")).isEqualTo("Le 10/12/2026 à 09:30");
    }

    @Test
    void emptyTextAnswer_isADash() {
        Map<String, Object> d = InterviewReportPdfFormatter.toData(
                source(List.of(text("Q", "  ")), "FAVORABLE", null, "Tunis", false, null), "S", "T");
        @SuppressWarnings("unchecked")
        List<Map<String, String>> rows = (List<Map<String, String>>) d.get("rows");
        assertThat(rows.get(0).get("observations")).isEqualTo("—");
    }
}
```

- [ ] **Step 2 : vérifier l'échec** — `mvn -q test -Dtest=InterviewReportPdfFormatterTest` → classe absente.

- [ ] **Step 3 : implémenter**
```java
package com.daf360.rh.service.pdf;

import com.daf360.rh.dto.interview.InterviewAnswerDto;
import com.daf360.rh.dto.interview.InterviewReportPdfSource;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Turns one PV into the variables of pdf-service's « compte-rendu-entretien » template
 * (ARX Word model 03). Everything is formatted here: the template only places strings.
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
        BigDecimal sum = BigDecimal.ZERO, max = BigDecimal.ZERO;
        boolean anyRating = false;
        for (InterviewAnswerDto a : s.answers() == null ? List.<InterviewAnswerDto>of() : s.answers()) {
            Map<String, String> row = new HashMap<>();
            row.put("label", orDash(a.label()));
            if ("RATING".equals(a.responseType())) {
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
                row.put("observations", a.options() == null || a.options().isEmpty() ? DASH : String.join(", ", a.options()));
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

    private static boolean isBlank(String s) { return s == null || s.isBlank(); }
    private static String orDash(String s) { return isBlank(s) ? DASH : s.trim(); }
}
```

- [ ] **Step 4 : tests verts** — `mvn -q test -Dtest=InterviewReportPdfFormatterTest` → BUILD SUCCESS.
- [ ] **Step 5 : commit**
```bash
git add src/main/java/com/daf360/rh/service/pdf/InterviewReportPdfFormatter.java src/test/java/com/daf360/rh/service/pdf/InterviewReportPdfFormatterTest.java
git commit -m "feat(interviews): mise en forme du compte rendu d'entretien (score, avis, reponses)" -m "Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 3 : génération + endpoint (rh-service)

**Files:** Modify `service/pdf/PdfDocumentService.java`, `controller/CandidateInterviewController.java` ;
Test `src/test/java/com/daf360/rh/service/pdf/PdfDocumentServiceInterviewReportTest.java`.

- [ ] **Step 1 : test qui échoue** (montage de `PdfDocumentServiceOffboardingDocsTest` : mêmes 6 mocks, même constructeur)
```java
@ExtendWith(MockitoExtension.class)
class PdfDocumentServiceInterviewReportTest {
    @Mock PdfClientService pdfClient;
    @Mock JdbcTemplate jdbc;
    @Mock AppProperties appProperties;
    @Mock DocumentTemplateService documentTemplateService;
    @Mock GraphSharePointService graphSharePointService;
    @Mock EmployeeFolderResolver employeeFolderResolver;

    PdfDocumentService service;

    @BeforeEach
    void setUp() {
        service = new PdfDocumentService(pdfClient, jdbc, appProperties, documentTemplateService,
            graphSharePointService, employeeFolderResolver);
        when(pdfClient.generatePdf(anyString(), anyMap())).thenReturn(new byte[] {37, 80, 68, 70});
    }

    private InterviewReportPdfSource src() {
        return new InterviewReportPdfSource(179L, 42L, 1, "Candidat Test", "Poste", null, "Entretien RH",
            List.of("Évaluateur A"), LocalDateTime.of(2026, 12, 10, 9, 30), "Tunis", false,
            "Évaluateur A", "Synthèse", "FAVORABLE", List.of(), null, null, null);
    }

    @SuppressWarnings("unchecked")
    @Test
    void rendersTheInterviewTemplate_withTheDgSignatory() {
        when(jdbc.queryForList(contains("parameter_sets"), eq(179L))).thenReturn(List.of(
            Map.of("cle", "DG_NAME", "valeur", "DG Person"), Map.of("cle", "DG_TITLE", "valeur", "Directrice RH")));

        byte[] pdf = service.generateInterviewReportPdf(src());

        assertThat(pdf).hasSize(4);
        ArgumentCaptor<Map<String, Object>> data = ArgumentCaptor.forClass(Map.class);
        verify(pdfClient).generatePdf(eq("compte-rendu-entretien"), data.capture());
        assertThat(data.getValue()).containsEntry("signatoryName", "DG Person")
            .containsEntry("signatoryTitle", "Directrice RH")
            .containsEntry("documentRef", "ARX-RH-REC-2026-042-1");
    }

    @Test
    void missingSignatory_fallsBackToBlanks() {
        when(jdbc.queryForList(contains("parameter_sets"), eq(179L))).thenReturn(List.of());
        service.generateInterviewReportPdf(src());
        verify(pdfClient).generatePdf(eq("compte-rendu-entretien"),
            argThat(m -> "________".equals(m.get("signatoryName")) && "________".equals(m.get("signatoryTitle"))));
    }
}
```
- [ ] **Step 2 : vérifier l'échec** — `mvn -q test -Dtest=PdfDocumentServiceInterviewReportTest`.
- [ ] **Step 3 : implémenter** dans `PdfDocumentService` (près de `generateCertificatTravailPdf`) :
```java
    /**
     * « Compte rendu d'entretien » of one PV (ARX Word model 03). Generated on demand and not
     * archived: generated_documents hangs off an employee, and a candidate is not one yet.
     * Signed off by the DG_* signatory of the candidate's country.
     */
    public byte[] generateInterviewReportPdf(com.daf360.rh.dto.interview.InterviewReportPdfSource source) {
        DgParametersDto dg = loadDgParameters(source.paysId());
        Map<String, Object> data = InterviewReportPdfFormatter.toData(source, dg.getDgName(), dg.getDgTitle());
        return pdfClient.generatePdf("compte-rendu-entretien", data);
    }
```
Note : `toDgParameters` remplace une clé absente par « ________ », mais une clé présente et vide reste "" ;
remplacer dans `generateInterviewReportPdf` une valeur vide par « ________ » :
```java
        String name  = dg.getDgName()  == null || dg.getDgName().isBlank()  ? "________" : dg.getDgName();
        String title = dg.getDgTitle() == null || dg.getDgTitle().isBlank() ? "________" : dg.getDgTitle();
        Map<String, Object> data = InterviewReportPdfFormatter.toData(source, name, title);
```
- [ ] **Step 4 : endpoint** dans `CandidateInterviewController` (ajouter le champ
`private final com.daf360.rh.service.pdf.PdfDocumentService pdfDocumentService;` — la classe est en
`@RequiredArgsConstructor` ; vérifier, sinon ajouter au constructeur) :
```java
    /** « Compte rendu d'entretien » PDF of one PV (Word model 03): its author, or an RH reader. */
    @GetMapping("/api/hr/candidates/{candidateId}/interviews/{interviewId}/reports/{reportId}/pdf")
    public ResponseEntity<?> reportPdf(@PathVariable Long candidateId,
                                       @PathVariable Long interviewId,
                                       @PathVariable Long reportId) {
        InterviewReportPdfSource source = service.reportPdfSource(candidateId, interviewId, reportId);
        try {
            byte[] pdf = pdfDocumentService.generateInterviewReportPdf(source);
            return ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_PDF)
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"compte-rendu-entretien-"
                            + interviewId + "-" + source.reportRank() + ".pdf\"")
                    .body(pdf);
        } catch (com.daf360.rh.service.pdf.PdfGenerationException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", e.getMessage()));
        }
    }
```
Imports : `InterviewReportPdfSource`, `org.springframework.http.{HttpHeaders,HttpStatus,MediaType,ResponseEntity}`, `java.util.Map`.
Si un test `@WebMvcTest` de ce contrôleur existe (`grep -rl CandidateInterviewController src/test`), y ajouter un
`@MockitoBean PdfDocumentService`.
- [ ] **Step 5 : suite complète du module** — `mvn -q test` → BUILD SUCCESS (signaler tout échec préexistant sans le masquer).
- [ ] **Step 6 : commit**
```bash
git add src/main/java/com/daf360/rh/service/pdf/PdfDocumentService.java src/main/java/com/daf360/rh/controller/CandidateInterviewController.java src/test/java/com/daf360/rh/service/pdf/PdfDocumentServiceInterviewReportTest.java
git commit -m "feat(interviews): telechargement du compte rendu d'entretien PDF d'un PV" -m "Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 4 : modèle pdf-service

**Files:** Create `C:\Temp\pdf-tpl\templates\arx\compte-rendu-entretien.html` ; Modify `routes/arx.js`.

Référence visuelle : `…\scratchpad\hr-tpl\word\03_Grille_Compte_Rendu_Entretien_ARX_p1.png` (rendu Word). Mesures
(positions, tailles) à relever avec `hr-tpl/tools/spans.py` sur le PDF Word, comme pour les autres modèles.

- [ ] **Step 1 : route** — dans `routes/arx.js`, avant `module.exports` :
```js
// Compte rendu d'entretien (ARX Word model 03) — one PV of a candidate interview.
router.post("/compte-rendu-entretien", async (req, res) => {
  try {
    const pdf = await generateArxPdf("compte-rendu-entretien", req.body);
    res.set({
      "Content-Type": "application/pdf",
      "Content-Disposition": 'attachment; filename="compte-rendu-entretien.pdf"',
    });
    res.send(pdf);
  } catch (err) {
    res.status(500).json({ error: err.message });
  }
});
```
- [ ] **Step 2 : modèle** — même squelette que `certificat-travail.html` (`<meta name="pdf-margins">`,
`<template id="pdf-header">` avec logo `{{logoBase64}}` à gauche, à droite « Réf. : {{documentRef}} » en gras et
« Direction des Ressources Humaines — ARX », filet noir ; `<template id="pdf-footer">` filet gris +
« Document confidentiel — Propriété exclusive de ARX Smart Minds — {{year}} »). Corps :
```html
<div class="title">COMPTE-RENDU D’ENTRETIEN &amp; GRILLE D’ÉVALUATION</div>
<div class="subtitle">Processus de Recrutement &amp; Sélection des Talents — ARX Smart Minds</div>
<div class="h">1. Informations Générales</div>
<table class="info">
  <tr><th>Candidat(e)</th><td>{{candidateName}}</td></tr>
  <tr><th>Poste visé</th><td>{{posteVise}}</td></tr>
  <tr><th>Type d’entretien</th><td>{{interviewType}}</td></tr>
  <tr><th>Évaluateur(s) / Consultant</th><td>{{evaluators}}</td></tr>
  <tr><th>Date &amp; Lieu / Modalité</th><td>{{dateLieu}}</td></tr>
</table>
<div class="h">2. Évaluation</div>
<table class="grid">
  <thead><tr><th class="c1">CRITÈRES D’ÉVALUATION</th><th class="c2">SCORE</th><th class="c3">OBSERVATIONS &amp; FAITS MARQUANTS</th></tr></thead>
  <tbody>
  {{#if hasRows}}{{#each rows}}
    <tr><td class="c1"><b>{{label}}</b></td><td class="c2">{{score}}</td><td class="c3 obs">{{observations}}</td></tr>
  {{/each}}{{else}}
    <tr><td colspan="3" class="empty">Aucune question n’a été renseignée pour cet entretien.</td></tr>
  {{/if}}
  </tbody>
</table>
<div class="h">3. Synthèse &amp; Décision du Recruteur</div>
<table class="synth">
  <tr>
    <td class="avis"><b>AVIS DU RECRUTEUR :</b>
      <span class="box{{#if opinionRetenir}} on{{/if}}"></span> Retenir
      <span class="box{{#if opinionAttente}} on{{/if}}"></span> Dossier en attente
      <span class="box{{#if opinionNonRetenu}} on{{/if}}"></span> Non retenu</td>
    {{#if hasGlobalScore}}<td class="score"><b>SCORE GLOBAL : {{globalScore}}</b></td>{{/if}}
  </tr>
  <tr><td colspan="2" class="comment"><b>Commentaire synthétique &amp; Prochaines étapes :</b><div class="pre">{{summary}}</div></td></tr>
</table>
<table class="sign">
  <tr>
    <td><b>Signature de l’Évaluateur / Consultant</b><div>{{authorName}}</div></td>
    <td><b>Validation Direction Administrative &amp; RH</b><div>{{signatoryName}} — {{signatoryTitle}}</div>
      {{#if validated}}<div class="dec">{{validationLine}}</div>{{#if validationComment}}<div class="muted pre">{{validationComment}}</div>{{/if}}{{/if}}</td>
  </tr>
</table>
```
Cases à cocher en CSS (pas de glyphe ☐ — la police Calibri/Carlito embarquée ne l'a pas) :
`.box{display:inline-block;width:8pt;height:8pt;border:0.8pt solid #111827;margin:0 3pt 0 9pt;vertical-align:-1pt;position:relative}`
`.box.on::after{content:"";position:absolute;left:1.5pt;top:1.5pt;width:5pt;height:5pt;background:#111827}`.
`.pre{white-space:pre-line}` ; `table.grid tr{page-break-inside:avoid}` ; `thead{display:table-header-group}` (en-tête
répété si le tableau passe sur 2 pages). Couleurs, bordures et tailles relevées sur le rendu Word (gris des en-têtes de
tableau, filets).
- [ ] **Step 3 : rendu de contrôle local** — script `scratchpad\hr-tpl\tools\render_cr.js` qui appelle
`generateArxPdf("compte-rendu-entretien", data)` (données neutres : 6 lignes, 1 texte long) et écrit le PDF ; puis
`topng.py` ; comparer à côté du PNG Word (structure, polices, en-tête/pied). Ajuster jusqu'à un rendu équivalent.
- [ ] **Step 4 : commit** (pdf-tpl)
```bash
git add templates/arx/compte-rendu-entretien.html routes/arx.js
git commit -m "feat(arx): compte rendu d'entretien selon le modele Word ARX 03" -m "Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 5 : front (rh-frontend)

**Files:** Modify `interview.service.ts`, `candidate-interviews.component.ts`, `public/assets/i18n/{fr,en,ar}.json` ;
Test `interview.service.spec.ts`.

- [ ] **Step 1 : test qui échoue** (`src/app/modules/candidates/interview.service.spec.ts`, créer s'il n'existe pas) :
```ts
import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { InterviewService } from './interview.service';
import { environment } from '../../../environments/environment';

describe('InterviewService.downloadReportPdf', () => {
  it('GETs the PV pdf as a blob', () => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    const svc = TestBed.inject(InterviewService);
    const http = TestBed.inject(HttpTestingController);
    let got: Blob | undefined;
    svc.downloadReportPdf(7, 70, 701).subscribe(b => (got = b));
    const req = http.expectOne(`${environment.hrApiUrl}/api/hr/candidates/7/interviews/70/reports/701/pdf`);
    expect(req.request.method).toBe('GET');
    expect(req.request.responseType).toBe('blob');
    req.flush(new Blob(['%PDF']));
    expect(got).toBeTruthy();
    http.verify();
  });
});
```
- [ ] **Step 2 : vérifier l'échec** (PowerShell, depuis `C:\Temp\rhf-tpl`, même commande que les autres specs du dépôt
avec `--build-target=…:esbuild:development` et le tsconfig de spec à la racine) → `downloadReportPdf` absent.
- [ ] **Step 3 : service**
```ts
  /** « Compte rendu d'entretien » PDF of one PV (its author, or an RH reader of every PV). */
  downloadReportPdf(candidateId: number, interviewId: number, reportId: number): Observable<Blob> {
    return this.http.get(`${this.candidatesBase}/${candidateId}/interviews/${interviewId}/reports/${reportId}/pdf`,
      { responseType: 'blob' });
  }
```
- [ ] **Step 4 : bouton** — dans le bloc du PV (`@for (r of iv.reports; track r.id)`), après la synthèse
`<p class="mt-3 whitespace-pre-line …">{{ r.summary }}</p>` :
```html
<div class="mt-3 flex justify-end">
  <button type="button" class="inline-flex items-center gap-1 rounded-lg border border-outline-variant/40 px-2.5 py-1 text-[12px] font-semibold text-primary hover:bg-primary/5 disabled:opacity-50"
          [disabled]="pdfLoadingId() === r.id" (click)="downloadPdf(iv, r)">
    <span class="material-symbols-outlined text-[16px]">picture_as_pdf</span>
    {{ (pdfLoadingId() === r.id ? 'CANDIDATES.INTERVIEWS.PV.PDF_LOADING' : 'CANDIDATES.INTERVIEWS.PV.PDF') | translate }}
  </button>
</div>
@if (pdfErrorId() === r.id) {
  <p class="mt-1 text-right text-[11px] text-error">{{ 'CANDIDATES.INTERVIEWS.PV.PDF_ERROR' | translate }}</p>
}
```
Dans la classe :
```ts
  readonly pdfLoadingId = signal<number | null>(null);
  readonly pdfErrorId = signal<number | null>(null);

  downloadPdf(iv: CandidateInterview, r: InterviewReport): void {
    this.pdfLoadingId.set(r.id);
    this.pdfErrorId.set(null);
    this.svc.downloadReportPdf(this.candidateId, iv.id, r.id).subscribe({
      next: blob => {
        this.pdfLoadingId.set(null);
        const url = URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = url;
        a.download = `compte-rendu-entretien-${iv.id}-${r.id}.pdf`;
        a.click();
        URL.revokeObjectURL(url);
      },
      error: () => { this.pdfLoadingId.set(null); this.pdfErrorId.set(r.id); },
    });
  }
```
(`signal` est déjà importé si le composant en utilise ; sinon l'ajouter à l'import `@angular/core`.)
- [ ] **Step 5 : i18n** — sous `CANDIDATES.INTERVIEWS.PV` :
  - fr : `"PDF": "Compte rendu (PDF)", "PDF_LOADING": "Génération…", "PDF_ERROR": "Le compte rendu n'a pas pu être généré."`
  - en : `"PDF": "Report (PDF)", "PDF_LOADING": "Generating…", "PDF_ERROR": "The report could not be generated."`
  - ar : `"PDF": "المحضر (PDF)", "PDF_LOADING": "جارٍ الإنشاء…", "PDF_ERROR": "تعذّر إنشاء المحضر."`
- [ ] **Step 6 : spec verte + typecheck** (`npx tsc -p tsconfig.app.json --noEmit`) — pas de `ng build`.
- [ ] **Step 7 : commit** (rhf-tpl)
```bash
git add src/app/modules/candidates/interview.service.ts src/app/modules/candidates/interview.service.spec.ts src/app/modules/candidates/candidate-interviews.component.ts public/assets/i18n/fr.json public/assets/i18n/en.json public/assets/i18n/ar.json
git commit -m "feat(interviews): bouton Compte rendu (PDF) sur chaque PV" -m "Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 6 : vérification de bout en bout (local)

- [ ] Reconstruire et relancer les conteneurs depuis les worktrees (images construites à la main, puis
`docker compose -f docker-compose.dev.yml up -d --no-build --no-deps --force-recreate <svc>` depuis
`C:\Users\ITEC2\OneDrive\Documents\projects`) : `pdf-service` (dockerfile `dockerfile`), `daf360-rh-backend`,
`daf360-rh-frontend` (`Dockerfile.dev`, `.npmrc` déjà copié).
- [ ] Trouver en base locale un PV avec réponses (`candidate_interview_reports` ⋈ `candidate_interview_report_answers`) ;
s'il n'y en a pas, en créer un via l'API (entretien passé + PV) avec un jeton local de l'utilisateur 10001.
- [ ] Appeler `GET /api/hr/candidates/{c}/interviews/{i}/reports/{r}/pdf` (jeton RH) → 200 `application/pdf` ;
jeton d'un autre membre du panel → 403.
- [ ] Convertir en PNG et comparer au rendu Word 03 ; vérifier le bouton dans l'écran (Playwright, onglet Entretiens).
- [ ] Ne jamais afficher de nom réel dans les comptes rendus de vérification.
