package com.daf360.rh.lifecycle;

import com.daf360.rh.domain.*;
import com.daf360.rh.dto.lifecycle.*;
import com.daf360.rh.exception.BusinessRuleException;
import com.daf360.rh.repository.*;
import com.daf360.rh.notification.RoutingContext;
import com.daf360.rh.notification.NotificationEntityType;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.Period;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class EmployeeLifecycleService {

    /**
     * Statuses that end a contract: it stops being active (no alert, no « Décider ») and
     * stays in the history. CONVERSION_CDI is one since 2026-11-30 — a CDD/CIVP converted to
     * CDI is closed, the new CDI carries on. The three détachement exits likewise.
     */
    static final List<String> TERMINAL_STATUSES = List.of(
        "INACTIF", "FIN_CONTRAT", "FIN_STAGE", "FIN_MISSION",
        "RESILIATION", "RETRAITE", "RUPTURE_PE",
        "CONVERSION_CDI", "RETOUR_ENTITE_A", "INTEGRATION_DEFINITIVE", "RUPTURE_ACCORD",
        "ANNULE"
    );

    /** Author recorded when the system acts on its own (automatic start). */
    static final String AUTO_START_COMMENT = "Démarrage automatique à la date de début du contrat.";


    private static final String EMPLOYEE_NAME_SQL =
        "SELECT COALESCE(u.fullName, u.username, u.email, 'Collaborateur') " +
        "FROM [dbo].[Users] u " +
        "JOIN [dbo].[employee_profiles] ep ON ep.user_id = u.id " +
        "WHERE ep.id = ?";

    private final EmployeeContractRepository         contractRepo;
    private final EmployeeLifecycleTransitionRepository transitionRepo;
    private final EmployeeLifecycleAlertRepository   alertRepo;
    private final ContractTypeConfigRepository       configRepo;
    private final EmployeeProfileRepository          profileRepo;
    private final LifecycleStateMachine              stateMachine;
    /** contract_type_code stores the CONTRACT_TYPE list id; rules follow the value's nature. */
    private final com.daf360.rh.lists.ContractTypeRefs contractTypeRefs;
    private final com.daf360.rh.notification.NotificationRoutingService notificationRoutingService;
    /** CIVP → CDI: the conversion must rest on an approved request (V119). */
    private final CdiConversionService               cdiConversionService;
    /** The signed contract a CDI / CDD / CIVP needs before it starts (V171). */
    private final EmployeeDocumentRepository         documentRepo;
    private final JdbcTemplate                       jdbc;
    private final ObjectMapper                       objectMapper;

    /** Field-injected, optional: hand-built services (tests) keep their constructor. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.daf360.rh.security.TenantService tenantService;

    /**
     * Review RH-050: the « Échéances de contrat » configs are read and written only for the
     * caller's entities — paysId and the config id were not checked (403 otherwise).
     */
    private void requireConfigInScope(Long paysId) {
        if (tenantService == null || tenantService.getPaysScope().unfiltered()) return;
        if (!tenantService.allows(paysId)) {
            throw new org.springframework.security.access.AccessDeniedException("Entité hors de votre périmètre");
        }
    }

    // ── Create contract ───────────────────────────────────────────────────────

    @PreAuthorize("hasPermission(null, 'RH_CREATE_CONTRACT')")
    public ContractDetailDto createContract(CreateContractRequest dto, Long createdBy) {
        return doCreateContract(dto, createdBy);
    }

    /** Called internally by the hire bridge — security is enforced at the calling endpoint level. */
    public ContractDetailDto createContractFromBridge(CreateContractRequest dto, Long createdBy) {
        return doCreateContract(dto, createdBy);
    }

    /** Natures whose contract is always « à durée déterminée ». */
    private static final java.util.Set<String> NEEDS_END_DATE = java.util.Set.of("CDD", "CIVP", "STAGE", "DETACHEMENT");

    /**
     * Would this contract be accepted? Throws the same refusals as its creation (type, rules of
     * the country, CIVP limits, détachement), plus a missing end date, and writes nothing.
     *
     * <p>For the onboarding: it creates the contract after its own commit, where a refusal can
     * only be logged — RH saw « dossier complété » and an employee without contract. Checking
     * first tells RH what is wrong while the wizard is still open.
     *
     * @param profile the employee as it will be saved; may not have an id yet
     */
    public void checkCreatable(CreateContractRequest dto, EmployeeProfile profile) {
        CreationCheck check = checkCreation(dto, profile);
        if (NEEDS_END_DATE.contains(check.nature()) && dto.getDateFinPrevue() == null) {
            throw new BusinessRuleException("D3-95",
                "La date de fin de contrat est obligatoire pour ce type de contrat.");
        }
        if (dto.getDateFinPrevue() != null && dto.getDateDebut() != null
                && !dto.getDateFinPrevue().isAfter(dto.getDateDebut())) {
            throw new BusinessRuleException("D3-95",
                "La date de fin de contrat doit être postérieure à la date de début.");
        }
    }

    /** What the creation checks resolve, reused to build the contract. */
    private record CreationCheck(String contractTypeId, String nature, ContractTypeConfig config,
                                 EmployeeContract detachementOrigin) {}

    private CreationCheck checkCreation(CreateContractRequest dto, EmployeeProfile profile) {
        // dto.contractTypeCode is a CONTRACT_TYPE code (CDI…) or list id; the contract stores the
        // id, and every rule below follows the value's nature (a « contrat » set to CDI → CDI rules).
        String contractTypeId = contractTypeRefs.toStored(dto.getContractTypeCode(), dto.getPaysId());
        String nature = contractTypeRefs.natureOf(contractTypeId, dto.getPaysId());

        ContractTypeConfig config = configRepo
            .findForType(dto.getPaysId(), contractTypeId, nature)
            .orElseThrow(() -> new BusinessRuleException("D3-95",
                "Configuration de contrat introuvable pour ce pays et type de contrat."));

        if ("CIVP".equals(nature)) {
            validateCIVPEligibility(profile, dto, config);
        }

        EmployeeContract detachementOrigin = "DETACHEMENT".equals(nature)
            ? validateDetachement(profile, dto) : null;

        return new CreationCheck(contractTypeId, nature, config, detachementOrigin);
    }

    private ContractDetailDto doCreateContract(CreateContractRequest dto, Long createdBy) {
        EmployeeProfile profile = profileRepo.findById(dto.getEmployeeProfileId())
            .orElseThrow(() -> new BusinessRuleException("D3-95", "Collaborateur introuvable."));

        CreationCheck check = checkCreation(dto, profile);
        String contractTypeId = check.contractTypeId();
        String nature = check.nature();
        ContractTypeConfig config = check.config();
        EmployeeContract detachementOrigin = check.detachementOrigin();

        // Where each nature enters its process (spec « Cycle de vie », 2026-11-30):
        //   CDI/CDD/CIVP  Recrutement — then Période d'essai (or Actif) at signature: see
        //                 startIfDue below, which starts it now when its start date has come.
        //   STAGE         Candidature (RECRUTEMENT) until the tripartite convention is signed.
        //   FREELANCE     Sourcing prestataire — the contrat de prestation is a later step.
        //   DETACHEMENT   Accord de détachement — creating it IS registering the agreement.
        String initialStatus = switch (nature) {
            case "STAGE"       -> Boolean.TRUE.equals(dto.getStageConventionSignee()) ? "CONVENTION_SIGNEE" : "RECRUTEMENT";
            case "FREELANCE"   -> "SOURCING_PRESTATAIRE";
            case "DETACHEMENT" -> "ACCORD_DETACHEMENT";
            default            -> "RECRUTEMENT";
        };

        if ("CDD".equals(nature) && dto.getCddContratParentId() != null) {
            EmployeeContract parent = contractRepo.findById(dto.getCddContratParentId())
                .orElseThrow(() -> new BusinessRuleException("D3-97", "Contrat CDD parent introuvable."));
            int max = config.getCddMaxRenewals() != null ? config.getCddMaxRenewals() : 1;
            if (parent.getCddRenouvellementCount() != null && parent.getCddRenouvellementCount() >= max) {
                throw new BusinessRuleException("D3-97",
                    "Ce CDD a déjà atteint le nombre maximal de renouvellements (" + max + ").");
            }
        }

        // A date RH typed (the onboarding's « fin de période d'essai ») wins over the computed
        // one: it is the agreed date, and the trial-end alert must announce that one.
        LocalDate trialEnd = dto.isNoTrialPeriod() ? null
            : dto.getDateFinPeriodeEssai() != null ? dto.getDateFinPeriodeEssai()
            : calculateTrialEndDate(dto.getDateDebut(), dto.getDateFinPrevue(), nature, dto.isManagerProfile(), config);

        ResolvedNotice notice = resolveNoticePeriod(dto, profile);

        EmployeeContract contract = EmployeeContract.builder()
            .employeeProfile(profile)
            .paysId(dto.getPaysId())
            .contractTypeId(contractTypeId)
            .currentStatusCode(initialStatus)
            .dateDebut(dto.getDateDebut())
            .dateFinPrevue(dto.getDateFinPrevue())
            .dateFinPeriodeEssai(trialEnd)
            .noticePeriodDays(notice.days())
            .noticePeriodSource(notice.source())
            .referenceContrat(dto.getReferenceContrat())
            .civpAnetiReference(dto.getCivpAnetiReference())
            .civpConventionDate(dto.getCivpConventionDate())
            .stageEcole(dto.getStageEcole())
            .stageTuteurId(dto.getStageTuteurId())
            .stageConventionSignee(dto.getStageConventionSignee() != null && dto.getStageConventionSignee())
            .freelanceTjm(dto.getFreelanceTjm())
            .freelanceDevise(dto.getFreelanceDevise() != null ? dto.getFreelanceDevise() : "EUR")
            .freelanceSociete(dto.getFreelanceSociete())
            .detachementEntiteOrigineId(detachementOrigin != null && dto.getDetachementEntiteOrigineId() == null
                ? detachementOrigin.getPaysId() : dto.getDetachementEntiteOrigineId())
            .detachementEntiteAccueilId(dto.getDetachementEntiteAccueilId())
            .detachementRetourPrevu(dto.getDetachementRetourPrevu() != null ? dto.getDetachementRetourPrevu()
                : detachementOrigin != null ? dto.getDateFinPrevue() : null)
            .detachementOrigineContractId(detachementOrigin != null ? detachementOrigin.getId() : null)
            .isActive(true)
            .createdBy(createdBy)
            .build();
        // Détachement: « durée déterminée » — the planned return is its end date.
        if (detachementOrigin != null && contract.getDateFinPrevue() == null) {
            contract.setDateFinPrevue(contract.getDetachementRetourPrevu());
        }

        if (dto.getCddContratParentId() != null) {
            contractRepo.findById(dto.getCddContratParentId())
                .ifPresent(contract::setCddContratParent);
        }

        contractRepo.save(contract);

        logTransition(contract, null, initialStatus, "CREATE_CONTRACT", createdBy, null, null);

        // A détachement keeps the original contract as the employee's contract (« maintien du
        // contrat d'origine »): it is a second, complementary contract, never the current one.
        if (detachementOrigin == null) {
            profile.setCurrentContractId(contract.getId());
            profile.setLifecycleStatusCode(initialStatus);
            profileRepo.save(profile);
        }

        // A contract whose start date has come starts right away; a future one is started by
        // ContractStartJob on its start date, or by RH (« Démarrer »). A CDI / CDD / CIVP never
        // starts here: its signed contract is attached afterwards (attachSignedContract).
        startIfDue(contract, createdBy, LocalDate.now(), "Démarrage à la signature du contrat.");

        // No alert planning here any more: LifecycleAlertJob derives due alerts from the
        // contract's dates on every run.

        return mapToDetailDto(contract);
    }

    /**
     * Détachement inter-entités — « le collaborateur est déjà actif dans l'entité d'origine »:
     * there must be a running contract to attach the détachement to, no other détachement in
     * progress, and a host entity different from the origin.
     *
     * @return the original contract
     */
    EmployeeContract validateDetachement(EmployeeProfile profile, CreateContractRequest dto) {
        List<EmployeeContract> active = contractRepo.findByEmployeeProfileIdOrderByCreatedAtDesc(profile.getId())
            .stream().filter(c -> Boolean.TRUE.equals(c.getIsActive())).toList();
        if (active.stream().anyMatch(c -> "DETACHEMENT".equals(natureOf(c)))) {
            throw new BusinessRuleException("D3-99",
                "Un détachement est déjà en cours pour ce collaborateur.");
        }
        EmployeeContract origin = active.stream()
            .filter(c -> List.of("ACTIF", "RENOUVELLEMENT_CDD", "SUSPENDU").contains(c.getCurrentStatusCode()))
            .findFirst()
            .orElseThrow(() -> new BusinessRuleException("D3-99",
                "Un détachement suppose un collaborateur actif dans son entité d'origine : "
                + "aucun contrat actif (hors période d'essai) n'a été trouvé."));
        Long originPays = dto.getDetachementEntiteOrigineId() != null ? dto.getDetachementEntiteOrigineId() : origin.getPaysId();
        if (dto.getDetachementEntiteAccueilId() == null) {
            throw new BusinessRuleException("D3-99", "L'entité d'accueil du détachement est obligatoire.");
        }
        if (dto.getDetachementEntiteAccueilId().equals(originPays)) {
            throw new BusinessRuleException("D3-99",
                "L'entité d'accueil doit être différente de l'entité d'origine.");
        }
        if (dto.getDateFinPrevue() == null && dto.getDetachementRetourPrevu() == null) {
            throw new BusinessRuleException("D3-99",
                "Un détachement est à durée déterminée : la date de retour prévue est obligatoire.");
        }
        return origin;
    }

    // ── Start (Recrutement → Période d'essai / Actif, and each nature's equivalent) ──

    /**
     * The status a waiting contract enters when it starts, or null when it does not start
     * by itself (a stage without convention, a freelance without contrat de prestation…).
     */
    public String startTarget(EmployeeContract c) {
        String status = c.getCurrentStatusCode();
        return switch (natureOf(c)) {
            case "CDI", "CDD", "CIVP" -> "RECRUTEMENT".equals(status) ? (hasTrial(c) ? "PERIODE_ESSAI" : "ACTIF") : null;
            case "STAGE"              -> "CONVENTION_SIGNEE".equals(status) ? "STAGE_ACTIF" : null;
            case "FREELANCE"          -> "CONTRAT_PRESTATION".equals(status) ? "MISSION_ACTIVE" : null;
            case "DETACHEMENT"        -> "ACCORD_DETACHEMENT".equals(status) ? "DETACHEMENT_ACTIF" : null;
            default                   -> null;
        };
    }

    private static boolean hasTrial(EmployeeContract c) {
        LocalDate end = c.getDateFinPeriodeEssai();
        return end != null && (c.getDateDebut() == null || end.isAfter(c.getDateDebut()));
    }

    private static String startActionCode(String target) {
        return switch (target) {
            case "STAGE_ACTIF"       -> "START_STAGE";
            case "MISSION_ACTIVE"    -> "START_MISSION";
            case "DETACHEMENT_ACTIF" -> "START_DETACHMENT";
            default                  -> "START_CONTRACT";
        };
    }

    /** Natures whose signed contract is required before the start (user decision, 2026-12-26). */
    private static final Set<String> SIGNATURE_REQUIRED = Set.of("CDI", "CDD", "CIVP");

    /**
     * A CDI / CDD / CIVP still waiting to start and without its signed contract. Nothing starts
     * it then: not RH, not the start job, not the creation. A deleted document does not count.
     * Stages, freelances and détachements have their own signature steps.
     */
    public boolean awaitsSignature(EmployeeContract c) {
        if (!SIGNATURE_REQUIRED.contains(natureOf(c)) || !"RECRUTEMENT".equals(c.getCurrentStatusCode())) return false;
        return c.getSignedDocumentId() == null
            || documentRepo.findById(c.getSignedDocumentId())
                .filter(d -> !Boolean.TRUE.equals(d.getIsDeleted())).isEmpty();
    }

    /**
     * The process steps RH can take now. SIGN_CONTRACT only while it is of use: once the start
     * date has come, « Démarrer » takes the signed contract itself. CANCEL_CONTRACT only while
     * the contract is unsigned: a signed one is broken, not cancelled.
     */
    List<ContractProcessAction> availableActions(EmployeeContract c) {
        boolean unsigned = awaitsSignature(c);
        boolean signable = unsigned
            && (c.getDateDebut() == null || c.getDateDebut().isAfter(LocalDate.now()));
        return ContractProcessAction.available(natureOf(c), c.getCurrentStatusCode()).stream()
            .filter(a -> a != ContractProcessAction.SIGN_CONTRACT || signable)
            .filter(a -> a != ContractProcessAction.CANCEL_CONTRACT || unsigned)
            .toList();
    }

    /**
     * Records the signed contract and starts the contract when its start date has come (else
     * ContractStartJob does, on that date). No effect on a contract that needs no signature or
     * has one. Unsecured like {@link #applyTransition}: the callers are guarded.
     */
    public ContractDetailDto attachSignedContract(Long contractId, Long documentId, Long by, String commentaire) {
        EmployeeContract c = contractRepo.findById(contractId)
            .orElseThrow(() -> new BusinessRuleException("D3-96", "Contrat introuvable."));
        if (!awaitsSignature(c)) return mapToDetailDto(c);
        recordSignature(c, documentId, by, commentaire);
        startIfDue(c, by, LocalDate.now(), "Démarrage à la date de début (contrat signé joint).");
        return mapToDetailDto(c);
    }

    /** Links the document and logs it; the status does not change. */
    void recordSignature(EmployeeContract c, Long documentId, Long by, String commentaire) {
        c.setSignedDocumentId(documentId);
        c.setUpdatedAt(OffsetDateTime.now());
        contractRepo.save(c);
        logTransition(c, c.getCurrentStatusCode(), c.getCurrentStatusCode(),
            ContractProcessAction.SIGN_CONTRACT.name(), by, commentaire, "document " + documentId);
    }

    private static final String SIGNATURE_MISSING =
        "Le contrat signé doit être joint avant de démarrer le contrat.";

    /**
     * Starts a waiting contract now, whatever its start date (RH: « Démarrer »). Logged like
     * any transition; the profile follows when it is the employee's current contract.
     * Security: the callers are guarded (process action endpoint, creation, start job).
     */
    public ContractDetailDto startContract(EmployeeContract c, Long by, String commentaire) {
        if (Boolean.TRUE.equals(c.getDossierLocked()) || !Boolean.TRUE.equals(c.getIsActive())) {
            throw new BusinessRuleException("D3-104", "Ce contrat n'est plus actif.");
        }
        String target = startTarget(c);
        if (target == null) {
            throw new BusinessRuleException("D3-96",
                "Ce contrat ne peut pas être démarré depuis le statut " + c.getCurrentStatusCode() + ".");
        }
        if (awaitsSignature(c)) {
            throw new BusinessRuleException("D3-96", SIGNATURE_MISSING);
        }
        if ("STAGE_ACTIF".equals(target)) c.setStageConventionSignee(true);
        ContractDetailDto result = applyTransition(c, target, startActionCode(target), by, commentaire, null, null, null);

        profileRepo.findById(c.getEmployeeProfile().getId())
            .filter(p -> isCurrentContractOf(p, c))
            .ifPresent(p -> {
                if ("PERIODE_ESSAI".equals(target)) {
                    // Feeds the home « Fin de période d'essai » card.
                    p.setIsOnProbation(true);
                    p.setProbationEndDate(LifecycleAlertJob.effectiveTrialEnd(c));
                } else {
                    p.setIsOnProbation(false);
                }
                if (c.getDateFinPrevue() != null) p.setContractEndDate(c.getDateFinPrevue());
                profileRepo.save(p);
            });
        return result;
    }

    /**
     * Starts the contract when it has a start, its start date has come and it is not waiting
     * for its signed contract. True when started.
     */
    public boolean startIfDue(EmployeeContract c, Long by, LocalDate today, String commentaire) {
        if (startTarget(c) == null || c.getDateDebut() == null || c.getDateDebut().isAfter(today)) return false;
        if (awaitsSignature(c)) return false;
        startContract(c, by, commentaire);
        return true;
    }

    /**
     * ContractStartJob, one contract per call (one transaction each: a failure on one never
     * rolls the others back). A détachement created before V169 sat in RECRUTEMENT, a status
     * its state machine never knew: it joins the process at the agreement first.
     */
    public boolean startDueContract(Long contractId, LocalDate today) {
        EmployeeContract c = contractRepo.findById(contractId).orElse(null);
        if (c == null || !Boolean.TRUE.equals(c.getIsActive()) || Boolean.TRUE.equals(c.getDossierLocked())) return false;
        if ("DETACHEMENT".equals(natureOf(c)) && "RECRUTEMENT".equals(c.getCurrentStatusCode())) {
            applyTransition(c, "ACCORD_DETACHEMENT", "SIGN_DETACHMENT_AGREEMENT", null,
                "Reprise : détachement créé avant la mise en place du processus.", null, null, null);
        }
        return startIfDue(c, null, today, AUTO_START_COMMENT);
    }

    /** Whether the profile points at this contract (or at none) — then it follows its status. */
    private static boolean isCurrentContractOf(EmployeeProfile p, EmployeeContract c) {
        return p.getCurrentContractId() == null || p.getCurrentContractId().equals(c.getId());
    }

    // ── Transition state ──────────────────────────────────────────────────────

    @PreAuthorize("hasPermission(null, 'RH_MANAGE_LIFECYCLE')")
    public ContractDetailDto transitionState(Long contractId, TransitionRequest dto, Long triggeredBy) {
        EmployeeContract contract = contractRepo.findById(contractId)
            .orElseThrow(() -> new BusinessRuleException("D3-96", "Contrat introuvable."));

        if (!stateMachine.isTransitionAllowed(
                natureOf(contract),
                contract.getCurrentStatusCode(),
                dto.getNewStatus())) {
            throw new BusinessRuleException("D3-96",
                "Transition non autorisée : " + contract.getCurrentStatusCode()
                + " → " + dto.getNewStatus()
                + " pour contrat type " + natureOf(contract) + ".");
        }

        if (Boolean.TRUE.equals(contract.getDossierLocked())) {
            throw new BusinessRuleException("D3-104",
                "Le dossier de ce collaborateur est verrouillé en lecture seule.");
        }

        // The generic transition must not be a way around the signed contract.
        if (List.of("PERIODE_ESSAI", "ACTIF").contains(dto.getNewStatus()) && awaitsSignature(contract)) {
            throw new BusinessRuleException("D3-96", SIGNATURE_MISSING);
        }

        return applyTransition(contract, dto.getNewStatus(), dto.getActionCode(), triggeredBy,
            dto.getCommentaire(), dto.getDocumentReference(), dto.getEndReasonCode(), null);
    }

    /**
     * Carries out a transition already checked by the caller (state machine, lock, rules):
     * status, end of an ending status, append-only log, profile, notification.
     *
     * <p>Public and unsecured on purpose — the start job and the process actions call it
     * through the proxy; every caller is a guarded entry point.
     *
     * <p>The profile follows the contract only when it is the employee's current contract: a
     * détachement (a second contract) no longer overwrites the status of the original one.
     */
    public ContractDetailDto applyTransition(EmployeeContract contract, String newStatus, String actionCode,
                                             Long triggeredBy, String commentaire, String documentReference,
                                             String endReasonCode, String metadata) {
        String previousStatus = contract.getCurrentStatusCode();

        if (endReasonCode != null) {
            contract.setEndReasonCode(endReasonCode);
        }
        if (TERMINAL_STATUSES.contains(newStatus)) {
            contract.setIsActive(false);
            if (contract.getDateFinReelle() == null) contract.setDateFinReelle(LocalDate.now());
            if ("INACTIF".equals(newStatus)) {
                contract.setDossierLocked(true);
            }
        }

        contract.setCurrentStatusCode(newStatus);
        contract.setUpdatedAt(OffsetDateTime.now());
        contractRepo.save(contract);

        logTransition(contract, previousStatus, newStatus, actionCode, triggeredBy, commentaire, documentReference, metadata);

        profileRepo.findById(contract.getEmployeeProfile().getId())
            .filter(p -> isCurrentContractOf(p, contract))
            .ifPresent(p -> {
                p.setLifecycleStatusCode(newStatus);
                profileRepo.save(p);
            });

        triggerTransitionNotifications(contract, previousStatus, newStatus, triggeredBy);

        return mapToDetailDto(contract);
    }

    // ── Validate trial period ─────────────────────────────────────────────────

    @PreAuthorize("hasPermission(null, 'RH_VALIDATE_TRIAL_PERIOD')")
    public ContractDetailDto validateTrialPeriod(Long contractId, ValidateTrialRequest dto, Long validatedBy) {
        EmployeeContract contract = contractRepo.findById(contractId)
            .orElseThrow(() -> new BusinessRuleException("D3-96", "Contrat introuvable."));

        if (!"PERIODE_ESSAI".equals(contract.getCurrentStatusCode())) {
            throw new BusinessRuleException("D3-96",
                "Ce contrat n'est pas en période d'essai.");
        }

        String newStatus  = Boolean.TRUE.equals(dto.getApproved()) ? "ACTIF"      : "RUPTURE_PE";
        String actionCode = Boolean.TRUE.equals(dto.getApproved()) ? "VALIDATE_PE": "RUPTURE_PE";

        ContractDetailDto result = transitionState(contractId,
            TransitionRequest.builder()
                .newStatus(newStatus)
                .actionCode(actionCode)
                .commentaire(dto.getCommentaire())
                .build(),
            validatedBy);

        // The trial is over either way: the profile's flag feeds the home « Fin de période
        // d'essai » card, which otherwise kept listing a confirmed employee.
        profileRepo.findById(contract.getEmployeeProfile().getId()).ifPresent(p -> {
            p.setIsOnProbation(false);
            profileRepo.save(p);
        });
        return result;
    }

    // ── Trial period: renew ───────────────────────────────────────────────────

    /**
     * One more trial period: the contract stays PERIODE_ESSAI with a new end date.
     *
     * Rules (contract_type_config of the contract's nature): the trial must be renewable,
     * renewed fewer than {@code trial_max_renewals} times, decided before it ends, and the
     * renewal may not be longer than the initial trial — the usual legal bound.
     */
    @PreAuthorize("hasPermission(null, 'RH_VALIDATE_TRIAL_PERIOD')")
    public ContractDetailDto renewTrialPeriod(Long contractId, LocalDate newEnd, String commentaire, Long renewedBy) {
        EmployeeContract contract = contractRepo.findById(contractId)
            .orElseThrow(() -> new BusinessRuleException("D3-96", "Contrat introuvable."));
        if (!"PERIODE_ESSAI".equals(contract.getCurrentStatusCode())) {
            throw new BusinessRuleException("D3-96", "Ce contrat n'est pas en période d'essai.");
        }
        if (Boolean.TRUE.equals(contract.getDossierLocked())) {
            throw new BusinessRuleException("D3-104",
                "Le dossier de ce collaborateur est verrouillé en lecture seule.");
        }
        ContractRules rules = rulesOf(contract);
        if (!rules.trialRenewable()) {
            throw new BusinessRuleException("D3-96",
                "La période d'essai de ce type de contrat n'est pas renouvelable.");
        }
        long done = trialRenewalCount(contractId);
        int max = rules.trialMaxRenewals();
        if (done >= max) {
            throw new BusinessRuleException("D3-96",
                "La période d'essai a déjà été renouvelée " + done + " fois (maximum : " + max + ").");
        }
        LocalDate currentEnd = LifecycleAlertJob.effectiveTrialEnd(contract);
        if (currentEnd == null) {
            throw new BusinessRuleException("D3-96", "Ce contrat n'a pas de date de fin de période d'essai.");
        }
        if (LocalDate.now().isAfter(currentEnd)) {
            throw new BusinessRuleException("D3-96",
                "Le renouvellement doit être décidé avant la fin de la période d'essai (" + currentEnd + ").");
        }
        if (newEnd == null || !newEnd.isAfter(currentEnd)) {
            throw new BusinessRuleException("D3-96",
                "La nouvelle date de fin doit être postérieure au " + currentEnd + ".");
        }
        if (contract.getDateDebut() != null && contract.getDateFinPeriodeEssai() != null) {
            long initial = ChronoUnit.DAYS.between(contract.getDateDebut(), contract.getDateFinPeriodeEssai());
            long asked   = ChronoUnit.DAYS.between(currentEnd, newEnd);
            if (initial > 0 && asked > initial) {
                throw new BusinessRuleException("D3-96",
                    "Le renouvellement (" + asked + " j) ne peut pas dépasser la période d'essai initiale ("
                    + initial + " j).");
            }
        }

        contract.setPeriodeEssaiRenouvelee(true);
        contract.setDateFinPeRenouvellement(newEnd);
        contract.setUpdatedAt(OffsetDateTime.now());
        contractRepo.save(contract);

        logTransition(contract, "PERIODE_ESSAI", "PERIODE_ESSAI",
            ContractDecisionAction.RENEW_TRIAL.name(), renewedBy, commentaire, null,
            dateMove(currentEnd, newEnd));

        profileRepo.findById(contract.getEmployeeProfile().getId()).ifPresent(p -> {
            p.setProbationEndDate(newEnd);
            p.setIsOnProbation(true);
            profileRepo.save(p);
        });
        // The new end date is a new TRIAL_PERIOD_END occurrence: LifecycleAlertJob reads
        // dateFinPeRenouvellement (effectiveTrialEnd), nothing to plan here.
        return mapToDetailDto(contract);
    }

    /** How many times this contract's trial was renewed — counted from the append-only log. */
    public long trialRenewalCount(Long contractId) {
        return transitionRepo.countByContract_IdAndActionCode(contractId, ContractDecisionAction.RENEW_TRIAL.name());
    }

    // ── Contract: extend (CIVP, stage, mission, détachement) ──────────────────

    /**
     * Moves the planned end date further. Bounded by the nature's maximum duration where the
     * configuration has one (CIVP, stage). A CDD is renewed through renewCDD, not here.
     */
    @PreAuthorize("hasPermission(null, 'RH_MANAGE_LIFECYCLE')")
    public ContractDetailDto extendContract(Long contractId, LocalDate newEnd, String commentaire, Long extendedBy) {
        EmployeeContract contract = contractRepo.findById(contractId)
            .orElseThrow(() -> new BusinessRuleException("D3-97", "Contrat introuvable."));
        if (Boolean.TRUE.equals(contract.getDossierLocked()) || !Boolean.TRUE.equals(contract.getIsActive())) {
            throw new BusinessRuleException("D3-104", "Ce contrat n'est plus actif.");
        }
        String nature = natureOf(contract);
        if ("CDD".equals(nature)) {
            throw new BusinessRuleException("D3-97", "Un CDD se renouvelle, il ne se prolonge pas.");
        }
        LocalDate currentEnd = contract.getDateFinPrevue();
        if (currentEnd == null) {
            throw new BusinessRuleException("D3-97", "Ce contrat n'a pas de date de fin prévue.");
        }
        if (newEnd == null || !newEnd.isAfter(currentEnd)) {
            throw new BusinessRuleException("D3-97",
                "La nouvelle date de fin doit être postérieure au " + currentEnd + ".");
        }
        // Détachement: « renouvellement de l'accord bilatéral avant terme », while it runs.
        if ("DETACHEMENT".equals(nature)) {
            if (!"DETACHEMENT_ACTIF".equals(contract.getCurrentStatusCode())) {
                throw new BusinessRuleException("D3-97", "Seul un détachement actif peut être renouvelé.");
            }
            if (LocalDate.now().isAfter(currentEnd)) {
                throw new BusinessRuleException("D3-97",
                    "L'accord de détachement doit être renouvelé avant son terme (" + currentEnd + ").");
            }
        }
        ContractTypeConfig config = configRepo.findForType(contract.getPaysId(), contract.getContractTypeId(), nature).orElse(null);
        Integer maxMonths = config == null ? null : switch (nature) {
            case "CIVP"  -> config.getCivpMaxDurationMonths()  != null ? config.getCivpMaxDurationMonths()  : 12;
            case "STAGE" -> config.getStageMaxDurationMonths() != null ? config.getStageMaxDurationMonths() : 6;
            default      -> null;
        };
        if (maxMonths != null && contract.getDateDebut() != null) {
            // Strictly more than the maximum is refused: 12 months to the day is allowed.
            if (newEnd.isAfter(contract.getDateDebut().plusMonths(maxMonths))) {
                throw new BusinessRuleException("D3-97",
                    "La durée totale ne peut pas dépasser " + maxMonths + " mois (au plus tard le "
                    + contract.getDateDebut().plusMonths(maxMonths) + ").");
            }
        }

        LocalDate previousEnd = contract.getDateFinPrevue();
        contract.setDateFinPrevue(newEnd);
        if ("DETACHEMENT".equals(nature)) contract.setDetachementRetourPrevu(newEnd);
        contract.setUpdatedAt(OffsetDateTime.now());
        contractRepo.save(contract);

        logTransition(contract, contract.getCurrentStatusCode(), contract.getCurrentStatusCode(),
            ContractDecisionAction.EXTEND.name(), extendedBy, commentaire, null,
            dateMove(previousEnd, newEnd));

        profileRepo.findById(contract.getEmployeeProfile().getId()).ifPresent(p -> {
            p.setContractEndDate(newEnd);
            profileRepo.save(p);
        });
        return mapToDetailDto(contract);
    }

    // ── CDD: renew ────────────────────────────────────────────────────────────

    @PreAuthorize("hasPermission(null, 'RH_MANAGE_LIFECYCLE')")
    public ContractDetailDto renewCDD(Long contractId, RenewCDDRequest dto, Long renewedBy) {
        EmployeeContract contract = contractRepo.findById(contractId)
            .orElseThrow(() -> new BusinessRuleException("D3-97", "Contrat introuvable."));

        if (!"CDD".equals(natureOf(contract))) {
            throw new BusinessRuleException("D3-97", "Ce contrat n'est pas un CDD.");
        }
        if (Boolean.TRUE.equals(contract.getDossierLocked()) || !Boolean.TRUE.equals(contract.getIsActive())) {
            throw new BusinessRuleException("D3-104", "Ce contrat n'est plus actif.");
        }
        // A renewed CDD (RENOUVELLEMENT_CDD) is still a running CDD: it can be renewed again
        // while it stays under the country's maximum (spec default: 1).
        if (!List.of("ACTIF", "RENOUVELLEMENT_CDD").contains(contract.getCurrentStatusCode())) {
            throw new BusinessRuleException("D3-97",
                "Seul un CDD en cours (actif ou déjà renouvelé) peut être renouvelé.");
        }
        int done = contract.getCddRenouvellementCount() != null ? contract.getCddRenouvellementCount() : 0;
        int max  = cddMaxRenewals(contract);
        if (done >= max) {
            throw new BusinessRuleException("D3-97",
                "Ce CDD a déjà été renouvelé " + done + " fois : maximum atteint (" + max
                + " — Listes configurables › Type de contrat).");
        }
        if (contract.getDateFinPrevue() != null
                && LocalDate.now().isAfter(contract.getDateFinPrevue())) {
            throw new BusinessRuleException("D3-97",
                "Le renouvellement doit être formalisé avant la date de terme initiale.");
        }
        if (dto.getNewDateFin() == null
                || (contract.getDateFinPrevue() != null && !dto.getNewDateFin().isAfter(contract.getDateFinPrevue()))) {
            throw new BusinessRuleException("D3-97",
                "La nouvelle date de fin doit être postérieure au " + contract.getDateFinPrevue() + ".");
        }

        String previousStatus = contract.getCurrentStatusCode();
        LocalDate previousCddEnd = contract.getDateFinPrevue();
        contract.setDateFinPrevue(dto.getNewDateFin());
        contract.setCddRenouvellementCount(done + 1);
        contract.setCurrentStatusCode("RENOUVELLEMENT_CDD");
        contract.setUpdatedAt(OffsetDateTime.now());
        contractRepo.save(contract);

        logTransition(contract, previousStatus, "RENOUVELLEMENT_CDD",
            "RENEWAL_CDD", renewedBy, dto.getCommentaire(), null,
            dateMove(previousCddEnd, dto.getNewDateFin()));

        profileRepo.findById(contract.getEmployeeProfile().getId())
            .filter(p -> isCurrentContractOf(p, contract))
            .ifPresent(p -> {
                p.setLifecycleStatusCode("RENOUVELLEMENT_CDD");
                p.setContractEndDate(dto.getNewDateFin());
                profileRepo.save(p);
            });

        // The new end date is a new alert occurrence (the ledger is keyed by target date), so
        // LifecycleAlertJob announces it without anything to plan here.

        return mapToDetailDto(contract);
    }

    // ── CDD / CIVP: convert to CDI ────────────────────────────────────────────

    /**
     * CDD → CDI stays a direct RH action. CIVP → CDI rests on an APPROVED conversion request
     * (CdiConversionService: technical &amp; salary validation, escalation); the request is
     * marked converted with the new CDI contract.
     */
    @PreAuthorize("hasPermission(null, 'RH_MANAGE_LIFECYCLE')")
    public ContractDetailDto convertToCDI(Long contractId, ConvertToCDIRequest dto, Long convertedBy) {
        EmployeeContract cdd = contractRepo.findById(contractId)
            .orElseThrow(() -> new BusinessRuleException("D3-97", "Contrat introuvable."));

        String nature = natureOf(cdd);
        if (!"CDD".equals(nature) && !"CIVP".equals(nature)) {
            throw new BusinessRuleException("D3-97", "Seul un CDD ou un CIVP peut être converti en CDI.");
        }
        CdiConversionRequest approved = "CIVP".equals(nature) ? cdiConversionService.requireApproved(contractId) : null;
        LocalDate cdiStart = dto.getCdiStartDate();
        if (cdiStart != null && cdd.getDateDebut() != null && cdiStart.isBefore(cdd.getDateDebut())) {
            throw new BusinessRuleException("D3-97",
                "Le CDI ne peut pas commencer avant le contrat qu'il remplace (" + cdd.getDateDebut() + ").");
        }

        // The old contract is CLOSED, not left running: CONVERSION_CDI is terminal, so it turns
        // inactive (no expiry alert, no « Décider ») and stays in the history. It ends the day
        // before the CDI starts. No indemnité de précarité is due on a conversion.
        transitionState(contractId,
            TransitionRequest.builder()
                .newStatus("CONVERSION_CDI")
                .actionCode("CONVERT_TO_CDI")
                .commentaire(dto.getCommentaire() != null && !dto.getCommentaire().isBlank()
                    ? "Conversion en CDI — " + dto.getCommentaire().trim() : "Conversion en CDI")
                .build(),
            convertedBy);
        if (cdiStart != null) {
            LocalDate last = cdiStart.minusDays(1);
            cdd.setDateFinReelle(cdd.getDateDebut() != null && last.isBefore(cdd.getDateDebut()) ? cdd.getDateDebut() : last);
            contractRepo.save(cdd);
        }

        // The CDI's trial starts from zero (spec): computed from the CDI rules. It starts now
        // when its start date has come, else on that date (ContractStartJob).
        CreateContractRequest cdiRequest = new CreateContractRequest();
        cdiRequest.setEmployeeProfileId(cdd.getEmployeeProfile().getId());
        cdiRequest.setPaysId(cdd.getPaysId());
        cdiRequest.setContractTypeCode("CDI");
        cdiRequest.setDateDebut(cdiStart);
        cdiRequest.setNoticePeriodDays(cdd.getNoticePeriodDays());

        ContractDetailDto cdi = createContract(cdiRequest, convertedBy);
        if (approved != null) {
            cdiConversionService.markConverted(approved, cdi.getId(), cdiStart, convertedBy);
        }

        // The profile now describes the CDI: its type, and no end date any more.
        profileRepo.findById(cdd.getEmployeeProfile().getId()).ifPresent(p -> {
            try {
                p.setContractTypeId(contractTypeRefs.toStored("CDI", cdd.getPaysId()));
            } catch (RuntimeException e) {
                log.warn("Profile {} keeps its contract type: no CDI value in the list for pays {}",
                    p.getId(), cdd.getPaysId());
            }
            p.setContractEndDate(null);
            profileRepo.save(p);
        });
        return cdi;
    }

    /** How many times a CDD of this contract's country may be renewed (spec default: 1). */
    public int cddMaxRenewals(EmployeeContract c) {
        return configRepo.findForType(c.getPaysId(), c.getContractTypeId(), "CDD")
            .map(ContractTypeConfig::getCddMaxRenewals)
            .filter(Objects::nonNull)
            .orElse(1);
    }

    // ── Profile → contract date sync ──────────────────────────────────────────

    /**
     * Copies the end dates edited on the profile onto the profile's current, active contract.
     *
     * The profile form edits employee_profiles.contract_end_date / probation_end_date, but the
     * alerts read employee_contracts. Without this an HR correction on the profile left the
     * alert announcing the old date — or nothing. Null means "not sent", never "clear".
     * Security: the caller (profile update) is already permission-guarded.
     */
    public void syncContractDatesFromProfile(Long contractId, LocalDate contractEnd, LocalDate probationEnd) {
        if (contractId == null || (contractEnd == null && probationEnd == null)) return;
        contractRepo.findById(contractId)
            .filter(c -> Boolean.TRUE.equals(c.getIsActive()))
            .ifPresent(c -> {
                boolean changed = false;
                if (contractEnd != null && !contractEnd.equals(c.getDateFinPrevue())) {
                    c.setDateFinPrevue(contractEnd);
                    changed = true;
                }
                // Only while the trial is still running: once validated, the date is history.
                if (probationEnd != null
                        && List.of("RECRUTEMENT", "PERIODE_ESSAI").contains(c.getCurrentStatusCode())
                        && !probationEnd.equals(c.getDateFinPeriodeEssai())) {
                    c.setDateFinPeriodeEssai(probationEnd);
                    changed = true;
                }
                if (changed) {
                    c.setUpdatedAt(OffsetDateTime.now());
                    contractRepo.save(c);
                }
            });
    }

    // ── Query methods ─────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    @PreAuthorize("@profileAccess.canReadContracts(authentication)")
    public List<ContractListDto> getContractsForEmployee(Long employeeProfileId) {
        return contractRepo.findByEmployeeProfileIdOrderByCreatedAtDesc(employeeProfileId)
            .stream().map(this::mapToListDto).collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    @PreAuthorize("@profileAccess.canReadContracts(authentication)")
    public ContractDetailDto getContract(Long contractId) {
        return contractRepo.findById(contractId)
            .map(this::mapToDetailDto)
            .orElseThrow(() -> new BusinessRuleException("D3-96", "Contrat introuvable."));
    }

    @Transactional(readOnly = true)
    @PreAuthorize("@profileAccess.canReadContracts(authentication)")
    public List<ContractTransitionHistoryDto> getContractHistory(Long contractId) {
        return withNames(transitionRepo.findByContractIdOrderByTriggeredAtAsc(contractId)
            .stream().map(this::mapToHistoryDto).collect(Collectors.toList()));
    }

    @Transactional(readOnly = true)
    @PreAuthorize("@profileAccess.canReadContracts(authentication)")
    public List<ContractTransitionHistoryDto> getEmployeeLifecycleHistory(Long employeeProfileId) {
        return withNames(transitionRepo.findByEmployeeProfileIdOrderByTriggeredAtDescIdDesc(employeeProfileId)
            .stream().map(this::mapToHistoryDto).collect(Collectors.toList()));
    }

    /** Fills triggeredByName from Users in one query. Never throws: a name is a nicety. */
    private List<ContractTransitionHistoryDto> withNames(List<ContractTransitionHistoryDto> list) {
        List<Long> ids = list.stream().map(ContractTransitionHistoryDto::getTriggeredByUserId)
            .filter(java.util.Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) return list;
        try {
            String in = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
            java.util.Map<Long, String> names = new java.util.HashMap<>();
            jdbc.query("SELECT id, COALESCE(NULLIF(LTRIM(RTRIM(fullName)), ''), username) AS name "
                     + "FROM [dbo].[Users] WHERE id IN (" + in + ")",
                rs -> { names.put(rs.getLong("id"), rs.getString("name")); }, ids.toArray());
            list.forEach(h -> h.setTriggeredByName(names.get(h.getTriggeredByUserId())));
        } catch (Exception e) {
            log.debug("Transition author lookup failed: {}", e.getMessage());
        }
        return list;
    }

    @Transactional(readOnly = true)
    @PreAuthorize("hasPermission(null, 'RH_MANAGE_ALERTS')")
    public List<LifecycleAlertDto> getAlerts(Long paysId, Boolean acknowledged) {
        List<EmployeeLifecycleAlert> alerts;
        if (acknowledged == null) {
            alerts = alertRepo.findAll();
        } else {
            alerts = alertRepo.findAll().stream()
                .filter(a -> acknowledged.equals(a.getIsAcknowledged()))
                .collect(Collectors.toList());
        }
        if (paysId != null) {
            alerts = alerts.stream()
                .filter(a -> paysId.equals(a.getContract().getPaysId()))
                .collect(Collectors.toList());
        }
        return alerts.stream().map(this::mapToAlertDto).collect(Collectors.toList());
    }

    @PreAuthorize("hasPermission(null, 'RH_MANAGE_ALERTS')")
    public LifecycleAlertDto acknowledgeAlert(Long alertId, Long userId) {
        EmployeeLifecycleAlert alert = alertRepo.findById(alertId)
            .orElseThrow(() -> new BusinessRuleException("D3-103", "Alerte introuvable."));
        alert.setIsAcknowledged(true);
        alert.setAcknowledgedBy(userId);
        alert.setAcknowledgedAt(OffsetDateTime.now());
        alertRepo.save(alert);
        return mapToAlertDto(alert);
    }

    @Transactional(readOnly = true)
    public ContractTypeConfigDto getConfig(Long paysId, String contractTypeCode) {
        // Accepts a code or a list id; the config is per nature, borrowed from Tunisie if missing.
        return configRepo.findForNature(paysId, contractTypeRefs.natureOf(contractTypeCode, paysId))
            .map(this::mapToConfigDto)
            .orElseThrow(() -> new BusinessRuleException("D3-105",
                "Configuration introuvable pour pays=" + paysId + " type=" + contractTypeCode));
    }

    /** Every configured contract type of one pays — the admin screen's grid. */
    @Transactional(readOnly = true)
    @PreAuthorize("hasPermission(null, 'RH_MANAGE_ALERTS')")
    public List<ContractTypeConfigDto> listConfigs(Long paysId) {
        requireConfigInScope(paysId);
        return configRepo.findByPaysId(paysId).stream()
            .sorted(Comparator.comparing(ContractTypeConfig::getContractTypeCode))
            .map(this::mapToConfigDto)
            .collect(Collectors.toList());
    }

    // ── Rules per CONTRACT TYPE (V170) — Listes configurables › Type de contrat ──

    /**
     * The rules of every contract type of an entity (its own values + the shared ones): the
     * type's own row, else — {@code inherited = true} — what it follows today (its nature's).
     */
    @Transactional(readOnly = true)
    public List<ContractTypeConfigDto> listTypeConfigs(Long paysId) {
        if (paysId == null) return List.of();
        return contractTypeRefs.valuesOf(paysId).stream()
            .map(v -> {
                String nature = com.daf360.rh.lists.ContractTypeRefs.natureOf(v);
                Optional<ContractTypeConfig> own = configRepo.findByPaysIdAndContractTypeValueId(paysId, v.getId());
                ContractTypeConfig cfg = own.or(() -> configRepo.findForNature(paysId, nature)).orElse(null);
                ContractTypeConfigDto dto = cfg != null ? mapToConfigDto(cfg)
                    : ContractTypeConfigDto.builder().paysId(paysId).contractTypeCode(nature).build();
                dto.setContractTypeValueId(v.getId());
                dto.setContractTypeCode(nature);
                dto.setInherited(own.isEmpty());
                if (own.isEmpty()) dto.setId(null);
                return dto;
            })
            .toList();
    }

    /**
     * Saves the rules of ONE contract type in an entity. The first save creates the type's row
     * as a copy of what it followed until then (its nature's row), then applies the edit — so a
     * partial form never resets the fields it does not show.
     */
    @PreAuthorize("hasPermission(null, 'ADMIN_ROLES') or hasPermission(null, 'ADMIN_LISTS')")
    public ContractTypeConfigDto saveTypeConfig(Long paysId, Long typeValueId,
                                                UpdateContractTypeConfigRequest dto, Long by) {
        if (paysId == null || typeValueId == null) {
            throw new BusinessRuleException("D3-105", "Entité et type de contrat obligatoires.");
        }
        com.daf360.rh.lists.ConfigurableListValue type = contractTypeRefs.find(String.valueOf(typeValueId), paysId)
            .filter(v -> v.getPaysId() == null || v.getPaysId().equals(paysId))
            .orElseThrow(() -> new BusinessRuleException("D3-105",
                "Type de contrat inconnu pour cette entité : " + typeValueId + "."));
        String nature = com.daf360.rh.lists.ContractTypeRefs.natureOf(type);

        ContractTypeConfig row = configRepo.findByPaysIdAndContractTypeValueId(paysId, typeValueId)
            .orElseGet(() -> copyOf(configRepo.findForNature(paysId, nature).orElse(null), paysId, nature, typeValueId));
        row.setContractTypeCode(nature);   // follows the type's « catégorie légale »
        row.setUpdatedBy(by);
        row = configRepo.save(row);
        return dto != null ? updateConfig(row.getId(), dto, by) : mapToConfigDto(row);
    }

    /** A new type row carrying the values of {@code src} (or the defaults when there is none). */
    private static ContractTypeConfig copyOf(ContractTypeConfig src, Long paysId, String nature, Long typeValueId) {
        ContractTypeConfig c = ContractTypeConfig.builder()
            .paysId(paysId)
            .contractTypeCode(nature)
            .contractTypeValueId(typeValueId)
            .trialPeriodDaysStandard("CDI".equals(nature) ? 90 : 0)
            .trialPeriodDaysManager("CDI".equals(nature) ? 180 : 0)
            .build();
        if (src == null) return c;
        c.setTrialPeriodDaysStandard(src.getTrialPeriodDaysStandard());
        c.setTrialPeriodDaysManager(src.getTrialPeriodDaysManager());
        c.setTrialPeriodRenewable(src.getTrialPeriodRenewable());
        c.setTrialMaxRenewals(src.getTrialMaxRenewals());
        c.setTrialDecisions(src.getTrialDecisions());
        c.setEndDecisions(src.getEndDecisions());
        c.setAlertDaysBeforeExpiry(src.getAlertDaysBeforeExpiry());
        c.setAlertDaysBeforeTrialEnd(src.getAlertDaysBeforeTrialEnd());
        c.setIndemnityRatePct(src.getIndemnityRatePct());
        c.setIndemnityApplicable(src.getIndemnityApplicable());
        c.setCivpMaxAge(src.getCivpMaxAge());
        c.setCivpMaxDurationMonths(src.getCivpMaxDurationMonths());
        c.setCivpAnetiRequired(src.getCivpAnetiRequired());
        c.setStageMaxDurationMonths(src.getStageMaxDurationMonths());
        c.setStageMinGratificationMonths(src.getStageMinGratificationMonths());
        c.setCddMaxRenewals(src.getCddMaxRenewals());
        c.setCddTrialDaysPerWeek(src.getCddTrialDaysPerWeek());
        c.setCddTrialShortMonths(src.getCddTrialShortMonths());
        c.setCddTrialCapShortDays(src.getCddTrialCapShortDays());
        c.setCddTrialCapLongDays(src.getCddTrialCapLongDays());
        return c;
    }

    /**
     * Creates the row for a (pays, contract type) that has none.
     *
     * Only pays_id=1 was ever seeded, so every other entity had no row: contract creation
     * threw D3-95 there and no expiry alert could be configured. The admin screen offers to
     * create the missing types from here, with the entity defaults unless values are given.
     */
    @PreAuthorize("hasPermission(null, 'RH_MANAGE_ALERTS')")
    public ContractTypeConfigDto createConfig(Long paysId, String contractTypeCode,
                                              UpdateContractTypeConfigRequest dto, Long createdBy) {
        if (paysId == null || contractTypeCode == null || contractTypeCode.isBlank()) {
            throw new BusinessRuleException("D3-105", "Pays et type de contrat obligatoires.");
        }
        requireConfigInScope(paysId);
        // Rows are keyed by nature (CDI, CDD…): a list value (id or code) is reduced to its
        // nature, so the row is the one createContract / the alert job will actually read.
        String requested = contractTypeCode.trim().toUpperCase();
        String code = com.daf360.rh.lists.ContractTypeRefs.NATURES.contains(requested) ? requested
            : contractTypeRefs.find(contractTypeCode.trim(), paysId)
                .map(com.daf360.rh.lists.ContractTypeRefs::natureOf)
                .orElseThrow(() -> new BusinessRuleException("D3-105",
                    "Type de contrat inconnu : " + contractTypeCode + "."));
        if (configRepo.findByPaysIdAndContractTypeCode(paysId, code).isPresent()) {
            throw new BusinessRuleException("D3-105",
                "Une configuration existe déjà pour ce pays et ce type de contrat.");
        }
        ContractTypeConfig config = ContractTypeConfig.builder()
            .paysId(paysId)
            .contractTypeCode(code)
            .trialPeriodDaysStandard("CDI".equals(code) ? 90 : 0)
            .trialPeriodDaysManager("CDI".equals(code) ? 180 : 0)
            .updatedBy(createdBy)
            .build();
        config = configRepo.save(config);
        // Same field-by-field rules as an edit, so a create can carry the lead times.
        return dto != null ? updateConfig(config.getId(), dto, createdBy) : mapToConfigDto(config);
    }

    @PreAuthorize("hasPermission(null, 'RH_MANAGE_ALERTS')")
    public ContractTypeConfigDto updateConfig(Long configId, UpdateContractTypeConfigRequest dto, Long updatedBy) {
        ContractTypeConfig config = configRepo.findById(configId)
            .orElseThrow(() -> new BusinessRuleException("D3-105", "Configuration introuvable."));
        requireConfigInScope(config.getPaysId());

        validateLeadDays(dto.getAlertDaysBeforeExpiry());
        validateLeadDays(dto.getAlertDaysBeforeTrialEnd());

        if (dto.getTrialPeriodDaysStandard()    != null) config.setTrialPeriodDaysStandard(dto.getTrialPeriodDaysStandard());
        if (dto.getTrialPeriodDaysManager()     != null) config.setTrialPeriodDaysManager(dto.getTrialPeriodDaysManager());
        if (dto.getTrialPeriodRenewable()       != null) config.setTrialPeriodRenewable(dto.getTrialPeriodRenewable());
        if (dto.getTrialMaxRenewals()           != null) config.setTrialMaxRenewals(dto.getTrialMaxRenewals());
        if (dto.getTrialDecisions() != null) {
            config.setTrialDecisions(decisionsCsv(dto.getTrialDecisions(), ContractDecisionAction.Moment.TRIAL_END));
        }
        if (dto.getEndDecisions() != null) {
            config.setEndDecisions(decisionsCsv(dto.getEndDecisions(), ContractDecisionAction.Moment.CONTRACT_END));
        }
        if (dto.getAlertDaysBeforeExpiry()      != null) config.setAlertDaysBeforeExpiry(dto.getAlertDaysBeforeExpiry());
        if (dto.getAlertDaysBeforeTrialEnd()    != null) config.setAlertDaysBeforeTrialEnd(dto.getAlertDaysBeforeTrialEnd());
        if (dto.getIndemnityRatePct()           != null) config.setIndemnityRatePct(dto.getIndemnityRatePct());
        if (dto.getIndemnityApplicable()        != null) config.setIndemnityApplicable(dto.getIndemnityApplicable());
        if (dto.getCivpMaxAge()                 != null) config.setCivpMaxAge(dto.getCivpMaxAge());
        if (dto.getCivpMaxDurationMonths()      != null) config.setCivpMaxDurationMonths(dto.getCivpMaxDurationMonths());
        if (dto.getCivpAnetiRequired()          != null) config.setCivpAnetiRequired(dto.getCivpAnetiRequired());
        if (dto.getStageMaxDurationMonths()     != null) config.setStageMaxDurationMonths(dto.getStageMaxDurationMonths());
        if (dto.getStageMinGratificationMonths()!= null) config.setStageMinGratificationMonths(dto.getStageMinGratificationMonths());
        if (dto.getCddMaxRenewals()             != null) config.setCddMaxRenewals(dto.getCddMaxRenewals());
        if (dto.getCddTrialDaysPerWeek()        != null) config.setCddTrialDaysPerWeek(dto.getCddTrialDaysPerWeek());
        if (dto.getCddTrialShortMonths()        != null) config.setCddTrialShortMonths(dto.getCddTrialShortMonths());
        if (dto.getCddTrialCapShortDays()       != null) config.setCddTrialCapShortDays(dto.getCddTrialCapShortDays());
        if (dto.getCddTrialCapLongDays()        != null) config.setCddTrialCapLongDays(dto.getCddTrialCapLongDays());

        config.setUpdatedAt(OffsetDateTime.now());
        config.setUpdatedBy(updatedBy);
        configRepo.save(config);

        logConfigChange(config, updatedBy);
        return mapToConfigDto(config);
    }

    /**
     * Action codes sent by the admin screen → the stored CSV. An unknown code, or one that
     * belongs to the other moment (RENEW_CDD offered at the end of a trial…), is refused
     * rather than silently dropped: the admin must see what was not kept.
     */
    public static String decisionsCsv(List<String> codes, ContractDecisionAction.Moment moment) {
        List<String> out = new ArrayList<>();
        for (String code : codes) {
            ContractDecisionAction a = ContractDecisionAction.parse(code).orElseThrow(() ->
                new BusinessRuleException("D3-105", "Décision inconnue : " + code
                    + " — attendu : " + ContractDecisionAction.codes()));
            if (a.moment() != moment) {
                throw new BusinessRuleException("D3-105", "La décision " + a.name()
                    + " ne s'applique pas à ce moment du contrat.");
            }
            if (!out.contains(a.name())) out.add(a.name());
        }
        return String.join(",", out);
    }

    /** Decisions a config row offers at a moment — its CSV, or the nature's defaults when NULL. */
    public static List<ContractDecisionAction> decisionsOf(ContractTypeConfig c, String nature,
                                                           ContractDecisionAction.Moment moment) {
        String csv = c == null ? null
            : moment == ContractDecisionAction.Moment.TRIAL_END ? c.getTrialDecisions() : c.getEndDecisions();
        List<ContractDecisionAction> parsed = ContractDecisionAction.parseCsv(csv);
        return parsed != null ? parsed : ContractDecisionAction.defaults(nature, moment);
    }

    /** Also enforced by the DTO's @Min/@Max; repeated here because createConfig calls in directly. */
    private static void validateLeadDays(Integer days) {
        if (days != null && (days < 0 || days > LifecycleAlertJob.MAX_LEAD_DAYS)) {
            throw new BusinessRuleException("D3-105",
                "Le délai d'alerte doit être compris entre 0 et " + LifecycleAlertJob.MAX_LEAD_DAYS + " jours.");
        }
    }

    // ── CIVP validation (D3-98, D3-105) ──────────────────────────────────────

    void validateCIVPEligibility(EmployeeProfile profile, CreateContractRequest dto, ContractTypeConfig config) {
        if (profile.getDateOfBirth() != null) {
            int age    = Period.between(profile.getDateOfBirth(), LocalDate.now()).getYears();
            int maxAge = config.getCivpMaxAge() != null ? config.getCivpMaxAge() : 30;
            if (age >= maxAge) {
                throw new BusinessRuleException("D3-98",
                    "Le CIVP est réservé aux primo-demandeurs d'emploi de moins de "
                    + maxAge + " ans. Âge actuel : " + age + " ans.");
            }
        }
        if (dto.getDateFinPrevue() == null) {
            throw new BusinessRuleException("D3-98",
                "La date de fin est obligatoire pour un CIVP.");
        }
        long months    = ChronoUnit.MONTHS.between(dto.getDateDebut(), dto.getDateFinPrevue());
        int maxMonths  = config.getCivpMaxDurationMonths() != null ? config.getCivpMaxDurationMonths() : 12;
        if (months > maxMonths) {
            throw new BusinessRuleException("D3-98",
                "La durée du CIVP ne peut pas dépasser " + maxMonths
                + " mois (durée demandée : " + months + " mois).");
        }
        if (Boolean.TRUE.equals(config.getCivpAnetiRequired())
                && (dto.getCivpAnetiReference() == null || dto.getCivpAnetiReference().isBlank())) {
            throw new BusinessRuleException("D3-98",
                "La référence ANETI est obligatoire pour un CIVP en Tunisie.");
        }
    }

    // ── Préavis resolution (V69) ──────────────────────────────────────────────

    /** The préavis to freeze on the contract, and where it came from. */
    record ResolvedNotice(Integer days, String source) {
        static final ResolvedNotice UNKNOWN = new ResolvedNotice(null, null);
    }

    /**
     * The préavis from the offer the candidate ACCEPTED — not the latest round.
     *
     * Since V98 job_offers holds one row per negotiation round, so this needed a rule for
     * which round to read, and "the most recent" is the wrong one: a round drafted or
     * renegotiated after acceptance would retroactively change the préavis frozen onto a
     * signed contract. The accepted round is the one the candidate actually agreed to, and
     * it is immutable once decided.
     *
     * A candidate hired without going through an offer (the direct-hire path) matches
     * nothing here and falls through to the grade default below, exactly as before.
     */
    private static final String OFFER_NOTICE_SQL =
        "SELECT TOP 1 jo.notice_period_days " +
        "FROM [dbo].[employee_profiles] ep " +
        "JOIN [dbo].[job_offers] jo ON jo.candidate_id = ep.candidate_id " +
        "WHERE ep.id = ? AND jo.notice_period_days IS NOT NULL " +
        "  AND jo.status = 'ACCEPTED' " +
        "ORDER BY jo.decided_at DESC, jo.id DESC";

    private static final String GRADE_NOTICE_SQL =
        "SELECT g.notice_period_days " +
        "FROM [dbo].[employee_profiles] ep " +
        "JOIN [dbo].[grades] g ON g.id = ep.grade_id " +
        "WHERE ep.id = ?";

    /**
     * Resolves the préavis once, at creation time: explicit request value → the candidate's
     * offer → the employee's grade default → unknown.
     *
     * The request wins outright (including a deliberate 0) because that is RH confirming the
     * figure on the Contrat step, which is the last word by design. Nothing here is
     * recomputed later — see EmployeeContract.noticePeriodDays.
     */
    ResolvedNotice resolveNoticePeriod(CreateContractRequest dto, EmployeeProfile profile) {
        if (dto.getNoticePeriodDays() != null) {
            return new ResolvedNotice(dto.getNoticePeriodDays(), "MANUAL");
        }
        Integer fromOffer = queryNotice(OFFER_NOTICE_SQL, profile.getId());
        if (fromOffer != null) return new ResolvedNotice(fromOffer, "NEGOTIATED");

        Integer fromGrade = queryNotice(GRADE_NOTICE_SQL, profile.getId());
        if (fromGrade != null) return new ResolvedNotice(fromGrade, "GRADE_DEFAULT");

        // Loud, because a contract with no préavis makes the offboarding exit date
        // unknowable and nothing downstream can invent one.
        log.warn("Contract for profile {} created with NO préavis: no value supplied, no offer "
                 + "figure, and its grade has no default", profile.getId());
        return ResolvedNotice.UNKNOWN;
    }

    /** Never throws: a missing column or absent row must not block contract creation. */
    private Integer queryNotice(String sql, Long profileId) {
        try {
            List<Integer> rows = jdbc.queryForList(sql, Integer.class, profileId);
            return rows.isEmpty() ? null : rows.get(0);
        } catch (Exception ex) {
            log.debug("Préavis lookup failed for profile {}: {}", profileId, ex.getMessage());
            return null;
        }
    }

    // ── Trial period calculation ───────────────────────────────────────────────

    LocalDate calculateTrialEndDate(LocalDate dateDebut, String contractType,
                                     boolean isManager, ContractTypeConfig config) {
        return calculateTrialEndDate(dateDebut, null, contractType, isManager, config);
    }

    /**
     * End of the trial, from the country's rules.
     *
     * <p>CDD (spec, 2026-11-30): « 1 jour par semaine de contrat — maximum 2 semaines pour les
     * contrats ≤ 6 mois ». Days = full weeks between start and planned end × days per week,
     * capped at {@code cdd_trial_cap_short_days} (14) for a CDD of at most
     * {@code cdd_trial_short_months} (6) months, else {@code cdd_trial_cap_long_days} (30).
     * Without a planned end (should not happen for a CDD) the fixed standard days apply, as
     * before. 0 days = no trial: the contract starts straight in Actif.
     */
    LocalDate calculateTrialEndDate(LocalDate dateDebut, LocalDate dateFinPrevue, String contractType,
                                     boolean isManager, ContractTypeConfig config) {
        if (dateDebut == null) return null;
        return switch (contractType) {
            case "CDI" -> {
                int days = isManager
                    ? (config.getTrialPeriodDaysManager() != null ? config.getTrialPeriodDaysManager() : 90)
                    : (config.getTrialPeriodDaysStandard() != null ? config.getTrialPeriodDaysStandard() : 30);
                yield dateDebut.plusDays(days);
            }
            case "CDD"  -> {
                long days = cddTrialDays(dateDebut, dateFinPrevue, config);
                yield days > 0 ? dateDebut.plusDays(days) : null;
            }
            case "CIVP" -> dateDebut.plusMonths(1);
            default     -> null;  // STAGE/FREELANCE/DETACHEMENT have no trial period
        };
    }

    /** CDD trial length in days — see {@link #calculateTrialEndDate}. */
    static long cddTrialDays(LocalDate start, LocalDate end, ContractTypeConfig config) {
        if (end == null || !end.isAfter(start)) {
            return config.getTrialPeriodDaysStandard() != null ? config.getTrialPeriodDaysStandard() : 7;
        }
        int perWeek     = orDefault(config.getCddTrialDaysPerWeek(), 1);
        int shortMonths = orDefault(config.getCddTrialShortMonths(), 6);
        int capShort    = orDefault(config.getCddTrialCapShortDays(), 14);
        int capLong     = orDefault(config.getCddTrialCapLongDays(), 30);
        long weeks = Math.max(1, ChronoUnit.DAYS.between(start, end) / 7);
        boolean shortCdd = !end.isAfter(start.plusMonths(shortMonths));
        return Math.min(weeks * perWeek, shortCdd ? capShort : capLong);
    }

    private static int orDefault(Integer v, int d) { return v != null ? v : d; }

    // ── Append-only transition log (D3-104) ───────────────────────────────────

    void logTransition(EmployeeContract contract, String statutAvant, String statutApres,
                        String actionCode, Long triggeredBy,
                        String commentaire, String documentReference) {
        logTransition(contract, statutAvant, statutApres, actionCode, triggeredBy, commentaire, documentReference, null);
    }

    /** Metadata of a date move — « from=2026-11-19;to=2026-12-19 », read back by mapToHistoryDto. */
    static String dateMove(LocalDate from, LocalDate to) {
        if (from == null && to == null) return null;
        return "from=" + (from != null ? from : "") + ";to=" + (to != null ? to : "");
    }

    private static LocalDate metaDate(String metadata, String key) {
        if (metadata == null) return null;
        for (String part : metadata.split(";")) {
            String[] kv = part.split("=", 2);
            if (kv.length == 2 && kv[0].trim().equals(key) && !kv[1].isBlank()) {
                try { return LocalDate.parse(kv[1].trim()); } catch (Exception ignored) { return null; }
            }
        }
        return null;
    }

    void logTransition(EmployeeContract contract, String statutAvant, String statutApres,
                        String actionCode, Long triggeredBy,
                        String commentaire, String documentReference, String metadata) {
        try {
            EmployeeLifecycleTransition t = EmployeeLifecycleTransition.builder()
                .contract(contract)
                .employeeProfileId(contract.getEmployeeProfile().getId())
                .statutAvant(statutAvant)
                .statutApres(statutApres)
                .actionCode(actionCode)
                .triggeredByUserId(triggeredBy)
                .triggeredAt(OffsetDateTime.now())
                .commentaire(commentaire)
                .documentReference(documentReference)
                .metadata(metadata)
                .build();
            transitionRepo.save(t);
        } catch (Exception e) {
            // NEVER throw — audit must not block business operations
            log.error("Failed to log lifecycle transition for contract {}: {}",
                contract.getId(), e.getMessage());
        }
    }

    // ── Notifications (D3-103) ────────────────────────────────────────────────

    /**
     * Raises EMPLOYEE_STATUS_CHANGED through the routing engine.
     *
     * The two permissions this used to query by hand — RH_VIEW_CONTRACTS and
     * RH_MANAGE_LIFECYCLE — are now the rule's recipients (V92), so the audience and the
     * de-duplication are unchanged while the wording and channels become admin-editable.
     * @Async stays: the engine is async too, but a caller must not wait on either.
     */
    @Async
    void triggerTransitionNotifications(EmployeeContract contract,
                                         String previousStatus, String newStatus,
                                         Long triggeredBy) {
        try {
            Long profileId = contract.getEmployeeProfile().getId();
            notificationRoutingService.resolveAndDispatch(RoutingContext.builder()
                .eventCode("EMPLOYEE_STATUS_CHANGED")
                .paysId(contract.getPaysId())
                .entityType(NotificationEntityType.EMPLOYEE_PROFILE)
                .entityId(profileId)
                .templateVars(Map.of(
                    "employeeName",   loadEmployeeName(profileId),
                    "previousStatus", previousStatus != null ? previousStatus : "",
                    "newStatus",      newStatus != null ? newStatus : "",
                    "contractType",   contractTypeLabel(contract)))
                .build());
        } catch (Exception e) {
            log.error("triggerTransitionNotifications failed for contract {}: {}",
                contract.getId(), e.getMessage());
        }
    }

    String loadEmployeeName(Long employeeProfileId) {
        try {
            return jdbc.queryForObject(EMPLOYEE_NAME_SQL, String.class, employeeProfileId);
        } catch (Exception e) {
            return "Collaborateur";
        }
    }

    void logConfigChange(ContractTypeConfig config, Long updatedBy) {
        try {
            jdbc.update(
                "INSERT INTO [dbo].[audit_log] (user_id, action, entity_type, entity_id, new_value, timestamp) " +
                "VALUES (?, 'UPDATE_CONTRACT_TYPE_CONFIG', 'ContractTypeConfig', ?, ?, SYSDATETIMEOFFSET())",
                updatedBy, config.getId(),
                "pays=" + config.getPaysId() + " type=" + config.getContractTypeCode()
            );
        } catch (Exception e) {
            log.error("Config audit log failed: {}", e.getMessage());
        }
    }

    // ── Mappers ───────────────────────────────────────────────────────────────

    /** Lifecycle nature (CDI, CDD…) of a contract — what the rules and the state machine key on. */
    String natureOf(EmployeeContract c) {
        return contractTypeRefs.natureOf(c.getContractTypeId(), c.getPaysId());
    }

    /** The « Décider » rules of a contract: its type's own, else its nature's (see ContractRules). */
    public ContractRules rulesOf(EmployeeContract c) {
        String nature = natureOf(c);
        ContractTypeConfig config = configRepo.findForType(c.getPaysId(), c.getContractTypeId(), nature).orElse(null);
        return ContractRules.resolve(contractTypeRefs.find(c.getContractTypeId(), c.getPaysId()).orElse(null),
            config, nature);
    }

    /** The contract type as people know it (« contrat », « CDI — Durée indéterminée »…). */
    String contractTypeLabel(EmployeeContract c) {
        return contractTypeRefs.find(c.getContractTypeId(), c.getPaysId())
            .map(com.daf360.rh.lists.ConfigurableListValue::getLabelFr)
            .orElseGet(() -> c.getContractTypeId() != null ? c.getContractTypeId() : "");
    }

    ContractDetailDto mapToDetailDto(EmployeeContract c) {
        return ContractDetailDto.builder()
            .id(c.getId())
            .employeeProfileId(c.getEmployeeProfile().getId())
            .paysId(c.getPaysId())
            .contractTypeCode(natureOf(c))
            .contractTypeId(contractTypeRefs.idOf(c.getContractTypeId(), c.getPaysId()))
            .contractTypeLabel(contractTypeLabel(c))
            .currentStatusCode(c.getCurrentStatusCode())
            .dateDebut(c.getDateDebut())
            .dateFinPrevue(c.getDateFinPrevue())
            .dateFinReelle(c.getDateFinReelle())
            .dateFinPeriodeEssai(c.getDateFinPeriodeEssai())
            .periodeEssaiRenouvelee(c.getPeriodeEssaiRenouvelee())
            .dateFinPeRenouvellement(c.getDateFinPeRenouvellement())
            .noticePeriodDays(c.getNoticePeriodDays())
            .noticePeriodSource(c.getNoticePeriodSource())
            .endReasonCode(c.getEndReasonCode())
            .endNotes(c.getEndNotes())
            .referenceContrat(c.getReferenceContrat())
            .civpAnetiReference(c.getCivpAnetiReference())
            .civpConventionDate(c.getCivpConventionDate())
            .stageEcole(c.getStageEcole())
            .stageTuteurId(c.getStageTuteurId())
            .stageConventionSignee(c.getStageConventionSignee())
            .freelanceTjm(c.getFreelanceTjm())
            .freelanceDevise(c.getFreelanceDevise())
            .freelanceSociete(c.getFreelanceSociete())
            .detachementEntiteOrigineId(c.getDetachementEntiteOrigineId())
            .detachementEntiteAccueilId(c.getDetachementEntiteAccueilId())
            .detachementRetourPrevu(c.getDetachementRetourPrevu())
            .detachementOrigineContractId(c.getDetachementOrigineContractId())
            .cddRenouvellementCount(c.getCddRenouvellementCount())
            .cddContratParentId(c.getCddContratParent() != null ? c.getCddContratParent().getId() : null)
            .avenantParentId(c.getAvenantParent() != null ? c.getAvenantParent().getId() : null)
            .awaitingSignature(awaitsSignature(c))
            .isActive(c.getIsActive())
            .isArchived(c.getIsArchived())
            .dossierLocked(c.getDossierLocked())
            .createdBy(c.getCreatedBy())
            .createdAt(c.getCreatedAt())
            .updatedAt(c.getUpdatedAt())
            .build();
    }

    ContractListDto mapToListDto(EmployeeContract c) {
        ContractRules rules = rulesOf(c);
        Integer defaultNotice = c.getNoticePeriodDays() == null
            ? queryNotice(GRADE_NOTICE_SQL, c.getEmployeeProfile().getId())
            : null;
        String nature = natureOf(c);
        boolean unsigned = awaitsSignature(c);
        return ContractListDto.builder()
            .id(c.getId())
            .paysId(c.getPaysId())
            .processActions(Boolean.TRUE.equals(c.getDossierLocked()) ? List.of()
                : availableActions(c).stream()
                    .map(a -> ContractProcessOptionDto.builder()
                        .action(a.name())
                        .targetStatus(a.targetStatus(startTarget(c)))
                        .requiresDate(a.requiresDate())
                        .requiresComment(a.requiresComment())
                        .requiresConsent(a.requiresConsent())
                        .requiresFile(unsigned && (a == ContractProcessAction.SIGN_CONTRACT
                            || a == ContractProcessAction.START_CONTRACT))
                        .build())
                    .toList())
            .awaitingSignature(unsigned)
            .cddRenouvellementCount(c.getCddRenouvellementCount())
            .cddMaxRenewals("CDD".equals(nature) ? cddMaxRenewals(c) : null)
            .detachementEntiteOrigineId(c.getDetachementEntiteOrigineId())
            .detachementEntiteAccueilId(c.getDetachementEntiteAccueilId())
            .detachementOrigineContractId(c.getDetachementOrigineContractId())
            .endReasonCode(c.getEndReasonCode())
            .employeeProfileId(c.getEmployeeProfile().getId())
            .contractTypeCode(natureOf(c))
            .contractTypeId(contractTypeRefs.idOf(c.getContractTypeId(), c.getPaysId()))
            .contractTypeLabel(contractTypeLabel(c))
            .currentStatusCode(c.getCurrentStatusCode())
            .dateDebut(c.getDateDebut())
            .dateFinPrevue(c.getDateFinPrevue())
            .dateFinPeriodeEssai(c.getDateFinPeriodeEssai())
            .periodeEssaiRenouvelee(c.getPeriodeEssaiRenouvelee())
            .dateFinPeRenouvellement(c.getDateFinPeRenouvellement())
            .trialRenewalCount(trialRenewalCount(c.getId()))
            .trialRenewable(rules.trialRenewable())
            .trialMaxRenewals(rules.trialMaxRenewals())
            .defaultNoticeDays(defaultNotice)
            .dateFinReelle(c.getDateFinReelle())
            .noticePeriodDays(c.getNoticePeriodDays())
            .noticePeriodSource(c.getNoticePeriodSource())
            .isActive(c.getIsActive())
            .dossierLocked(c.getDossierLocked())
            .referenceContrat(c.getReferenceContrat())
            .createdAt(c.getCreatedAt())
            .build();
    }

    ContractTransitionHistoryDto mapToHistoryDto(EmployeeLifecycleTransition t) {
        return ContractTransitionHistoryDto.builder()
            .id(t.getId())
            .contractId(t.getContract().getId())
            .employeeProfileId(t.getEmployeeProfileId())
            .statutAvant(t.getStatutAvant())
            .statutApres(t.getStatutApres())
            .actionCode(t.getActionCode())
            .triggeredByUserId(t.getTriggeredByUserId())
            .triggeredAt(t.getTriggeredAt())
            .commentaire(t.getCommentaire())
            .documentReference(t.getDocumentReference())
            .previousDate(metaDate(t.getMetadata(), "from"))
            .newDate(metaDate(t.getMetadata(), "to"))
            .build();
    }

    LifecycleAlertDto mapToAlertDto(EmployeeLifecycleAlert a) {
        return LifecycleAlertDto.builder()
            .id(a.getId())
            .contractId(a.getContract().getId())
            .employeeProfileId(a.getEmployeeProfileId())
            .alertType(a.getAlertType())
            .alertDate(a.getAlertDate())
            .targetDate(a.getTargetDate())
            .recipients(a.getRecipients())
            .isSent(a.getIsSent())
            .sentAt(a.getSentAt())
            .isAcknowledged(a.getIsAcknowledged())
            .acknowledgedBy(a.getAcknowledgedBy())
            .acknowledgedAt(a.getAcknowledgedAt())
            .build();
    }

    ContractTypeConfigDto mapToConfigDto(ContractTypeConfig c) {
        return ContractTypeConfigDto.builder()
            .id(c.getId())
            .paysId(c.getPaysId())
            .contractTypeCode(c.getContractTypeCode())
            .contractTypeValueId(c.getContractTypeValueId())
            .trialPeriodDaysStandard(c.getTrialPeriodDaysStandard())
            .trialPeriodDaysManager(c.getTrialPeriodDaysManager())
            .trialPeriodRenewable(c.getTrialPeriodRenewable())
            .trialMaxRenewals(c.getTrialMaxRenewals())
            .trialDecisions(decisionsOf(c, c.getContractTypeCode(), ContractDecisionAction.Moment.TRIAL_END)
                .stream().map(Enum::name).toList())
            .endDecisions(decisionsOf(c, c.getContractTypeCode(), ContractDecisionAction.Moment.CONTRACT_END)
                .stream().map(Enum::name).toList())
            .alertDaysBeforeExpiry(c.getAlertDaysBeforeExpiry())
            .alertDaysBeforeTrialEnd(c.getAlertDaysBeforeTrialEnd())
            .indemnityRatePct(c.getIndemnityRatePct())
            .indemnityApplicable(c.getIndemnityApplicable())
            .civpMaxAge(c.getCivpMaxAge())
            .civpMaxDurationMonths(c.getCivpMaxDurationMonths())
            .civpAnetiRequired(c.getCivpAnetiRequired())
            .stageMaxDurationMonths(c.getStageMaxDurationMonths())
            .stageMinGratificationMonths(c.getStageMinGratificationMonths())
            .cddMaxRenewals(c.getCddMaxRenewals())
            .cddTrialDaysPerWeek(c.getCddTrialDaysPerWeek())
            .cddTrialShortMonths(c.getCddTrialShortMonths())
            .cddTrialCapShortDays(c.getCddTrialCapShortDays())
            .cddTrialCapLongDays(c.getCddTrialCapLongDays())
            .build();
    }
}
