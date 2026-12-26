package com.daf360.rh.lifecycle;

import com.daf360.rh.domain.ContractTypeConfig;
import com.daf360.rh.domain.EmployeeContract;
import com.daf360.rh.domain.EmployeeLifecycleAlert;
import com.daf360.rh.domain.EmployeeProfile;
import com.daf360.rh.dto.lifecycle.*;
import com.daf360.rh.exception.BusinessRuleException;
import com.daf360.rh.notification.NotificationRoutingService;
import com.daf360.rh.notification.NotificationEntityType;
import com.daf360.rh.notification.RoutingContext;
import com.daf360.rh.repository.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.mockito.ArgumentMatchers;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class EmployeeLifecycleServiceTest {

    @Mock EmployeeContractRepository              contractRepo;
    @Mock EmployeeLifecycleTransitionRepository   transitionRepo;
    @Mock EmployeeLifecycleAlertRepository        alertRepo;
    @Mock ContractTypeConfigRepository            configRepo;
    @Mock EmployeeProfileRepository               profileRepo;
    @Mock LifecycleStateMachine                   stateMachine;
    @Mock NotificationRoutingService              notificationRoutingService;
    @Mock EmployeeDocumentRepository              documentRepo;
    @Mock JdbcTemplate                            jdbc;
    @Mock ObjectMapper                            objectMapper;
    /** Stands in for the CONTRACT_TYPE list: a code is stored as is and is its own nature. */
    @Mock com.daf360.rh.lists.ContractTypeRefs     contractTypeRefs;

    @InjectMocks EmployeeLifecycleService service;

    private EmployeeProfile profile;
    private ContractTypeConfig cdiConfig;
    private ContractTypeConfig cddConfig;
    private ContractTypeConfig civpConfig;

    @BeforeEach
    void setup() {
        lenient().when(contractTypeRefs.toStored(anyString(), any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(contractTypeRefs.natureOf(anyString(), any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(configRepo.findForNature(any(), any())).thenCallRealMethod();
        lenient().when(configRepo.findForType(any(), any(), any())).thenCallRealMethod();
        lenient().when(configRepo.findFirstByContractTypeCodeOrderByIdAsc(any())).thenCallRealMethod();

        profile = EmployeeProfile.builder()
            .id(10L)
            .dateOfBirth(LocalDate.of(1990, 1, 1))
            .build();

        cdiConfig = ContractTypeConfig.builder()
            .id(1L).paysId(1L).contractTypeCode("CDI")
            .trialPeriodDaysStandard(30).trialPeriodDaysManager(90)
            .alertDaysBeforeExpiry(30).build();

        cddConfig = ContractTypeConfig.builder()
            .id(2L).paysId(1L).contractTypeCode("CDD")
            .trialPeriodDaysStandard(7)
            .alertDaysBeforeExpiry(30).build();

        civpConfig = ContractTypeConfig.builder()
            .id(3L).paysId(1L).contractTypeCode("CIVP")
            .civpMaxAge(30).civpMaxDurationMonths(12).civpAnetiRequired(true).build();
    }

    /** The document 77 exists and is not deleted. */
    private void signedDocumentExists() {
        when(documentRepo.findById(77L)).thenReturn(Optional.of(
            com.daf360.rh.domain.EmployeeDocument.builder().id(77L).isDeleted(false).build()));
    }

    // ── 1. Create CDI — happy path ────────────────────────────────────────────

    @Test
    void createCDI_validData_setsRecrutementStatus() throws Exception {
        when(profileRepo.findById(10L)).thenReturn(Optional.of(profile));
        when(configRepo.findByPaysIdAndContractTypeCode(1L, "CDI")).thenReturn(Optional.of(cdiConfig));
        when(contractRepo.save(any())).thenAnswer(inv -> {
            EmployeeContract c = inv.getArgument(0);
            c.setId(100L);
            return c;
        });

        CreateContractRequest dto = new CreateContractRequest();
        dto.setEmployeeProfileId(10L);
        dto.setPaysId(1L);
        dto.setContractTypeCode("CDI");
        // Future start: the contract waits in RECRUTEMENT until its start date (ContractStartJob).
        dto.setDateDebut(LocalDate.now().plusDays(30));
        dto.setReferenceContrat("CDI-001");

        ContractDetailDto result = service.createContract(dto, 1L);

        assertThat(result.getCurrentStatusCode()).isEqualTo("RECRUTEMENT");
        ArgumentCaptor<EmployeeContract> captor = ArgumentCaptor.forClass(EmployeeContract.class);
        verify(contractRepo, atLeastOnce()).save(captor.capture());
        assertThat(captor.getAllValues().get(0).getContractTypeId()).isEqualTo("CDI");
    }

    // ── 2. Create CIVP — age over 30 → exception ─────────────────────────────

    @Test
    void createCIVP_ageOver30_throwsException() {
        EmployeeProfile oldProfile = EmployeeProfile.builder()
            .id(10L)
            .dateOfBirth(LocalDate.now().minusYears(35))
            .build();

        when(profileRepo.findById(10L)).thenReturn(Optional.of(oldProfile));
        when(configRepo.findByPaysIdAndContractTypeCode(1L, "CIVP")).thenReturn(Optional.of(civpConfig));

        CreateContractRequest dto = new CreateContractRequest();
        dto.setEmployeeProfileId(10L);
        dto.setPaysId(1L);
        dto.setContractTypeCode("CIVP");
        dto.setDateDebut(LocalDate.of(2026, 7, 1));
        dto.setDateFinPrevue(LocalDate.of(2027, 1, 1));
        dto.setCivpAnetiReference("ANETI-001");

        assertThatThrownBy(() -> service.createContract(dto, 1L))
            .isInstanceOf(BusinessRuleException.class)
            .hasMessageContaining("moins de 30 ans");
    }

    // ── Onboarding pre-check: refuses before anything is written ─────────────

    @Test
    void checkCreatable_cddWithoutEndDate_refusedAndNothingSaved() {
        when(configRepo.findByPaysIdAndContractTypeCode(1L, "CDD")).thenReturn(Optional.of(cddConfig));
        CreateContractRequest dto = new CreateContractRequest();
        dto.setPaysId(1L);
        dto.setContractTypeCode("CDD");
        dto.setDateDebut(LocalDate.now());

        // The onboarding checks before the profile is saved: it may have no id yet.
        assertThatThrownBy(() -> service.checkCreatable(dto, new EmployeeProfile()))
            .isInstanceOf(BusinessRuleException.class)
            .hasMessageContaining("date de fin");

        dto.setDateFinPrevue(LocalDate.now().plusMonths(6));
        assertThatCode(() -> service.checkCreatable(dto, new EmployeeProfile())).doesNotThrowAnyException();
        verify(contractRepo, never()).save(any());
    }

    @Test
    void transitionRequest_isReadableFromJson() throws Exception {
        TransitionRequest r = new ObjectMapper().readValue(
            "{\"newStatus\":\"PERIODE_ESSAI\",\"actionCode\":\"START_CONTRACT\"}", TransitionRequest.class);
        assertThat(r.getNewStatus()).isEqualTo("PERIODE_ESSAI");
    }

    // ── 3. Create CIVP — missing ANETI ref → exception ───────────────────────

    @Test
    void createCIVP_missingAnetiRef_throwsException() {
        EmployeeProfile youngProfile = EmployeeProfile.builder()
            .id(10L)
            .dateOfBirth(LocalDate.now().minusYears(24))
            .build();

        when(profileRepo.findById(10L)).thenReturn(Optional.of(youngProfile));
        when(configRepo.findByPaysIdAndContractTypeCode(1L, "CIVP")).thenReturn(Optional.of(civpConfig));

        CreateContractRequest dto = new CreateContractRequest();
        dto.setEmployeeProfileId(10L);
        dto.setPaysId(1L);
        dto.setContractTypeCode("CIVP");
        dto.setDateDebut(LocalDate.of(2026, 7, 1));
        dto.setDateFinPrevue(LocalDate.of(2027, 1, 1));
        // civpAnetiReference intentionally absent

        assertThatThrownBy(() -> service.createContract(dto, 1L))
            .isInstanceOf(BusinessRuleException.class)
            .hasMessageContaining("ANETI");
    }

    // ── 4. Create CIVP — duration > 12 months → exception ────────────────────

    @Test
    void createCIVP_durationOver12Months_throwsException() {
        EmployeeProfile youngProfile = EmployeeProfile.builder()
            .id(10L)
            .dateOfBirth(LocalDate.now().minusYears(24))
            .build();

        when(profileRepo.findById(10L)).thenReturn(Optional.of(youngProfile));
        when(configRepo.findByPaysIdAndContractTypeCode(1L, "CIVP")).thenReturn(Optional.of(civpConfig));

        CreateContractRequest dto = new CreateContractRequest();
        dto.setEmployeeProfileId(10L);
        dto.setPaysId(1L);
        dto.setContractTypeCode("CIVP");
        dto.setDateDebut(LocalDate.of(2026, 7, 1));
        dto.setDateFinPrevue(LocalDate.of(2028, 1, 1)); // 18 months
        dto.setCivpAnetiReference("ANETI-001");

        assertThatThrownBy(() -> service.createContract(dto, 1L))
            .isInstanceOf(BusinessRuleException.class)
            .hasMessageContaining("dépasser 12 mois");
    }

    // ── 5. Create CDD with parent — count allows it ───────────────────────────

    @Test
    void createCDD_withParent_incrementsCount() throws Exception {
        EmployeeContract parentCdd = EmployeeContract.builder()
            .id(50L).contractTypeId("CDD")
            .cddRenouvellementCount(0)
            .employeeProfile(profile).build();

        when(profileRepo.findById(10L)).thenReturn(Optional.of(profile));
        when(configRepo.findByPaysIdAndContractTypeCode(1L, "CDD")).thenReturn(Optional.of(cddConfig));
        when(contractRepo.findById(50L)).thenReturn(Optional.of(parentCdd));
        when(contractRepo.save(any())).thenAnswer(inv -> {
            EmployeeContract c = inv.getArgument(0);
            c.setId(101L);
            return c;
        });
        CreateContractRequest dto = new CreateContractRequest();
        dto.setEmployeeProfileId(10L);
        dto.setPaysId(1L);
        dto.setContractTypeCode("CDD");
        dto.setDateDebut(LocalDate.of(2026, 7, 1));
        dto.setDateFinPrevue(LocalDate.of(2027, 7, 1));
        dto.setCddContratParentId(50L);

        ContractDetailDto result = service.createContract(dto, 1L);

        assertThat(result).isNotNull();
        ArgumentCaptor<EmployeeContract> captor = ArgumentCaptor.forClass(EmployeeContract.class);
        verify(contractRepo, atLeastOnce()).save(captor.capture());
        EmployeeContract saved = captor.getAllValues().get(0);
        assertThat(saved.getCddContratParent()).isEqualTo(parentCdd);
    }

    // ── 6. Create CDD — parent already renewed → exception ───────────────────

    @Test
    void createCDD_parentAlreadyRenewed_throwsException() {
        EmployeeContract parentCdd = EmployeeContract.builder()
            .id(50L).contractTypeId("CDD")
            .cddRenouvellementCount(1) // already renewed
            .employeeProfile(profile).build();

        when(profileRepo.findById(10L)).thenReturn(Optional.of(profile));
        when(configRepo.findByPaysIdAndContractTypeCode(1L, "CDD")).thenReturn(Optional.of(cddConfig));
        when(contractRepo.findById(50L)).thenReturn(Optional.of(parentCdd));

        CreateContractRequest dto = new CreateContractRequest();
        dto.setEmployeeProfileId(10L);
        dto.setPaysId(1L);
        dto.setContractTypeCode("CDD");
        dto.setDateDebut(LocalDate.of(2026, 7, 1));
        dto.setDateFinPrevue(LocalDate.of(2027, 7, 1));
        dto.setCddContratParentId(50L);

        assertThatThrownBy(() -> service.createContract(dto, 1L))
            .isInstanceOf(BusinessRuleException.class)
            .hasMessageContaining("nombre maximal de renouvellements (1)");
    }

    // ── 7. Transition — valid → saves new status ──────────────────────────────

    @Test
    void transitionState_validTransition_succeeds() {
        EmployeeContract contract = EmployeeContract.builder()
            .id(200L).contractTypeId("CDI")
            .currentStatusCode("RECRUTEMENT")
            .signedDocumentId(77L)
            .dossierLocked(false)
            .paysId(1L).employeeProfile(profile).build();

        signedDocumentExists();
        when(contractRepo.findById(200L)).thenReturn(Optional.of(contract));
        when(stateMachine.isTransitionAllowed("CDI", "RECRUTEMENT", "PERIODE_ESSAI")).thenReturn(true);
        when(contractRepo.save(any())).thenReturn(contract);
        when(profileRepo.findById(10L)).thenReturn(Optional.of(profile));

        TransitionRequest dto = TransitionRequest.builder()
            .newStatus("PERIODE_ESSAI").actionCode("START_TRIAL").build();

        ContractDetailDto result = service.transitionState(200L, dto, 1L);

        assertThat(result.getCurrentStatusCode()).isEqualTo("PERIODE_ESSAI");
        verify(contractRepo).save(contract);
    }

    // ── 8. Transition — invalid state machine → exception ────────────────────

    @Test
    void transitionState_invalidTransition_throwsException() {
        EmployeeContract contract = EmployeeContract.builder()
            .id(200L).contractTypeId("CDI")
            .currentStatusCode("ACTIF")
            .dossierLocked(false)
            .paysId(1L).employeeProfile(profile).build();

        when(contractRepo.findById(200L)).thenReturn(Optional.of(contract));
        when(stateMachine.isTransitionAllowed("CDI", "ACTIF", "RECRUTEMENT")).thenReturn(false);

        TransitionRequest dto = TransitionRequest.builder()
            .newStatus("RECRUTEMENT").actionCode("ILLEGAL").build();

        assertThatThrownBy(() -> service.transitionState(200L, dto, 1L))
            .isInstanceOf(BusinessRuleException.class)
            .hasMessageContaining("Transition non autorisée");
    }

    // ── 9. Transition — locked dossier → exception ────────────────────────────

    @Test
    void transitionState_lockedDossier_throwsException() {
        EmployeeContract contract = EmployeeContract.builder()
            .id(200L).contractTypeId("CDI")
            .currentStatusCode("FIN_CONTRAT")
            .dossierLocked(true)
            .paysId(1L).employeeProfile(profile).build();

        when(contractRepo.findById(200L)).thenReturn(Optional.of(contract));
        when(stateMachine.isTransitionAllowed("CDI", "FIN_CONTRAT", "INACTIF")).thenReturn(true);

        TransitionRequest dto = TransitionRequest.builder()
            .newStatus("INACTIF").actionCode("CLOSE").build();

        assertThatThrownBy(() -> service.transitionState(200L, dto, 1L))
            .isInstanceOf(BusinessRuleException.class)
            .hasMessageContaining("verrouillé");
    }

    // ── 10. Validate trial — approved → ACTIF ────────────────────────────────

    @Test
    void validateTrialPeriod_approved_setsActif() {
        EmployeeContract contract = EmployeeContract.builder()
            .id(201L).contractTypeId("CDI")
            .currentStatusCode("PERIODE_ESSAI")
            .dossierLocked(false)
            .paysId(1L).employeeProfile(profile).build();

        when(contractRepo.findById(201L)).thenReturn(Optional.of(contract));
        when(stateMachine.isTransitionAllowed("CDI", "PERIODE_ESSAI", "ACTIF")).thenReturn(true);
        when(contractRepo.save(any())).thenReturn(contract);
        when(profileRepo.findById(10L)).thenReturn(Optional.of(profile));

        ValidateTrialRequest dto = new ValidateTrialRequest();
        dto.setApproved(true);
        dto.setCommentaire("Période validée");

        ContractDetailDto result = service.validateTrialPeriod(201L, dto, 1L);

        assertThat(result.getCurrentStatusCode()).isEqualTo("ACTIF");
    }

    // ── 11. Validate trial — rejected → RUPTURE_PE ───────────────────────────

    @Test
    void validateTrialPeriod_rejected_setsRupturePE() {
        EmployeeContract contract = EmployeeContract.builder()
            .id(202L).contractTypeId("CDI")
            .currentStatusCode("PERIODE_ESSAI")
            .dossierLocked(false)
            .paysId(1L).employeeProfile(profile).build();

        when(contractRepo.findById(202L)).thenReturn(Optional.of(contract));
        when(stateMachine.isTransitionAllowed("CDI", "PERIODE_ESSAI", "RUPTURE_PE")).thenReturn(true);
        when(contractRepo.save(any())).thenReturn(contract);
        when(profileRepo.findById(10L)).thenReturn(Optional.of(profile));

        ValidateTrialRequest dto = new ValidateTrialRequest();
        dto.setApproved(false);
        dto.setCommentaire("Échec PE");

        ContractDetailDto result = service.validateTrialPeriod(202L, dto, 1L);

        assertThat(result.getCurrentStatusCode()).isEqualTo("RUPTURE_PE");
    }

    // ── 12. Renew CDD — second renewal → exception ───────────────────────────

    @Test
    void renewCDD_secondRenewal_throwsException() {
        EmployeeContract contract = EmployeeContract.builder()
            .id(300L).contractTypeId("CDD")
            .currentStatusCode("ACTIF")
            .cddRenouvellementCount(1) // already renewed once
            .dateFinPrevue(LocalDate.now().plusDays(60))
            .paysId(1L).employeeProfile(profile).build();

        when(contractRepo.findById(300L)).thenReturn(Optional.of(contract));

        RenewCDDRequest dto = new RenewCDDRequest();
        dto.setNewDateFin(LocalDate.now().plusYears(1));

        // No config row: the spec default applies — 1 renewal.
        assertThatThrownBy(() -> service.renewCDD(300L, dto, 1L))
            .isInstanceOf(BusinessRuleException.class)
            .hasMessageContaining("maximum atteint (1");
    }

    // ── 13. Convert CDD to CDI — creates new CDI contract ────────────────────

    @Test
    void convertToCDI_createsNewCDIContract() throws Exception {
        EmployeeContract cdd = EmployeeContract.builder()
            .id(400L).contractTypeId("CDD")
            .currentStatusCode("ACTIF")
            .dossierLocked(false)
            .paysId(1L).employeeProfile(profile).build();

        // First call: transitionState("CONVERSION_CDI") → second call: createContract(CDI)
        when(contractRepo.findById(400L)).thenReturn(Optional.of(cdd));
        when(stateMachine.isTransitionAllowed("CDD", "ACTIF", "CONVERSION_CDI")).thenReturn(true);
        when(contractRepo.save(any())).thenAnswer(inv -> {
            EmployeeContract c = inv.getArgument(0);
            if (c.getId() == null) c.setId(401L);
            return c;
        });
        when(profileRepo.findById(10L)).thenReturn(Optional.of(profile));
        when(configRepo.findByPaysIdAndContractTypeCode(1L, "CDI")).thenReturn(Optional.of(cdiConfig));

        ConvertToCDIRequest dto = new ConvertToCDIRequest();
        LocalDate cdiStart = LocalDate.now().plusDays(15);
        dto.setCdiStartDate(cdiStart);

        ContractDetailDto result = service.convertToCDI(400L, dto, 1L);

        assertThat(result.getContractTypeCode()).isEqualTo("CDI");
        assertThat(result.getCurrentStatusCode()).isEqualTo("RECRUTEMENT");
        // The CDD is closed: kept in the history, inactive (no alert), ended the day before the CDI.
        assertThat(cdd.getCurrentStatusCode()).isEqualTo("CONVERSION_CDI");
        assertThat(cdd.getIsActive()).isFalse();
        assertThat(cdd.getDateFinReelle()).isEqualTo(cdiStart.minusDays(1));
    }

    // ── Process (2026-11-30) ──────────────────────────────────────────────────

    @Test
    void createCDI_startDateReached_waitsForTheSignedContractThenEntersTrial() {
        when(profileRepo.findById(10L)).thenReturn(Optional.of(profile));
        when(configRepo.findByPaysIdAndContractTypeCode(1L, "CDI")).thenReturn(Optional.of(cdiConfig));
        when(contractRepo.save(any())).thenAnswer(inv -> {
            EmployeeContract c = inv.getArgument(0);
            if (c.getId() == null) c.setId(110L);
            return c;
        });

        CreateContractRequest dto = new CreateContractRequest();
        dto.setEmployeeProfileId(10L);
        dto.setPaysId(1L);
        dto.setContractTypeCode("CDI");
        dto.setDateDebut(LocalDate.now());

        ContractDetailDto waiting = service.createContract(dto, 1L);
        assertThat(waiting.getCurrentStatusCode()).isEqualTo("RECRUTEMENT");
        assertThat(waiting.isAwaitingSignature()).isTrue();

        ArgumentCaptor<EmployeeContract> saved = ArgumentCaptor.forClass(EmployeeContract.class);
        verify(contractRepo, atLeastOnce()).save(saved.capture());
        when(contractRepo.findById(110L)).thenReturn(Optional.of(saved.getValue()));
        signedDocumentExists();

        ContractDetailDto result = service.attachSignedContract(110L, 77L, 1L, null);

        assertThat(result.getCurrentStatusCode()).isEqualTo("PERIODE_ESSAI");
        assertThat(result.isAwaitingSignature()).isFalse();
        assertThat(profile.getIsOnProbation()).isTrue();
        assertThat(profile.getProbationEndDate()).isEqualTo(LocalDate.now().plusDays(30));
    }

    @Test
    void createCDI_withoutTrial_startsActifOnceSigned() {
        when(profileRepo.findById(10L)).thenReturn(Optional.of(profile));
        when(configRepo.findByPaysIdAndContractTypeCode(1L, "CDI")).thenReturn(Optional.of(cdiConfig));
        when(contractRepo.save(any())).thenAnswer(inv -> {
            EmployeeContract c = inv.getArgument(0);
            if (c.getId() == null) c.setId(111L);
            return c;
        });

        CreateContractRequest dto = new CreateContractRequest();
        dto.setEmployeeProfileId(10L);
        dto.setPaysId(1L);
        dto.setContractTypeCode("CDI");
        dto.setDateDebut(LocalDate.now().minusDays(3));
        dto.setNoTrialPeriod(true);

        assertThat(service.createContract(dto, 1L).getCurrentStatusCode()).isEqualTo("RECRUTEMENT");

        ArgumentCaptor<EmployeeContract> saved = ArgumentCaptor.forClass(EmployeeContract.class);
        verify(contractRepo, atLeastOnce()).save(saved.capture());
        when(contractRepo.findById(111L)).thenReturn(Optional.of(saved.getValue()));
        signedDocumentExists();
        assertThat(service.attachSignedContract(111L, 77L, 1L, null).getCurrentStatusCode()).isEqualTo("ACTIF");
    }

    private EmployeeContract waiting(String nature, LocalDate start, Long signedDocumentId) {
        return EmployeeContract.builder()
            .id(120L).contractTypeId(nature).currentStatusCode("RECRUTEMENT")
            .dateDebut(start).signedDocumentId(signedDocumentId).dossierLocked(false)
            .paysId(1L).employeeProfile(profile).build();
    }

    @Test
    void unsignedContract_isStartedByNothing() {
        EmployeeContract c = waiting("CDD", LocalDate.now().minusDays(1), null);
        when(contractRepo.findById(120L)).thenReturn(Optional.of(c));
        when(stateMachine.isTransitionAllowed("CDD", "RECRUTEMENT", "ACTIF")).thenReturn(true);

        // The 07:30 job
        assertThat(service.startDueContract(120L, LocalDate.now())).isFalse();
        // « Démarrer »
        assertThatThrownBy(() -> service.startContract(c, 1L, null))
            .isInstanceOf(BusinessRuleException.class).hasMessageContaining("contrat signé");
        // The generic transition
        assertThatThrownBy(() -> service.transitionState(120L, TransitionRequest.builder()
                .newStatus("ACTIF").actionCode("X").build(), 1L))
            .isInstanceOf(BusinessRuleException.class).hasMessageContaining("contrat signé");
        assertThat(c.getCurrentStatusCode()).isEqualTo("RECRUTEMENT");
    }

    @Test
    void deletedSignedDocument_doesNotCount() {
        EmployeeContract c = waiting("CIVP", LocalDate.now(), 77L);
        when(documentRepo.findById(77L)).thenReturn(Optional.of(
            com.daf360.rh.domain.EmployeeDocument.builder().id(77L).isDeleted(true).build()));
        assertThat(service.awaitsSignature(c)).isTrue();
    }

    @Test
    void signedBeforeTheStartDate_waitsForThatDate() {
        EmployeeContract c = waiting("CDI", LocalDate.now().plusDays(10), null);
        when(contractRepo.findById(120L)).thenReturn(Optional.of(c));
        signedDocumentExists();

        ContractDetailDto result = service.attachSignedContract(120L, 77L, 1L, null);

        assertThat(result.getCurrentStatusCode()).isEqualTo("RECRUTEMENT");
        assertThat(result.isAwaitingSignature()).isFalse();
        assertThat(service.startDueContract(120L, LocalDate.now().plusDays(10))).isTrue();
        assertThat(c.getCurrentStatusCode()).isEqualTo("ACTIF");
    }

    @Test
    void signContractStep_isOfferedOnlyAheadOfTheStartDate() {
        assertThat(service.availableActions(waiting("CDI", LocalDate.now().plusDays(5), null)))
            .containsExactly(ContractProcessAction.SIGN_CONTRACT, ContractProcessAction.START_CONTRACT,
                ContractProcessAction.CANCEL_CONTRACT);
        assertThat(service.availableActions(waiting("CDI", LocalDate.now(), null)))
            .containsExactly(ContractProcessAction.START_CONTRACT, ContractProcessAction.CANCEL_CONTRACT);
        // A stage keeps its own signature step.
        assertThat(service.availableActions(waiting("STAGE", LocalDate.now(), null)))
            .containsExactly(ContractProcessAction.SIGN_CONVENTION);
        assertThat(service.awaitsSignature(waiting("STAGE", LocalDate.now(), null))).isFalse();
    }

    @Test
    void signedContract_canNoLongerBeCancelled() {
        signedDocumentExists();
        assertThat(service.availableActions(waiting("CDI", LocalDate.now().plusDays(5), 77L)))
            .containsExactly(ContractProcessAction.START_CONTRACT);
    }

    @Test
    void cancelUnsigned_closesTheContract_andClearsTheProfile() {
        LocalDate start = LocalDate.now().plusDays(5);
        EmployeeContract c = waiting("CDD", start, null);
        profile.setCurrentContractId(120L);
        profile.setIsOnProbation(true);
        profile.setProbationEndDate(start.plusDays(14));
        profile.setContractEndDate(start.plusMonths(6));
        when(contractRepo.findById(120L)).thenReturn(Optional.of(c));
        when(profileRepo.findById(10L)).thenReturn(Optional.of(profile));
        ContractProcessService process = new ContractProcessService(contractRepo, profileRepo, contractTypeRefs, service, null);
        com.daf360.rh.dto.lifecycle.ContractProcessRequest req = new com.daf360.rh.dto.lifecycle.ContractProcessRequest();
        req.setAction("CANCEL_CONTRACT");

        assertThatThrownBy(() -> process.perform(120L, req, null, 1L)).hasMessageContaining("motif");
        assertThat(c.getIsActive()).isTrue();

        req.setCommentaire("Désistement");
        ContractDetailDto result = process.perform(120L, req, null, 1L);

        assertThat(result.getCurrentStatusCode()).isEqualTo("ANNULE");
        assertThat(result.getIsActive()).isFalse();
        assertThat(result.getDateFinReelle()).isEqualTo(start);
        assertThat(profile.getLifecycleStatusCode()).isEqualTo("ANNULE");
        assertThat(profile.getIsOnProbation()).isFalse();
        assertThat(profile.getProbationEndDate()).isNull();
        assertThat(profile.getContractEndDate()).isNull();
        // Nothing starts it any more, and it cannot be cancelled twice.
        assertThat(service.startDueContract(120L, start)).isFalse();
        assertThatThrownBy(() -> process.perform(120L, req, null, 1L)).isInstanceOf(BusinessRuleException.class);
    }

    @Test
    void cddTrial_isOneDayPerWeek_cappedAtTwoWeeksUpToSixMonths() {
        LocalDate start = LocalDate.of(2027, 1, 4);
        // 6 months = 26 weeks → 26 days, capped at 14.
        assertThat(service.calculateTrialEndDate(start, start.plusMonths(6), "CDD", false, cddConfig))
            .isEqualTo(start.plusDays(14));
        // 2 months ≈ 8 weeks → 8 days.
        assertThat(service.calculateTrialEndDate(start, start.plusWeeks(8), "CDD", false, cddConfig))
            .isEqualTo(start.plusDays(8));
        // 12 months: long CDD → cap 30.
        assertThat(EmployeeLifecycleService.cddTrialDays(start, start.plusMonths(12), cddConfig)).isEqualTo(30);
        // 3 weeks → 3 days.
        assertThat(EmployeeLifecycleService.cddTrialDays(start, start.plusWeeks(3), cddConfig)).isEqualTo(3);
    }

    @Test
    void renewCDD_alreadyRenewed_canBeRenewedAgainUnderTheCountryMaximum() {
        cddConfig.setCddMaxRenewals(2);
        EmployeeContract contract = EmployeeContract.builder()
            .id(310L).contractTypeId("CDD")
            .currentStatusCode("RENOUVELLEMENT_CDD")
            .cddRenouvellementCount(1)
            .dateFinPrevue(LocalDate.now().plusDays(30))
            .paysId(1L).employeeProfile(profile).build();
        when(contractRepo.findById(310L)).thenReturn(Optional.of(contract));
        when(configRepo.findByPaysIdAndContractTypeCode(1L, "CDD")).thenReturn(Optional.of(cddConfig));
        when(contractRepo.save(any())).thenReturn(contract);

        RenewCDDRequest dto = new RenewCDDRequest();
        dto.setNewDateFin(LocalDate.now().plusDays(200));
        service.renewCDD(310L, dto, 1L);

        assertThat(contract.getCddRenouvellementCount()).isEqualTo(2);
        assertThat(contract.getDateFinPrevue()).isEqualTo(LocalDate.now().plusDays(200));
    }

    @Test
    void cddRules_comeFromTheContractTypeRow_beforeTheNatureRow() {
        // V170: the type « 42 » (a CDD) has its own row allowing 3 renewals; the nature row says 1.
        ContractTypeConfig typeRow = ContractTypeConfig.builder()
            .id(9L).paysId(1L).contractTypeCode("CDD").contractTypeValueId(42L).cddMaxRenewals(3).build();
        lenient().when(configRepo.findByPaysIdAndContractTypeValueId(1L, 42L)).thenReturn(Optional.of(typeRow));
        lenient().when(configRepo.findByPaysIdAndContractTypeCode(1L, "CDD")).thenReturn(Optional.of(cddConfig));

        EmployeeContract ofType   = EmployeeContract.builder().paysId(1L).contractTypeId("42").build();
        EmployeeContract legacy   = EmployeeContract.builder().paysId(1L).contractTypeId("CDD").build();
        EmployeeContract otherTyp = EmployeeContract.builder().paysId(1L).contractTypeId("43").build();

        assertThat(service.cddMaxRenewals(ofType)).isEqualTo(3);
        assertThat(service.cddMaxRenewals(legacy)).isEqualTo(1);     // code stored: nature row
        assertThat(service.cddMaxRenewals(otherTyp)).isEqualTo(1);   // no row of its own: nature row
    }

    @Test
    void stateMachine_followsTheSpec() {
        LifecycleStateMachine m = new LifecycleStateMachine();
        assertThat(m.isTransitionAllowed("CDD", "RENOUVELLEMENT_CDD", "CONVERSION_CDI")).isTrue();
        assertThat(m.isTransitionAllowed("CDD", "RENOUVELLEMENT_CDD", "RENOUVELLEMENT_CDD")).isTrue();
        assertThat(m.isTransitionAllowed("CDI", "RECRUTEMENT", "ACTIF")).isTrue();
        assertThat(m.isTransitionAllowed("DETACHEMENT", "ACCORD_DETACHEMENT", "DETACHEMENT_ACTIF")).isTrue();
        assertThat(m.isTransitionAllowed("DETACHEMENT", "DETACHEMENT_ACTIF", "INTEGRATION_DEFINITIVE")).isTrue();
        assertThat(m.isTransitionAllowed("DETACHEMENT", "DETACHEMENT_ACTIF", "RUPTURE_ACCORD")).isTrue();
        assertThat(m.isTransitionAllowed("FREELANCE", "SOURCING_PRESTATAIRE", "MISSION_ACTIVE")).isFalse();
        assertThat(m.isTransitionAllowed("FREELANCE", "CONTRAT_PRESTATION", "MISSION_ACTIVE")).isTrue();
    }

    @Test
    void processActions_perNatureAndStatus() {
        assertThat(ContractProcessAction.available("CDD", "RECRUTEMENT")).containsExactly(
            ContractProcessAction.SIGN_CONTRACT, ContractProcessAction.START_CONTRACT,
            ContractProcessAction.CANCEL_CONTRACT);
        assertThat(ContractProcessAction.available("STAGE", "RECRUTEMENT")).containsExactly(ContractProcessAction.SIGN_CONVENTION);
        assertThat(ContractProcessAction.available("DETACHEMENT", "DETACHEMENT_ACTIF")).containsExactly(
            ContractProcessAction.RETURN_TO_ORIGIN, ContractProcessAction.INTEGRATE, ContractProcessAction.BREAK_AGREEMENT);
        assertThat(ContractProcessAction.available("CDI", "ACTIF")).isEmpty();
    }

    // ── 14. logTransition — repo failure does not throw ──────────────────────

    @Test
    void logTransition_neverThrowsOnFailure() {
        EmployeeContract contract = EmployeeContract.builder()
            .id(500L).contractTypeId("CDI")
            .employeeProfile(profile).build();

        when(transitionRepo.save(any())).thenThrow(new RuntimeException("DB down"));

        // Should complete without throwing
        assertThatCode(() ->
            service.logTransition(contract, "RECRUTEMENT", "PERIODE_ESSAI",
                "START_TRIAL", 1L, null, null)
        ).doesNotThrowAnyException();
    }

    // ── 15–21. LifecycleAlertJob — alerts derived from the contract dates each run ──

    private static final LocalDate TODAY = LocalDate.of(2026, 10, 8);
    private static final NotificationRoutingService.DispatchResult REACHED =
        new NotificationRoutingService.DispatchResult(true, 2, 0, false);
    private static final NotificationRoutingService.DispatchResult NOBODY =
        new NotificationRoutingService.DispatchResult(true, 0, 0, false);

    private LifecycleAlertJob job() {
        lenient().when(jdbc.queryForObject(anyString(), eq(String.class), eq(10L))).thenReturn("Test User");
        return new LifecycleAlertJob(contractRepo, alertRepo, configRepo, service, notificationRoutingService);
    }

    private EmployeeContract cdd(long id, LocalDate end) {
        return EmployeeContract.builder()
            .id(id).paysId(1L).contractTypeId("CDD").currentStatusCode("ACTIF")
            .dateDebut(TODAY.minusMonths(6)).dateFinPrevue(end)
            .isActive(true).employeeProfile(profile).build();
    }

    private void onlyExpiring(EmployeeContract... contracts) {
        when(contractRepo.findExpiringContracts(TODAY, TODAY.plusDays(LifecycleAlertJob.MAX_LEAD_DAYS)))
            .thenReturn(List.of(contracts));
        when(contractRepo.findTrialPeriodsEnding(any(), any())).thenReturn(List.of());
    }

    @Test
    void job_shortCdd_insideWindowAtCreation_isAlerted() {
        // The case the old planner dropped: alert date already in the past when planned.
        onlyExpiring(cdd(600L, TODAY.plusDays(10)));
        when(configRepo.findByPaysIdAndContractTypeCode(1L, "CDD")).thenReturn(Optional.of(cddConfig));
        when(notificationRoutingService.dispatchNow(any())).thenReturn(REACHED);

        LifecycleAlertJob.RunSummary s = job().run(TODAY);

        ArgumentCaptor<RoutingContext> ctx = ArgumentCaptor.forClass(RoutingContext.class);
        verify(notificationRoutingService).dispatchNow(ctx.capture());
        assertThat(ctx.getValue().getEventCode()).isEqualTo("CONTRACT_EXPIRY");
        assertThat(ctx.getValue().getPaysId()).isEqualTo(1L);
        assertThat(ctx.getValue().getEntityType()).isEqualTo(NotificationEntityType.EMPLOYEE_PROFILE);
        assertThat(ctx.getValue().getEntityId()).isEqualTo(10L);
        assertThat(ctx.getValue().getTemplateVars())
            .containsEntry("employeeName", "Test User")
            .containsEntry("contractType", "CDD")
            .containsEntry("targetDate", "18/10/2026")
            .containsEntry("daysLeft", "10");

        ArgumentCaptor<EmployeeLifecycleAlert> saved = ArgumentCaptor.forClass(EmployeeLifecycleAlert.class);
        verify(alertRepo).save(saved.capture());
        assertThat(saved.getValue().getIsSent()).isTrue();
        assertThat(saved.getValue().getTargetDate()).isEqualTo(TODAY.plusDays(10));
        assertThat(s.sent()).isEqualTo(1);
    }

    @Test
    void job_notYetInsideLeadTime_sendsNothing() {
        onlyExpiring(cdd(601L, TODAY.plusDays(60)));
        when(configRepo.findByPaysIdAndContractTypeCode(1L, "CDD")).thenReturn(Optional.of(cddConfig)); // lead 30

        job().run(TODAY);

        verify(notificationRoutingService, never()).dispatchNow(any());
        verify(alertRepo, never()).save(any());
    }

    @Test
    void job_leadTimeAbove30Days_isHonoured() {
        cddConfig.setAlertDaysBeforeExpiry(60);
        onlyExpiring(cdd(602L, TODAY.plusDays(45)));
        when(configRepo.findByPaysIdAndContractTypeCode(1L, "CDD")).thenReturn(Optional.of(cddConfig));
        when(notificationRoutingService.dispatchNow(any())).thenReturn(REACHED);

        job().run(TODAY);

        verify(notificationRoutingService).dispatchNow(any());
    }

    @Test
    void job_nobodyReached_staysPendingForRetry() {
        onlyExpiring(cdd(603L, TODAY.plusDays(5)));
        when(configRepo.findByPaysIdAndContractTypeCode(1L, "CDD")).thenReturn(Optional.of(cddConfig));
        when(notificationRoutingService.dispatchNow(any())).thenReturn(NOBODY);

        LifecycleAlertJob.RunSummary s = job().run(TODAY);

        ArgumentCaptor<EmployeeLifecycleAlert> saved = ArgumentCaptor.forClass(EmployeeLifecycleAlert.class);
        verify(alertRepo).save(saved.capture());
        assertThat(saved.getValue().getIsSent()).isFalse();
        assertThat(s.pending()).isEqualTo(1);
    }

    @Test
    void job_legacyRowAlreadySentForSameDate_isNotResent() {
        EmployeeContract c = cdd(604L, TODAY.plusDays(20));
        onlyExpiring(c);
        when(configRepo.findByPaysIdAndContractTypeCode(1L, "CDD")).thenReturn(Optional.of(cddConfig));
        when(alertRepo.findFirstByContractIdAndAlertTypeInAndTargetDateOrderByIdAsc(
                eq(604L), anyCollection(), eq(TODAY.plusDays(20))))
            .thenReturn(Optional.of(EmployeeLifecycleAlert.builder()
                .alertType("CONTRACT_EXPIRY_30D").targetDate(TODAY.plusDays(20)).isSent(true).build()));

        job().run(TODAY);

        verify(notificationRoutingService, never()).dispatchNow(any());
    }

    @Test
    void job_trialPeriodEnding_raisesTrialEvent() {
        EmployeeContract c = EmployeeContract.builder()
            .id(605L).paysId(1L).contractTypeId("CDI").currentStatusCode("PERIODE_ESSAI")
            .dateDebut(TODAY.minusDays(85)).dateFinPeriodeEssai(TODAY.plusDays(5))
            .isActive(true).employeeProfile(profile).build();
        when(contractRepo.findExpiringContracts(any(), any())).thenReturn(List.of());
        when(contractRepo.findTrialPeriodsEnding(any(), any())).thenReturn(List.of(c));
        when(configRepo.findByPaysIdAndContractTypeCode(1L, "CDI")).thenReturn(Optional.of(cdiConfig)); // trial lead 15
        when(notificationRoutingService.dispatchNow(any())).thenReturn(REACHED);

        job().run(TODAY);

        ArgumentCaptor<RoutingContext> ctx = ArgumentCaptor.forClass(RoutingContext.class);
        verify(notificationRoutingService).dispatchNow(ctx.capture());
        assertThat(ctx.getValue().getEventCode()).isEqualTo("TRIAL_PERIOD_END");
        assertThat(ctx.getValue().getTemplateVars()).containsEntry("daysLeft", "5");
    }

    @Test
    void job_renewedTrial_usesRenewedDate() {
        EmployeeContract c = EmployeeContract.builder()
            .dateFinPeriodeEssai(TODAY.minusDays(1))
            .periodeEssaiRenouvelee(true).dateFinPeRenouvellement(TODAY.plusDays(40)).build();

        assertThat(LifecycleAlertJob.effectiveTrialEnd(c)).isEqualTo(TODAY.plusDays(40));
    }
}
