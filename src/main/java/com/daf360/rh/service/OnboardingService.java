package com.daf360.rh.service;

import com.daf360.rh.config.AppProperties;
import com.daf360.rh.common.GenderNormalizer;
import com.daf360.rh.domain.Candidate;
import com.daf360.rh.domain.EmployeeProfile;
import com.daf360.rh.domain.ItAsset;
import com.daf360.rh.domain.ItProvisioning;
import com.daf360.rh.domain.WorkingTimeRegime;
import com.daf360.rh.domain.enums.CandidateStatus;
import com.daf360.rh.domain.enums.ItProvisioningStatus;
import com.daf360.rh.domain.enums.LifecycleStatus;
import com.daf360.rh.dto.lifecycle.CreateContractRequest;
import com.daf360.rh.dto.onboarding.CompleteProfileRequest;
import com.daf360.rh.dto.onboarding.CompletionResult;
import com.daf360.rh.dto.onboarding.OnboardingFormResponse;
import com.daf360.rh.dto.onboarding.OnboardingKpiDto;
import com.daf360.rh.dto.onboarding.OnboardingListItem;
import com.daf360.rh.dto.onboarding.OnboardingRecruitmentDto;
import com.daf360.rh.dto.onboarding.RegimeSummary;
import com.daf360.rh.dto.onboarding.SaveDraftRequest;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.notification.RoutingContext;
import com.daf360.rh.repository.CandidateRepository;
import com.daf360.rh.repository.EmployeeProfileRepository;
import com.daf360.rh.repository.ItProvisioningRepository;
import com.daf360.rh.repository.WorkingTimeRegimeRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class OnboardingService {

    private final CandidateRepository        candidateRepo;
    private final ItProvisioningRepository   itProvisioningRepo;
    private final EmployeeProfileRepository  profileRepo;
    private final WorkingTimeRegimeRepository regimeRepo;
    private final WorkflowInstanceService    workflowInstanceService;
    private final MailService                mailService;
    private final AuditService               auditService;
    private final AppProperties              appProperties;
    private final JdbcTemplate               jdbc;
    private final ObjectMapper               objectMapper;
    private final com.daf360.rh.notification.NotificationRoutingService notificationRoutingService;
    private final com.daf360.rh.security.TenantService tenantService;
    // Dimension repos for FK resolution (V23)
    private final com.daf360.rh.repository.GradeRepository        gradeRepo;
    private final com.daf360.rh.repository.DisciplineRepository   disciplineRepo;
    private final com.daf360.rh.repository.NogLevelRepository     nogLevelRepo;
    private final com.daf360.rh.repository.HrDepartmentRepository deptRepo;
    private final com.daf360.rh.repository.NationalityRepository  natRepo;
    private final com.daf360.rh.repository.BankRepository         bankRepo;
    private final com.daf360.rh.lifecycle.ContractTypeBridge      contractTypeBridge;
    /** Regime step: personal assignment only when the choice differs from the inherited regime (V127). */
    private final EmployeeRegimeAssignmentService regimeAssignments;
    /** employee_profiles.contract_type stores the CONTRACT_TYPE row id, not the code. */
    private final com.daf360.rh.lists.ContractTypeRefs             contractTypeRefs;
    /**
     * Contract creation at completion (V69). Safe injection: EmployeeLifecycleService knows
     * nothing about onboarding, so there is no cycle.
     */
    /** Still here for stageCandidateDocument; the onboarding-completion use moved to sideEffects. */
    private final EmployeeDocumentService                          documentService;
    /**
     * The three optional steps of completeEmployeeProfile, each in its own transaction.
     * They used to be called inline under a try/catch, which could not work: every one of
     * them is @Transactional, so a failure marked THIS transaction rollback-only and the
     * onboarding died at commit with UnexpectedRollbackException.
     */
    private final OnboardingSideEffects                            sideEffects;
    /** V166: the candidate's CV becomes a document of the new profile. */
    private final CandidateCvHandover                              cvHandover;
    /** The agreed net salary becomes the first salary in payroll. */
    private final HiringSalaryTransfer                             hiringSalary;

    // ─── Valid statuses for the onboarding pending list ──────────────────────
    // Onboarding starts as soon as the offer is agreed, in parallel with IT (HiringHandoffService
    // → HR_IN_PROGRESS). IT_IN_PROGRESS / EMAIL_RECEIVED are files from the old sequential flow.
    // The file is listed at once, but locked (no draft, no upload, no completion) until IT has
    // assigned the Microsoft 365 email — see requireItReady (2026-12-22, V163).
    private static final Set<CandidateStatus> PENDING_STATUSES =
            EnumSet.of(CandidateStatus.IT_IN_PROGRESS, CandidateStatus.EMAIL_RECEIVED,
                       CandidateStatus.HR_IN_PROGRESS);

    // ─── Valid statuses for saving a draft ───────────────────────────────────
    private static final Set<CandidateStatus> DRAFT_ALLOWED_STATUSES =
            EnumSet.of(CandidateStatus.PENDING, CandidateStatus.ACCEPTED,
                       CandidateStatus.IT_IN_PROGRESS, CandidateStatus.EMAIL_RECEIVED,
                       CandidateStatus.HR_IN_PROGRESS);

    // ─── Required document slot labels ───────────────────────────────────────
    private static final List<String> REQUIRED_DOCUMENT_SLOTS = List.of(
            "CIN/Passeport",
            "Contrat de travail",
            "Photo d'identité",
            "RIB bancaire",
            "CNSS",
            "Certificat de scolarité (si applicable)"
    );

    // =========================================================================
    // getPendingList
    // =========================================================================

    @Transactional(readOnly = true)
    public List<OnboardingListItem> getPendingList() {
        return getPendingList(null);
    }

    /** {@code requestedPaysIds} : drapeaux de la navbar, croisés avec le périmètre du rôle. */
    @Transactional(readOnly = true)
    public List<OnboardingListItem> getPendingList(List<Long> requestedPaysIds) {
        List<Long> paysIds = tenantService.resolvePaysList(requestedPaysIds);
        List<Candidate> candidates = paysIds != null
                ? candidateRepo.findByStatusInAndPaysIdIn(PENDING_STATUSES, paysIds)
                : candidateRepo.findByStatusIn(PENDING_STATUSES);

        // One read of the (small) pays table, so the list's "Entité" filter can show the
        // entity name in both languages instead of a bare "#id".
        Map<Long, String[]> paysLabels = new java.util.HashMap<>();
        try {
            jdbc.query("SELECT id, french_label, english_label FROM [dbo].[pays]",
                    rs -> { paysLabels.put(rs.getLong("id"),
                            new String[] { rs.getString("french_label"), rs.getString("english_label") }); });
        } catch (Exception e) {
            log.warn("[Onboarding] pays labels unavailable: {}", e.getMessage());
        }

        return candidates.stream()
                .map(c -> {
                    ItProvisioning prov = itProvisioningRepo.findByCandidateId(c.getId())
                            .orElse(null);
                    return toListItem(c, prov, paysLabels.get(c.getPaysId()));
                })
                .sorted(Comparator.comparing(
                        OnboardingListItem::getMs365EmailCreatedAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))   // le plus récent en tête
                .collect(Collectors.toList());
    }

    // =========================================================================
    // getKpi
    // =========================================================================

    public OnboardingKpiDto getKpi() {
        return getKpi(null);
    }

    /**
     * {@code requestedPaysIds} : drapeaux de la navbar, croisés avec le périmètre du rôle.
     * Avant (2026-11-23) aucun de ces compteurs n'était filtré par pays : chaque RH voyait
     * les chiffres de toutes les entités.
     */
    @Transactional(readOnly = true)
    public OnboardingKpiDto getKpi(List<Long> requestedPaysIds) {
        com.daf360.rh.security.PaysFilter pays =
                com.daf360.rh.security.PaysFilter.of(tenantService.resolvePaysList(requestedPaysIds));
        Object[] args = pays.params().toArray();

        long pendingCount = pays.unfiltered()
                ? candidateRepo.countByStatusIn(PENDING_STATUSES)
                : candidateRepo.findByStatusInAndPaysIdIn(PENDING_STATUSES, pays.ids()).size();

        Long createdTodayRaw = jdbc.queryForObject(
                "SELECT COUNT(*) FROM [dbo].[employee_profiles] " +
                "WHERE CAST(created_at AS DATE) = CAST(GETDATE() AS DATE) AND deleted = 0" +
                pays.and("pays_id"),
                Long.class, args);
        long profilesCreatedToday = createdTodayRaw != null ? createdTodayRaw : 0L;

        Long incompleteRaw = jdbc.queryForObject(
                "SELECT COUNT(*) FROM [dbo].[employee_profiles] " +
                "WHERE deleted = 0 " +
                "  AND lifecycle_status NOT IN ('TERMINATED', 'ARCHIVED') " +
                "  AND (hire_date IS NULL OR contract_type IS NULL OR contract_type = '' " +
                "       OR cnss_number IS NULL OR cnss_number = '' " +
                "       OR rib IS NULL OR rib = '')" +
                pays.and("pays_id"),
                Long.class, args);
        long incompleteProfiles = incompleteRaw != null ? incompleteRaw : 0L;

        Double avgCreationMinutes = jdbc.queryForObject(
                "SELECT AVG(CAST(DATEDIFF(MINUTE, ip.ms365_email_created_at, ep.onboarding_completed_at) AS FLOAT)) " +
                "FROM [dbo].[it_provisioning] ip " +
                "JOIN [dbo].[employee_profiles] ep ON ep.candidate_id = ip.candidate_id " +
                "WHERE ep.onboarding_completed = 1 " +
                "  AND ep.onboarding_completed_at >= DATEADD(day, -30, SYSDATETIMEOFFSET()) " +
                "  AND ip.ms365_email_created_at IS NOT NULL " +
                "  AND ep.deleted = 0" +
                pays.and("ep.pays_id"),
                Double.class, args);

        return OnboardingKpiDto.builder()
                .pendingCount(pendingCount)
                .profilesCreatedToday(profilesCreatedToday)
                .incompleteProfiles(incompleteProfiles)
                .avgCreationMinutes(avgCreationMinutes)
                .build();
    }

    /**
     * Review RH-015: an onboarding file opened by its candidate id must belong to one of the
     * caller's entities — the lists (/pending, /kpi) were scoped, the file itself was not (any
     * HR_ONBOARDING holder could read, save or complete another country's file through the URL).
     */
    private Candidate findInScope(Long candidateId) {
        Candidate candidate = candidateRepo.findById(candidateId)
                .orElseThrow(() -> new AppException(ErrorCode.CANDIDATE_NOT_FOUND));
        requireInScope(candidate);
        return candidate;
    }

    /** Same check for the « Activité » feed (GET /{candidateId}/historique). */
    @Transactional(readOnly = true)
    public void requireInScope(Long candidateId) {
        findInScope(candidateId);
    }

    private void requireInScope(Candidate candidate) {
        var scope = tenantService.getPaysScope();
        if (scope.unfiltered()) return;
        Long paysId = candidate.getPaysId();
        if (paysId == null || !scope.paysIds().contains(paysId)) {
            throw new org.springframework.security.access.AccessDeniedException("Dossier hors de votre périmètre");
        }
    }

    // =========================================================================
    // IT gate (V163)
    // =========================================================================

    /** Minimum gap between two « Relancer l'IT » on the same file. */
    static final java.time.Duration IT_REMINDER_COOLDOWN = java.time.Duration.ofHours(24);

    /**
     * IT is done as far as onboarding is concerned once the Microsoft 365 email is assigned —
     * submitEmail sets the email AND creates the portal user in one go. Equipment and the AD
     * account (status COMPLETED) are not waited for: the profile needs the account, not the PC.
     */
    public static boolean isItReady(ItProvisioning prov) {
        return prov != null
                && prov.getMs365Email() != null && !prov.getMs365Email().isBlank()
                && prov.getUserId() != null;
    }

    /**
     * The wizard is locked while IT has not assigned the email: no draft, no upload, no
     * completion. Onboarding used to run fully in parallel with IT (HiringHandoffService);
     * since 2026-12-22 HR waits for the account before touching the file.
     */
    private void requireItReady(Long candidateId) {
        ItProvisioning prov = itProvisioningRepo.findByCandidateId(candidateId).orElse(null);
        if (!isItReady(prov)) {
            throw new AppException(ErrorCode.ONBOARDING_IT_NOT_READY);
        }
    }

    /** Last reminder on an IT file: when and by whom (both null = never). */
    private record ReminderInfo(OffsetDateTime at, String byName) {
        static final ReminderInfo NONE = new ReminderInfo(null, null);
    }

    /**
     * Reads the V163 columns with JdbcTemplate, not through the entity: mapped on
     * ItProvisioning they would break every IT page on a database where V163 is not applied
     * yet. Here a missing column only hides the « relancé le … » line.
     */
    private ReminderInfo readLastReminder(Long provisioningId) {
        if (provisioningId == null) return ReminderInfo.NONE;
        try {
            List<ReminderInfo> rows = jdbc.query(
                    "SELECT ip.last_reminder_at, u.fullName FROM [dbo].[it_provisioning] ip " +
                    "LEFT JOIN [dbo].[Users] u ON u.id = ip.last_reminder_by WHERE ip.id = ?",
                    (rs, n) -> new ReminderInfo(rs.getObject("last_reminder_at", OffsetDateTime.class),
                                                rs.getString("fullName")),
                    provisioningId);
            return rows.isEmpty() ? ReminderInfo.NONE : rows.get(0);
        } catch (Exception ex) {
            log.warn("[Onboarding] last IT reminder unavailable for provisioning {} (V163 applied?): {}",
                    provisioningId, ex.getMessage());
            return ReminderInfo.NONE;
        }
    }

    /**
     * « Relancer l'IT » — sends IT_PROVISIONING_REMINDER (in-app, to the IT_PROVISIONING
     * holders by default; editable in Administration › Notifications) linked to the IT file.
     *
     * At most once per {@link #IT_REMINDER_COOLDOWN} per file, enforced by a conditional
     * UPDATE so two clicks at the same moment cannot both pass.
     */
    public Map<String, Object> remindIt(Long candidateId, Long hrOfficerId) {
        Candidate candidate = findInScope(candidateId);
        if (!PENDING_STATUSES.contains(candidate.getStatus())) {
            throw new AppException(ErrorCode.ONBOARDING_STATUS_INVALID);
        }
        ItProvisioning prov = itProvisioningRepo.findByCandidateId(candidateId)
                .orElseThrow(() -> new AppException(ErrorCode.IT_PROVISIONING_NOT_FOUND));
        if (isItReady(prov)) {
            throw new AppException(ErrorCode.ONBOARDING_IT_ALREADY_READY);
        }

        int claimed = jdbc.update(
                "UPDATE [dbo].[it_provisioning] SET last_reminder_at = SYSDATETIMEOFFSET(), last_reminder_by = ? " +
                "WHERE id = ? AND (last_reminder_at IS NULL " +
                "  OR last_reminder_at <= DATEADD(MINUTE, ?, SYSDATETIMEOFFSET()))",
                // int, not long: DATEADD refuses a bigint increment.
                hrOfficerId, prov.getId(), (int) -IT_REMINDER_COOLDOWN.toMinutes());
        if (claimed == 0) {
            throw new AppException(ErrorCode.ONBOARDING_IT_REMINDER_TOO_SOON);
        }

        ReminderInfo sent = readLastReminder(prov.getId());
        String actorName = sent.byName() != null ? sent.byName() : "RH";
        String startDate = candidate.getExpectedStartDate() != null
                ? candidate.getExpectedStartDate().format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy"))
                : "non définie";

        RoutingContext reminder = RoutingContext.builder()
                .eventCode("IT_PROVISIONING_REMINDER")
                .paysId(candidate.getPaysId())
                .entityType(com.daf360.rh.notification.NotificationEntityType.IT_PROVISIONING)
                .entityId(prov.getId())
                .actorUserId(hrOfficerId)
                .templateVars(Map.of(
                        "candidateName",     candidate.getFirstName() + " " + candidate.getLastName(),
                        "firstName",         candidate.getFirstName(),
                        "lastName",          candidate.getLastName(),
                        "expectedStartDate", startDate,
                        "actorName",         actorName))
                .build();
        afterCommit(() -> notificationRoutingService.resolveAndDispatch(reminder));

        // Logged on the IT file: it shows in that file's « Activité » and, through
        // it_provisioning.candidate_id, in the onboarding file's one.
        auditService.log(hrOfficerId != null ? hrOfficerId.toString() : "SYSTEM",
                "REMIND_IT_PROVISIONING", "IT_PROVISIONING", prov.getId(), null, null);

        OffsetDateTime at = sent.at() != null ? sent.at() : OffsetDateTime.now();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("itReminderLastSentAt", at);
        out.put("itReminderLastSentBy", sent.byName());
        out.put("itReminderNextAllowedAt", at.plus(IT_REMINDER_COOLDOWN));
        return out;
    }

    // =========================================================================
    // getOnboardingForm
    // =========================================================================

    @Transactional(readOnly = true)
    public OnboardingFormResponse getOnboardingForm(Long candidateId) {
        Candidate candidate = findInScope(candidateId);

        ItProvisioning prov = itProvisioningRepo.findByCandidateId(candidateId)
                .orElse(null);

        // Seasonal regimes are left out: they apply to the whole entity through their own
        // window, and picked here they used to pin the new hire to summer hours all year.
        List<WorkingTimeRegime> regimes =
                regimeRepo.findByPaysIdAndIsActiveTrue(candidate.getPaysId()).stream()
                        .filter(r -> r.getSeasonalFrom() == null)
                        .toList();

        // Load draft
        SaveDraftRequest draft    = null;
        OffsetDateTime   draftSavedAt = null;
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT draft_data, saved_at FROM [dbo].[onboarding_drafts] WHERE candidate_id = ?",
                candidateId);
        if (!rows.isEmpty()) {
            Map<String, Object> row = rows.get(0);
            String json = (String) row.get("draft_data");
            draftSavedAt = row.get("saved_at") instanceof OffsetDateTime
                    ? (OffsetDateTime) row.get("saved_at")
                    : null;
            if (draftSavedAt == null && row.get("saved_at") != null) {
                // JDBC may return a java.time type or a sql type — convert safely
                Object raw = row.get("saved_at");
                try {
                    draftSavedAt = OffsetDateTime.parse(raw.toString());
                } catch (Exception ex) {
                    log.warn("Could not parse draft saved_at value '{}': {}", raw, ex.getMessage());
                }
            }
            draft = deserializeDraft(json);
        }

        // Load existing employee profile if it exists (may have been pre-filled from Profiles page)
        EmployeeProfile existingProfile = (prov != null && prov.getUserId() != null)
                ? profileRepo.findByUserId(prov.getUserId()).orElse(null)
                : null;

        return buildFormResponse(candidate, prov, regimes, draft, draftSavedAt, existingProfile);
    }

    // =========================================================================
    // saveDraft
    // =========================================================================

    public Map<String, Object> saveDraft(Long candidateId, SaveDraftRequest dto, Long hrOfficerId) {
        Candidate candidate = findInScope(candidateId);

        if (!DRAFT_ALLOWED_STATUSES.contains(candidate.getStatus())) {
            throw new AppException(ErrorCode.ONBOARDING_STATUS_INVALID);
        }
        requireItReady(candidateId);

        String json;
        try {
            json = objectMapper.writeValueAsString(dto);
        } catch (JsonProcessingException ex) {
            log.error("Failed to serialize draft for candidateId={}: {}", candidateId, ex.getMessage());
            throw new AppException(ErrorCode.INTERNAL_ERROR, "Échec de la sérialisation du brouillon");
        }

        // The previous save, read before it is overwritten: the log records what THIS save changed.
        SaveDraftRequest previous = null;
        try {
            List<String> previousJson = jdbc.queryForList(
                    "SELECT CAST(draft_data AS NVARCHAR(MAX)) FROM [dbo].[onboarding_drafts] WHERE candidate_id = ?",
                    String.class, candidateId);
            if (!previousJson.isEmpty()) previous = deserializeDraft(previousJson.get(0));
        } catch (RuntimeException ex) {
            log.warn("Could not read the previous onboarding draft of candidateId={}: {}", candidateId, ex.getMessage());
        }

        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM [dbo].[onboarding_drafts] WHERE candidate_id = ?",
                Integer.class, candidateId);
        if (count != null && count > 0) {
            jdbc.update(
                    "UPDATE [dbo].[onboarding_drafts] SET draft_data = ?, saved_by = ?, saved_at = SYSDATETIMEOFFSET() WHERE candidate_id = ?",
                    json, hrOfficerId, candidateId);
        } else {
            jdbc.update(
                    "INSERT INTO [dbo].[onboarding_drafts] (candidate_id, draft_data, saved_by, saved_at) VALUES (?, ?, ?, SYSDATETIMEOFFSET())",
                    candidateId, json, hrOfficerId);
        }

        if (candidate.getStatus() != CandidateStatus.HR_IN_PROGRESS) {
            candidate.setStatus(CandidateStatus.HR_IN_PROGRESS);
        }
        candidate.setUpdatedAt(OffsetDateTime.now());
        candidateRepo.save(candidate);

        // The draft row keeps only its LAST save; the log keeps every one, with its author and
        // the fields it changed (before / after, confidential ones masked) — what the onboarding
        // « Historique » tab and the file's « Activité » panel show.
        String[] diff = draftDiff(previous, dto, candidate);
        auditService.log(hrOfficerId != null ? hrOfficerId.toString() : "SYSTEM",
                "SAVE_ONBOARDING_DRAFT", "CANDIDATE", candidateId, diff[0], diff[1]);

        OffsetDateTime savedAt = OffsetDateTime.now();
        return Map.of("candidateId", candidateId, "savedAt", savedAt);
    }

    // =========================================================================
    // completeEmployeeProfile
    // =========================================================================

    public CompletionResult completeEmployeeProfile(Long candidateId,
                                                    CompleteProfileRequest dto,
                                                    Long hrOfficerId) {
        // STEP 0 — Validate candidate
        Candidate candidate = findInScope(candidateId);
        if (!PENDING_STATUSES.contains(candidate.getStatus())) {
            throw new AppException(ErrorCode.ONBOARDING_STATUS_INVALID);
        }

        // STEP 0b — Validate provisioning
        ItProvisioning prov = itProvisioningRepo.findByCandidateId(candidateId)
                .orElseThrow(() -> new AppException(ErrorCode.IT_PROVISIONING_NOT_FOUND));
        if (prov.getUserId() == null) {
            throw new AppException(ErrorCode.ONBOARDING_USER_NOT_CREATED);
        }
        if (!isItReady(prov)) {
            throw new AppException(ErrorCode.ONBOARDING_IT_NOT_READY);
        }

        // STEP 0c — Guard: block only if onboarding already fully completed; allow re-run for incomplete attempts
        profileRepo.findByCandidateId(candidateId).ifPresent(existing -> {
            if (Boolean.TRUE.equals(existing.getOnboardingCompleted())) {
                throw new AppException(ErrorCode.ONBOARDING_PROFILE_EXISTS);
            }
            log.warn("Re-running onboarding for candidateId={} — previous attempt was incomplete, overwriting.", candidateId);
        });

        // STEP 1 — Find existing profile by userId (may be a batch-created minimal profile)
        //          If found → enrich it. If not → create a new one.
        EmployeeProfile profile = profileRepo.findByUserId(prov.getUserId())
                .orElseGet(() -> EmployeeProfile.builder()
                        .userId(prov.getUserId())
                        .paysId(candidate.getPaysId())
                        .deleted(false)
                        .createdAt(OffsetDateTime.now())
                        .build());

        // Apply all fields from the onboarding form
        profile.setCandidateId(candidateId);
        profile.setLifecycleStatus(LifecycleStatus.PRE_ONBOARDING);
        profile.setOnboardingCompleted(false);
        profile.setPaysId(candidate.getPaysId());
        profile.setUpdatedAt(OffsetDateTime.now());
        // Employment
        profile.setHireDate(dto.getHireDate());
        profile.setContractTypeId(contractTypeRefs.toStored(dto.getContractType(), candidate.getPaysId()));
        profile.setContractEndDate(dto.getContractEndDate());
        profile.setProbationEndDate(dto.getProbationEndDate());
        profile.setIsOnProbation(dto.getIsOnProbation());
        // The salary RH confirmed on the Contrat step. Before this, the négociated figure
        // reached no profile field at all and had to be retyped on the profile page later.
        // Guarded so a wizard submitted without the step does not blank an existing value.
        if (dto.getAgreedNetSalary() != null) {
            profile.setSalaireNetRh(dto.getAgreedNetSalary());
        }
        // Regime — these two columns only RECORD the wizard's choice (dashboard completeness,
        // re-opening the wizard). What applies is decided after the save below by
        // EmployeeRegimeAssignmentService#recordOnboardingChoice (V127).
        LocalDate regimeStart = dto.getRegimeStartDate() != null ? dto.getRegimeStartDate() : dto.getHireDate();
        profile.setRegimeTemplateId(dto.getRegimeTemplateId());
        profile.setRegimeStartDate(regimeStart);
        // Personal & Social
        profile.setCnssNumber(dto.getCnssNumber());
        profile.setCnssAffiliationDate(dto.getCnssAffiliationDate());
        profile.setMaritalStatus(dto.getMaritalStatus());
        profile.setNumberOfChildren(dto.getNumberOfChildren());
        profile.setDateOfBirth(dto.getDateOfBirth());
        profile.setGender(GenderNormalizer.normalize(dto.getGender()));
        profile.setNationalId(dto.getNationalId());
        profile.setPassportNumber(dto.getPassportNumber());
        // Contact — personal line only. The pro line stays null until RH adds it on the
        // profile page after activation; the wizard has no field for it.
        // dto wins over the candidate record: before CompleteProfileRequest carried the
        // field, a number corrected on the Personnel step was silently discarded here.
        profile.setPersonalPhone(
                dto.getPersonalPhone() != null && !dto.getPersonalPhone().isBlank()
                        ? dto.getPersonalPhone()
                        : candidate.getPhone());
        profile.setPersonalAddress(
                dto.getPersonalAddress() != null && !dto.getPersonalAddress().isBlank()
                        ? dto.getPersonalAddress()
                        : candidate.getLocation());
        // Bank / RIB
        profile.setBankAccountNumber(dto.getBankAccountNumber());
        profile.setRib(dto.getRib());
        profile.setIban(dto.getIban());
        profile.setSocialSecurityNumber(dto.getSocialSecurityNumber());
        profile.setTaxId(dto.getTaxId());
        // Emergency contact
        profile.setEmergencyContactName(dto.getEmergencyContactName());
        profile.setEmergencyContactRelation(dto.getEmergencyContactRelation());
        profile.setEmergencyContactPhone(dto.getEmergencyContactPhone());

        // Dimension FK IDs (V23 — grade, discipline, nog, department, nationality, bank)
        if (dto.getGradeId()       != null) gradeRepo.findById(dto.getGradeId()).ifPresent(profile::setGrade);
        if (dto.getDisciplineId()  != null) disciplineRepo.findById(dto.getDisciplineId()).ifPresent(profile::setDiscipline);
        if (dto.getNogLevelId()    != null) nogLevelRepo.findById(dto.getNogLevelId()).ifPresent(profile::setNogLevel);
        if (dto.getDepartmentId()  != null) deptRepo.findById(dto.getDepartmentId()).ifPresent(profile::setDepartment);
        if (dto.getNationalityId() != null) natRepo.findById(dto.getNationalityId()).ifPresent(profile::setNationality);
        if (dto.getBankId()        != null) bankRepo.findById(dto.getBankId()).ifPresent(profile::setBank);

        // STEP 1a — The contract created after the commit (STEP 2b) must be acceptable: refused here,
        // nothing is saved and RH reads why; refused there, it was only logged and the employee
        // ended up without a contract.
        if (profile.getCurrentContractId() == null) {
            sideEffects.checkContract(contractRequest(profile, candidate, dto), profile);
        }

        EmployeeProfile saved = profileRepo.save(profile);

        // STEP 1b — Regime. Used to become a personal assignment for EVERY new hire, which
        // outranks the role assignment and the entity default forever. Now a personal row is
        // written only when RH picked something other than what the employee inherits on the
        // start date; the regime is also checked (same entity, active, not seasonal).
        regimeAssignments.recordOnboardingChoice(saved, dto.getRegimeTemplateId(), regimeStart,
                hrOfficerId != null ? hrOfficerId : prov.getUserId());

        // STEP 2 — Update candidate to HIRED
        candidate.setStatus(CandidateStatus.HIRED);
        candidate.setUpdatedAt(OffsetDateTime.now());
        candidateRepo.save(candidate);

        // STEPS 2b / 2c / 2d — the contract, the signed PDF and the IT ledger — no longer run
        // here. They are deferred to after the commit; see the block below STEP 7.

        // STEP 3 — Delete onboarding draft
        jdbc.update("DELETE FROM [dbo].[onboarding_drafts] WHERE candidate_id = ?", candidateId);

        // STEP 4 — Create workflow instance.
        // triggered_by is NOT NULL + FK → Users(id); hrOfficerId is null when the request
        // carries no valid JWT, so fall back to the (guaranteed non-null) provisioned user id.
        Long triggeredBy = hrOfficerId != null ? hrOfficerId : prov.getUserId();
        Long workflowId = workflowInstanceService.createOnboardingInstance(
                saved.getId(), triggeredBy, candidate.getPaysId(), dto.getHireDate());

        // STEP 5 — Send welcome email (non-fatal)
        try {
            mailService.sendWelcomeEmail(
                    prov.getMs365Email(),
                    candidate.getFirstName(),
                    prov.getMs365Email(),
                    appProperties.getPortalUrl());
        } catch (Exception ex) {
            log.error("Failed to send welcome email to {} for candidateId={}: {}",
                    prov.getMs365Email(), candidateId, ex.getMessage());
        }

        // STEP 6 — In-app notification to new employee (non-fatal)
        //
        // Dispatched AFTER COMMIT, not here. resolveAndDispatch is @Async, so it runs on its
        // own thread outside this transaction and fires whatever the transaction goes on to
        // do: when the completion rolled back, the new employee still received "bienvenue"
        // for a profile that does not exist. The hook below is skipped entirely on rollback.
        RoutingContext onboardingCompleted = RoutingContext.builder()
                .eventCode("ONBOARDING_COMPLETED")
                .paysId(candidate.getPaysId())
                .subjectUserId(prov.getUserId())
                // The new employee is the SUBJECT: the rule targets them via a SUBJECT
                // recipient, so an admin can add RH or the manager alongside them.
                .templateVars(Map.of(
                    "firstName",      candidate.getFirstName(),
                    "candidateName",  candidate.getFirstName() + " " + candidate.getLastName(),
                    "ms365Email",     prov.getMs365Email() != null ? prov.getMs365Email() : ""
                ))
                .build();
        afterCommit(() -> notificationRoutingService.resolveAndDispatch(onboardingCompleted));

        // STEP 7 — Mark onboarding as COMPLETE and activate the profile
        saved.setOnboardingCompleted(true);
        saved.setOnboardingCompletedAt(OffsetDateTime.now());
        saved.setLifecycleStatus(LifecycleStatus.ACTIVE);
        // No payroll matricule here: it comes from the accounting firm and is typed in
        // once on the profile's Emploi tab (EmployeeProfileService.applyPayrollMatricule).
        saved.setUpdatedAt(OffsetDateTime.now());
        saved = profileRepo.save(saved);
        log.info("Onboarding completed: profileId={} userId={} now ACTIVE", saved.getId(), saved.getUserId());

        /*
         * STEPS 2b / 2c / 2d — the optional extras, AFTER the commit and each in its own
         * transaction (OnboardingSideEffects).
         *
         *  • 2b — the lifecycle contract carrying the agreed préavis. Onboarding used to write
         *         contract_type / hire_date onto the PROFILE and create no employee_contracts
         *         row at all, so a wizard-completed employee had no contract and no state
         *         machine; only the candidates-page hire flow created one.
         *  • 2c — the signed contract PDF, staged against the candidate while the profile did
         *         not yet exist.
         *  • 2d — the IT equipment ledger (V76). The other end of the same hook lives in
         *         ItProvisioningService.completeProvisioning, which no-ops when IT finishes
         *         BEFORE the profile exists (the usual order). Idempotent on
         *         (provisioning, asset type), so running both is safe.
         *
         * After the commit, and not merely in a nested transaction, for a concrete reason: all
         * three READ the employee profile this method has just written — doCreateContract opens
         * with findById and throws "Collaborateur introuvable" otherwise, seedFromProvisioning
         * looks it up by candidate id. A REQUIRES_NEW transaction suspends this one while it is
         * still uncommitted, so the profile row would be invisible to all three and they would
         * fail or quietly seed nothing. Deferring past the commit is what makes the row visible
         * AND keeps their failures off this transaction.
         */
        final EmployeeProfile onboarded = saved;
        // Built before the hook: the contract step fills in the contract it created.
        final CompletionResult result = CompletionResult.builder()
                .employeeProfileId(saved.getId())
                .candidateId(candidateId)
                .userId(prov.getUserId())
                .workflowInstanceId(workflowId)
                .ms365Email(prov.getMs365Email())
                .message("Dossier complété avec succès. Email de bienvenue envoyé à " + prov.getMs365Email())
                .build();
        // Each step guarded on its own: the onboarding is committed by now, so nothing here may
        // reach the HTTP call (a 500 there left the candidate HIRED and every retry got a 422),
        // and one failing step must not skip the next ones.
        afterCommit(() -> {
            runSideEffect("contract", candidateId,
                    () -> createLifecycleContract(onboarded, candidate, dto, hrOfficerId, result));
            runSideEffect("signed contract PDF", candidateId,
                    () -> linkContractDocument(onboarded, dto, hrOfficerId, result));
            runSideEffect("CV", candidateId,
                    () -> cvHandover.linkToProfile(onboarded.getId(), candidateId, hrOfficerId));   // V166
            runSideEffect("IT assets", candidateId,
                    () -> sideEffects.seedItAssets(prov.getId(), candidateId, hrOfficerId));
            // Last: the only step that calls another service.
            runSideEffect("payroll salary", candidateId,
                    () -> result.setPayrollSalaryStatus(hiringSalary.transfer(
                            onboarded, candidateId, onboarded.getSalaireNetRh(), hrOfficerId)));
        });

        // STEP 8 — Audit log (hrOfficerId is null when the request carries no valid JWT)
        auditService.log(
                hrOfficerId != null ? hrOfficerId.toString() : "SYSTEM",
                "COMPLETE_ONBOARDING_PROFILE",
                "EMPLOYEE_PROFILE",
                saved.getId(),
                null,
                "candidateId=" + candidateId);

        return result;
    }

    // =========================================================================
    // Private helpers
    // =========================================================================

    /**
     * Runs {@code action} once this transaction has actually committed, or immediately when
     * there is no transaction to wait for (a direct call outside the proxy, or a test).
     *
     * For work that must not happen on a rollback but must also not be able to fail the
     * commit — the completion notification. {@code @Async} alone does not give that: it
     * leaves the transaction immediately and fires regardless of the outcome.
     */
    /** Runs one after-commit side-effect; a failure is logged, never thrown. */
    private void runSideEffect(String what, Long candidateId, Runnable step) {
        try {
            step.run();
        } catch (Exception ex) {
            log.warn("Onboarding side-effect '{}' failed for candidateId={} — onboarding itself is complete.",
                    what, candidateId, ex);
        }
    }

    private void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { action.run(); }
        });
    }

    private OnboardingListItem toListItem(Candidate c, ItProvisioning prov, String[] paysLabel) {
        return OnboardingListItem.builder()
                .candidateId(c.getId())
                .candidateFullName(c.getFirstName() + " " + c.getLastName())
                .appliedPosition(c.getAppliedPosition())
                .paysId(c.getPaysId())
                .paysLabel(paysLabel != null ? paysLabel[0] : null)
                .paysLabelEn(paysLabel != null ? paysLabel[1] : null)
                .expectedStartDate(c.getExpectedStartDate())
                .candidateStatus(c.getStatus())
                .ms365Email(prov != null ? prov.getMs365Email() : null)
                .itProvisioningStatus(prov != null ? prov.getStatus() : null)
                .ms365EmailCreatedAt(prov != null ? prov.getMs365EmailCreatedAt() : null)
                .itProvisioningId(prov != null ? prov.getId() : null)
                .itBlocked(!isItReady(prov))
                .gender(c.getGender())
                .build();
    }

    /**
     * Pre-fills the onboarding contract type from the candidate's employment type.
     * Both now speak the same vocabulary — the CONTRACT_TYPE configurable list (Admin ›
     * Listes configurables › Type de contrat) — so the candidate's value code is used as is.
     * It used to be mapped onto a hardcoded PERMANENT/FIXED_TERM/INTERN/CONSULTANT set,
     * which dropped DETACHEMENT and any value added in the admin.
     */
    private String onboardingContractTypeFromCandidate(Long employmentTypeId) {
        return contractTypeBridge.resolveListValueCode(employmentTypeId);
    }

    private RegimeSummary toRegimeSummary(WorkingTimeRegime r) {
        return RegimeSummary.builder()
                .id(r.getId())
                .code(r.getCode())
                .labelFr(r.getLabelFr())
                .labelEn(r.getLabelEn())
                .hoursPerWeek(r.getHoursPerWeek())
                .daysPerWeek(r.getDaysPerWeek())
                .isFlexible(r.getIsFlexible())
                .isDefault(r.getIsDefault())
                .build();
    }

    private String buildLicenseLabel(ItProvisioning prov) {
        java.util.List<String> licenses = new java.util.ArrayList<>();
        if (Boolean.TRUE.equals(prov.getLicenseOffice365()))  licenses.add("Microsoft 365");
        if (Boolean.TRUE.equals(prov.getLicenseAutocad()))    licenses.add("AutoCAD");
        if (Boolean.TRUE.equals(prov.getLicenseRevit()))      licenses.add("Revit");
        if (Boolean.TRUE.equals(prov.getLicenseAutodesk()))   licenses.add("Autodesk");
        if (Boolean.TRUE.equals(prov.getLicenseKaspersky()))  licenses.add("Kaspersky");
        if (prov.getLicenseOther() != null && !prov.getLicenseOther().isBlank()) {
            licenses.add(prov.getLicenseOther());
        }
        return licenses.isEmpty() ? null : String.join(", ", licenses);
    }

    /** Draft fields never written to the action log in clear: changed, but masked. */
    private static final Set<String> DRAFT_MASKED_FIELDS = Set.of(
            "iban", "rib", "bankAccountNumber", "nationalId", "passportNumber",
            "socialSecurityNumber", "taxId", "cnssNumber", "agreedNetSalary");

    /** Draft fields that mean nothing on screen (a storage URL, a template id). */
    private static final Set<String> DRAFT_HIDDEN_FIELDS = Set.of("contractDocumentUrl", "regimeTemplateId");

    /**
     * What a draft save changed, as two JSON objects {field: value} — before and after — or
     * {@code [null, null]} when nothing changed. The first save is compared with the
     * candidature (name) and an empty form, so it lists what RH filled in.
     */
    String[] draftDiff(SaveDraftRequest previous, SaveDraftRequest next, Candidate candidate) {
        try {
            Map<String, String> before = flatten(previous);
            if (before.get("firstName") == null) before.put("firstName", candidate.getFirstName());
            if (before.get("lastName") == null)  before.put("lastName", candidate.getLastName());
            Map<String, String> after = flatten(next);
            if (after.get("firstName") == null) after.put("firstName", before.get("firstName"));
            if (after.get("lastName") == null)  after.put("lastName", before.get("lastName"));

            Map<String, String> b = new LinkedHashMap<>();
            Map<String, String> a = new LinkedHashMap<>();
            for (Map.Entry<String, String> e : after.entrySet()) {
                String k = e.getKey();
                if (DRAFT_HIDDEN_FIELDS.contains(k)) continue;
                String av = e.getValue();
                String bv = before.get(k);
                if (Objects.equals(av, bv)) continue;
                boolean mask = DRAFT_MASKED_FIELDS.contains(k);
                b.put(k, bv == null ? null : mask ? "•••" : bv);
                a.put(k, av == null ? null : mask ? "•••" : av);
            }
            if (a.isEmpty()) return new String[]{null, null};
            return new String[]{objectMapper.writeValueAsString(b), objectMapper.writeValueAsString(a)};
        } catch (JsonProcessingException | RuntimeException ex) {
            log.warn("Could not compute the onboarding draft diff: {}", ex.getMessage());
            return new String[]{null, null};
        }
    }

    /** A draft as field → text (ISO dates, plain numbers), blanks as null, in declaration order. */
    private Map<String, String> flatten(SaveDraftRequest draft) throws JsonProcessingException {
        Map<String, String> out = new LinkedHashMap<>();
        if (draft == null) return out;
        com.fasterxml.jackson.databind.JsonNode node = objectMapper.readTree(objectMapper.writeValueAsString(draft));
        node.fields().forEachRemaining(f -> {
            com.fasterxml.jackson.databind.JsonNode v = f.getValue();
            String text = v == null || v.isNull() ? null : v.isValueNode() ? v.asText() : v.toString();
            out.put(f.getKey(), text == null || text.isBlank() ? null : text);
        });
        return out;
    }

    private SaveDraftRequest deserializeDraft(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, SaveDraftRequest.class);
        } catch (JsonProcessingException ex) {
            log.warn("Could not deserialize onboarding draft JSON: {}", ex.getMessage());
            return null;
        }
    }

    private OnboardingFormResponse buildFormResponse(Candidate c,
                                                     ItProvisioning prov,
                                                     List<WorkingTimeRegime> regimes,
                                                     SaveDraftRequest draft,
                                                     OffsetDateTime draftSavedAt,
                                                     EmployeeProfile existingProfile) {
        boolean hasDraft   = draft != null;
        boolean hasProfile = existingProfile != null;

        String matricule = hasProfile ? String.format("EMP-%05d", existingProfile.getId()) : null;

        boolean itBlocked = !isItReady(prov);
        ReminderInfo reminder = itBlocked && prov != null ? readLastReminder(prov.getId()) : ReminderInfo.NONE;
        OffsetDateTime nextReminder = reminder.at() != null ? reminder.at().plus(IT_REMINDER_COOLDOWN) : null;
        if (nextReminder != null && nextReminder.isBefore(OffsetDateTime.now())) nextReminder = null;

        String itDeviceName = prov != null
                ? prov.getAssets().stream()
                        .filter(a -> a.getBrandModel() != null && !a.getBrandModel().isBlank())
                        .findFirst()
                        .map(ItAsset::getBrandModel)
                        .orElse(null)
                : null;

        // Priority: draft > existing profile > blank
        // Helper: return draft value, or profile value, or null
        return OnboardingFormResponse.builder()
                // Section 1 — Identity
                .candidateId(c.getId())
                .paysId(c.getPaysId())
                // The draft's spelling wins: a name corrected on the first step survives a reload.
                .firstName(hasDraft && draft.getFirstName() != null && !draft.getFirstName().isBlank()
                        ? draft.getFirstName() : c.getFirstName())
                .lastName(hasDraft && draft.getLastName() != null && !draft.getLastName().isBlank()
                        ? draft.getLastName() : c.getLastName())
                .emailPersonal(c.getEmailPersonal())
                // Profile value wins once onboarding has been attempted, so a number
                // corrected on a previous run survives the re-open; candidate otherwise.
                .personalPhone(hasProfile && existingProfile.getPersonalPhone() != null
                             ? existingProfile.getPersonalPhone() : c.getPhone())
                .dateOfBirth(hasDraft ? draft.getDateOfBirth()
                           : hasProfile ? existingProfile.getDateOfBirth() : c.getDateOfBirth())
                .nationality(c.getNationality() != null ? c.getNationality().getLabelFr() : null)
                // CIN / passport are no longer on the candidature: typed here, at onboarding.
                .nationalId(hasDraft ? draft.getNationalId()
                          : hasProfile ? existingProfile.getNationalId() : null)
                .ms365Email(prov != null ? prov.getMs365Email() : null)
                // The vacancy behind this hire — read straight off the candidate, so it holds
                // for the whole wizard without another lookup per step.
                .recruitmentDemandId(c.getRecruitmentDemandId())
                .recruitmentDemandJobTitle(resolveDemandTitle(c.getRecruitmentDemandId()))
                // Section 2 — Employment
                .appliedPosition(c.getAppliedPosition())
                .appliedGrade(c.getAppliedGrade() != null ? c.getAppliedGrade().getLabelFr() : null)
                .appliedDiscipline(c.getAppliedDiscipline() != null ? c.getAppliedDiscipline().getLabelFr() : null)
                .department(c.getDepartment() != null ? c.getDepartment().getLabelFr() : null)
                .contractType(hasDraft ? draft.getContractType()
                            : hasProfile ? contractTypeRefs.codeOf(existingProfile.getContractTypeId(), existingProfile.getPaysId())
                            : onboardingContractTypeFromCandidate(c.getEmploymentTypeId()))
                .expectedStartDate(c.getExpectedStartDate())
                // The draft's dates first: they were saved but never read back, so a reopened file
                // lost its contract end date and the contract was then refused.
                .hireDate(hasDraft && draft.getHireDate() != null ? draft.getHireDate()
                        : hasProfile ? existingProfile.getHireDate() : null)
                .contractEndDate(hasDraft && draft.getContractEndDate() != null ? draft.getContractEndDate()
                        : hasProfile ? existingProfile.getContractEndDate() : null)
                .probationEndDate(hasDraft && draft.getProbationEndDate() != null ? draft.getProbationEndDate()
                        : hasProfile ? existingProfile.getProbationEndDate() : null)
                .isOnProbation(hasDraft && draft.getIsOnProbation() != null ? draft.getIsOnProbation()
                        : hasProfile ? existingProfile.getIsOnProbation() : false)
                // Dimension FK IDs — profile first, then candidate fallback
                .gradeId(hasProfile && existingProfile.getGrade() != null
                        ? existingProfile.getGrade().getId()
                        : c.getAppliedGrade() != null ? c.getAppliedGrade().getId() : null)
                .disciplineId(hasProfile && existingProfile.getDiscipline() != null
                        ? existingProfile.getDiscipline().getId()
                        : c.getAppliedDiscipline() != null ? c.getAppliedDiscipline().getId() : null)
                .nogLevelId(hasProfile && existingProfile.getNogLevel() != null
                        ? existingProfile.getNogLevel().getId() : null)
                .departmentId(hasProfile && existingProfile.getDepartment() != null
                        ? existingProfile.getDepartment().getId()
                        : c.getDepartment() != null ? c.getDepartment().getId() : null)
                // Section 2c — Contrat
                .recruitment(buildRecruitmentSummary(c))
                // Préavis: draft > profile's contract > the accepted offer > grade default.
                // The offer/grade fallbacks make the field arrive PREFILLED so RH confirms a
                // figure instead of typing one from memory — which is the whole point of the
                // step. It stays editable; only after completion is it fixed.
                .noticePeriodDays(hasDraft && draft.getNoticePeriodDays() != null
                                ? draft.getNoticePeriodDays()
                                : resolvePrefilledNotice(c, existingProfile))
                .agreedNetSalary(hasDraft && draft.getAgreedNetSalary() != null
                               ? draft.getAgreedNetSalary()
                               : hasProfile && existingProfile.getSalaireNetRh() != null
                                 ? existingProfile.getSalaireNetRh()
                                 : resolveOfferSalary(c))
                .contractDocumentUrl(hasDraft ? draft.getContractDocumentUrl() : null)
                .contractDocumentName(hasDraft ? draft.getContractDocumentName() : null)
                .civpAnetiReference(hasDraft ? draft.getCivpAnetiReference() : null)
                .civpConventionDate(hasDraft ? draft.getCivpConventionDate() : null)
                // Section 3 — Regime
                .availableRegimes(regimes.stream().map(this::toRegimeSummary).collect(Collectors.toList()))
                .selectedRegimeId(hasDraft ? draft.getRegimeTemplateId()
                                : hasProfile ? existingProfile.getRegimeTemplateId() : null)
                // Section 4 — Personal & Social
                // Gender: draft > existing profile > candidate (gender is now captured on
                // the candidate itself, so onboarding pre-fills instead of asking afresh).
                .gender(hasDraft ? draft.getGender()
                       : hasProfile ? existingProfile.getGender()
                       : GenderNormalizer.normalize(c.getGender()))
                .nationalityId(hasProfile && existingProfile.getNationality() != null
                        ? existingProfile.getNationality().getId()
                        : c.getNationality() != null ? c.getNationality().getId() : null)
                .passportNumber(hasDraft ? draft.getPassportNumber()
                              : hasProfile ? existingProfile.getPassportNumber() : null)
                .cnssNumber(hasDraft ? draft.getCnssNumber()
                          : hasProfile ? existingProfile.getCnssNumber() : null)
                .cnssAffiliationDate(hasDraft ? draft.getCnssAffiliationDate()
                                   : hasProfile ? existingProfile.getCnssAffiliationDate() : null)
                .maritalStatus(hasDraft ? draft.getMaritalStatus()
                             : hasProfile ? existingProfile.getMaritalStatus() : null)
                .numberOfChildren(hasDraft ? draft.getNumberOfChildren()
                                : hasProfile ? existingProfile.getNumberOfChildren() : null)
                // Address: draft > profile > the candidate's free-text location (often just a
                // city — a starting point RH completes, not a full address).
                .personalAddress(hasDraft ? draft.getPersonalAddress()
                               : hasProfile && existingProfile.getPersonalAddress() != null
                                 ? existingProfile.getPersonalAddress()
                                 : c.getLocation())
                // Section 5 — Bank / RIB
                .bankId(hasProfile && existingProfile.getBank() != null
                        ? existingProfile.getBank().getId() : null)
                .bankName(hasProfile && existingProfile.getBank() != null
                        ? existingProfile.getBank().getLabelFr()
                        : hasDraft ? draft.getBankName() : null)
                .bankAccountNumber(hasDraft ? draft.getBankAccountNumber()
                                 : hasProfile ? existingProfile.getBankAccountNumber() : null)
                .rib(hasDraft ? draft.getRib()
                   : hasProfile ? existingProfile.getRib() : null)
                .iban(hasDraft ? draft.getIban()
                    : hasProfile ? existingProfile.getIban() : null)
                .socialSecurityNumber(hasDraft ? draft.getSocialSecurityNumber()
                                    : hasProfile ? existingProfile.getSocialSecurityNumber() : null)
                .taxId(hasDraft ? draft.getTaxId()
                     : hasProfile ? existingProfile.getTaxId() : null)
                // Section 6 — Emergency contact
                .emergencyContactName(hasDraft ? draft.getEmergencyContactName()
                                    : hasProfile ? existingProfile.getEmergencyContactName() : null)
                .emergencyContactRelation(hasDraft ? draft.getEmergencyContactRelation()
                                        : hasProfile ? existingProfile.getEmergencyContactRelation() : null)
                .emergencyContactPhone(hasDraft ? draft.getEmergencyContactPhone()
                                     : hasProfile ? existingProfile.getEmergencyContactPhone() : null)
                // Section 7 — Document slots
                .requiredDocumentSlots(REQUIRED_DOCUMENT_SLOTS)
                // Section 8 — Provisioning & HR timeline
                .matricule(matricule)
                .itDeviceName(itDeviceName)
                .ms365LicenseType(prov != null ? buildLicenseLabel(prov) : null)
                // The raw code, not a label: the front translates it (IT_PROVISIONING.STATUS.*).
                .itProvisioningStatus(prov != null && prov.getStatus() != null ? prov.getStatus().name() : null)
                .requestValidatedAt(c.getAcceptedAt())
                .itAccountCreatedAt(prov != null ? prov.getMs365EmailCreatedAt() : null)
                .equipmentAssignedAt(prov != null ? prov.getCompletedAt() : null)
                // IT gate (V163)
                .itBlocked(itBlocked)
                .itProvisioningId(prov != null ? prov.getId() : null)
                .itReminderLastSentAt(reminder.at())
                .itReminderLastSentBy(reminder.byName())
                .itReminderNextAllowedAt(nextReminder)
                // Meta
                .candidateStatus(c.getStatus())
                .employeeProfileId(hiredProfileId(c, existingProfile))
                .hasDraft(hasDraft)
                .draftSavedAt(draftSavedAt)
                .build();
    }

    /**
     * The profile a HIRED candidate became, so the page can link to it instead of offering
     * a wizard the server will refuse. Looked up by candidate first (the onboarding and the
     * direct hire both stamp it), then by the IT account. Null while not hired.
     */
    private Long hiredProfileId(Candidate c, EmployeeProfile existingProfile) {
        if (c.getStatus() != CandidateStatus.HIRED) return null;
        return profileRepo.findByCandidateId(c.getId())
                .map(EmployeeProfile::getId)
                .orElse(existingProfile != null ? existingProfile.getId() : null);
    }

    // ─── Section 2c — Contrat: the signed PDF ─────────────────────────────────

    /**
     * Stages the signed contract against the candidate and returns {url, name} for the draft.
     *
     * Gated on the same candidate statuses as saving a draft, so a file cannot be attached to
     * a candidature that is closed or not yet at the onboarding stage.
     */
    public Map<String, String> stageContractDocument(Long candidateId, MultipartFile file)
            throws java.io.IOException {
        Candidate candidate = candidateRepo.findById(candidateId)
                .orElseThrow(() -> new AppException(ErrorCode.CANDIDATE_NOT_FOUND,
                        "Candidat introuvable : id=" + candidateId));
        requireInScope(candidate);   // review RH-015
        if (!DRAFT_ALLOWED_STATUSES.contains(candidate.getStatus())) {
            throw new AppException(ErrorCode.CANDIDATE_STATUS_INVALID,
                    "Le contrat ne peut être joint qu'à un candidat en cours d'onboarding.");
        }
        requireItReady(candidateId);
        return documentService.stageCandidateDocument(candidateId, file);
    }

    // ─── Section 2c — Contrat: completion side effects ────────────────────────

    /**
     * Creates the employee_contracts row this completion implies, carrying the agreed préavis.
     *
     * A CDI / CDD / CIVP is created in Recrutement; linkContractDocument, the next step, attaches
     * its signed contract, which starts it when its start date has come. A later one waits for
     * ContractStartJob, one without a signed contract waits for RH (V171).
     *
     * NON-FATAL at this point: the onboarding is committed. The refusals RH can fix (missing end
     * date, CIVP limits, missing rules…) were raised by sideEffects.checkContract before the save;
     * anything left is reported by a null contractId in the result, which the success page shows.
     *
     * Skipped when the profile already has a contract: a candidate can arrive here after the
     * candidates-page hire flow, and two contracts for one hire is worse than none.
     */
    private void createLifecycleContract(EmployeeProfile profile, Candidate candidate,
                                         CompleteProfileRequest dto, Long hrOfficerId,
                                         CompletionResult result) {
        if (profile.getCurrentContractId() != null) {
            result.setContractId(profile.getCurrentContractId());
            log.info("Profile {} already has contract {} — onboarding will not create a second one.",
                    profile.getId(), profile.getCurrentContractId());
            return;
        }
        // The call and its catch are in OnboardingSideEffects: createContractFromBridge is
        // @Transactional, so a failure inside the onboarding's own transaction marked it
        // rollback-only and a catch here could not undo that.
        var created = sideEffects.createContract(contractRequest(profile, candidate, dto), profile, hrOfficerId);
        if (created != null) {
            result.setContractId(created.getId());
            result.setContractStatusCode(created.getCurrentStatusCode());
            result.setContractStartDate(created.getDateDebut());
            result.setContractAwaitingSignature(created.isAwaitingSignature());
        }
    }

    /** The contract the wizard describes — the same request for the check and for the creation. */
    private CreateContractRequest contractRequest(EmployeeProfile profile, Candidate candidate,
                                                  CompleteProfileRequest dto) {
        // The list id (or CDI): the contract stores it and applies its nature's rules.
        String contractTypeCode = resolveOnboardingContractType(profile, candidate);

        CreateContractRequest req = new CreateContractRequest();
        req.setEmployeeProfileId(profile.getId());
        req.setPaysId(candidate.getPaysId());
        req.setContractTypeCode(contractTypeCode);
        req.setDateDebut(dto.getHireDate());
        req.setDateFinPrevue(dto.getContractEndDate());
        // The trial end RH typed on the same step — the date the trial-end alert must announce.
        // « Pas de période d'essai » must not fall back to the computed default, or HR would be
        // alerted about a trial that does not exist.
        if (Boolean.FALSE.equals(dto.getIsOnProbation())) {
            req.setNoTrialPeriod(true);
        } else {
            req.setDateFinPeriodeEssai(dto.getProbationEndDate());
        }
        // Null is fine and meaningful: doCreateContract then resolves the négociated figure
        // from the offer, then the grade default, and records which one it used.
        req.setNoticePeriodDays(dto.getNoticePeriodDays());

        String nature = contractTypeRefs.natureOf(contractTypeCode, candidate.getPaysId());
        if ("CIVP".equals(nature)) {
            req.setCivpAnetiReference(dto.getCivpAnetiReference());
            req.setCivpConventionDate(dto.getCivpConventionDate());
        }
        // A stage starts from its signed convention: the PDF attached on the Contrat step is it.
        if ("STAGE".equals(nature)) {
            req.setStageConventionSignee(
                    dto.getContractDocumentUrl() != null && !dto.getContractDocumentUrl().isBlank());
        }
        return req;
    }

    /** Turns the contract PDF staged against the candidate into a document on the profile. */
    /**
     * The contract type of the onboarding contract — the same one as the profile.
     *
     * The contract used to take candidate.employment_type_id, which on older candidates points
     * at the former EMPLOYMENT_TYPE list: toStored then rejected it (not a CONTRACT_TYPE row)
     * and the contract was never created, while the profile showed the type RH had just
     * confirmed on the wizard. Order: the profile's type (the wizard's choice), then the
     * candidate's only if it is a real CONTRACT_TYPE row, then CDI.
     */
    private String resolveOnboardingContractType(EmployeeProfile profile, Candidate candidate) {
        Long paysId = candidate.getPaysId();
        Long fromProfile = contractTypeRefs.idOf(profile.getContractTypeId(), paysId);
        if (fromProfile != null) return String.valueOf(fromProfile);
        if (candidate.getEmploymentTypeId() != null) {
            Long fromCandidate = contractTypeRefs.idOf(String.valueOf(candidate.getEmploymentTypeId()), paysId);
            if (fromCandidate != null) return String.valueOf(fromCandidate);
            log.warn("Candidate {} employmentTypeId={} is not a CONTRACT_TYPE value and the profile has "
                     + "no contract type — onboarding contract created as {}.",
                    candidate.getId(), candidate.getEmploymentTypeId(), com.daf360.rh.lists.ContractTypeRefs.DEFAULT_NATURE);
        }
        return com.daf360.rh.lists.ContractTypeRefs.DEFAULT_NATURE;
    }

    private void linkContractDocument(EmployeeProfile profile, CompleteProfileRequest dto,
                                      Long hrOfficerId, CompletionResult result) {
        if (dto.getContractDocumentUrl() == null || dto.getContractDocumentUrl().isBlank()) return;
        Long documentId = sideEffects.linkContractDocument(profile.getId(), dto.getContractDocumentUrl(),
                dto.getContractDocumentName(), hrOfficerId);
        if (documentId == null || result.getContractId() == null) return;
        var signed = sideEffects.signContract(result.getContractId(), documentId, hrOfficerId);
        if (signed != null) {
            result.setContractStatusCode(signed.getCurrentStatusCode());
            result.setContractStartDate(signed.getDateDebut());
            result.setContractAwaitingSignature(signed.isAwaitingSignature());
        }
    }

    // ─── Section 2c — Contrat: the recruitment recap ─────────────────────────

    /**
     * The offer round to show in the recap: the one the candidate ACCEPTED, else the current
     * one.
     *
     * Since V98 there can be several rounds per candidate, and this query took `rows.get(0)`
     * from an unordered result — so which round the recap displayed was down to whatever the
     * server returned first. The recap sits next to a field RH is about to confirm, so it has
     * to show the round that was actually agreed.
     *
     * ORDER BY puts an ACCEPTED round first, then the current (unsuperseded) one, then the
     * newest. TOP 1 makes the choice explicit rather than leaving it to rows.get(0).
     */
    private static final String OFFER_SQL =
            "SELECT TOP 1 asked_salary, proposed_salary, salary_note, notice_period_days, " +
            "       notice_period_note, expected_hire_date, expiry_date, status, sent_at, decided_at " +
            "FROM [dbo].[job_offers] WHERE candidate_id = ? " +
            "ORDER BY CASE WHEN status = 'ACCEPTED' THEN 0 " +
            "              WHEN superseded_at IS NULL THEN 1 ELSE 2 END, " +
            "         round_number DESC, id DESC";

    private static final String COST_APPROVAL_SQL =
            "SELECT status, salaire_net_rh, salaire_net_candidat, contre_prop_salaire, " +
            "       approval_notes, submitted_at, approved_at " +
            "FROM [dbo].[candidate_cost_approvals] WHERE candidate_id = ? ORDER BY submitted_at DESC";

    private static final String INTERVIEW_NOTES_SQL =
            "SELECT ci.sequence_number, it.name AS interview_type, it.name_en AS interview_type_en, ci.result, " +
            "       ci.interviewer_notes, ci.scheduled_at " +
            "FROM [dbo].[candidate_interviews] ci " +
            "LEFT JOIN [dbo].[interview_types] it ON it.id = ci.interview_type_id " +
            "WHERE ci.candidate_id = ? AND ci.interviewer_notes IS NOT NULL " +
            "  AND LTRIM(RTRIM(ci.interviewer_notes)) <> '' " +
            "ORDER BY ci.sequence_number ASC";

    /**
     * Gathers what recruitment already decided, for RH to confirm rather than retype.
     *
     * Read via JdbcTemplate rather than the JPA entities on purpose: this is a read-only
     * recap assembled inside a form response, and going through JobOffer /
     * CandidateCostApproval / CandidateInterview would drag three lazy graphs into it for
     * fields the step only displays.
     *
     * Degrades to nulls and empty lists — an incomplete recap is worth showing; a 500 on the
     * onboarding form because a candidate has no offer is not.
     */
    private OnboardingRecruitmentDto buildRecruitmentSummary(Candidate c) {
        OnboardingRecruitmentDto.OfferSummary offer = null;
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(OFFER_SQL, c.getId());
            if (!rows.isEmpty()) {
                Map<String, Object> r = rows.get(0);
                offer = OnboardingRecruitmentDto.OfferSummary.builder()
                        .askedSalary(bigDecimal(r.get("asked_salary")))
                        .proposedSalary(bigDecimal(r.get("proposed_salary")))
                        .salaryNote((String) r.get("salary_note"))
                        .noticePeriodDays(integer(r.get("notice_period_days")))
                        .noticePeriodNote((String) r.get("notice_period_note"))
                        .expectedHireDate(localDate(r.get("expected_hire_date")))
                        .expiryDate(localDate(r.get("expiry_date")))
                        .status((String) r.get("status"))
                        .sentAt(offsetDateTime(r.get("sent_at")))
                        .decidedAt(offsetDateTime(r.get("decided_at")))
                        .build();
            }
        } catch (Exception ex) {
            log.debug("Could not read the offer for candidate {}: {}", c.getId(), ex.getMessage());
        }

        List<OnboardingRecruitmentDto.CostApprovalSummary> approvals = List.of();
        try {
            approvals = jdbc.queryForList(COST_APPROVAL_SQL, c.getId()).stream()
                    .map(r -> OnboardingRecruitmentDto.CostApprovalSummary.builder()
                            .status((String) r.get("status"))
                            .salaireNetRh(bigDecimal(r.get("salaire_net_rh")))
                            .salaireNetCandidat(bigDecimal(r.get("salaire_net_candidat")))
                            .contrePropSalaire(bigDecimal(r.get("contre_prop_salaire")))
                            .approvalNotes((String) r.get("approval_notes"))
                            .submittedAt(offsetDateTime(r.get("submitted_at")))
                            .approvedAt(offsetDateTime(r.get("approved_at")))
                            .build())
                    .collect(Collectors.toList());
        } catch (Exception ex) {
            log.debug("Could not read cost approvals for candidate {}: {}", c.getId(), ex.getMessage());
        }

        List<OnboardingRecruitmentDto.InterviewNote> notes = List.of();
        try {
            notes = jdbc.queryForList(INTERVIEW_NOTES_SQL, c.getId()).stream()
                    .map(r -> OnboardingRecruitmentDto.InterviewNote.builder()
                            .sequenceNumber(integer(r.get("sequence_number")))
                            .interviewType((String) r.get("interview_type"))
                            .interviewTypeEn((String) r.get("interview_type_en"))
                            .result((String) r.get("result"))
                            .interviewerNotes((String) r.get("interviewer_notes"))
                            .scheduledAt(offsetDateTime(r.get("scheduled_at")))
                            .build())
                    .collect(Collectors.toList());
        } catch (Exception ex) {
            log.debug("Could not read interview notes for candidate {}: {}", c.getId(), ex.getMessage());
        }

        Integer gradeDefault = null;
        try {
            gradeDefault = c.getAppliedGrade() != null
                    ? c.getAppliedGrade().getNoticePeriodDays() : null;
        } catch (Exception ex) {
            log.debug("Could not read the grade préavis default for candidate {}: {}",
                    c.getId(), ex.getMessage());
        }

        return OnboardingRecruitmentDto.builder()
                .offer(offer)
                .candidateDeclaredNetSalary(c.getSalaireNetCandidat())
                .hrAssessedNetSalary(c.getSalaireNetRh())
                .gradeNoticePeriodDays(gradeDefault)
                .costApprovals(approvals)
                .interviewNotes(notes)
                .build();
    }

    /**
     * The préavis the Contrat step opens on: the figure already frozen on the employee's
     * contract if one exists (re-running an incomplete onboarding must not silently propose a
     * different number), else the negotiated offer, else the grade default.
     */
    private Integer resolvePrefilledNotice(Candidate c, EmployeeProfile profile) {
        if (profile != null && profile.getCurrentContractId() != null) {
            Integer fromContract = queryInteger(
                    "SELECT notice_period_days FROM [dbo].[employee_contracts] WHERE id = ?",
                    profile.getCurrentContractId());
            if (fromContract != null) return fromContract;
        }
        // TOP 1 + the same round precedence as OFFER_SQL (accepted → current → newest).
        // Without it this threw once a candidate had a second round: queryInteger expects
        // one row, and V98 lets job_offers hold one per negotiation round.
        Integer fromOffer = queryInteger(
                "SELECT TOP 1 notice_period_days FROM [dbo].[job_offers] WHERE candidate_id = ? " +
                "ORDER BY CASE WHEN status = 'ACCEPTED' THEN 0 " +
                "              WHEN superseded_at IS NULL THEN 1 ELSE 2 END, " +
                "         round_number DESC, id DESC", c.getId());
        if (fromOffer != null) return fromOffer;
        try {
            return c.getAppliedGrade() != null ? c.getAppliedGrade().getNoticePeriodDays() : null;
        } catch (Exception ex) {
            return null;
        }
    }

    /** The salary actually offered — the figure that used to have to be retyped. */
    private BigDecimal resolveOfferSalary(Candidate c) {
        try {
            // Same round precedence as OFFER_SQL — the accepted round is what the candidate
            // agreed to, and it is this figure RH confirms as agreedNetSalary two fields away.
            List<BigDecimal> rows = jdbc.queryForList(
                    "SELECT TOP 1 proposed_salary FROM [dbo].[job_offers] WHERE candidate_id = ? " +
                    "ORDER BY CASE WHEN status = 'ACCEPTED' THEN 0 " +
                    "              WHEN superseded_at IS NULL THEN 1 ELSE 2 END, " +
                    "         round_number DESC, id DESC",
                    BigDecimal.class, c.getId());
            if (!rows.isEmpty() && rows.get(0) != null) return rows.get(0);
        } catch (Exception ex) {
            log.debug("Could not read the offer salary for candidate {}: {}", c.getId(), ex.getMessage());
        }
        // Falls back to HR's assessment, then the candidate's own declaration.
        return c.getSalaireNetRh() != null ? c.getSalaireNetRh() : c.getSalaireNetCandidat();
    }

    /**
     * The vacancy's display title. Read via JdbcTemplate rather than the repository so this
     * stays a one-column lookup — the wizard only shows the name.
     */
    private String resolveDemandTitle(Long demandId) {
        if (demandId == null) return null;
        try {
            List<String> rows = jdbc.queryForList(
                    "SELECT COALESCE(NULLIF(LTRIM(RTRIM(job_exact_title)), ''), job_title) "
                  + "FROM [dbo].[recruitment_demands] WHERE id = ?",
                    String.class, demandId);
            return rows.isEmpty() ? null : rows.get(0);
        } catch (Exception ex) {
            log.debug("Could not read the recruitment demand title for {}: {}", demandId, ex.getMessage());
            return null;
        }
    }

    private Integer queryInteger(String sql, Object arg) {
        try {
            List<Integer> rows = jdbc.queryForList(sql, Integer.class, arg);
            return rows.isEmpty() ? null : rows.get(0);
        } catch (Exception ex) {
            return null;
        }
    }

    // ─── Null-safe JDBC coercions for the recap ──────────────────────────────

    private static BigDecimal bigDecimal(Object v) {
        if (v == null) return null;
        if (v instanceof BigDecimal b) return b;
        return v instanceof Number n ? BigDecimal.valueOf(n.doubleValue()) : null;
    }

    private static Integer integer(Object v) {
        return v instanceof Number n ? n.intValue() : null;
    }

    private static LocalDate localDate(Object v) {
        if (v == null) return null;
        if (v instanceof LocalDate d) return d;
        if (v instanceof java.sql.Date d) return d.toLocalDate();
        return null;
    }

    private static OffsetDateTime offsetDateTime(Object v) {
        if (v == null) return null;
        if (v instanceof OffsetDateTime o) return o;
        if (v instanceof java.sql.Timestamp t) return t.toInstant().atOffset(java.time.ZoneOffset.UTC);
        return null;
    }
}
