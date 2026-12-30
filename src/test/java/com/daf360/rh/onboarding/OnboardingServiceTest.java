package com.daf360.rh.onboarding;

import com.daf360.rh.config.AppProperties;
import com.daf360.rh.domain.Candidate;
import com.daf360.rh.domain.EmployeeProfile;
import com.daf360.rh.domain.ItProvisioning;
import com.daf360.rh.domain.enums.CandidateStatus;
import com.daf360.rh.domain.enums.ItProvisioningStatus;
import com.daf360.rh.dto.onboarding.CompleteProfileRequest;
import com.daf360.rh.dto.onboarding.CompletionResult;
import com.daf360.rh.dto.onboarding.SaveDraftRequest;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.repository.CandidateRepository;
import com.daf360.rh.repository.EmployeeProfileRepository;
import com.daf360.rh.repository.ItProvisioningRepository;
import com.daf360.rh.repository.WorkingTimeRegimeRepository;
import com.daf360.rh.service.AuditService;
import com.daf360.rh.service.MailService;
import com.daf360.rh.service.OnboardingService;
import com.daf360.rh.service.WorkflowInstanceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OnboardingServiceTest {

    @Mock CandidateRepository        candidateRepo;
    @Mock ItProvisioningRepository   itProvRepo;
    @Mock EmployeeProfileRepository  profileRepo;
    @Mock WorkingTimeRegimeRepository regimeRepo;
    @Mock WorkflowInstanceService    workflowInstanceService;
    @Mock MailService                mailService;
    @Mock AuditService               auditService;
    @Mock AppProperties              appProperties;
    @Mock JdbcTemplate               jdbc;
    @Mock ObjectMapper               objectMapper;
    @Mock com.daf360.rh.notification.NotificationRoutingService notificationRoutingService;
    @Mock com.daf360.rh.lists.ContractTypeRefs contractTypeRefs;
    @Mock com.daf360.rh.service.EmployeeRegimeAssignmentService regimeAssignments;
    @Mock com.daf360.rh.lifecycle.ContractTypeBridge contractTypeBridge;
    // Collaborators added to OnboardingService after this test was written (tenant scope,
    // référentiels, documents, post-commit side effects) — unmocked they were null → NPE.
    @Mock com.daf360.rh.security.TenantService tenantService;
    @Mock com.daf360.rh.repository.GradeRepository        gradeRepo;
    @Mock com.daf360.rh.repository.DisciplineRepository   disciplineRepo;
    @Mock com.daf360.rh.repository.NogLevelRepository     nogLevelRepo;
    @Mock com.daf360.rh.repository.HrDepartmentRepository deptRepo;
    @Mock com.daf360.rh.repository.NationalityRepository  natRepo;
    @Mock com.daf360.rh.repository.BankRepository         bankRepo;
    @Mock com.daf360.rh.service.EmployeeDocumentService   documentService;
    @Mock com.daf360.rh.service.OnboardingSideEffects     sideEffects;
    @Mock com.daf360.rh.service.CandidateCvHandover       cvHandover;   // V166
    @Mock com.daf360.rh.service.HiringSalaryTransfer      hiringSalary;

    @InjectMocks OnboardingService service;

    /** Callers see every country unless a test says otherwise (country checks, permissions review RH-013 / RH-015). */
    @org.junit.jupiter.api.BeforeEach
    void allCountries() {
        lenient().when(tenantService.getPaysScope())
                .thenReturn(new com.daf360.rh.security.PaysScopeContext.Scope(true, java.util.Set.of()));
    }

    static final Long HR_ID        = 99L;
    static final Long CANDIDATE_ID = 20L;
    static final Long PAYS_ID      = 1L;
    static final Long PROV_ID      = 10L;
    static final Long USER_ID      = 200L;
    static final Long PROFILE_ID   = 300L;

    // ── Fixtures ──────────────────────────────────────────────────────────────

    private Candidate candidateInEmailReceived() {
        return Candidate.builder()
                .id(CANDIDATE_ID)
                .paysId(PAYS_ID)
                .firstName("Alice")
                .lastName("Martin")
                .emailPersonal("alice.martin@example.com")
                .status(CandidateStatus.EMAIL_RECEIVED)
                .createdBy(HR_ID)
                .createdAt(OffsetDateTime.now())
                .updatedAt(OffsetDateTime.now())
                .build();
    }

    private Candidate candidateInHrInProgress() {
        return Candidate.builder()
                .id(CANDIDATE_ID)
                .paysId(PAYS_ID)
                .firstName("Alice")
                .lastName("Martin")
                .emailPersonal("alice.martin@example.com")
                .status(CandidateStatus.HR_IN_PROGRESS)
                .createdBy(HR_ID)
                .createdAt(OffsetDateTime.now())
                .updatedAt(OffsetDateTime.now())
                .build();
    }

    private ItProvisioning provisioningWithUser() {
        return ItProvisioning.builder()
                .id(PROV_ID)
                .candidateId(CANDIDATE_ID)
                .userId(USER_ID)
                .ms365Email("alice@itec.com")
                .status(ItProvisioningStatus.EMAIL_CREATED)
                // hardware columns moved to it_assets table (V23 migration)
                .licenseOffice365(false)
                .licenseAutocad(false)
                .licenseRevit(false)
                .licenseAutodesk(false)
                .licenseKaspersky(false)
                .adAccountCreated(false)
                .createdAt(OffsetDateTime.now())
                .updatedAt(OffsetDateTime.now())
                .build();
    }

    private CompleteProfileRequest minimalCompleteProfileRequest() {
        CompleteProfileRequest dto = new CompleteProfileRequest();
        dto.setHireDate(LocalDate.now());
        dto.setContractType("PERMANENT");
        dto.setIsOnProbation(false);
        // grade/discipline/department are FK IDs after V23 — left null in unit test
        // (HR sets them via PATCH /api/hr/profiles/{id} with gradeId/disciplineId/departmentId)
        dto.setRib("TN123");
        dto.setRegimeTemplateId(1L);
        dto.setCnssNumber("CN001");
        return dto;
    }

    // ── Test 1: completeEmployeeProfile_success_profileCreated ───────────────

    @Test
    void completeEmployeeProfile_signedContractStartsTheContract() {
        CompleteProfileRequest dto = minimalCompleteProfileRequest();
        dto.setContractDocumentUrl("/files/candidates/20/contrat.pdf");
        dto.setContractDocumentName("contrat.pdf");
        EmployeeProfile saved = EmployeeProfile.builder().id(PROFILE_ID).userId(USER_ID).paysId(PAYS_ID)
                .candidateId(CANDIDATE_ID).deleted(false).onboardingCompleted(false).build();
        when(candidateRepo.findById(CANDIDATE_ID)).thenReturn(Optional.of(candidateInEmailReceived()));
        when(itProvRepo.findByCandidateId(CANDIDATE_ID)).thenReturn(Optional.of(provisioningWithUser()));
        when(profileRepo.findByCandidateId(CANDIDATE_ID)).thenReturn(Optional.empty());
        when(profileRepo.save(any(EmployeeProfile.class))).thenReturn(saved);
        lenient().when(appProperties.getPortalUrl()).thenReturn("http://localhost:8080");
        when(sideEffects.createContract(any(), any(), eq(HR_ID))).thenReturn(
                com.daf360.rh.dto.lifecycle.ContractDetailDto.builder()
                        .id(70L).currentStatusCode("RECRUTEMENT").awaitingSignature(true).build());
        when(sideEffects.linkContractDocument(PROFILE_ID, "/files/candidates/20/contrat.pdf", "contrat.pdf", HR_ID))
                .thenReturn(900L);
        when(sideEffects.signContract(70L, 900L, HR_ID)).thenReturn(
                com.daf360.rh.dto.lifecycle.ContractDetailDto.builder()
                        .id(70L).currentStatusCode("PERIODE_ESSAI").build());

        CompletionResult result = service.completeEmployeeProfile(CANDIDATE_ID, dto, HR_ID);

        assertThat(result.getContractStatusCode()).isEqualTo("PERIODE_ESSAI");
        assertThat(result.isContractAwaitingSignature()).isFalse();
    }

    @Test
    void completeEmployeeProfile_success_profileCreated() {
        Candidate candidate = candidateInEmailReceived();
        ItProvisioning prov = provisioningWithUser();
        CompleteProfileRequest dto = minimalCompleteProfileRequest();

        EmployeeProfile savedProfile = EmployeeProfile.builder()
                .id(PROFILE_ID)
                .userId(USER_ID)
                .paysId(PAYS_ID)
                .candidateId(CANDIDATE_ID)
                .deleted(false)
                .onboardingCompleted(false)
                .build();

        when(candidateRepo.findById(CANDIDATE_ID)).thenReturn(Optional.of(candidate));
        when(itProvRepo.findByCandidateId(CANDIDATE_ID)).thenReturn(Optional.of(prov));
        when(profileRepo.findByCandidateId(CANDIDATE_ID)).thenReturn(Optional.empty());
        when(profileRepo.save(any(EmployeeProfile.class))).thenReturn(savedProfile);
        when(candidateRepo.save(any(Candidate.class))).thenReturn(candidate);
        when(workflowInstanceService.createOnboardingInstance(
                eq(PROFILE_ID), eq(HR_ID), eq(PAYS_ID), any())).thenReturn(50L);
        when(appProperties.getPortalUrl()).thenReturn("http://localhost:8080");

        when(sideEffects.createContract(any(), any(), eq(HR_ID))).thenReturn(
                com.daf360.rh.dto.lifecycle.ContractDetailDto.builder().id(70L).currentStatusCode("ACTIF").build());

        when(hiringSalary.transfer(any(), eq(CANDIDATE_ID), any(), eq(HR_ID))).thenReturn("SAVED");

        CompletionResult result = service.completeEmployeeProfile(CANDIDATE_ID, dto, HR_ID);

        assertThat(result.getPayrollSalaryStatus()).isEqualTo("SAVED");
        assertThat(result.getEmployeeProfileId()).isEqualTo(PROFILE_ID);
        assertThat(result.getUserId()).isEqualTo(USER_ID);
        assertThat(result.getWorkflowInstanceId()).isEqualTo(50L);
        assertThat(result.getContractId()).isEqualTo(70L);
        assertThat(result.getContractStatusCode()).isEqualTo("ACTIF");

        verify(candidateRepo).save(any(Candidate.class));
        verify(workflowInstanceService).createOnboardingInstance(
                eq(PROFILE_ID), eq(HR_ID), eq(PAYS_ID), any());
        verify(mailService).sendWelcomeEmail(
                eq("alice@itec.com"), eq("Alice"), eq("alice@itec.com"), anyString());
        verify(auditService).log(
                eq(HR_ID.toString()),
                eq("COMPLETE_ONBOARDING_PROFILE"),
                eq("EMPLOYEE_PROFILE"),
                eq(PROFILE_ID),
                any(),
                any());
        // Notifications dispatched via NotificationRoutingService (async) — not via direct jdbc
        verify(notificationRoutingService, atLeastOnce()).resolveAndDispatch(any());
        // The regime step goes through the dated-assignment service (V127), never straight
        // into a personal override.
        verify(regimeAssignments).recordOnboardingChoice(
                eq(savedProfile), eq(dto.getRegimeTemplateId()), any(), eq(HR_ID));
    }

    // ── Test 1b: a contract that would be refused stops the onboarding before any write ──

    @Test
    void completeEmployeeProfile_contractRefused_nothingSaved() {
        when(candidateRepo.findById(CANDIDATE_ID)).thenReturn(Optional.of(candidateInEmailReceived()));
        when(itProvRepo.findByCandidateId(CANDIDATE_ID)).thenReturn(Optional.of(provisioningWithUser()));
        when(profileRepo.findByCandidateId(CANDIDATE_ID)).thenReturn(Optional.empty());
        doThrow(new com.daf360.rh.exception.BusinessRuleException("D3-98", "La référence ANETI est obligatoire"))
                .when(sideEffects).checkContract(any(), any());

        assertThatThrownBy(() ->
                service.completeEmployeeProfile(CANDIDATE_ID, minimalCompleteProfileRequest(), HR_ID))
                .hasMessageContaining("ANETI");

        verify(profileRepo, never()).save(any());
        verify(candidateRepo, never()).save(any());
    }

    // ── Test 2: completeEmployeeProfile_candidateStatusHired_throwsStatusInvalid

    @Test
    void completeEmployeeProfile_candidateStatusHired_throwsStatusInvalid() {
        Candidate candidate = candidateInEmailReceived();
        candidate.setStatus(CandidateStatus.HIRED);

        when(candidateRepo.findById(CANDIDATE_ID)).thenReturn(Optional.of(candidate));

        assertThatThrownBy(() ->
                service.completeEmployeeProfile(CANDIDATE_ID, minimalCompleteProfileRequest(), HR_ID))
                .isInstanceOf(AppException.class)
                .satisfies(ex -> assertThat(((AppException) ex).getErrorCode())
                        .isEqualTo(ErrorCode.ONBOARDING_STATUS_INVALID));

        verify(profileRepo, never()).save(any());
    }

    // ── Test 3: completeEmployeeProfile_provisioningUserIdNull_throwsMissingUser

    @Test
    void completeEmployeeProfile_provisioningUserIdNull_throwsMissingUser() {
        Candidate candidate = candidateInEmailReceived();
        ItProvisioning provNoUser = provisioningWithUser();
        provNoUser.setUserId(null);

        when(candidateRepo.findById(CANDIDATE_ID)).thenReturn(Optional.of(candidate));
        when(itProvRepo.findByCandidateId(CANDIDATE_ID)).thenReturn(Optional.of(provNoUser));

        assertThatThrownBy(() ->
                service.completeEmployeeProfile(CANDIDATE_ID, minimalCompleteProfileRequest(), HR_ID))
                .isInstanceOf(AppException.class)
                .satisfies(ex -> assertThat(((AppException) ex).getErrorCode())
                        .isEqualTo(ErrorCode.ONBOARDING_USER_NOT_CREATED));

        verify(profileRepo, never()).save(any());
    }

    // ── Test 4: completeEmployeeProfile_draftDeletedAfterCompletion ──────────

    @Test
    void completeEmployeeProfile_draftDeletedAfterCompletion() {
        Candidate candidate = candidateInEmailReceived();
        ItProvisioning prov = provisioningWithUser();
        CompleteProfileRequest dto = minimalCompleteProfileRequest();

        EmployeeProfile savedProfile = EmployeeProfile.builder()
                .id(PROFILE_ID)
                .userId(USER_ID)
                .paysId(PAYS_ID)
                .candidateId(CANDIDATE_ID)
                .deleted(false)
                .onboardingCompleted(false)
                .build();

        when(candidateRepo.findById(CANDIDATE_ID)).thenReturn(Optional.of(candidate));
        when(itProvRepo.findByCandidateId(CANDIDATE_ID)).thenReturn(Optional.of(prov));
        when(profileRepo.findByCandidateId(CANDIDATE_ID)).thenReturn(Optional.empty());
        when(profileRepo.save(any(EmployeeProfile.class))).thenReturn(savedProfile);
        when(candidateRepo.save(any(Candidate.class))).thenReturn(candidate);
        when(workflowInstanceService.createOnboardingInstance(any(), any(), any(), any())).thenReturn(50L);
        when(appProperties.getPortalUrl()).thenReturn("http://localhost:8080");

        service.completeEmployeeProfile(CANDIDATE_ID, dto, HR_ID);

        verify(jdbc).update(contains("onboarding_drafts"), eq(CANDIDATE_ID));
    }

    // ── Test 5: saveDraft_upsertAndStatusUpdate ───────────────────────────────

    @Test
    void saveDraft_upsertAndStatusUpdate() throws Exception {
        Candidate candidate = candidateInEmailReceived();

        when(candidateRepo.findById(CANDIDATE_ID)).thenReturn(Optional.of(candidate));
        when(itProvRepo.findByCandidateId(CANDIDATE_ID)).thenReturn(Optional.of(provisioningWithUser()));
        when(jdbc.queryForObject(
                contains("COUNT(*)"), eq(Integer.class), eq(CANDIDATE_ID)))
                .thenReturn(0);
        when(objectMapper.writeValueAsString(any())).thenReturn("{}");
        when(candidateRepo.save(any(Candidate.class))).thenReturn(candidate);

        service.saveDraft(CANDIDATE_ID, new SaveDraftRequest(), HR_ID);

        verify(jdbc).update(contains("INSERT INTO [dbo].[onboarding_drafts]"), any(), any(), any());
        verify(candidateRepo).save(argThat(c -> c.getStatus() == CandidateStatus.HR_IN_PROGRESS));
    }

    // ── Test 6: saveDraft_candidateAlreadyHrInProgress_noStatusChange ─────────

    @Test
    void saveDraft_candidateAlreadyHrInProgress_noStatusChange() throws Exception {
        Candidate candidate = candidateInHrInProgress();

        when(candidateRepo.findById(CANDIDATE_ID)).thenReturn(Optional.of(candidate));
        when(itProvRepo.findByCandidateId(CANDIDATE_ID)).thenReturn(Optional.of(provisioningWithUser()));
        when(jdbc.queryForObject(
                contains("COUNT(*)"), eq(Integer.class), eq(CANDIDATE_ID)))
                .thenReturn(0);
        when(objectMapper.writeValueAsString(any())).thenReturn("{}");
        when(candidateRepo.save(any(Candidate.class))).thenReturn(candidate);

        assertThatNoException().isThrownBy(() ->
                service.saveDraft(CANDIDATE_ID, new SaveDraftRequest(), HR_ID));
    }

    // ── IT gate (V163) ────────────────────────────────────────────────────────

    private ItProvisioning provisioningWithoutEmail() {
        ItProvisioning prov = provisioningWithUser();
        prov.setUserId(null);
        prov.setMs365Email(null);
        prov.setStatus(ItProvisioningStatus.IN_PROGRESS);
        return prov;
    }

    @Test
    void saveDraft_itEmailNotAssigned_blocked() {
        when(candidateRepo.findById(CANDIDATE_ID)).thenReturn(Optional.of(candidateInHrInProgress()));
        when(itProvRepo.findByCandidateId(CANDIDATE_ID)).thenReturn(Optional.of(provisioningWithoutEmail()));

        assertThatThrownBy(() -> service.saveDraft(CANDIDATE_ID, new SaveDraftRequest(), HR_ID))
                .isInstanceOf(AppException.class)
                .satisfies(ex -> assertThat(((AppException) ex).getErrorCode())
                        .isEqualTo(ErrorCode.ONBOARDING_IT_NOT_READY));

        verify(jdbc, never()).update(contains("onboarding_drafts"), any(), any(), any());
        verify(candidateRepo, never()).save(any());
    }

    @Test
    void saveDraft_noItFileAtAll_blocked() {
        when(candidateRepo.findById(CANDIDATE_ID)).thenReturn(Optional.of(candidateInHrInProgress()));
        when(itProvRepo.findByCandidateId(CANDIDATE_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.saveDraft(CANDIDATE_ID, new SaveDraftRequest(), HR_ID))
                .isInstanceOf(AppException.class)
                .satisfies(ex -> assertThat(((AppException) ex).getErrorCode())
                        .isEqualTo(ErrorCode.ONBOARDING_IT_NOT_READY));
    }

    @Test
    void remindIt_itPending_dispatchesReminderAndLogs() {
        ItProvisioning prov = provisioningWithoutEmail();
        when(candidateRepo.findById(CANDIDATE_ID)).thenReturn(Optional.of(candidateInHrInProgress()));
        when(itProvRepo.findByCandidateId(CANDIDATE_ID)).thenReturn(Optional.of(prov));
        when(jdbc.update(contains("last_reminder_at"), eq(HR_ID), eq(PROV_ID), anyInt())).thenReturn(1);

        var result = service.remindIt(CANDIDATE_ID, HR_ID);

        assertThat(result).containsKeys("itReminderLastSentAt", "itReminderNextAllowedAt");
        verify(notificationRoutingService).resolveAndDispatch(argThat(ctx ->
                "IT_PROVISIONING_REMINDER".equals(ctx.getEventCode())
                        && PROV_ID.equals(ctx.getEntityId())
                        && HR_ID.equals(ctx.getActorUserId())));
        verify(auditService).log(eq(HR_ID.toString()), eq("REMIND_IT_PROVISIONING"),
                eq("IT_PROVISIONING"), eq(PROV_ID), isNull(), isNull());
    }

    @Test
    void remindIt_withinCooldown_tooSoon_noNotification() {
        when(candidateRepo.findById(CANDIDATE_ID)).thenReturn(Optional.of(candidateInHrInProgress()));
        when(itProvRepo.findByCandidateId(CANDIDATE_ID)).thenReturn(Optional.of(provisioningWithoutEmail()));
        when(jdbc.update(contains("last_reminder_at"), eq(HR_ID), eq(PROV_ID), anyInt())).thenReturn(0);

        assertThatThrownBy(() -> service.remindIt(CANDIDATE_ID, HR_ID))
                .isInstanceOf(AppException.class)
                .satisfies(ex -> assertThat(((AppException) ex).getErrorCode())
                        .isEqualTo(ErrorCode.ONBOARDING_IT_REMINDER_TOO_SOON));

        verify(notificationRoutingService, never()).resolveAndDispatch(any());
        verify(auditService, never()).log(any(), eq("REMIND_IT_PROVISIONING"), any(), any(), any(), any());
    }

    @Test
    void remindIt_emailAlreadyAssigned_refused() {
        when(candidateRepo.findById(CANDIDATE_ID)).thenReturn(Optional.of(candidateInHrInProgress()));
        when(itProvRepo.findByCandidateId(CANDIDATE_ID)).thenReturn(Optional.of(provisioningWithUser()));

        assertThatThrownBy(() -> service.remindIt(CANDIDATE_ID, HR_ID))
                .isInstanceOf(AppException.class)
                .satisfies(ex -> assertThat(((AppException) ex).getErrorCode())
                        .isEqualTo(ErrorCode.ONBOARDING_IT_ALREADY_READY));

        verify(notificationRoutingService, never()).resolveAndDispatch(any());
    }

    // ── Test 7: completeEmployeeProfile_mailFailure_doesNotFailRequest ────────

    @Test
    void completeEmployeeProfile_mailFailure_doesNotFailRequest() {
        Candidate candidate = candidateInEmailReceived();
        ItProvisioning prov = provisioningWithUser();
        CompleteProfileRequest dto = minimalCompleteProfileRequest();

        EmployeeProfile savedProfile = EmployeeProfile.builder()
                .id(PROFILE_ID)
                .userId(USER_ID)
                .paysId(PAYS_ID)
                .candidateId(CANDIDATE_ID)
                .deleted(false)
                .onboardingCompleted(false)
                .build();

        when(candidateRepo.findById(CANDIDATE_ID)).thenReturn(Optional.of(candidate));
        when(itProvRepo.findByCandidateId(CANDIDATE_ID)).thenReturn(Optional.of(prov));
        when(profileRepo.findByCandidateId(CANDIDATE_ID)).thenReturn(Optional.empty());
        when(profileRepo.save(any(EmployeeProfile.class))).thenReturn(savedProfile);
        when(candidateRepo.save(any(Candidate.class))).thenReturn(candidate);
        when(workflowInstanceService.createOnboardingInstance(any(), any(), any(), any())).thenReturn(50L);
        when(appProperties.getPortalUrl()).thenReturn("http://localhost:8080");
        doThrow(new RuntimeException("SMTP timeout"))
                .when(mailService).sendWelcomeEmail(anyString(), anyString(), anyString(), anyString());

        CompletionResult result = service.completeEmployeeProfile(CANDIDATE_ID, dto, HR_ID);

        assertThat(result).isNotNull();
        assertThat(result.getEmployeeProfileId()).isEqualTo(PROFILE_ID);
    }
}
