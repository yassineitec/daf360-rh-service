package com.daf360.rh.service;

import com.daf360.rh.config.AppProperties;
import com.daf360.rh.domain.Candidate;
import com.daf360.rh.domain.EmployeeProfile;
import com.daf360.rh.domain.ItProvisioning;
import com.daf360.rh.domain.RecruitmentDemand;
import com.daf360.rh.domain.enums.CandidateStatus;
import com.daf360.rh.domain.enums.InterviewResult;
import com.daf360.rh.domain.enums.LifecycleStatus;
import com.daf360.rh.domain.enums.RecruitmentDemandStatus;
import com.daf360.rh.dto.candidate.*;
import com.daf360.rh.dto.lifecycle.CreateContractRequest;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.lifecycle.ContractTypeBridge;
import com.daf360.rh.lifecycle.EmployeeLifecycleService;
import com.daf360.rh.mapper.CandidateMapper;
import com.daf360.rh.domain.CandidateInterview;
import com.daf360.rh.repository.CandidateInterviewRepository;
import com.daf360.rh.repository.CandidateRepository;
import com.daf360.rh.repository.RecruitmentDemandRepository;
import com.daf360.rh.repository.DisciplineRepository;
import com.daf360.rh.repository.EmployeeProfileRepository;
import com.daf360.rh.repository.GradeRepository;
import com.daf360.rh.repository.HrDepartmentRepository;
import com.daf360.rh.repository.ItAssetRepository;
import com.daf360.rh.repository.ItProvisioningRepository;
import com.daf360.rh.lists.ConfigurableListValueRepository;
import com.daf360.rh.repository.NationalityRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;



