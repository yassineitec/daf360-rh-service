package com.daf360.rh.internship;

import com.daf360.rh.domain.*;
import com.daf360.rh.domain.enums.QuestionAudience;
import com.daf360.rh.domain.enums.QuestionKind;
import com.daf360.rh.dto.internship.*;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.repository.*;
import com.daf360.rh.security.TenantService;
import com.daf360.rh.service.InternQuestionnaireService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.OffsetDateTime;
import java.util.*;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class InternQuestionnaireServiceTest {
    static final long TN = 179L, EG = 53L, ME = 10L, PFE = 7L, DEV = 3L;

    InternQuestionSetRepository setRepo = mock(InternQuestionSetRepository.class);
    InternQuestionRepository questionRepo = mock(InternQuestionRepository.class);
    InternQuestionAnswerRepository answerRepo = mock(InternQuestionAnswerRepository.class);
    InternRepository internRepo = mock(InternRepository.class);
    InternshipRepository internshipRepo = mock(InternshipRepository.class);
    TenantService tenantService = mock(TenantService.class);
    InternAccess access = new InternAccess(tenantService);
    InternLookups lookups = mock(InternLookups.class);
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    InternshipClock clock = mock(InternshipClock.class);
    InternQuestionnaireService service = new InternQuestionnaireService(setRepo, questionRepo, answerRepo, internRepo,
            internshipRepo, access, lookups, jdbc, new ObjectMapper(), clock);

    Intern intern;
    Internship stage;

    @BeforeEach void setUp() {
        as("RH_MANAGE_INTERNS");
        when(tenantService.allows(TN)).thenReturn(true);
        when(tenantService.allows(EG)).thenReturn(false);
        when(jdbc.queryForObject(InternQuestionnaireService.TYPE_SQL, Integer.class, PFE)).thenReturn(1);
        when(jdbc.queryForObject(InternQuestionnaireService.TYPE_SQL, Integer.class, 99L)).thenReturn(0);
        when(jdbc.queryForObject(InternQuestionnaireService.DEPT_SQL, Integer.class, DEV)).thenReturn(1);
        when(jdbc.queryForObject(InternQuestionnaireService.DEPT_SQL, Integer.class, 98L)).thenReturn(0);
        when(setRepo.saveAndFlush(any())).thenAnswer(inv -> { InternQuestionSet s = inv.getArgument(0); if (s.getId() == null) s.setId(1L); return s; });
        when(setRepo.findById(1L)).thenAnswer(inv -> Optional.of(InternQuestionSet.builder().id(1L).audience(QuestionAudience.SUPERVISOR)
                .typeValueId(PFE).label("Ancien").active(true).createdBy(ME).build()));
        when(setRepo.findByAudienceAndActiveTrue(any())).thenReturn(List.of());
        when(clock.now()).thenReturn(OffsetDateTime.parse("2026-12-18T09:00:00Z"));
        when(lookups.userNames(any())).thenReturn(Map.of(ME, "Rania RH"));
        when(lookups.listLabels(any())).thenReturn(Map.of(PFE, "PFE"));

        intern = Intern.builder().id(5L).paysId(TN).archived(false).build();
        stage = Internship.builder().id(50L).internId(5L).typeValueId(PFE).departmentId(DEV).build();
        when(internshipRepo.findById(50L)).thenReturn(Optional.of(stage));
        when(internRepo.findById(5L)).thenReturn(Optional.of(intern));
    }

    @AfterEach void tearDown() { SecurityContextHolder.clearContext(); }

    static void as(String... a) { SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("x", null, a)); }

    static void fails(ThrowingCallable call, ErrorCode code) {
        assertThatThrownBy(call).isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(code);
    }

    static QuestionRequest q(String label, QuestionKind kind, String... choices) {
        return new QuestionRequest(label, kind, choices.length == 0 ? null : List.of(choices), null);
    }
    static QuestionSetRequest req(QuestionAudience a, Long type, Long dept, String label, Boolean active, List<QuestionRequest> qs) {
        return new QuestionSetRequest(a, type, dept, label, active, qs);
    }
    static final List<QuestionRequest> THREE = List.of(q("Points forts", QuestionKind.TEXT), q("Autonomie", QuestionKind.RATING_1_5),
            q(" Suite ", QuestionKind.CHOICE, "Embauche", " Aucune "));

    List<InternQuestion> savedQuestions() {
        ArgumentCaptor<InternQuestion> c = ArgumentCaptor.forClass(InternQuestion.class);
        verify(questionRepo, atLeast(0)).save(c.capture());
        return c.getAllValues();
    }

    static InternQuestion question(long id, long setId, int order, String label, QuestionKind kind, String choices, boolean required) {
        return InternQuestion.builder().id(id).setId(setId).sortOrder(order).label(label).kind(kind).choices(choices).required(required).build();
    }

    // ── 1. création ──
    @Test void create_savesTheSetAndItsQuestionsInOrder() {
        QuestionSetDto dto = service.create(req(QuestionAudience.SUPERVISOR, PFE, null, " Clôture PFE ", null, THREE), ME);

        ArgumentCaptor<InternQuestionSet> set = ArgumentCaptor.forClass(InternQuestionSet.class);
        verify(setRepo).saveAndFlush(set.capture());
        assertThat(set.getValue().getLabel()).isEqualTo("Clôture PFE");
        assertThat(set.getValue().getActive()).isTrue();
        assertThat(set.getValue().getTypeValueId()).isEqualTo(PFE);
        assertThat(set.getValue().getCreatedBy()).isEqualTo(ME);
        List<InternQuestion> qs = savedQuestions();
        assertThat(qs).extracting(InternQuestion::getSortOrder).containsExactly(1, 2, 3);
        assertThat(qs).extracting(InternQuestion::getSetId).containsOnly(1L);
        assertThat(qs).extracting(InternQuestion::getRequired).containsOnly(true);
        assertThat(qs.get(2).getLabel()).isEqualTo("Suite");
        assertThat(qs.get(2).getChoices()).isEqualTo("[\"Embauche\",\"Aucune\"]");
        assertThat(qs.get(0).getChoices()).isNull();
        assertThat(dto.id()).isEqualTo(1L);
    }

    // ── 2. un seul actif par combinaison ──
    @Test void create_secondActiveSetForTheSameCombination_is409() {
        when(setRepo.findByAudienceAndActiveTrue(QuestionAudience.SUPERVISOR)).thenReturn(List.of(
                InternQuestionSet.builder().id(4L).audience(QuestionAudience.SUPERVISOR).typeValueId(PFE).active(true).build()));
        fails(() -> service.create(req(QuestionAudience.SUPERVISOR, PFE, null, "Doublon", true, THREE), ME),
                ErrorCode.INTERN_QUESTION_SET_CONFLICT);
        verify(setRepo, never()).saveAndFlush(any());

        service.create(req(QuestionAudience.SUPERVISOR, PFE, null, "Brouillon", false, THREE), ME);
        verify(setRepo).saveAndFlush(any());
        // Même type mais département différent : autre combinaison.
        service.create(req(QuestionAudience.SUPERVISOR, PFE, DEV, "Dev", true, THREE), ME);
        // Autre public : autre combinaison.
        service.create(req(QuestionAudience.HR, PFE, null, "RH", true, THREE), ME);
        verify(setRepo, times(3)).saveAndFlush(any());
    }

    // ── 3. contrôles ──
    @Test void create_invalid_is400() {
        List<QuestionRequest> fiftyOne = IntStream.rangeClosed(1, 51).mapToObj(i -> q("Q" + i, QuestionKind.TEXT)).toList();
        List<QuestionSetRequest> bad = List.of(
                req(null, null, null, "X", true, THREE),
                req(QuestionAudience.HR, null, null, "  ", true, THREE),
                req(QuestionAudience.HR, null, null, "x".repeat(256), true, THREE),
                req(QuestionAudience.HR, null, null, "X", true, List.of()),
                req(QuestionAudience.HR, null, null, "X", true, null),
                req(QuestionAudience.HR, null, null, "X", true, fiftyOne),
                req(QuestionAudience.HR, null, null, "X", true, List.of(q(" ", QuestionKind.TEXT))),
                req(QuestionAudience.HR, null, null, "X", true, List.of(q("x".repeat(501), QuestionKind.TEXT))),
                req(QuestionAudience.HR, null, null, "X", true, List.of(q("Type ?", null))),
                req(QuestionAudience.HR, null, null, "X", true, List.of(q("Suite", QuestionKind.CHOICE, "Seul"))),
                req(QuestionAudience.HR, null, null, "X", true, List.of(q("Suite", QuestionKind.CHOICE, "A", " "))),
                req(QuestionAudience.HR, null, null, "X", true, List.of(q("Suite", QuestionKind.CHOICE, "A", " A"))),
                req(QuestionAudience.HR, 99L, null, "X", true, THREE),
                req(QuestionAudience.HR, null, 98L, "X", true, THREE));
        for (QuestionSetRequest r : bad) {
            fails(() -> service.create(r, ME), ErrorCode.INTERN_QUESTION_SET_INVALID);
        }
        fails(() -> service.create(null, ME), ErrorCode.INTERN_QUESTION_SET_INVALID);
        verify(setRepo, never()).saveAndFlush(any());
        verify(questionRepo, never()).save(any());
    }

    // ── 4. modification ──
    @Test void update_replacesTheQuestions() {
        service.update(1L, req(QuestionAudience.SUPERVISOR, PFE, null, "Nouveau", true,
                List.of(q("A", QuestionKind.YES_NO), q("B", QuestionKind.TEXT))), ME);
        InOrder order = inOrder(questionRepo);
        order.verify(questionRepo).deleteBySetId(1L);
        order.verify(questionRepo, times(2)).save(any());
        ArgumentCaptor<InternQuestionSet> set = ArgumentCaptor.forClass(InternQuestionSet.class);
        verify(setRepo).saveAndFlush(set.capture());
        assertThat(set.getValue().getLabel()).isEqualTo("Nouveau");
        assertThat(set.getValue().getUpdatedBy()).isEqualTo(ME);
        assertThat(set.getValue().getUpdatedAt()).isEqualTo(OffsetDateTime.parse("2026-12-18T09:00:00Z"));
        assertThat(savedQuestions()).extracting(InternQuestion::getLabel).containsExactly("A", "B");
    }

    @Test void update_ownActiveCombination_isNotAConflict() {
        when(setRepo.findByAudienceAndActiveTrue(QuestionAudience.SUPERVISOR)).thenReturn(List.of(
                InternQuestionSet.builder().id(1L).audience(QuestionAudience.SUPERVISOR).typeValueId(PFE).active(true).build()));
        assertThatCode(() -> service.update(1L, req(QuestionAudience.SUPERVISOR, PFE, null, "Même", true, THREE), ME))
                .doesNotThrowAnyException();
    }

    @Test void update_unknown_is404() {
        fails(() -> service.update(2L, req(QuestionAudience.SUPERVISOR, PFE, null, "X", true, THREE), ME),
                ErrorCode.INTERN_QUESTION_SET_NOT_FOUND);
    }

    @Test void update_activatingIntoAnExistingCombination_is409() {
        when(setRepo.findByAudienceAndActiveTrue(QuestionAudience.HR)).thenReturn(List.of(
                InternQuestionSet.builder().id(4L).audience(QuestionAudience.HR).active(true).build()));
        fails(() -> service.update(1L, req(QuestionAudience.HR, null, null, "X", true, THREE), ME),
                ErrorCode.INTERN_QUESTION_SET_CONFLICT);
        verify(questionRepo, never()).deleteBySetId(any());
    }

    // ── 5. suppression ──
    @Test void delete_removesTheSet() {
        when(setRepo.existsById(1L)).thenReturn(true);
        service.delete(1L);
        verify(setRepo).deleteById(1L);
    }

    @Test void delete_unknown_is404() {
        fails(() -> service.delete(2L), ErrorCode.INTERN_QUESTION_SET_NOT_FOUND);
        verify(setRepo, never()).deleteById(any());
    }

    // ── liste (administration) ──
    @Test void listSets_groupsQuestionsAndResolvesLabels() {
        InternQuestionSet a = InternQuestionSet.builder().id(1L).audience(QuestionAudience.SUPERVISOR).typeValueId(PFE)
                .label("A").active(true).createdBy(ME).build();
        InternQuestionSet b = InternQuestionSet.builder().id(2L).audience(QuestionAudience.HR).label("B").active(false)
                .createdBy(11L).updatedBy(ME).updatedAt(OffsetDateTime.parse("2026-12-18T10:00:00Z")).build();
        when(setRepo.findAllByOrderByAudienceAscLabelAscIdAsc()).thenReturn(List.of(a, b));
        when(questionRepo.findBySetIdInOrderBySetIdAscSortOrderAscIdAsc(any())).thenReturn(List.of(
                question(10L, 1L, 1, "Q1", QuestionKind.TEXT, null, true),
                question(11L, 1L, 2, "Q2", QuestionKind.CHOICE, "[\"x\",\"y\"]", false),
                question(12L, 2L, 1, "Q3", QuestionKind.YES_NO, null, true)));
        List<QuestionSetDto> out = service.listSets();
        assertThat(out).extracting(QuestionSetDto::id).containsExactly(1L, 2L);
        assertThat(out.get(0).typeLabel()).isEqualTo("PFE");
        assertThat(out.get(0).questions()).extracting(QuestionDto::label).containsExactly("Q1", "Q2");
        assertThat(out.get(0).questions().get(1).choices()).containsExactly("x", "y");
        assertThat(out.get(0).updatedByName()).isEqualTo("Rania RH");
        assertThat(out.get(1).questions()).extracting(QuestionDto::label).containsExactly("Q3");
        assertThat(out.get(1).active()).isFalse();
    }

    // ── 6. questionnaire applicable ──
    @Test void applicable_picksTheMostSpecificActiveSet() {
        when(setRepo.findByAudienceAndActiveTrue(QuestionAudience.SUPERVISOR)).thenReturn(List.of(
                InternQuestionSet.builder().id(1L).audience(QuestionAudience.SUPERVISOR).label("Tous").active(true).build(),
                InternQuestionSet.builder().id(4L).audience(QuestionAudience.SUPERVISOR).typeValueId(PFE).departmentId(DEV)
                        .label("PFE Dev").active(true).build()));
        when(questionRepo.findBySetIdOrderBySortOrderAscIdAsc(4L)).thenReturn(List.of(
                question(40L, 4L, 1, "Autonomie", QuestionKind.RATING_1_5, null, true)));
        QuestionnaireDto dto = service.applicable(QuestionAudience.SUPERVISOR, PFE, DEV);
        assertThat(dto.setId()).isEqualTo(4L);
        assertThat(dto.label()).isEqualTo("PFE Dev");
        assertThat(dto.questions()).extracting(QuestionDto::id).containsExactly(40L);
        assertThat(dto.questions().get(0).choices()).isEmpty();

        assertThat(service.applicable(QuestionAudience.HR, PFE, DEV)).isEqualTo(QuestionnaireDto.none(QuestionAudience.HR));
    }

    // ── 7. questionnaire RH ──
    @Test void hrQuestionnaire_needsManageAndScope() {
        as("RH_VIEW_INTERNS");
        fails(() -> service.hrQuestionnaire(50L), ErrorCode.FORBIDDEN);
        as("RH_MANAGE_INTERNS");
        intern.setPaysId(EG);
        fails(() -> service.hrQuestionnaire(50L), ErrorCode.INTERN_NOT_FOUND);
        intern.setPaysId(TN);
        assertThat(service.hrQuestionnaire(50L).setId()).isNull();
        fails(() -> service.hrQuestionnaire(51L), ErrorCode.INTERNSHIP_NOT_FOUND);
    }

    void hrSet() {
        when(setRepo.findByAudienceAndActiveTrue(QuestionAudience.HR)).thenReturn(List.of(
                InternQuestionSet.builder().id(6L).audience(QuestionAudience.HR).label("Clôture RH").active(true).build()));
        when(questionRepo.findBySetIdOrderBySortOrderAscIdAsc(6L)).thenReturn(List.of(
                question(60L, 6L, 1, "Bilan", QuestionKind.TEXT, null, true),
                question(61L, 6L, 2, "Embauche ?", QuestionKind.YES_NO, null, false)));
    }

    // ── 8. réponses RH ──
    @Test void saveHrAnswers_noQuestionnaire_returnsFalse_andKeepsPreviousAnswers() {
        assertThat(service.saveHrAnswers(stage, List.of(), ME)).isFalse();
        verify(answerRepo, never()).deleteByInternshipIdAndAudience(any(), any());
        verify(answerRepo, never()).save(any());
    }

    @Test void saveHrAnswers_missingRequired_is400_andDeletesNothing() {
        hrSet();
        fails(() -> service.saveHrAnswers(stage, List.of(new AnswerRequest(61L, null, 1)), ME), ErrorCode.INTERN_QUESTIONNAIRE_INCOMPLETE);
        verify(answerRepo, never()).deleteByInternshipIdAndAudience(any(), any());
        verify(answerRepo, never()).save(any());
    }

    @Test void saveHrAnswers_replacesPreviousHrAnswers() {
        hrSet();
        assertThat(service.saveHrAnswers(stage, List.of(new AnswerRequest(60L, " Très bien ", null), new AnswerRequest(61L, null, 1)), ME))
                .isTrue();
        InOrder order = inOrder(answerRepo);
        order.verify(answerRepo).deleteByInternshipIdAndAudience(50L, QuestionAudience.HR);
        ArgumentCaptor<InternQuestionAnswer> c = ArgumentCaptor.forClass(InternQuestionAnswer.class);
        order.verify(answerRepo, times(2)).save(c.capture());
        InternQuestionAnswer first = c.getAllValues().get(0);
        assertThat(first.getQuestionId()).isEqualTo(60L);
        assertThat(first.getQuestionLabel()).isEqualTo("Bilan");
        assertThat(first.getKind()).isEqualTo(QuestionKind.TEXT);
        assertThat(first.getSortOrder()).isEqualTo(1);
        assertThat(first.getAnswerText()).isEqualTo("Très bien");
        assertThat(first.getMeetingId()).isNull();
        assertThat(first.getAnsweredBy()).isEqualTo(ME);
        assertThat(first.getAudience()).isEqualTo(QuestionAudience.HR);
        assertThat(first.getInternshipId()).isEqualTo(50L);
        assertThat(c.getAllValues().get(1).getAnswerNumber()).isEqualTo(1);
    }

    // ── 9. réponses encadrant ──
    @Test void saveSupervisorAnswers_storesTheMeetingId() {
        when(setRepo.findByAudienceAndActiveTrue(QuestionAudience.SUPERVISOR)).thenReturn(List.of(
                InternQuestionSet.builder().id(4L).audience(QuestionAudience.SUPERVISOR).typeValueId(PFE).label("PFE").active(true).build()));
        when(questionRepo.findBySetIdOrderBySortOrderAscIdAsc(4L)).thenReturn(List.of(
                question(40L, 4L, 1, "Autonomie", QuestionKind.RATING_1_5, null, true)));
        InternshipMeeting m = InternshipMeeting.builder().id(77L).build();
        service.saveSupervisorAnswers(stage, m, List.of(new AnswerRequest(40L, null, 4)), 20L);
        ArgumentCaptor<InternQuestionAnswer> c = ArgumentCaptor.forClass(InternQuestionAnswer.class);
        verify(answerRepo).save(c.capture());
        assertThat(c.getValue().getMeetingId()).isEqualTo(77L);
        assertThat(c.getValue().getAudience()).isEqualTo(QuestionAudience.SUPERVISOR);
        assertThat(c.getValue().getAnswerNumber()).isEqualTo(4);
        assertThat(c.getValue().getAnsweredBy()).isEqualTo(20L);
        verify(answerRepo).deleteByInternshipIdAndAudience(50L, QuestionAudience.SUPERVISOR);   // remplace, sans doublon
    }

    @Test void saveSupervisorAnswers_invalid_deletesNothing() {
        when(setRepo.findByAudienceAndActiveTrue(QuestionAudience.SUPERVISOR)).thenReturn(List.of(
                InternQuestionSet.builder().id(4L).audience(QuestionAudience.SUPERVISOR).label("PFE").active(true).build()));
        when(questionRepo.findBySetIdOrderBySortOrderAscIdAsc(4L)).thenReturn(List.of(
                question(40L, 4L, 1, "Autonomie", QuestionKind.RATING_1_5, null, true)));
        fails(() -> service.saveSupervisorAnswers(stage, InternshipMeeting.builder().id(77L).build(), List.of(), 20L),
                ErrorCode.INTERN_QUESTIONNAIRE_INCOMPLETE);
        verify(answerRepo, never()).deleteByInternshipIdAndAudience(any(), any());
    }

    @Test void missingSupervisorAnswers_mostSpecificSetWithARequiredQuestion_andNoAnswer() {
        InternQuestionSet all = InternQuestionSet.builder().id(1L).audience(QuestionAudience.SUPERVISOR).label("Tous").active(true).build();
        InternQuestionSet pfeOptional = InternQuestionSet.builder().id(4L).audience(QuestionAudience.SUPERVISOR).typeValueId(PFE)
                .label("PFE").active(true).build();
        when(setRepo.findByAudienceAndActiveTrue(QuestionAudience.SUPERVISOR)).thenReturn(List.of(all, pfeOptional));
        when(questionRepo.findBySetIdInOrderBySetIdAscSortOrderAscIdAsc(any())).thenReturn(List.of(
                question(10L, 1L, 1, "Bilan", QuestionKind.TEXT, null, true),
                question(40L, 4L, 1, "Remarque", QuestionKind.TEXT, null, false)));
        Internship pfe = stage;                                                                      // jeu 4 : tout facultatif
        Internship other = Internship.builder().id(51L).typeValueId(8L).build();                     // jeu 1 : obligatoire
        Internship answered = Internship.builder().id(52L).typeValueId(8L).build();
        when(answerRepo.findInternshipIdsWithAnswers(any(), eq(QuestionAudience.SUPERVISOR))).thenReturn(List.of(52L));
        assertThat(service.missingSupervisorAnswers(List.of(pfe, other, answered))).containsExactly(51L);
        verify(answerRepo).findInternshipIdsWithAnswers(List.of(51L, 52L), QuestionAudience.SUPERVISOR);
        assertThat(service.missingSupervisorAnswers(List.of())).isEmpty();
    }

    @Test void create_concurrentTwin_uniqueIndexViolation_is409() {
        doThrow(new org.springframework.dao.DataIntegrityViolationException("UX_InternQuestionSets_Active")).when(setRepo).saveAndFlush(any());
        fails(() -> service.create(req(QuestionAudience.SUPERVISOR, PFE, null, "X", true, THREE), ME), ErrorCode.INTERN_QUESTION_SET_CONFLICT);
        verify(questionRepo, never()).save(any());
    }

    @Test void saveSupervisorAnswers_noQuestionnaire_storesNothing() {
        service.saveSupervisorAnswers(stage, InternshipMeeting.builder().id(77L).build(), null, 20L);
        verify(answerRepo, never()).save(any());
    }

    // ── 10. lecture des réponses ──
    @Test void answers_splitsSupervisorAndHr_withNames() {
        as("RH_VIEW_INTERNS");
        OffsetDateTime at = OffsetDateTime.parse("2027-03-31T10:00:00Z");
        when(answerRepo.findByInternshipIdOrderByAudienceAscSortOrderAscIdAsc(50L)).thenReturn(List.of(
                InternQuestionAnswer.builder().id(1L).internshipId(50L).audience(QuestionAudience.HR).questionId(60L)
                        .questionLabel("Bilan").kind(QuestionKind.TEXT).sortOrder(1).answerText("OK").answeredBy(ME).answeredAt(at).build(),
                InternQuestionAnswer.builder().id(2L).internshipId(50L).audience(QuestionAudience.SUPERVISOR).questionId(null)
                        .questionLabel("Autonomie").kind(QuestionKind.RATING_1_5).sortOrder(1).answerNumber(4).meetingId(77L)
                        .answeredBy(ME).answeredAt(at).build()));
        InternshipQuestionnairesDto dto = service.answers(50L);
        assertThat(dto.supervisor()).extracting(AnswerDto::questionLabel).containsExactly("Autonomie");
        assertThat(dto.supervisor().get(0).meetingId()).isEqualTo(77L);
        assertThat(dto.supervisor().get(0).number()).isEqualTo(4);
        assertThat(dto.hr()).extracting(AnswerDto::text).containsExactly("OK");
        assertThat(dto.hr().get(0).answeredByName()).isEqualTo("Rania RH");

        as("SOMETHING_ELSE");
        fails(() -> service.answers(50L), ErrorCode.FORBIDDEN);
        as("RH_VIEW_INTERNS");
        intern.setPaysId(EG);
        fails(() -> service.answers(50L), ErrorCode.INTERN_NOT_FOUND);
    }
}
