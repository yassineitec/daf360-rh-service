package com.daf360.rh.internship;

import com.daf360.rh.domain.Intern;
import com.daf360.rh.domain.Internship;
import com.daf360.rh.domain.InternshipHistory;
import com.daf360.rh.domain.enums.InternshipEvent;
import com.daf360.rh.domain.enums.InternshipManualStatus;
import com.daf360.rh.dto.internship.CreateInternRequest;
import com.daf360.rh.dto.internship.InternIdentityRequest;
import com.daf360.rh.dto.internship.InternshipRequest;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.repository.InternRepository;
import com.daf360.rh.repository.InternshipHistoryRepository;
import com.daf360.rh.repository.InternshipRepository;
import com.daf360.rh.security.TenantContext;
import com.daf360.rh.security.TenantService;
import com.daf360.rh.service.InternshipService;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDate;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class InternshipServiceTest {
    static final long TN = 179L, EG = 53L, ME = 10L;
    static final LocalDate TODAY = LocalDate.of(2026, 12, 18);

    InternRepository internRepo = mock(InternRepository.class);
    InternshipRepository internshipRepo = mock(InternshipRepository.class);
    InternRules rules = mock(InternRules.class);
    TenantService tenantService = mock(TenantService.class);
    InternAccess access = new InternAccess(tenantService);
    InternSequenceService sequences = mock(InternSequenceService.class);
    InternshipClock clock = mock(InternshipClock.class);
    InternshipHistoryRepository historyRepo = mock(InternshipHistoryRepository.class);
    InternHistoryWriter history = new InternHistoryWriter(historyRepo);
    InternMapper mapper = mock(InternMapper.class);
    InternLookups lookups = mock(InternLookups.class);
    InternshipCurrency currency = mock(InternshipCurrency.class);
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    com.daf360.rh.service.InternMeetingService meetings = mock(com.daf360.rh.service.InternMeetingService.class);
    com.daf360.rh.service.InternQuestionnaireService questionnaires = mock(com.daf360.rh.service.InternQuestionnaireService.class);
    InternshipService service = new InternshipService(internRepo, internshipRepo, rules, access, sequences, clock,
            history, mapper, lookups, currency, tenantService, jdbc, meetings, questionnaires);

    Intern tnIntern, egIntern, archivedIntern;
    Internship stage;

    @BeforeEach void setUp() {
        as("RH_MANAGE_INTERNS", "RH_SET_INTERNSHIP_END_DATE");
        when(tenantService.allows(TN)).thenReturn(true);
        when(tenantService.allows(EG)).thenReturn(false);
        when(clock.today(any())).thenReturn(TODAY);
        when(sequences.next(InternSequenceService.Kind.INTERN, TN, 2026)).thenReturn("STG-TN-2026-001");
        when(sequences.next(InternSequenceService.Kind.INTERNSHIP, TN, 2026)).thenReturn("ST-TN-2026-001", "ST-TN-2026-002");
        when(internRepo.save(any())).thenAnswer(inv -> { Intern i = inv.getArgument(0); if (i.getId() == null) i.setId(5L); return i; });
        when(internshipRepo.save(any())).thenAnswer(inv -> { Internship s = inv.getArgument(0); if (s.getId() == null) s.setId(50L); return s; });
        when(internshipRepo.findOverlapping(any(), any(), any(), any())).thenReturn(List.of());
        when(lookups.userNames(any())).thenReturn(Map.of(20L, "Ali Encadrant", 21L, "Mona Encadrante"));
        when(lookups.departmentLabels(any())).thenReturn(Map.of());
        when(lookups.listLabels(any())).thenReturn(Map.of());
        // rules (mock) applies the period so that overlap checks see real dates
        when(rules.applyInternship(any(), any(), any())).thenAnswer(inv -> {
            Internship t = inv.getArgument(0);
            InternshipRequest r = inv.getArgument(1);
            if (r != null) { t.setStartDate(r.startDate()); t.setEndDate(r.endDate()); }
            return List.of();
        });

        tnIntern = Intern.builder().id(5L).paysId(TN).matricule("STG-2026-0001").archived(false).build();
        egIntern = Intern.builder().id(6L).paysId(EG).archived(false).build();
        archivedIntern = Intern.builder().id(7L).paysId(TN).archived(true).build();
        when(internRepo.findByIdForUpdate(5L)).thenReturn(Optional.of(tnIntern));
        when(internRepo.findByIdForUpdate(6L)).thenReturn(Optional.of(egIntern));
        when(internRepo.findByIdForUpdate(7L)).thenReturn(Optional.of(archivedIntern));
        when(internRepo.findById(5L)).thenReturn(Optional.of(tnIntern));
        when(internRepo.findById(6L)).thenReturn(Optional.of(egIntern));

        stage = Internship.builder().id(50L).internId(5L).reference("ST-2026-0001")
                .startDate(LocalDate.of(2026, 12, 1)).endDate(LocalDate.of(2027, 1, 31)).closed(false).supervisorUserId(20L).build();
        when(internshipRepo.findByIdForUpdate(50L)).thenReturn(Optional.of(stage));
        when(internshipRepo.findInternIdById(50L)).thenReturn(Optional.of(5L));
    }

    @AfterEach void tearDown() { SecurityContextHolder.clearContext(); TenantContext.clear(); }

    static void as(String... a) { SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("x", null, a)); }

    static InternIdentityRequest identity(Long paysId) {
        return new InternIdentityRequest(paysId, "Ben Ali", "Sami", "20000000", "sami@mail.tn", null, null, null,
                10L, null, "Informatique", 20L, "2026-2027");
    }
    static InternshipRequest req(LocalDate start, LocalDate end) {
        return new InternshipRequest(30L, "Sujet", 3L, 20L, start, end, null, null);
    }

    List<InternshipHistory> events() {
        ArgumentCaptor<InternshipHistory> c = ArgumentCaptor.forClass(InternshipHistory.class);
        verify(historyRepo, atLeast(0)).save(c.capture());
        return c.getAllValues();
    }
    InternshipHistory lastEvent() {
        List<InternshipHistory> all = events();
        assertThat(all).isNotEmpty();
        return all.get(all.size() - 1);
    }

    static void fails(ThrowingCallable call, ErrorCode code) {
        assertThatThrownBy(call).isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(code);
    }
    static void fails(ThrowingCallable call, ErrorCode code, String fragment) {
        assertThatThrownBy(call).isInstanceOf(AppException.class).hasMessageContaining(fragment)
                .extracting("errorCode").isEqualTo(code);
    }

    // ── 1–3 création ──
    @Test void create_defaultsToTheCallerCountry_andNumbersBoth() {
        TenantContext.set(TN);
        service.create(new CreateInternRequest(identity(null), req(LocalDate.of(2027, 2, 1), LocalDate.of(2027, 7, 31))), ME);

        ArgumentCaptor<Intern> ci = ArgumentCaptor.forClass(Intern.class);
        verify(internRepo).save(ci.capture());
        assertThat(ci.getValue().getPaysId()).isEqualTo(TN);
        assertThat(ci.getValue().getMatricule()).isEqualTo("STG-TN-2026-001");
        assertThat(ci.getValue().getCreatedBy()).isEqualTo(ME);
        ArgumentCaptor<Internship> cs = ArgumentCaptor.forClass(Internship.class);
        verify(internshipRepo).save(cs.capture());
        assertThat(cs.getValue().getReference()).isEqualTo("ST-TN-2026-001");
        assertThat(cs.getValue().getInternId()).isEqualTo(5L);
        assertThat(cs.getValue().getCreatedBy()).isEqualTo(ME);
        InternshipHistory h = lastEvent();
        assertThat(h.getEvent()).isEqualTo(InternshipEvent.CREATED);
        assertThat(h.getInternId()).isEqualTo(5L);
        assertThat(h.getInternshipId()).isEqualTo(50L);
        assertThat(h.getActorUserId()).isEqualTo(ME);
        verify(mapper).dossier(5L);
    }

    @Test void create_outOfScopeCountry_isForbidden_andNothingSaved() {
        fails(() -> service.create(new CreateInternRequest(identity(EG), req(LocalDate.of(2027, 2, 1), LocalDate.of(2027, 3, 1))), ME),
                ErrorCode.FORBIDDEN, "Ce pays est hors de votre périmètre");
        verify(internRepo, never()).save(any());
        verify(internshipRepo, never()).save(any());
        verify(sequences, never()).next(any(), any(), anyInt());
    }

    @Test void create_countryWithoutCode_createsNothing() {
        TenantContext.set(TN);
        when(sequences.next(InternSequenceService.Kind.INTERN, TN, 2026))
                .thenThrow(new AppException(ErrorCode.INTERN_PAYS_CODE_MISSING, "code ISO à 2 lettres"));
        fails(() -> service.create(new CreateInternRequest(identity(null), req(LocalDate.of(2027, 2, 1), LocalDate.of(2027, 3, 1))), ME),
                ErrorCode.INTERN_PAYS_CODE_MISSING);
        verify(internRepo, never()).save(any());
        verify(internshipRepo, never()).save(any());
    }

    @Test void create_withoutManage_isForbidden() {
        as("RH_VIEW_INTERNS");
        fails(() -> service.create(new CreateInternRequest(identity(TN), req(LocalDate.of(2027, 2, 1), LocalDate.of(2027, 3, 1))), ME),
                ErrorCode.FORBIDDEN);
        verify(internRepo, never()).save(any());
    }

    @Test void create_missingBlock_isInvalid() {
        fails(() -> service.create(new CreateInternRequest(identity(TN), null), ME), ErrorCode.INTERN_INVALID);
    }

    // ── 4 modification A + B ──
    @Test void updateIntern_archived_isReadOnly() {
        fails(() -> service.updateIntern(7L, identity(null), ME), ErrorCode.INTERN_ARCHIVED);
    }

    @Test void updateIntern_otherCountry_is404() {
        fails(() -> service.updateIntern(6L, identity(null), ME), ErrorCode.INTERN_NOT_FOUND);
    }

    @Test void updateIntern_recordsTheChanges() {
        when(rules.applyIdentity(any(), any())).thenReturn(List.of("Email : a@b.tn → c@d.tn", "Niveau d'études : #20 → #21"));
        when(lookups.listLabels(any())).thenReturn(Map.of(20L, "Licence 3", 21L, "Master 1"));
        service.updateIntern(5L, identity(null), ME);
        InternshipHistory h = lastEvent();
        assertThat(h.getEvent()).isEqualTo(InternshipEvent.INTERN_UPDATED);
        assertThat(h.getInternshipId()).isNull();
        assertThat(h.getDetails()).isEqualTo("Email : a@b.tn → c@d.tn ; Niveau d'études : Licence 3 → Master 1");
        assertThat(tnIntern.getUpdatedBy()).isEqualTo(ME);
    }

    @Test void updateIntern_noChange_noEvent() {
        when(rules.applyIdentity(any(), any())).thenReturn(List.of());
        service.updateIntern(5L, identity(null), ME);
        verify(historyRepo, never()).save(any());
    }

    // ── 5 nouveau stage ──
    @Test void addInternship_numbersAndRecords() {
        sequences = mock(InternSequenceService.class);
        when(sequences.next(InternSequenceService.Kind.INTERNSHIP, TN, 2026)).thenReturn("ST-TN-2026-002");
        service = new InternshipService(internRepo, internshipRepo, rules, access, sequences, clock,
                history, mapper, lookups, currency, tenantService, jdbc, meetings, questionnaires);
        service.addInternship(5L, req(LocalDate.of(2027, 3, 1), LocalDate.of(2027, 6, 30)), ME);
        ArgumentCaptor<Internship> cs = ArgumentCaptor.forClass(Internship.class);
        verify(internshipRepo).save(cs.capture());
        assertThat(cs.getValue().getReference()).isEqualTo("ST-TN-2026-002");
        assertThat(cs.getValue().getInternId()).isEqualTo(5L);
        assertThat(lastEvent().getEvent()).isEqualTo(InternshipEvent.INTERNSHIP_CREATED);
        verify(internshipRepo).findOverlapping(5L, LocalDate.of(2027, 3, 1), LocalDate.of(2027, 6, 30), InternshipRepository.NO_EXCLUSION);
    }

    @Test void addInternship_overlap_is409WithTheOtherStage() {
        when(internshipRepo.findOverlapping(any(), any(), any(), any())).thenReturn(List.of(stage));
        fails(() -> service.addInternship(5L, req(LocalDate.of(2027, 1, 15), LocalDate.of(2027, 3, 1)), ME),
                ErrorCode.INTERNSHIP_OVERLAP, "ST-2026-0001 du 01/12/2026 au 31/01/2027");
        verify(internshipRepo, never()).save(any());
    }

    @Test void addInternship_archived_isReadOnly() {
        fails(() -> service.addInternship(7L, req(LocalDate.of(2027, 3, 1), LocalDate.of(2027, 6, 30)), ME), ErrorCode.INTERN_ARCHIVED);
    }

    // ── 6 modification du stage ──
    @Test void updateInternship_excludesItselfFromOverlap_andRecords() {
        when(rules.applyInternship(any(), any(), any())).thenReturn(List.of("Encadrant : #20 → #21", "Sujet : A → B"));
        service.updateInternship(50L, req(stage.getStartDate(), stage.getEndDate()), ME);
        verify(internshipRepo).findOverlapping(eq(5L), any(), any(), eq(50L));
        InternshipHistory h = lastEvent();
        assertThat(h.getEvent()).isEqualTo(InternshipEvent.UPDATED);
        assertThat(h.getDetails()).isEqualTo("Encadrant : Ali Encadrant → Mona Encadrante ; Sujet : A → B");
        assertThat(stage.getUpdatedBy()).isEqualTo(ME);
    }

    @Test void updateInternship_otherCountry_is404() {
        Internship eg = Internship.builder().id(60L).internId(6L).startDate(TODAY).endDate(TODAY.plusDays(30)).closed(false).build();
        when(internshipRepo.findByIdForUpdate(60L)).thenReturn(Optional.of(eg));
        when(internshipRepo.findInternIdById(60L)).thenReturn(Optional.of(6L));
        fails(() -> service.updateInternship(60L, req(TODAY, TODAY.plusDays(30)), ME), ErrorCode.INTERNSHIP_NOT_FOUND);
    }

    @Test void unknownInternship_is404() {
        when(internshipRepo.findByIdForUpdate(999L)).thenReturn(Optional.empty());
        fails(() -> service.close(999L, List.of(), ME), ErrorCode.INTERNSHIP_NOT_FOUND);
    }

    // ── 7–9 statuts manuels ──
    @Test void suspend_inProgress() {
        service.suspend(50L, "  absence prolongée ", ME);
        assertThat(stage.getManualStatus()).isEqualTo(InternshipManualStatus.SUSPENDED);
        assertThat(stage.getManualStatusReason()).isEqualTo("absence prolongée");
        assertThat(stage.getManualStatusBy()).isEqualTo(ME);
        assertThat(stage.getManualStatusAt()).isNotNull();
        InternshipHistory h = lastEvent();
        assertThat(h.getEvent()).isEqualTo(InternshipEvent.STATUS_MANUAL);
        assertThat(h.getDetails()).isEqualTo("Suspendu — absence prolongée");
    }

    @Test void suspend_requiresAReason() {
        fails(() -> service.suspend(50L, " ", ME), ErrorCode.INTERN_INVALID, "Motif obligatoire");
    }

    @Test void suspend_completed_isInvalid() {
        stage.setClosed(true);
        fails(() -> service.suspend(50L, "x", ME), ErrorCode.INTERNSHIP_INVALID_TRANSITION, "Terminé");
    }

    @Test void cancel_fromSuspended() {
        stage.setManualStatus(InternshipManualStatus.SUSPENDED);
        stage.setManualStatusReason("r");
        service.cancel(50L, "abandon", ME);
        assertThat(stage.getManualStatus()).isEqualTo(InternshipManualStatus.CANCELLED);
        assertThat(lastEvent().getDetails()).isEqualTo("Annulé — abandon");
    }

    @Test void cancel_cancelsFutureMeetings() {
        service.cancel(50L, "abandon", ME);
        verify(meetings).cancelFuture(stage, ME, "stage annulé");
    }

    @Test void suspend_leavesMeetingsAlone() {
        service.suspend(50L, "maladie", ME);
        verifyNoInteractions(meetings);
    }

    @Test void close_cancelsFutureMeetings() {
        service.close(50L, List.of(), ME);
        verify(meetings).cancelFuture(stage, ME, "stage clôturé");
    }

    @Test void supervisorChange_resyncsMeetings() {
        when(rules.applyInternship(any(), any(), any())).thenAnswer(inv -> {
            Internship t = inv.getArgument(0);
            t.setSupervisorUserId(21L);
            return List.of("Encadrant : #20 → #21");
        });
        service.updateInternship(50L, req(stage.getStartDate(), stage.getEndDate()), ME);
        verify(meetings).supervisorChanged(tnIntern, stage, ME);
        verify(meetings, never()).periodChanged(any(), any(), any());
    }

    @Test void sameSupervisor_doesNotResyncMeetings() {
        when(rules.applyInternship(any(), any(), any())).thenReturn(List.of("Sujet : A → B"));
        service.updateInternship(50L, req(stage.getStartDate(), stage.getEndDate()), ME);
        verify(meetings, never()).supervisorChanged(any(), any(), any());
    }

    @Test void periodChange_cancelsMeetingsOutsideTheNewPeriod() {
        service.updateInternship(50L, req(stage.getStartDate(), LocalDate.of(2027, 1, 15)), ME);
        verify(meetings).periodChanged(tnIntern, stage, ME);
    }

    @Test void actualEndDate_cancelsMeetingsOutsideTheNewPeriod() {
        service.setActualEndDate(50L, LocalDate.of(2026, 12, 15), ME);
        verify(meetings).periodChanged(tnIntern, stage, ME);
    }

    @Test void actualEndDate_unchanged_touchesNoMeeting() {
        stage.setActualEndDate(LocalDate.of(2026, 12, 15));
        service.setActualEndDate(50L, LocalDate.of(2026, 12, 15), ME);
        verifyNoInteractions(meetings);
    }

    @Test void close_usesTheInjectableClock() {
        java.time.OffsetDateTime at = java.time.OffsetDateTime.parse("2026-12-18T09:00:00Z");
        when(clock.now()).thenReturn(at);
        service.close(50L, List.of(), ME);
        assertThat(stage.getClosedAt()).isEqualTo(at);
    }

    @Test void cancel_fromCancelled_isInvalid() {
        stage.setManualStatus(InternshipManualStatus.CANCELLED);
        fails(() -> service.cancel(50L, "x", ME), ErrorCode.INTERNSHIP_INVALID_TRANSITION, "Annulé");
    }

    @Test void resume_removesTheManualStatus() {
        stage.setManualStatus(InternshipManualStatus.SUSPENDED);
        stage.setManualStatusReason("r");
        stage.setManualStatusBy(3L);
        service.resume(50L, ME);
        assertThat(stage.getManualStatus()).isNull();
        assertThat(stage.getManualStatusReason()).isNull();
        assertThat(stage.getManualStatusBy()).isNull();
        assertThat(stage.getManualStatusAt()).isNull();
        assertThat(lastEvent().getEvent()).isEqualTo(InternshipEvent.STATUS_MANUAL_REMOVED);
    }

    @Test void resume_withoutManualStatus_isInvalid() {
        fails(() -> service.resume(50L, ME), ErrorCode.INTERNSHIP_INVALID_TRANSITION);
    }

    // ── 10 clôture ──
    @Test void close_andReopen() {
        service.close(50L, List.of(), ME);
        assertThat(stage.getClosed()).isTrue();
        assertThat(stage.getClosedBy()).isEqualTo(ME);
        assertThat(lastEvent().getEvent()).isEqualTo(InternshipEvent.CLOSED);
        service.reopen(50L, ME);
        assertThat(stage.getClosed()).isFalse();
        assertThat(stage.getClosedBy()).isNull();
        assertThat(lastEvent().getEvent()).isEqualTo(InternshipEvent.REOPENED);
    }

    @Test void close_withIncompleteHrQuestionnaire_staysOpen() {
        List<com.daf360.rh.dto.internship.AnswerRequest> answers = List.of(new com.daf360.rh.dto.internship.AnswerRequest(60L, null, null));
        when(questionnaires.saveHrAnswers(stage, answers, ME))
                .thenThrow(new AppException(ErrorCode.INTERN_QUESTIONNAIRE_INCOMPLETE, "Réponses obligatoires manquantes : Bilan"));
        fails(() -> service.close(50L, answers, ME), ErrorCode.INTERN_QUESTIONNAIRE_INCOMPLETE, "Bilan");
        assertThat(stage.getClosed()).isFalse();
        assertThat(events()).extracting(InternshipHistory::getEvent).doesNotContain(InternshipEvent.CLOSED);
        verifyNoInteractions(meetings);
    }

    @Test void close_withHrQuestionnaire_tracesIt() {
        List<com.daf360.rh.dto.internship.AnswerRequest> answers = List.of(new com.daf360.rh.dto.internship.AnswerRequest(60L, "Bien", null));
        when(questionnaires.saveHrAnswers(stage, answers, ME)).thenReturn(true);
        service.close(50L, answers, ME);
        assertThat(stage.getClosed()).isTrue();
        assertThat(events()).extracting(InternshipHistory::getEvent)
                .containsSubsequence(InternshipEvent.CLOSED, InternshipEvent.HR_QUESTIONNAIRE);
    }

    @Test void close_withoutHrQuestionnaire_tracesOnlyTheClosing() {
        service.close(50L, List.of(), ME);
        assertThat(events()).extracting(InternshipHistory::getEvent).doesNotContain(InternshipEvent.HR_QUESTIONNAIRE);
    }

    @Test void close_withManualStatus_orAlreadyClosed_isInvalid() {
        stage.setManualStatus(InternshipManualStatus.SUSPENDED);
        fails(() -> service.close(50L, List.of(), ME), ErrorCode.INTERNSHIP_INVALID_TRANSITION);
        stage.setManualStatus(null);
        stage.setClosed(true);
        fails(() -> service.close(50L, List.of(), ME), ErrorCode.INTERNSHIP_INVALID_TRANSITION);
    }

    @Test void reopen_notClosed_isInvalid() {
        fails(() -> service.reopen(50L, ME), ErrorCode.INTERNSHIP_INVALID_TRANSITION);
    }

    // ── 11 date effective ──
    @Test void actualEndDate_withoutTheCode_isForbidden() {
        as("RH_MANAGE_INTERNS");
        fails(() -> service.setActualEndDate(50L, LocalDate.of(2027, 1, 10), ME), ErrorCode.FORBIDDEN);
    }

    @Test void actualEndDate_beforeStart_isInvalid() {
        fails(() -> service.setActualEndDate(50L, LocalDate.of(2026, 11, 30), ME), ErrorCode.INTERNSHIP_INVALID_PERIOD);
    }

    @Test void actualEndDate_setAndCleared() {
        service.setActualEndDate(50L, LocalDate.of(2026, 12, 15), ME);
        assertThat(stage.getActualEndDate()).isEqualTo(LocalDate.of(2026, 12, 15));
        assertThat(lastEvent().getDetails()).isEqualTo("Date effective de fin : 15/12/2026");
        service.setActualEndDate(50L, null, ME);
        assertThat(stage.getActualEndDate()).isNull();
        assertThat(lastEvent().getEvent()).isEqualTo(InternshipEvent.END_DATE_SET);
        assertThat(lastEvent().getDetails()).isEqualTo("Date effective de fin effacée");
    }

    @Test void actualEndDate_overlappingAnotherStage_is409() {
        when(internshipRepo.findOverlapping(eq(5L), any(), any(), eq(50L))).thenReturn(List.of(
                Internship.builder().id(51L).reference("ST-2026-0009").startDate(LocalDate.of(2027, 2, 1))
                        .endDate(LocalDate.of(2027, 3, 1)).build()));
        fails(() -> service.setActualEndDate(50L, LocalDate.of(2027, 2, 15), ME), ErrorCode.INTERNSHIP_OVERLAP);
    }

    // ── 12 appréciation RH ──
    @Test void hrAppraisal_trimmed_andCleared() {
        service.setHrAppraisal(50L, "  Très bon stage  ", ME);
        assertThat(stage.getHrAppraisal()).isEqualTo("Très bon stage");
        assertThat(stage.getHrAppraisalBy()).isEqualTo(ME);
        assertThat(stage.getHrAppraisalAt()).isNotNull();
        assertThat(lastEvent().getEvent()).isEqualTo(InternshipEvent.HR_APPRAISAL);
        service.setHrAppraisal(50L, "  ", ME);
        assertThat(stage.getHrAppraisal()).isNull();
        assertThat(stage.getHrAppraisalBy()).isNull();
    }

    // ── 13 archivage ──
    @Test void archive_andUnarchive() {
        service.archive(5L, ME);
        assertThat(tnIntern.getArchived()).isTrue();
        assertThat(tnIntern.getArchivedBy()).isEqualTo(ME);
        assertThat(tnIntern.getArchivedAt()).isNotNull();
        assertThat(lastEvent().getEvent()).isEqualTo(InternshipEvent.ARCHIVED);
        fails(() -> service.archive(5L, ME), ErrorCode.INTERNSHIP_INVALID_TRANSITION);
        service.unarchive(5L, ME);
        assertThat(tnIntern.getArchived()).isFalse();
        assertThat(tnIntern.getArchivedBy()).isNull();
        assertThat(lastEvent().getEvent()).isEqualTo(InternshipEvent.UNARCHIVED);
        fails(() -> service.unarchive(5L, ME), ErrorCode.INTERNSHIP_INVALID_TRANSITION);
    }

    @Test void anyWriteOnAnArchivedDossiersInternship_isReadOnly() {
        tnIntern.setArchived(true);
        fails(() -> service.close(50L, List.of(), ME), ErrorCode.INTERN_ARCHIVED);
        fails(() -> service.suspend(50L, "x", ME), ErrorCode.INTERN_ARCHIVED);
        fails(() -> service.setHrAppraisal(50L, "x", ME), ErrorCode.INTERN_ARCHIVED);
        fails(() -> service.setActualEndDate(50L, null, ME), ErrorCode.INTERN_ARCHIVED);
        fails(() -> service.updateInternship(50L, req(stage.getStartDate(), stage.getEndDate()), ME), ErrorCode.INTERN_ARCHIVED);
    }

    // ── lecture ──
    @Test void dossier_requiresReadAndScope() {
        as("RH_SET_INTERNSHIP_END_DATE");
        service.dossier(5L);
        verify(mapper).dossier(5L);
        fails(() -> service.dossier(6L), ErrorCode.INTERN_NOT_FOUND);
        as("RH_VIEW_MISSIONS");
        fails(() -> service.dossier(5L), ErrorCode.FORBIDDEN);
    }

    // ── review fixes ──
    @Test void writes_lockTheFreshInstance_neverAStaleUnlockedOne() {
        Internship stale = Internship.builder().id(50L).internId(5L).reference("ST-2026-0001")
                .startDate(stage.getStartDate()).endDate(stage.getEndDate()).closed(false)
                .supervisorAppraisal("ancienne").build();
        stage.setSupervisorAppraisal("saisie entre-temps par l'encadrant");
        when(internshipRepo.findById(50L)).thenReturn(Optional.of(stale));
        service.setHrAppraisal(50L, "RH", ME);
        verify(internshipRepo, never()).findById(any());
        verify(internshipRepo).save(stage);
        verify(internshipRepo, never()).save(stale);
        assertThat(stage.getSupervisorAppraisal()).isEqualTo("saisie entre-temps par l'encadrant");
        org.mockito.InOrder order = inOrder(internRepo, internshipRepo);
        order.verify(internRepo).findByIdForUpdate(5L);
        order.verify(internshipRepo).findByIdForUpdate(50L);
    }

    @Test void create_withoutAnyCountry_saysTheCountryIsMissing() {
        fails(() -> service.create(new CreateInternRequest(identity(null), req(LocalDate.of(2027, 2, 1), LocalDate.of(2027, 3, 1))), ME),
                ErrorCode.INTERN_INVALID, "Pays du stagiaire obligatoire");
    }

    @Test void blockingEnd_closedEarly_isTheClosingDay() {
        Internship s = Internship.builder().startDate(LocalDate.of(2026, 12, 1)).endDate(LocalDate.of(2027, 1, 31)).closed(true)
                .closedAt(java.time.OffsetDateTime.parse("2026-12-10T15:00:00+01:00")).build();
        assertThat(s.blockingEndDate()).isEqualTo(LocalDate.of(2026, 12, 10));
        s.setActualEndDate(LocalDate.of(2026, 12, 12));
        assertThat(s.blockingEndDate()).isEqualTo(LocalDate.of(2026, 12, 12));
        s.setActualEndDate(null);
        s.setClosed(false);
        assertThat(s.blockingEndDate()).isEqualTo(LocalDate.of(2027, 1, 31));
    }

    @Test void overlapSql_closedUsesClosingDay_cancelledIgnored() {
        assertThat(InternshipRepository.OVERLAP_SQL)
                .contains("COALESCE(s.actual_end_date,")
                .contains("CASE WHEN s.closed = 1 AND s.closed_at IS NOT NULL THEN CAST(s.closed_at AS date) END")
                .contains("s.end_date) >= :from")
                .contains("s.manual_status <> 'CANCELLED'");
    }

    @Test void overlapCheck_ofAClosedInternship_usesItsClosingDay() {
        stage.setClosed(true);
        stage.setClosedAt(java.time.OffsetDateTime.parse("2026-12-10T09:00:00Z"));
        service.updateInternship(50L, req(stage.getStartDate(), stage.getEndDate()), ME);
        verify(internshipRepo).findOverlapping(5L, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 10), 50L);
    }

    @Test void reopen_overlappingAnotherInternship_is409() {
        stage.setClosed(true);
        stage.setClosedAt(java.time.OffsetDateTime.parse("2026-12-10T09:00:00Z"));
        when(internshipRepo.findOverlapping(eq(5L), any(), eq(LocalDate.of(2027, 1, 31)), eq(50L))).thenReturn(List.of(
                Internship.builder().id(51L).reference("ST-2026-0009").startDate(LocalDate.of(2027, 1, 5))
                        .endDate(LocalDate.of(2027, 3, 1)).closed(false).build()));
        fails(() -> service.reopen(50L, ME), ErrorCode.INTERNSHIP_OVERLAP, "ST-2026-0009");
    }

    @Test void cancelled_neverBlocks_andResumeChecksOverlap() {
        stage.setManualStatus(InternshipManualStatus.CANCELLED);
        stage.setManualStatusReason("r");
        service.setActualEndDate(50L, LocalDate.of(2026, 12, 20), ME);
        verify(internshipRepo, never()).findOverlapping(any(), any(), any(), any());
        when(internshipRepo.findOverlapping(eq(5L), any(), any(), eq(50L))).thenReturn(List.of(
                Internship.builder().id(51L).reference("ST-2026-0009").startDate(LocalDate.of(2026, 12, 15))
                        .endDate(LocalDate.of(2027, 3, 1)).closed(false).build()));
        fails(() -> service.resume(50L, ME), ErrorCode.INTERNSHIP_OVERLAP);
    }

    @Test void supervisors_ofTheInternCountry() {
        when(tenantService.getPaysScope()).thenReturn(new com.daf360.rh.security.PaysScopeContext.Scope(false, java.util.Set.of(TN, 70L)));
        service.supervisors(TN);
        verify(jdbc).query(argThat((String sql) -> sql.contains("u.pays_id = 179") && !sql.contains("IN (")),
                any(org.springframework.jdbc.core.RowMapper.class));
        assertThat(service.supervisors(EG)).isEmpty();
        service.supervisors(null);
        verify(jdbc).query(argThat((String sql) -> sql.contains("u.pays_id IN (")), any(org.springframework.jdbc.core.RowMapper.class));
    }
}