import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class CandidateService {

    private static final Set<String> ALLOWED_CV_TYPES = Set.of(
            "application/pdf",
            "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    );
    private static final long MAX_CV_SIZE = 10 * 1024 * 1024L; // 10 MB

    private final CandidateRepository          candidateRepo;
    private final CandidateInterviewRepository interviewRepo;
    private final RecruitmentDemandRepository  recruitmentDemandRepo;
    private final ItProvisioningRepository   itProvRepo;
    private final ItAssetRepository          itAssetRepo;
    private final EmployeeProfileRepository  profileRepo;
    private final CandidateMapper            mapper;
    private final AuditService               auditService;
    private final AppProperties              appProperties;
    private final JdbcTemplate               jdbc;
    private final EmployeeLifecycleService   lifecycleService;
    private final ContractTypeBridge         contractTypeBridge;
    private final com.daf360.rh.lists.ContractTypeRefs contractTypeRefs;
    private final com.daf360.rh.security.TenantService tenantService;

    // ── Dimension repos for FK resolution ────────────────────────────────────
    private final NationalityRepository           nationalityRepo;
    private final GradeRepository                 gradeRepo;
    private final DisciplineRepository            disciplineRepo;
    private final HrDepartmentRepository          departmentRepo;
    private final ConfigurableListValueRepository listValueRepo;
    /** Only to resolve the CONTRACT_TYPE list id — see applyEmploymentType. */
    private final com.daf360.rh.lists.ConfigurableListTypeRepository listTypeRepo;
    /** Equipment ledger (V76) — seeded here too, see hireCandidate. */
    private final ItAssetAssignmentService        assetAssignmentService;
    /** Entity timezone — reads the recruitment list's date filter as local calendar days. */
    private final PaysTimezoneService             paysTimezoneService;
    /** V132: who may read the record (interviewers without RH codes included). */
    private final InterviewAccess                 interviewAccess;
    /** V137: posts filled per demand — guards and recounts on attach / move / hire. */
    private final DemandFillService               demandFillService;
    /** V166: SharePoint copy of the CV (« 06_Talents Acquisation »). */
    private final com.daf360.rh.service.sharepoint.CandidateCvMirror cvMirror;
    /** V166: the CV becomes a document of the profile at hire. */
    private final CandidateCvHandover             cvHandover;

    // ── Public API ────────────────────────────────────────────────────────────

    /**
     * Statuses of a candidature whose process is still running (V137). Only these block a new
     * candidature with the same e-mail: a person whose earlier candidature was archived,
     * rejected — or who was hired and has since left — may apply again.
     */
    private static final Set<CandidateStatus> IN_PROGRESS = Set.of(
            CandidateStatus.PENDING, CandidateStatus.ACCEPTED, CandidateStatus.OFFER_SENT,
            CandidateStatus.IT_IN_PROGRESS, CandidateStatus.EMAIL_RECEIVED, CandidateStatus.HR_IN_PROGRESS);

    public CandidateResponse createCandidate(CreateCandidateRequest request, Long actorUserId) {
        if (request.getEmailPersonal() != null
                && candidateRepo.existsByEmailPersonalIgnoreCaseAndStatusIn(request.getEmailPersonal().trim(), IN_PROGRESS)) {
            throw new AppException(ErrorCode.CANDIDATE_EMAIL_DUPLICATE,
                    "Une candidature est déjà en cours avec cet email. Une nouvelle candidature n'est possible "
                    + "qu'une fois la précédente terminée (rejetée ou archivée).");
        }
        // V137: a full demand takes no new candidature, even before the reconcile closes it.
        demandFillService.requireOpenPost(request.getRecruitmentDemandId());

        Candidate candidate = mapper.toEntity(request);
        // Prénom with leading capitals, NOM in capitals — the same rule as the profile page.
        String firstName = com.daf360.rh.common.PersonNameFormatter.formatFirstName(request.getFirstName());
        String lastName  = com.daf360.rh.common.PersonNameFormatter.formatLastName(request.getLastName());
        if (firstName != null) candidate.setFirstName(firstName);
        if (lastName  != null) candidate.setLastName(lastName);
        candidate.setGender(com.daf360.rh.common.GenderNormalizer.normalize(request.getGender()));
        applyDimensionFks(candidate,
                request.getNationalityId(), request.getAppliedGradeId(),
                request.getAppliedDisciplineId(), request.getDepartmentId());
        // After the FKs: the pays check inside needs the candidate's own paysId, which
        // toEntity has already copied from the request.
        applyRecruitmentDemand(candidate, request.getRecruitmentDemandId());
        candidate.setCreatedBy(actorUserId);
        candidate.setCreatedAt(OffsetDateTime.now());
        candidate.setUpdatedAt(OffsetDateTime.now());
        candidate = candidateRepo.save(candidate);

        auditService.log(actorUserId.toString(), "CREATE", "CANDIDATE", candidate.getId(),
                null, "status=PENDING"
                        + (request.getCopiedFromCandidateId() != null ? "; copiedFrom=" + request.getCopiedFromCandidateId() : ""));

        if (request.getCopiedFromCandidateId() != null) {
            candidate = copyCvFrom(request.getCopiedFromCandidateId(), candidate);
        }

        demandFillService.recomputeFor(candidate.getRecruitmentDemandId(), actorUserId);

        return toFullResponse(candidate);
    }

    /**
     * A candidature copied from an archived one gets its own copy of the CV file — never a shared
     * path: replacing the CV of one must not delete the other's (uploadCv deletes the old file).
     * The source must be ARCHIVED and in the caller's scope; a missing file is skipped, not fatal.
     */
    private Candidate copyCvFrom(Long sourceId, Candidate target) {
        Candidate source = findOrThrow(sourceId);
        if (source.getStatus() != CandidateStatus.ARCHIVED) {
            throw new AppException(ErrorCode.BUSINESS_RULE_VIOLATION,
                    "Seule une candidature archivée peut être reprise.");
        }
        if (source.getPaysId() != null && target.getPaysId() != null
                && !source.getPaysId().equals(target.getPaysId())) {
            throw new AppException(ErrorCode.BUSINESS_RULE_VIOLATION,
                    "La candidature archivée appartient à une autre entité.");
        }
        if (source.getCvPath() == null) return target;
        try {
            Path from = Paths.get(source.getCvPath());
            if (!Files.exists(from)) {
                log.warn("Archived candidate {} CV file missing ({}), not copied", sourceId, from);
                return target;
            }
            Path dir = Paths.get(appProperties.getStoragePath(), "candidates", target.getId().toString());
            Files.createDirectories(dir);
            String name = source.getCvOriginalName() != null ? source.getCvOriginalName() : from.getFileName().toString();
            Path to = dir.resolve(UUID.randomUUID() + "_" + name);
            Files.copy(from, to);
            target.setCvPath(to.toString());
            target.setCvOriginalName(source.getCvOriginalName());
            target.setCvUploadedAt(OffsetDateTime.now());
            target.setCvSharepointPath(null);
            target.setUpdatedAt(OffsetDateTime.now());
            Candidate saved = candidateRepo.save(target);
            cvMirror.mirrorAfterCommit(saved.getId());   // V166 — the new candidature's own copy
            return saved;
        } catch (IOException ex) {
            // The candidature exists; RH can still upload the CV by hand.
            log.warn("CV copy from candidate {} to {} failed: {}", sourceId, target.getId(), ex.getMessage());
            return target;
        }
    }

    public CandidateResponse updateCandidate(Long id, UpdateCandidateRequest request, Long actorUserId) {
        Candidate candidate = findOrThrow(id);

        if (request.getEmailPersonal() != null
                && !request.getEmailPersonal().equalsIgnoreCase(candidate.getEmailPersonal())
                && candidateRepo.existsByEmailPersonalIgnoreCaseAndStatusInAndIdNot(
                        request.getEmailPersonal().trim(), IN_PROGRESS, candidate.getId())) {
            throw new AppException(ErrorCode.CANDIDATE_EMAIL_DUPLICATE,
                    "Une autre candidature est en cours avec cet email.");
        }

        Map<String, String> snapBefore = editSnapshot(candidate);
        Long demandBefore = candidate.getRecruitmentDemandId();
        mapper.updateEntity(candidate, request);
        if (request.getGender() != null) {
            candidate.setGender(com.daf360.rh.common.GenderNormalizer.normalize(request.getGender()));
        }
        applyDimensionFks(candidate,
                request.getNationalityId(), request.getAppliedGradeId(),
                request.getAppliedDisciplineId(), request.getDepartmentId());
        applyEmploymentType(candidate, request.getEmploymentTypeId());
        // Absent → left as it was; present (including null) → applied. That is what lets a
        // spontaneous application be attached to a vacancy later, or detached.
        if (request.isRecruitmentDemandProvided()) {
            // V137: moving a candidature onto a demand takes one of its posts — refused when none
            // is left. Staying on the same demand is not a move.
            Long target = request.getRecruitmentDemandId();
            if (target != null && !target.equals(demandBefore)) {
                demandFillService.requireOpenPost(target);
            }
            applyRecruitmentDemand(candidate, target);
        }
        candidate.setUpdatedAt(OffsetDateTime.now());
        candidate = candidateRepo.save(candidate);

        // Both demands recount: the one it left may have a post free again, the one it joined
        // may now be full.
        Long demandAfter = candidate.getRecruitmentDemandId();
        if (!java.util.Objects.equals(demandBefore, demandAfter)) {
            demandFillService.recomputeFor(demandBefore, actorUserId);
            demandFillService.recomputeFor(demandAfter, actorUserId);
        }

        // What the edit changed, field by field (before / after, salaries masked) — read by the
        // candidate's « Activité » panel.
        String[] diff = editDiff(snapBefore, editSnapshot(candidate));
        auditService.log(actorUserId.toString(), "UPDATE", "CANDIDATE", candidate.getId(), diff[0], diff[1]);

        return toFullResponse(candidate);
    }

    public CandidateResponse acceptCandidate(Long id, Long actorUserId) {
        Candidate candidate = findOrThrow(id);

        if (candidate.getStatus() != CandidateStatus.PENDING) {
            throw new AppException(ErrorCode.CANDIDATE_STATUS_INVALID,
                    "Seuls les candidats PENDING peuvent être acceptés");
        }

        // Step gate: the candidature only moves on once the interview step is done — at
        // least one PASS and no FAIL, the same rule the offer applies. Accepting also opens
        // the IT provisioning task, so letting it through earlier would start IT work for
        // a candidate who has not been interviewed.
        List<CandidateInterview> interviews = interviewRepo.findByCandidateIdOrderBySequenceNumber(id);
        boolean anyPass = interviews.stream().anyMatch(i -> i.getResult() == InterviewResult.PASS);
        boolean anyFail = interviews.stream().anyMatch(i -> i.getResult() == InterviewResult.FAIL);
        if (!anyPass || anyFail) {
            throw new AppException(ErrorCode.BUSINESS_RULE_VIOLATION,
                    "La candidature ne peut être validée qu'après au moins un entretien réussi et aucun échec.");
        }
        // V132: and nothing left open — an interview still planned, or held but whose PVs RH
        // has not validated, could still turn into a FAIL.
        boolean open = interviews.stream().anyMatch(i ->
                i.getStatus() == com.daf360.rh.domain.enums.InterviewStatus.PLANNED
                || (i.getStatus() == com.daf360.rh.domain.enums.InterviewStatus.DONE && i.getResult() == null));
        if (open) {
            throw new AppException(ErrorCode.BUSINESS_RULE_VIOLATION,
                    "Des entretiens sont encore planifiés ou attendent la validation de leur PV : "
                    + "terminez-les ou annulez-les avant de valider la candidature.");
        }

        candidate.setStatus(CandidateStatus.ACCEPTED);
        candidate.setAcceptedBy(actorUserId);
        candidate.setAcceptedAt(OffsetDateTime.now());
        candidate.setUpdatedAt(OffsetDateTime.now());
        candidate = candidateRepo.save(candidate);

        // No IT provisioning here any more: the candidature only moves on to the offer. The IT
        // file and onboarding open together once the salary is agreed — see
        // HiringHandoffService, called by OfferService — so IT never prepares equipment for
        // someone still negotiating. The CANDIDATE_ACCEPTED event moved there with it.

        auditService.log(actorUserId != null ? actorUserId.toString() : "SYSTEM",
                "ACCEPT", "CANDIDATE", candidate.getId(),
                "status=PENDING", "status=ACCEPTED");

        return toFullResponse(candidate);
    }

    public CandidateResponse rejectCandidate(Long id, RejectCandidateRequest request, Long actorUserId) {
        Candidate candidate = findOrThrow(id);

        if (candidate.getStatus() != CandidateStatus.PENDING) {
            throw new AppException(ErrorCode.CANDIDATE_STATUS_INVALID,
                    "Seuls les candidats PENDING peuvent être rejetés");
        }

        candidate.setStatus(CandidateStatus.REJECTED);
        candidate.setRejectionReason(request.getRejectionReason());
        candidate.setUpdatedAt(OffsetDateTime.now());
        candidate = candidateRepo.save(candidate);

        auditService.log(actorUserId != null ? actorUserId.toString() : "SYSTEM",
                "REJECT", "CANDIDATE", candidate.getId(),
                "status=PENDING", "status=REJECTED; reason=" + request.getRejectionReason());

        return toFullResponse(candidate);
    }

    private static final Set<CandidateStatus> HIREABLE_STATUSES = Set.of(
            CandidateStatus.ACCEPTED, CandidateStatus.EMAIL_RECEIVED, CandidateStatus.HR_IN_PROGRESS);

    private static final Set<String> NEEDS_END_DATE = Set.of("CDD", "CIVP", "STAGE", "DETACHEMENT");

    public HireCandidateResponse hireCandidate(Long id, HireCandidateRequest req, Long actorUserId) {
        Candidate candidate = findOrThrow(id);

        if (!HIREABLE_STATUSES.contains(candidate.getStatus())) {
            throw new AppException(ErrorCode.CANDIDATE_STATUS_INVALID,
                    "Le candidat doit être en statut ACCEPTED, EMAIL_RECEIVED ou HR_IN_PROGRESS pour être recruté.");
        }

        ItProvisioning prov = itProvRepo.findByCandidateId(id)
                .orElseThrow(() -> new AppException(ErrorCode.IT_PROVISIONING_NOT_FOUND,
                        "Le provisioning IT doit être complété avant de recruter."));
        if (prov.getUserId() == null) {
            throw new AppException(ErrorCode.ONBOARDING_USER_NOT_CREATED,
                    "Le compte utilisateur n'a pas encore été créé par l'équipe IT.");
        }

        EmployeeProfile profile = profileRepo.findByUserId(prov.getUserId())
                .orElseGet(() -> EmployeeProfile.builder()
                        .userId(prov.getUserId())
                        .paysId(candidate.getPaysId())
                        .candidateId(id)
                        .hireDate(req.getHireDate())
                        .lifecycleStatus(LifecycleStatus.ACTIVE)
                        .onboardingCompleted(false)
                        .deleted(false)
                        .createdAt(OffsetDateTime.now())
                        .updatedAt(OffsetDateTime.now())
                        .build());
        profile.setHireDate(req.getHireDate());
        profile.setUpdatedAt(OffsetDateTime.now());
        profile = profileRepo.save(profile);

        // The contract stores the CONTRACT_TYPE list id; the rules follow its nature (CDI, CDD…).
        String contractTypeRef = req.getContractTypeCode() != null && !req.getContractTypeCode().isBlank()
                ? req.getContractTypeCode()
                : contractTypeBridge.resolveContractTypeRef(candidate.getEmploymentTypeId());
        String contractTypeCode = contractTypeRefs.natureOf(contractTypeRef, candidate.getPaysId());

        if (NEEDS_END_DATE.contains(contractTypeCode) && req.getDateFinPrevue() == null) {
            throw new AppException(ErrorCode.BUSINESS_RULE_VIOLATION,
                    "La date de fin est obligatoire pour le type de contrat : " + contractTypeCode);
        }

        CreateContractRequest contractReq = new CreateContractRequest();
        contractReq.setEmployeeProfileId(profile.getId());
        contractReq.setPaysId(candidate.getPaysId());
        contractReq.setContractTypeCode(contractTypeRef);
        contractReq.setDateDebut(req.getHireDate());
        contractReq.setDateFinPrevue(req.getDateFinPrevue());
        contractReq.setManagerProfile(req.isManagerProfile());
        // No noticePeriodDays: leaving it null lets doCreateContract resolve the négociated
        // figure from this candidate's own offer (stamped NEGOTIATED), then the grade default.
        // Setting it here would only be able to repeat the same lookup and would stamp the
        // result MANUAL, losing where it came from.

        var created = lifecycleService.createContractFromBridge(contractReq, actorUserId);

        candidate.setStatus(CandidateStatus.HIRED);
        candidate.setUpdatedAt(OffsetDateTime.now());
        candidateRepo.save(candidate);

        // A hire straight from ACCEPTED takes a post here, not at an offer hand-off (V137).
        demandFillService.recomputeFor(candidate.getRecruitmentDemandId(), actorUserId);

        /*
         * Open the IT equipment ledger for the new employee (V76).
         *
         * Required HERE and not only in ItProvisioningService / OnboardingService: this is the
         * OTHER hire path. IT normally completes provisioning before any profile exists, so the
         * hook there finds nothing to attach to, and this flow never touches the onboarding
         * wizard. Without this call the equipment list stayed in `it_assets` and the profile's
         * "Matériel IT" tab looked empty until someone pressed "Synchroniser".
         *
         * Idempotent on (provisioning, asset type), so a profile that later goes through the
         * wizard gains no duplicates. Non-fatal: the hire itself must not fail over a projection.
         */
        try {
            assetAssignmentService.seedFromProvisioning(prov.getId(), actorUserId);
        } catch (Exception ex) {
            log.warn("IT asset ledger seeding failed for candidateId={}: {}", id, ex.getMessage());
        }

        // V166 — the CV becomes a « CV » document of the profile (and goes to the employee's
        // SharePoint folder with it). After the commit: the handover reads the profile row in
        // its own transaction, and its failure must not touch the hire.
        final Long hiredProfileId = profile.getId();
        afterCommit(() -> cvHandover.linkToProfile(hiredProfileId, id, actorUserId));

        auditService.log(actorUserId.toString(), "HIRE_CANDIDATE", "CANDIDATE", id,
                "status=" + candidate.getStatus(), "status=HIRED; contractType=" + contractTypeCode);

        return HireCandidateResponse.builder()
                .candidateId(id)
                .employeeProfileId(profile.getId())
                .contractId(created.getId())
                .contractTypeCode(contractTypeCode)
                .userId(prov.getUserId())
                .message("Candidat recruté. Contrat " + contractTypeCode + " créé avec succès.")
                .build();
    }

    @Transactional(readOnly = true)
    public Page<CandidateListItem> listCandidates(List<CandidateStatus> statuses, String stage,
                                                   List<Long> paysIds, String search,
                                                   CandidateListFilter filter, Pageable pageable) {
        // Les pays cochés dans la navbar, croisés avec le périmètre du rôle (OWN / LIST / ALL).
        // Avant : getEffectivePaysId() écrasait tout sur le pays de l'utilisateur, sauf rôle ALL.
        com.daf360.rh.security.PaysFilter pays =
                com.daf360.rh.security.PaysFilter.of(tenantService.resolvePaysList(paysIds));

        // Calendar days as the entity sees them; UTC when several entities (or every one) are
        // on screen, or the entity has no zone. `createdTo` is inclusive, so the bound is the next day.
        ZoneId zone = !pays.unfiltered() && pays.ids().size() == 1
                ? paysTimezoneService.zoneFor(pays.ids().get(0)) : null;
        if (zone == null) zone = ZoneOffset.UTC;
        OffsetDateTime createdFrom = filter.createdFrom() == null ? null
                : filter.createdFrom().atStartOfDay(zone).toOffsetDateTime();
        OffsetDateTime createdTo = filter.createdTo() == null ? null
                : filter.createdTo().plusDays(1).atStartOfDay(zone).toOffsetDateTime();

        // Les statuts cochés sont le filtre le plus étroit et l'emportent ; une étape seule est
        // un ensemble de statuts ; ni l'un ni l'autre = tous les statuts.
        boolean byStage = (statuses == null || statuses.isEmpty()) && stage != null && !stage.isBlank();
        List<CandidateStatus> wanted = statuses != null && !statuses.isEmpty() ? statuses
                : byStage ? stageToStatuses(stage) : List.of();
        // Listes vides : un id fictif pour que `IN` reste valide, le drapeau `all…` désactivant le filtre.
        List<Long> departmentIds = filter.departmentIds();
        List<Long> demandIds = filter.demandIds();
        boolean allDemands = demandIds.isEmpty() && !filter.spontaneous();
        // Sans tri demandé, la liste (avec ou sans étape) montre aussi le plus récent en tête :
        // la requête n'a pas d'ORDER BY, SQL Server rendait l'ordre d'insertion.
        Pageable stagePage = pageable.getSort().isUnsorted()
                ? PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by(Sort.Direction.DESC, "createdAt"))
                : pageable;
        Page<Candidate> page = candidateRepo.searchPaged(
                wanted.isEmpty(), wanted.isEmpty() ? List.of(CandidateStatus.values()) : wanted,
                pays.unfiltered(), pays.idsOrPlaceholder(), search,
                departmentIds.isEmpty(), departmentIds.isEmpty() ? List.of(-1L) : departmentIds,
                allDemands, demandIds.isEmpty() ? List.of(-1L) : demandIds, filter.spontaneous(),
                createdFrom, createdTo, stagePage);

        Map<Long, String> contractLabels = resolveEmploymentTypeLabels(page.getContent());
        Map<Long, CandidateInterview> nextInterviews = resolveNextInterviews(page.getContent());
        Map<Long, String> demandTitles = resolveDemandTitles(page.getContent());

        return page.map(candidate -> {
            CandidateListItem item = mapper.toListItem(candidate);
            if (candidate.getEmploymentTypeId() != null) {
                item.setContractType(contractLabels.get(candidate.getEmploymentTypeId()));
            }
            item.setRecruitmentDemandId(candidate.getRecruitmentDemandId());
            if (candidate.getRecruitmentDemandId() != null) {
                item.setRecruitmentDemandJobTitle(demandTitles.get(candidate.getRecruitmentDemandId()));
            }
            CandidateInterview next = nextInterviews.get(candidate.getId());
            if (next != null) {
                item.setNextInterviewAt(next.getScheduledAt());
                item.setNextInterviewLocation(next.getLocation());
            }
            return item;
        });
    }

    /**
     * Batch-loads each candidate's next PLANNED interview (earliest scheduledAt).
     * One query for the whole page — avoids an N+1 per card on the kanban.
     */
    private Map<Long, CandidateInterview> resolveNextInterviews(List<Candidate> candidates) {
        Set<Long> ids = candidates.stream()
                .map(Candidate::getId)
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        if (ids.isEmpty()) return Map.of();
        Map<Long, CandidateInterview> earliest = new java.util.HashMap<>();
        // Query returns rows ordered by scheduledAt ASC → first seen per candidate is the earliest.
        for (CandidateInterview ci : interviewRepo.findPlannedByCandidateIds(ids)) {
            earliest.putIfAbsent(ci.getCandidateId(), ci);
        }
        return earliest;
    }

    /** Batch-loads employment-type labels for a page of candidates (avoids N+1). */
    /**
     * Batch-loads the vacancy title for a page of candidates.
     *
     * One query for the page rather than {@code demandTitle()} per row: the list is paged at
     * 20+ and several candidatures usually answer the SAME demand, so per-row lookups would be
     * both N+1 and largely duplicated.
     */
    private static final com.fasterxml.jackson.databind.ObjectMapper DIFF_JSON =
            new com.fasterxml.jackson.databind.ObjectMapper();

    /** Edit-log fields shown as changed but never written in clear. */
    private static final Set<String> MASKED_EDIT_FIELDS = Set.of("salaireNetCandidat");

    /** The editable facts of a candidature, as readable text (labels, not ids). */
    private Map<String, String> editSnapshot(Candidate c) {
        Map<String, String> m = new java.util.LinkedHashMap<>();
        try {
            m.put("firstName", c.getFirstName());
            m.put("lastName", c.getLastName());
            m.put("emailPersonal", c.getEmailPersonal());
            m.put("phone", c.getPhone());
            m.put("dateOfBirth", c.getDateOfBirth() != null ? c.getDateOfBirth().toString() : null);
            m.put("gender", c.getGender());
            m.put("nationality", c.getNationality() != null ? c.getNationality().getLabelFr() : null);
            m.put("appliedPosition", c.getAppliedPosition());
            m.put("grade", c.getAppliedGrade() != null ? c.getAppliedGrade().getLabelFr() : null);
            m.put("discipline", c.getAppliedDiscipline() != null ? c.getAppliedDiscipline().getLabelFr() : null);
            m.put("department", c.getDepartment() != null ? c.getDepartment().getLabelFr() : null);
            m.put("employmentType", c.getEmploymentTypeId() == null ? null
                    : listValueRepo.findById(c.getEmploymentTypeId()).map(v -> v.getLabelFr()).orElse(String.valueOf(c.getEmploymentTypeId())));
            m.put("recruitmentDemand", c.getRecruitmentDemandId() == null ? null
                    : recruitmentDemandRepo.findById(c.getRecruitmentDemandId()).map(d ->
                            d.getJobExactTitle() != null && !d.getJobExactTitle().isBlank() ? d.getJobExactTitle() : d.getJobTitle())
                            .orElse(String.valueOf(c.getRecruitmentDemandId())));
            m.put("expectedStartDate", c.getExpectedStartDate() != null ? c.getExpectedStartDate().toString() : null);
            m.put("experienceYears", c.getExperienceYears() != null ? String.valueOf(c.getExperienceYears()) : null);
            m.put("location", c.getLocation());
            m.put("salaireNetCandidat", c.getSalaireNetCandidat() != null ? c.getSalaireNetCandidat().stripTrailingZeros().toPlainString() : null);
            m.put("notes", c.getNotes());
        } catch (RuntimeException ex) {
            log.warn("Candidate {} edit snapshot incomplete: {}", c.getId(), ex.getMessage());
        }
        m.replaceAll((k, v) -> v == null || v.isBlank() ? null : v);
        return m;
    }

    /** Two JSON objects {field: value} of what changed — before, after. */
    private static String[] editDiff(Map<String, String> before, Map<String, String> after) {
        Map<String, String> b = new java.util.LinkedHashMap<>();
        Map<String, String> a = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, String> e : after.entrySet()) {
            String k = e.getKey();
            String bv = before.get(k);
            String av = e.getValue();
            if (java.util.Objects.equals(bv, av)) continue;
            boolean mask = MASKED_EDIT_FIELDS.contains(k);
            b.put(k, bv == null ? null : mask ? "•••" : bv);
            a.put(k, av == null ? null : mask ? "•••" : av);
        }
        try {
            return new String[]{DIFF_JSON.writeValueAsString(b), DIFF_JSON.writeValueAsString(a)};
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            return new String[]{null, null};
        }
    }

    private Map<Long, String> resolveDemandTitles(List<Candidate> candidates) {
        Set<Long> ids = candidates.stream()
                .map(Candidate::getRecruitmentDemandId)
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        if (ids.isEmpty()) return Map.of();
        Map<Long, String> titles = new java.util.HashMap<>();
        recruitmentDemandRepo.findAllById(ids).forEach(d ->
                titles.put(d.getId(),
                        d.getJobExactTitle() != null && !d.getJobExactTitle().isBlank()
                                ? d.getJobExactTitle() : d.getJobTitle()));
        return titles;
    }

    private Map<Long, String> resolveEmploymentTypeLabels(List<Candidate> candidates) {
        Set<Long> typeIds = candidates.stream()
                .map(Candidate::getEmploymentTypeId)
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        if (typeIds.isEmpty()) return Map.of();
        Map<Long, String> labels = new java.util.HashMap<>();
        listValueRepo.findAllById(typeIds).forEach(v ->
                labels.put(v.getId(), v.getLabelFr() != null ? v.getLabelFr() : v.getLabelEn()));
        return labels;
    }

    /**
     * KPI tiles for the /candidates dashboard: total (+ 30-day growth), average
     * recruitment delay (+ 90-day trend) and urgent open positions. All figures
     * are tenant-scoped when the caller resolves to a specific pays.
     */
    @Transactional(readOnly = true)
    public CandidateDashboardStats getDashboardStats(List<Long> requestedPaysIds) {
        // Les pays cochés dans la navbar, dans le périmètre du rôle (plus seulement le sien).
        com.daf360.rh.security.PaysFilter pays =
                com.daf360.rh.security.PaysFilter.of(tenantService.resolvePaysList(requestedPaysIds));
        String scope    = pays.unfiltered() ? "" : pays.and("pays_id");
        Object[] args   = pays.params().toArray();

        long total  = firstLong("SELECT COUNT(*) FROM [dbo].[candidates] WHERE 1=1" + scope, args);

        long curr30 = firstLong(
                "SELECT COUNT(*) FROM [dbo].[candidates] " +
                "WHERE created_at >= DATEADD(DAY,-30,SYSDATETIMEOFFSET())" + scope, args);
        long prev30 = firstLong(
                "SELECT COUNT(*) FROM [dbo].[candidates] " +
                "WHERE created_at >= DATEADD(DAY,-60,SYSDATETIMEOFFSET()) " +
                "  AND created_at <  DATEADD(DAY,-30,SYSDATETIMEOFFSET())" + scope, args);
        Double monthGrowthPct = prev30 > 0 ? (curr30 - prev30) * 100.0 / prev30
                                           : (curr30 > 0 ? 100.0 : null);

        Double avgAll  = firstDouble(
                "SELECT AVG(CAST(DATEDIFF(DAY, created_at, accepted_at) AS FLOAT)) " +
                "FROM [dbo].[candidates] WHERE accepted_at IS NOT NULL" + scope, args);
        Double avgCurr = firstDouble(
                "SELECT AVG(CAST(DATEDIFF(DAY, created_at, accepted_at) AS FLOAT)) " +
                "FROM [dbo].[candidates] WHERE accepted_at IS NOT NULL " +
                "  AND accepted_at >= DATEADD(DAY,-90,SYSDATETIMEOFFSET())" + scope, args);
        Double avgPrev = firstDouble(
                "SELECT AVG(CAST(DATEDIFF(DAY, created_at, accepted_at) AS FLOAT)) " +
                "FROM [dbo].[candidates] WHERE accepted_at IS NOT NULL " +
                "  AND accepted_at >= DATEADD(DAY,-180,SYSDATETIMEOFFSET()) " +
                "  AND accepted_at <  DATEADD(DAY,-90,SYSDATETIMEOFFSET())" + scope, args);
        Double avgDelta = (avgCurr != null && avgPrev != null) ? avgCurr - avgPrev : null;

        long urgent = firstLong(
                "SELECT COUNT(*) FROM [dbo].[recruitment_demands] WHERE statut = 'EN_ATTENTE'" + scope, args);

        // ── Funnel-health KPIs ──────────────────────────────────────────────────
        long active = firstLong(
                "SELECT COUNT(*) FROM [dbo].[candidates] WHERE status IN " +
                "('PENDING','ACCEPTED','OFFER_SENT','IT_IN_PROGRESS','EMAIL_RECEIVED','HR_IN_PROGRESS')" + scope, args);
        long hiredTotal = firstLong(
                "SELECT COUNT(*) FROM [dbo].[candidates] WHERE status = 'HIRED'" + scope, args);

        // Offer acceptance rate — only if the job_offers table exists (V41 applied);
        // checked via sys.tables so a missing table can't poison the transaction.
        Double offerAcceptanceRate = null;
        if (firstLong("SELECT COUNT(*) FROM sys.tables WHERE name = 'job_offers'", new Object[]{}) > 0) {
            String offerScope = pays.unfiltered() ? "" : pays.and("c.pays_id");
            // One row PER CANDIDATE, not per offer row.
            //
            // Since V98 job_offers holds a row per negotiation round, and the old query
            // counted them all: a candidate renegotiated three times before accepting
            // contributed three decisions instead of one, so the rate measured how often we
            // renegotiate rather than how often offers are accepted. The inner OUTER APPLY
            // picks each candidate's decided round — accepted first, else the last refusal.
            offerAcceptanceRate = firstDouble(
                    "SELECT CASE WHEN COUNT(d.status) = 0 THEN NULL " +
                    "  ELSE 100.0 * SUM(CASE WHEN d.status = 'ACCEPTED' THEN 1 ELSE 0 END) " +
                    "       / COUNT(d.status) END " +
                    "FROM [dbo].[candidates] c " +
                    "CROSS APPLY ( " +
                    "    SELECT TOP 1 jo.status " +
                    "    FROM [dbo].[job_offers] jo " +
                    "    WHERE jo.candidate_id = c.id AND jo.status IN ('ACCEPTED','REJECTED') " +
                    "    ORDER BY CASE WHEN jo.status = 'ACCEPTED' THEN 0 ELSE 1 END, jo.id DESC " +
                    ") d " +
                    "WHERE 1=1" + offerScope, args);
        }

        return CandidateDashboardStats.builder()
                .totalCandidates(total)
                .monthGrowthPct(monthGrowthPct)
                .avgRecruitmentDays(avgAll)
                .avgRecruitmentDaysDelta(avgDelta)
                .urgentPositions(urgent)
                .activeCandidates(active)
                .hiredTotal(hiredTotal)
                .offerAcceptanceRate(offerAcceptanceRate)
                .build();
    }

    private long firstLong(String sql, Object[] args) {
        try {
            Long v = jdbc.queryForObject(sql, Long.class, args);
            return v != null ? v : 0L;
        } catch (Exception ex) {
            log.warn("Dashboard stat query failed: {}", ex.getMessage());
            return 0L;
        }
    }

    private Double firstDouble(String sql, Object[] args) {
        try {
            return jdbc.queryForObject(sql, Double.class, args);
        } catch (Exception ex) {
            return null;
        }
    }

    private static final List<CandidateStatus> CANDIDATE_WORKFLOW_STATUSES = List.of(
            CandidateStatus.PENDING, CandidateStatus.ACCEPTED, CandidateStatus.OFFER_SENT,
            CandidateStatus.REJECTED, CandidateStatus.ARCHIVED);

    private static List<CandidateStatus> stageToStatuses(String stage) {
        return switch (stage.toUpperCase()) {
            case "CANDIDATURE"          -> List.of(CandidateStatus.PENDING);
            case "SCREENING_RH"         -> List.of(CandidateStatus.ACCEPTED, CandidateStatus.HR_IN_PROGRESS);
            case "ENTRETIEN_TECHNIQUE"  -> List.of(CandidateStatus.IT_IN_PROGRESS);
            case "OFFRE_ENVOYEE"        -> List.of(CandidateStatus.EMAIL_RECEIVED);
            case "RECRUTE"              -> List.of(CandidateStatus.HIRED);
            case "REJETE"               -> List.of(CandidateStatus.REJECTED, CandidateStatus.ARCHIVED);
            // The candidates home page (/rh/candidates): only files still in the candidate /
            // negotiation workflow. Once the offer is agreed the candidate is hired in all but
            // paperwork and lives in onboarding (IT provisioning included) — never here again.
            case "CANDIDATE_WORKFLOW"   -> CANDIDATE_WORKFLOW_STATUSES;
            // « Pipeline RH » (/rh/recrutement): the whole lifecycle — in recruitment, in
            // onboarding, hired, closed. Every status, newest first like the other stages.
            case "LIFECYCLE"            -> List.of(CandidateStatus.values());
            default                    -> List.of(CandidateStatus.values());
        };
    }

    @Transactional(readOnly = true)
    public CandidateResponse getCandidate(Long id) {
        return toFullResponse(findOrThrow(id));
    }

    /**
     * GET /candidates/{id}: full record for HR_ONBOARDING / IT_PROVISIONING; the record without
     * salaries / IT file for the other codes of the page (review RH-009); a reduced one for an
     * interviewer who holds none — what they need to prepare and judge an interview.
     */
    @Transactional(readOnly = true)
    public CandidateResponse getCandidateForViewer(Long id) {
        Candidate candidate = findOrThrow(id);
        // Review RH-008: « Reprendre une candidature archivée » of the creation wizard copies
        // the whole archived record (salary claim and CV included). A creator holding only
        // CREATE_CANDIDATE may read an ARCHIVED candidature of their entities — nothing else.
        if (!interviewAccess.hasFullRecordAccess()
                && interviewAccess.has(com.daf360.rh.common.PermissionCatalog.CREATE_CANDIDATE)
                && candidate.getStatus() == CandidateStatus.ARCHIVED
                && inPaysScope(candidate.getPaysId())) {
            CandidateResponse copy = toFullResponse(candidate);
            copy.setItProvisioning(null);
            return copy;
        }
        interviewAccess.requireCandidateRead(id);
        CandidateResponse response = toFullResponse(candidate);
        if (interviewAccess.hasFullRecordAccess()) return response;
        if (interviewAccess.isDetailReader()) {
            // Review RH-009: the other codes of the page read the record of their entities
            // (like the board) — without the salaries (rule pending, RH-009 line 20) or the IT
            // file. Not the interviewer view: they see the page as RH does.
            if (!inPaysScope(candidate.getPaysId()) && !interviewAccess.isInterviewerOf(id)) {
                throw new org.springframework.security.access.AccessDeniedException("Accès refusé à ce candidat");
            }
            response.setSalaireNetRh(null);
            response.setSalaireNetCandidat(null);
            response.setItProvisioning(null);
            return response;
        }
        // A panel member without any code of the page: the reduced interviewer record (V132).
        response.setSalaireNetRh(null);
        response.setSalaireNetCandidat(null);
        response.setItProvisioning(null);
        response.setCvPath(null);
        response.setInterviewerView(true);
        return response;
    }

    /** The candidature's entity is one of the caller's (or the caller sees every entity). */
    private boolean inPaysScope(Long paysId) {
        var scope = tenantService.getPaysScope();
        return scope.unfiltered() || (paysId != null && scope.paysIds().contains(paysId));
    }

    @Transactional(readOnly = true)
    public com.daf360.rh.dto.candidate.CandidateAccessDto accessOf(Long id) {
        findOrThrow(id);
        // fullAccess = « opens the page as RH » — every code of the page since review RH-009.
        return new com.daf360.rh.dto.candidate.CandidateAccessDto(
                interviewAccess.isDetailReader(), interviewAccess.isInterviewerOf(id));
    }

    @Transactional(readOnly = true)
    public Resource downloadCvForViewer(Long id) {
        interviewAccess.requireCvRead(id);
        return downloadCv(id);
    }

    // ── CV upload / download ──────────────────────────────────────────────────

    public CandidateResponse uploadCv(Long id, MultipartFile file, Long actorUserId) {
        Candidate candidate = findOrThrow(id);

        if (file.isEmpty()) {
            throw new AppException(ErrorCode.DOCUMENT_TYPE_UNSUPPORTED, "Le fichier est vide");
        }
        if (file.getSize() > MAX_CV_SIZE) {
            throw new AppException(ErrorCode.DOCUMENT_SIZE_EXCEEDED,
                    "Fichier trop volumineux — max 10 Mo");
        }
        String contentType = file.getContentType();
        if (contentType == null || !ALLOWED_CV_TYPES.contains(contentType)) {
            throw new AppException(ErrorCode.DOCUMENT_TYPE_UNSUPPORTED,
                    "Format non supporté — PDF, DOC ou DOCX uniquement");
        }

        // Delete previous CV file if it exists
        if (candidate.getCvPath() != null) {
            try { Files.deleteIfExists(Paths.get(candidate.getCvPath())); }
            catch (IOException ex) { log.warn("Could not delete old CV: {}", ex.getMessage()); }
        }

        // Store new file: {storagePath}/candidates/{id}/{uuid}_{originalName}
        try {
            Path dir = Paths.get(appProperties.getStoragePath(), "candidates", id.toString());
            Files.createDirectories(dir);
            String storedName = UUID.randomUUID() + "_" + file.getOriginalFilename();
            Path target = dir.resolve(storedName);
            Files.copy(file.getInputStream(), target);

            candidate.setCvPath(target.toString());
            candidate.setCvOriginalName(file.getOriginalFilename());
            candidate.setCvUploadedAt(OffsetDateTime.now());
            // The previous CV's SharePoint copy stays where it is (decision 2026-12-22); only the
            // pointer moves, to the copy of this one once it exists.
            candidate.setCvSharepointPath(null);
            candidate.setUpdatedAt(OffsetDateTime.now());
            candidate = candidateRepo.save(candidate);

            auditService.log(actorUserId.toString(), "UPLOAD_CV", "CANDIDATE", candidate.getId(),
                    null, "cv=" + file.getOriginalFilename());

            // V166 — copy to SharePoint after the commit, in the background; never blocks the upload.
            cvMirror.mirrorAfterCommit(candidate.getId());
        } catch (IOException ex) {
            log.error("CV upload failed for candidateId={}: {}", id, ex.getMessage());
            throw new AppException(ErrorCode.INTERNAL_ERROR, "Échec du téléversement du CV");
        }

        return toFullResponse(candidate);
    }

    @Transactional(readOnly = true)
    public Resource downloadCv(Long id) {
        Candidate candidate = findOrThrow(id);
        if (candidate.getCvPath() == null) {
            throw new AppException(ErrorCode.NOT_FOUND, "Aucun CV n'a été téléversé pour ce candidat");
        }
        Path file = Paths.get(candidate.getCvPath());
        try {
            Resource resource = new UrlResource(file.toUri());
            if (resource.exists() && resource.isReadable()) return resource;
        } catch (Exception ex) {
            log.debug("CV du candidat {} illisible sur le disque : {}", id, ex.getMessage());
        }

        // Local file gone (container recreated, disk cleared): the SharePoint copy (V166), put
        // back on the disk so the next download is local again.
        byte[] bytes = cvMirror.fetch(candidate.getCvSharepointPath()).orElseThrow(() ->
                new AppException(ErrorCode.NOT_FOUND, "Fichier CV introuvable"));
        try {
            Files.createDirectories(file.getParent());
            Files.write(file, bytes);
            log.info("CV du candidat {} restauré depuis SharePoint vers {}", id, file);
            return new UrlResource(file.toUri());
        } catch (Exception ex) {
            log.warn("CV du candidat {} non remis en cache ({}) : {}", id, file, ex.getMessage());
            // Same name the controller would have read off the disk file: « {uuid}_{original} ».
            String name = file.getFileName().toString();
            return new org.springframework.core.io.ByteArrayResource(bytes) {
                @Override public String getFilename() { return name; }
            };
        }
    }

    /** Runs after the commit when a transaction is active, at once otherwise. */
    private static void afterCommit(Runnable action) {
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override public void afterCommit() { action.run(); }
                    });
        } else {
            action.run();
        }
    }

    // History moved to CandidateHistoryService (« Historique » tab).

    // ── Helpers ───────────────────────────────────────────────────────────────

    private Candidate findOrThrow(Long id) {
        return candidateRepo.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.CANDIDATE_NOT_FOUND));
    }

    /**
     * Resolves dimension FK IDs to entities and sets them on the candidate.
     * Only non-null IDs are applied so that PATCH semantics are preserved.
     */
    private void applyDimensionFks(Candidate candidate,
                                   Long nationalityId, Long gradeId,
                                   Long disciplineId, Long departmentId) {
        if (nationalityId != null) nationalityRepo.findById(nationalityId).ifPresent(candidate::setNationality);
        if (gradeId       != null) gradeRepo.findById(gradeId).ifPresent(candidate::setAppliedGrade);
        if (disciplineId  != null) disciplineRepo.findById(disciplineId).ifPresent(candidate::setAppliedDiscipline);
        if (departmentId  != null) departmentRepo.findById(departmentId).ifPresent(candidate::setDepartment);
    }

    /**
     * Attaches the candidature to the vacancy it answers — `candidates.recruitment_demand_id`.
     *
     * The column, the entity field and the request field all existed already, but nothing ever
     * wrote it: the mapper ignores it (it is a plain Long, not one of the FK dimension
     * associations) and the service never set it, so every candidate carried null and
     * `recruitmentDemandJobTitle` was permanently empty.
     *
     * Validated rather than trusted: only an APPROVED demand of the candidate's own entity can
     * be attached. An unapproved demand is not yet a vacancy, and a demand from another pays
     * would leak one entity's headcount into another's pipeline.
     *
     * Null clears the link, which is deliberate — a spontaneous application that turns out not
     * to match the vacancy must be detachable.
     */
    private void applyRecruitmentDemand(Candidate candidate, Long demandId) {
        if (demandId == null) {
            candidate.setRecruitmentDemandId(null);
            return;
        }
        RecruitmentDemand demand = recruitmentDemandRepo.findById(demandId)
                .orElseThrow(() -> new AppException(ErrorCode.RECRUITMENT_DEMAND_NOT_FOUND,
                        "Demande de recrutement introuvable : id=" + demandId));

        if (demand.getStatut() != RecruitmentDemandStatus.APPROUVEE) {
            throw new AppException(ErrorCode.BUSINESS_RULE_VIOLATION,
                    "Seule une demande de recrutement approuvée peut recevoir des candidatures "
                  + "(demande " + demandId + " : " + demand.getStatut() + ").");
        }
        if (candidate.getPaysId() != null && demand.getPaysId() != null
                && !candidate.getPaysId().equals(demand.getPaysId())) {
            throw new AppException(ErrorCode.BUSINESS_RULE_VIOLATION,
                    "La demande de recrutement appartient à une autre entité.");
        }
        candidate.setRecruitmentDemandId(demandId);
    }

    /**
     * Sets the candidature's contract type — an CONTRACT_TYPE `configurable_list_values.id`.
     *
     * Null means "leave it alone", like every other field on the update DTO. There is no
     * "detach" here: a candidature without a contract type falls back to CDI everywhere
     * downstream ({@link ContractTypeBridge#resolveContractTypeCode}), so clearing it would
     * quietly turn a CDD offer into a CDI rather than leaving a blank.
     *
     * Validated rather than trusted — unlike creation, which writes the raw id straight
     * through the mapper. The id must be an ACTIVE value of the CONTRACT_TYPE list and
     * either global (`pays_id IS NULL`) or the candidate's own entity; otherwise a typo, a
     * stale dropdown or another entity's list would be persisted and only surface much later,
     * as a wrong contract at hire time.
     *
     * Refused outright once the candidate is HIRED: the employee profile and the signed
     * contract were derived from this field, so changing it afterwards makes the candidature
     * disagree with the dossier it produced. The type moves through a new contract on
     * `/rh/profiles/:id`, not here.
     */
    private void applyEmploymentType(Candidate candidate, Long employmentTypeId) {
        if (employmentTypeId == null
                || employmentTypeId.equals(candidate.getEmploymentTypeId())) {
            return;
        }
        if (candidate.getStatus() == CandidateStatus.HIRED) {
            throw new AppException(ErrorCode.CANDIDATE_STATUS_INVALID,
                    "Le type de contrat d'un candidat déjà embauché ne peut plus être modifié — "
                  + "passez par un nouveau contrat sur la fiche employé.");
        }

        Long listTypeId = listTypeRepo.findByCode("CONTRACT_TYPE")
                .map(com.daf360.rh.lists.ConfigurableListType::getId)
                .orElseThrow(() -> new AppException(ErrorCode.BUSINESS_RULE_VIOLATION,
                        "Liste CONTRACT_TYPE introuvable."));

        // The same query the dropdown is built from, so anything the user can pick is
        // accepted and anything else is not.
        boolean allowed = listValueRepo
                .findActiveByListTypeAndPays(listTypeId, candidate.getPaysId())
                .stream()
                .anyMatch(v -> v.getId().equals(employmentTypeId));
        if (!allowed) {
            throw new AppException(ErrorCode.BUSINESS_RULE_VIOLATION,
                    "Type de contrat invalide pour cette entité : id=" + employmentTypeId);
        }
        candidate.setEmploymentTypeId(employmentTypeId);
    }

    /** The vacancy's title for display — `jobExactTitle` when set, else the generic one. */
    private String demandTitle(Long demandId) {
        if (demandId == null) return null;
        return recruitmentDemandRepo.findById(demandId)
                .map(d -> d.getJobExactTitle() != null && !d.getJobExactTitle().isBlank()
                        ? d.getJobExactTitle() : d.getJobTitle())
                .orElse(null);
    }

    private CandidateResponse toFullResponse(Candidate candidate) {
        CandidateResponse response = mapper.toResponse(candidate);
        itProvRepo.findByCandidateId(candidate.getId())
                .map(prov -> {
                    ItProvisioningSummary summary = mapper.toItSummary(prov);
                    // The mapper ignores assetsProvided (it lives in it_assets, not on the
                    // provisioning row), so the candidate's IT tab always showed "null / 6".
                    summary.setAssetsProvided((int) itAssetRepo.findByProvisioningId(prov.getId()).stream()
                            .filter(a -> Boolean.TRUE.equals(a.getProvided()))
                            .count());
                    return summary;
                })
                .ifPresent(response::setItProvisioning);
        // The mapper ignores this (recruitmentDemandId is a plain Long, not an association it
        // can navigate), so it was always null. Filled here, where the repo is available.
        response.setRecruitmentDemandJobTitle(demandTitle(candidate.getRecruitmentDemandId()));
        if (candidate.getEmploymentTypeId() != null) {
            listValueRepo.findById(candidate.getEmploymentTypeId())
                    .ifPresent(v -> response.setEmploymentTypeLabel(
                            v.getLabelFr() != null ? v.getLabelFr() : v.getLabelEn()));
        }
        return response;
    }
}
