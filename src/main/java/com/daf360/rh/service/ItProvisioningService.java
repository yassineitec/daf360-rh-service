package com.daf360.rh.service;

import com.daf360.rh.domain.Candidate;
import com.daf360.rh.domain.ItAsset;
import com.daf360.rh.domain.ItAssetType;
import com.daf360.rh.domain.ItProvisioning;
import com.daf360.rh.domain.enums.CandidateStatus;
import com.daf360.rh.domain.enums.ItProvisioningStatus;
import com.daf360.rh.dto.provisioning.*;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.notification.RoutingContext;
import com.daf360.rh.service.pdf.PdfDocumentService;
import java.util.Map;
import com.daf360.rh.repository.CandidateRepository;
import com.daf360.rh.repository.ItAssetRepository;
import com.daf360.rh.repository.ItAssetTypeRepository;
import com.daf360.rh.repository.ItProvisioningRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class ItProvisioningService {

    /** Candidates past the offer — the only ones IT prepares equipment for. */
    private static final Set<CandidateStatus> HANDED_OFF = Set.of(
            CandidateStatus.IT_IN_PROGRESS, CandidateStatus.EMAIL_RECEIVED,
            CandidateStatus.HR_IN_PROGRESS, CandidateStatus.HIRED);

    private static final List<ItProvisioningStatus> OPEN_STATUSES = List.of(
            ItProvisioningStatus.PENDING,
            ItProvisioningStatus.IN_PROGRESS,
            ItProvisioningStatus.EMAIL_CREATED);

    private static final List<ItProvisioningStatus> ALL_STATUSES = List.of(
            ItProvisioningStatus.PENDING,
            ItProvisioningStatus.IN_PROGRESS,
            ItProvisioningStatus.EMAIL_CREATED,
            ItProvisioningStatus.COMPLETED);

    private static final String CHECK_USERNAME_SQL =
        "SELECT COUNT(*) FROM [dbo].[Users] WHERE username = ?";

    private static final String COLLABORATEUR_ROLE_SQL =
        "SELECT id FROM [dbo].[Roles] WHERE frenchName = 'Collaborateur' AND (deleted = 0 OR deleted IS NULL)";

    private static final String INSERT_USER_SQL =
        "INSERT INTO [dbo].[Users] (fullName, username, email, azure_upn, pays_id, isActive, role_id, created_at, soldeConge, soldeMaladie, soldeTeletravail) " +
        "VALUES (?, ?, ?, ?, ?, 1, ?, SYSDATETIMEOFFSET(), 0, 0, 0)";

    private static final String UPDATE_MATRICULE_SQL =
        "UPDATE [dbo].[Users] SET employee_id = ? WHERE id = ?";


    private final ItProvisioningRepository itProvRepo;
    private final CandidateRepository      candidateRepo;
    private final ItAssetRepository        assetRepo;
    private final ItAssetTypeRepository    assetTypeRepo;
    private final EmployeeIdGeneratorService idGeneratorService;
    private final AuditService             auditService;
    private final JdbcTemplate             jdbc;
    private final com.daf360.rh.notification.NotificationRoutingService notificationRoutingService;
    private final PdfDocumentService       pdfDocumentService;
    private final ItAssetAssignmentService assetAssignmentService;
    private final com.daf360.rh.security.TenantService tenantService;

    // ── Queries ───────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<ProvisioningListItem> getPendingList() {
        return getPendingList(null);
    }

    /** {@code requestedPaysIds} : drapeaux de la navbar, croisés avec le périmètre du rôle. */
    @Transactional(readOnly = true)
    public List<ProvisioningListItem> getPendingList(List<Long> requestedPaysIds) {
        List<Long> paysIds = tenantService.resolvePaysList(requestedPaysIds);
        List<ItProvisioning> provs = paysIds != null
                ? itProvRepo.findByStatusInAndCandidatePaysIdIn(OPEN_STATUSES, paysIds)
                : itProvRepo.findByStatusIn(OPEN_STATUSES);
        if (provs.isEmpty()) return List.of();

        Set<Long> candidateIds = provs.stream()
                .map(ItProvisioning::getCandidateId).collect(Collectors.toSet());
        Map<Long, Candidate> candidateMap = candidateRepo.findAllById(candidateIds).stream()
                .collect(Collectors.toMap(Candidate::getId, c -> c));

        // IT works only for candidates whose offer is agreed. Files opened by the old flow at
        // validation time — candidate still negotiating, or turned down since — stay out of
        // the to-do list (they reappear once the offer is agreed, the hand-off reusing them).
        provs = provs.stream()
                .filter(p -> {
                    Candidate c = candidateMap.get(p.getCandidateId());
                    return c != null && HANDED_OFF.contains(c.getStatus());
                })
                .toList();
        if (provs.isEmpty()) return List.of();

        // Batch-load assets to avoid N+1
        Set<Long> provIds = provs.stream().map(ItProvisioning::getId).collect(Collectors.toSet());
        Map<Long, List<ItAsset>> assetsByProv = new HashMap<>();
        for (Long provId : provIds) {
            assetsByProv.put(provId, assetRepo.findByProvisioningId(provId));
        }

        return provs.stream()
                .sorted(Comparator.comparing((ItProvisioning p) -> {
                    Candidate c = candidateMap.get(p.getCandidateId());
                    return c != null && c.getAcceptedAt() != null
                            ? c.getAcceptedAt()
                            : OffsetDateTime.MIN;
                }).reversed())   // acceptation la plus récente en tête
                .map(p -> toListItem(p, candidateMap.get(p.getCandidateId()),
                        assetsByProv.getOrDefault(p.getId(), List.of())))
                .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public List<ProvisioningListItem> getAllList() {
        return getAllList(null);
    }

    /**
     * {@code requestedPaysIds} : drapeaux de la navbar, croisés avec le périmètre du rôle
     * (avant : le seul pays de l'utilisateur pour tout rôle non-ALL).
     */
    @Transactional(readOnly = true)
    public List<ProvisioningListItem> getAllList(List<Long> requestedPaysIds) {
        List<Long> paysIds = tenantService.resolvePaysList(requestedPaysIds);
        List<ItProvisioning> provs = paysIds != null
                ? itProvRepo.findByStatusInAndCandidatePaysIdIn(ALL_STATUSES, paysIds)
                : itProvRepo.findByStatusIn(ALL_STATUSES);
        if (provs.isEmpty()) return List.of();

        Set<Long> candidateIds = provs.stream()
                .map(ItProvisioning::getCandidateId).collect(Collectors.toSet());
        Map<Long, Candidate> candidateMap = candidateRepo.findAllById(candidateIds).stream()
                .collect(Collectors.toMap(Candidate::getId, c -> c));

        Set<Long> provIds = provs.stream().map(ItProvisioning::getId).collect(Collectors.toSet());
        Map<Long, List<ItAsset>> assetsByProv = new HashMap<>();
        for (Long provId : provIds) {
            assetsByProv.put(provId, assetRepo.findByProvisioningId(provId));
        }

        Map<Long, String> completedByNames = loadUserNames(provs.stream()
                .map(ItProvisioning::getCompletedBy).filter(Objects::nonNull).collect(Collectors.toSet()));

        return provs.stream()
                .sorted(Comparator.comparing((ItProvisioning p) -> {
                    Candidate c = candidateMap.get(p.getCandidateId());
                    return c != null && c.getAcceptedAt() != null
                            ? c.getAcceptedAt()
                            : OffsetDateTime.MIN;
                }).reversed())   // acceptation la plus récente en tête
                .map(p -> toListItem(p, candidateMap.get(p.getCandidateId()),
                        assetsByProv.getOrDefault(p.getId(), List.of()),
                        completedByNames.get(p.getCompletedBy())))
                .collect(Collectors.toList());
    }

    /** Users.fullName of whoever completed each file — shown by the history page. */
    private Map<Long, String> loadUserNames(Set<Long> userIds) {
        Map<Long, String> names = new HashMap<>();
        if (userIds.isEmpty()) return names;
        String placeholders = userIds.stream().map(id -> "?").collect(Collectors.joining(","));
        jdbc.query("SELECT id, fullName FROM [dbo].[Users] WHERE id IN (" + placeholders + ")",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> names.put(rs.getLong("id"), rs.getString("fullName")),
                userIds.toArray());
        return names;
    }

    public ProvisioningResponse getProvisioning(Long id) {
        ItProvisioning prov = findInScope(id);
        Candidate candidate = candidateRepo.findById(prov.getCandidateId())
                .orElseThrow(() -> new AppException(ErrorCode.CANDIDATE_NOT_FOUND));
        List<ItAsset> saved = assetRepo.findByProvisioningId(id);
        List<ItAsset> assets = mergeWithAllTypes(prov, saved);
        return toResponse(prov, candidate, assets);
    }

    /** Returns saved assets merged with all active asset types. Types with no saved row appear as
     *  transient (unsaved) empty slots so the form always shows the full hardware list. */
    private List<ItAsset> mergeWithAllTypes(ItProvisioning prov, List<ItAsset> saved) {
        List<ItAssetType> allTypes = assetTypeRepo.findAllByIsActiveTrueOrderBySortOrderAsc();
        Map<String, ItAsset> savedByCode = saved.stream()
                .filter(a -> a.getAssetType() != null)
                .collect(Collectors.toMap(a -> a.getAssetType().getCode(), a -> a));
        return allTypes.stream()
                .map(type -> savedByCode.containsKey(type.getCode())
                        ? savedByCode.get(type.getCode())
                        : ItAsset.builder().provisioning(prov).assetType(type).provided(false).build())
                .collect(Collectors.toList());
    }

    // ── Updates ───────────────────────────────────────────────────────────────

    public ProvisioningResponse updateProvisioning(Long id, UpdateProvisioningRequest dto,
                                                   Long itManagerId) {
        ItProvisioning prov = findInScope(id);
        // Read before anything is touched: the log records what THIS save changed.
        Map<String, String> snapBefore = activitySnapshot(prov, assetRepo.findByProvisioningId(prov.getId()));

        // Apply license / AD / notes fields (PATCH — non-null only)
        if (dto.getLicenseOffice365()   != null) prov.setLicenseOffice365(dto.getLicenseOffice365());
        if (dto.getLicenseAutocad()     != null) prov.setLicenseAutocad(dto.getLicenseAutocad());
        if (dto.getLicenseRevit()       != null) prov.setLicenseRevit(dto.getLicenseRevit());
        if (dto.getLicenseAutodesk()    != null) prov.setLicenseAutodesk(dto.getLicenseAutodesk());
        if (dto.getLicenseKaspersky()   != null) prov.setLicenseKaspersky(dto.getLicenseKaspersky());
        if (dto.getLicenseOther()       != null) prov.setLicenseOther(dto.getLicenseOther());
        if (dto.getAdAccountCreated()   != null) prov.setAdAccountCreated(dto.getAdAccountCreated());
        if (dto.getAdProfileType()      != null) prov.setAdProfileType(dto.getAdProfileType());
        if (dto.getAdAccountCreatedAt() != null) prov.setAdAccountCreatedAt(dto.getAdAccountCreatedAt());
        if (dto.getNotes()              != null) prov.setNotes(dto.getNotes());

        // Apply hardware asset updates
        List<ItAsset> updatedAssets = new ArrayList<>();
        if (dto.getAssets() != null && !dto.getAssets().isEmpty()) {
            // Load existing assets keyed by type code for efficient lookup
            List<ItAsset> existing = assetRepo.findByProvisioningId(prov.getId());
            Map<String, ItAsset> existingByCode = existing.stream()
                    .filter(a -> a.getAssetType() != null)
                    .collect(Collectors.toMap(a -> a.getAssetType().getCode(), a -> a,
                             (a, b) -> a)); // keep first on duplicate

            for (ItAssetUpdateRequest assetReq : dto.getAssets()) {
                if (assetReq.getAssetTypeCode() == null) continue;

                ItAsset asset = existingByCode.get(assetReq.getAssetTypeCode());
                if (asset == null) {
                    // Create new asset record
                    ItAssetType assetType = assetTypeRepo.findByCode(assetReq.getAssetTypeCode())
                            .orElseGet(() -> {
                                // Auto-create unknown type so provisioning never hard-fails
                                log.warn("Unknown asset type code '{}' — creating on the fly",
                                        assetReq.getAssetTypeCode());
                                return assetTypeRepo.save(ItAssetType.builder()
                                        .code(assetReq.getAssetTypeCode())
                                        .labelFr(assetReq.getAssetTypeCode())
                                        .labelEn(assetReq.getAssetTypeCode())
                                        .build());
                            });
                    asset = ItAsset.builder()
                            .provisioning(prov)
                            .assetType(assetType)
                            .build();
                }
                if (assetReq.getProvided()      != null) asset.setProvided(assetReq.getProvided());
                if (assetReq.getSerialNumber()  != null) asset.setSerialNumber(assetReq.getSerialNumber());
                if (assetReq.getBrandModel()    != null) asset.setBrandModel(assetReq.getBrandModel());
                if (assetReq.getAssetTag()      != null) asset.setAssetTag(assetReq.getAssetTag());
                if (assetReq.getStatus()        != null) asset.setStatus(assetReq.getStatus());

                boolean empty = !Boolean.TRUE.equals(asset.getProvided())
                        && (asset.getSerialNumber() == null || asset.getSerialNumber().isBlank())
                        && (asset.getBrandModel()   == null || asset.getBrandModel().isBlank())
                        && (asset.getAssetTag()     == null || asset.getAssetTag().isBlank());
                if (empty) {
                    if (asset.getId() != null) assetRepo.delete(asset);
                } else {
                    updatedAssets.add(assetRepo.save(asset));
                }
            }
        } else {
            updatedAssets = assetRepo.findByProvisioningId(prov.getId());
        }

        // First touch on a PENDING task → move to IN_PROGRESS
        if (prov.getStatus() == ItProvisioningStatus.PENDING) {
            prov.setStatus(ItProvisioningStatus.IN_PROGRESS);
        }

        prov.setUpdatedAt(OffsetDateTime.now());
        prov = itProvRepo.save(prov);

        String[] diff = activityDiff(snapBefore, activitySnapshot(prov, updatedAssets));
        auditService.log(itManagerId != null ? itManagerId.toString() : "SYSTEM", "UPDATE_IT_PROVISIONING", "IT_PROVISIONING",
                prov.getId(), diff[0], diff[1]);

        Candidate candidate = candidateRepo.findById(prov.getCandidateId())
                .orElseThrow(() -> new AppException(ErrorCode.CANDIDATE_NOT_FOUND));
        return toResponse(prov, candidate, mergeWithAllTypes(prov, updatedAssets));
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper ACTIVITY_JSON =
            new com.fasterxml.jackson.databind.ObjectMapper();

    /**
     * The file as the « Activité » panel compares it: status, licences, AD account, notes, and
     * one line per piece of equipment (« Remis — Dell Latitude 5540 · SN-… · ARX-… »).
     */
    private static Map<String, String> activitySnapshot(ItProvisioning p, List<ItAsset> assets) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("status", p.getStatus() != null ? p.getStatus().name() : null);
        m.put("licenseOffice365", String.valueOf(Boolean.TRUE.equals(p.getLicenseOffice365())));
        m.put("licenseAutocad", String.valueOf(Boolean.TRUE.equals(p.getLicenseAutocad())));
        m.put("licenseRevit", String.valueOf(Boolean.TRUE.equals(p.getLicenseRevit())));
        m.put("licenseAutodesk", String.valueOf(Boolean.TRUE.equals(p.getLicenseAutodesk())));
        m.put("licenseKaspersky", String.valueOf(Boolean.TRUE.equals(p.getLicenseKaspersky())));
        m.put("licenseOther", blankToNull(p.getLicenseOther()));
        m.put("adAccountCreated", String.valueOf(Boolean.TRUE.equals(p.getAdAccountCreated())));
        m.put("adProfileType", blankToNull(p.getAdProfileType()));
        m.put("notes", blankToNull(p.getNotes()));
        if (assets != null) {
            for (ItAsset a : assets) {
                if (a.getAssetType() == null) continue;
                List<String> parts = new ArrayList<>();
                parts.add(Boolean.TRUE.equals(a.getProvided()) ? "Remis" : "À fournir");
                if (blankToNull(a.getBrandModel()) != null)   parts.add(a.getBrandModel());
                if (blankToNull(a.getSerialNumber()) != null) parts.add(a.getSerialNumber());
                if (blankToNull(a.getAssetTag()) != null)     parts.add(a.getAssetTag());
                m.put("asset." + a.getAssetType().getCode(),
                        parts.get(0) + (parts.size() > 1 ? " — " + String.join(" · ", parts.subList(1, parts.size())) : ""));
            }
        }
        return m;
    }

    /** {field: before} and {field: after} of what changed, as JSON — or [null, null]. */
    private static String[] activityDiff(Map<String, String> before, Map<String, String> after) {
        Map<String, String> b = new LinkedHashMap<>();
        Map<String, String> a = new LinkedHashMap<>();
        Set<String> keys = new LinkedHashSet<>(after.keySet());
        keys.addAll(before.keySet());
        for (String k : keys) {
            if (Objects.equals(before.get(k), after.get(k))) continue;
            b.put(k, before.get(k));
            a.put(k, after.get(k));
        }
        try {
            return new String[]{ACTIVITY_JSON.writeValueAsString(b), ACTIVITY_JSON.writeValueAsString(a)};
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return new String[]{null, null};
        }
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v;
    }

    public ProvisioningResponse submitEmail(Long id, String ms365Email, Long itManagerId) {
        ItProvisioning prov = findInScope(id);
        Candidate candidate = candidateRepo.findById(prov.getCandidateId())
                .orElseThrow(() -> new AppException(ErrorCode.CANDIDATE_NOT_FOUND));

        Integer usernameCount = jdbc.queryForObject(CHECK_USERNAME_SQL, Integer.class, ms365Email);
        if (usernameCount != null && usernameCount > 0) {
            throw new AppException(ErrorCode.IT_EMAIL_ALREADY_IN_USE,
                    "L'email " + ms365Email + " est déjà utilisé comme identifiant système");
        }

        Long collaborateurRoleId = jdbc.queryForObject(COLLABORATEUR_ROLE_SQL, Long.class);
        if (collaborateurRoleId == null) {
            throw new AppException(ErrorCode.IT_COLLABORATEUR_ROLE_NOT_FOUND);
        }

        String fullName = candidate.getFirstName() + " " + candidate.getLastName();
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(INSERT_USER_SQL,
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, fullName);
            ps.setString(2, ms365Email);
            ps.setString(3, ms365Email);
            ps.setString(4, ms365Email);
            ps.setLong(5, candidate.getPaysId());
            ps.setLong(6, collaborateurRoleId);
            return ps;
        }, keyHolder);
        Long newUserId = Objects.requireNonNull(keyHolder.getKey()).longValue();

        // Generate matricule AFTER INSERT — userId is needed for uniqueness
        // Format: [3 letters lastName][3 letters firstName][userId]
        // Example: Dupont Pierre, id=125 → DUPPIE125
        String matricule = idGeneratorService.generate(
                candidate.getLastName(), candidate.getFirstName(), newUserId);
        jdbc.update(UPDATE_MATRICULE_SQL, matricule, newUserId);
        log.info("Created User id={} matricule={} email={}", newUserId, matricule, ms365Email);

        prov.setMs365Email(ms365Email);
        prov.setMs365EmailCreatedAt(OffsetDateTime.now());
        prov.setUserId(newUserId);
        prov.setStatus(ItProvisioningStatus.EMAIL_CREATED);
        prov.setUpdatedAt(OffsetDateTime.now());
        prov = itProvRepo.save(prov);

        // Onboarding runs in parallel now (HiringHandoffService): a candidate already in
        // HR_IN_PROGRESS stays there — the account only unlocks the final « Créer le profil ».
        // Only a file from the old sequential flow (IT_IN_PROGRESS) still advances here.
        if (candidate.getStatus() == CandidateStatus.IT_IN_PROGRESS) {
            candidate.setStatus(CandidateStatus.EMAIL_RECEIVED);
        }
        candidate.setUpdatedAt(OffsetDateTime.now());
        candidateRepo.save(candidate);

        notificationRoutingService.resolveAndDispatch(
            RoutingContext.builder()
                .eventCode("IT_EMAIL_SUBMITTED")
                .paysId(candidate.getPaysId())
                .entityType(com.daf360.rh.notification.NotificationEntityType.IT_PROVISIONING)
                .entityId(prov.getId())
                .templateVars(Map.of(
                    "candidateName", candidate.getFirstName() + " " + candidate.getLastName(),
                    "firstName", candidate.getFirstName(),
                    "ms365Email", ms365Email
                ))
                .build()
        );

        auditService.log(itManagerId != null ? itManagerId.toString() : "SYSTEM", "SUBMIT_MS365_EMAIL", "IT_PROVISIONING",
                prov.getId(), "status=IN_PROGRESS",
                "status=EMAIL_CREATED; email=" + ms365Email + "; userId=" + newUserId);

        // Merged like getProvisioning: the page re-inits its hardware rows from this
        // response, and saved rows alone left step 3 empty on a fresh provisioning.
        List<ItAsset> assets = mergeWithAllTypes(prov, assetRepo.findByProvisioningId(prov.getId()));
        return toResponse(prov, candidate, assets);
    }

    public ProvisioningResponse completeProvisioning(Long id, Long itManagerId) {
        ItProvisioning prov = findInScope(id);

        if (prov.getMs365Email() == null || prov.getMs365Email().isBlank()) {
            throw new AppException(ErrorCode.IT_EMAIL_REQUIRED);
        }
        if (!Boolean.TRUE.equals(prov.getAdAccountCreated())) {
            throw new AppException(ErrorCode.IT_AD_ACCOUNT_REQUIRED);
        }

        prov.setStatus(ItProvisioningStatus.COMPLETED);
        prov.setCompletedBy(itManagerId);
        prov.setCompletedAt(OffsetDateTime.now());
        prov.setUpdatedAt(OffsetDateTime.now());
        prov = itProvRepo.save(prov);

        auditService.log(itManagerId != null ? itManagerId.toString() : "SYSTEM", "COMPLETE_IT_PROVISIONING", "IT_PROVISIONING",
                prov.getId(), "status=EMAIL_CREATED", "status=COMPLETED");

        try {
            pdfDocumentService.generateDechargePdf(
                    prov.getCandidateId(), prov.getId(), "IT_COMPLETE", itManagerId);
        } catch (Exception ex) {
            log.warn("Décharge PDF generation failed for provisioning {}: {}", prov.getId(), ex.getMessage());
        }

        /*
         * Copy what was actually handed over into the equipment ledger (V76), which is what
         * the profile's "Matériel IT" tab reads. Idempotent on (provisioning, asset type),
         * and a no-op while the employee profile does not exist yet — onboarding creates it
         * after this point for some flows, and the tab's "Synchroniser" action catches up.
         *
         * Never allowed to fail the completion: the provisioning is the record of truth for
         * the hire, the ledger is a projection of it.
         */
        try {
            assetAssignmentService.seedFromProvisioning(prov.getId(), itManagerId);
        } catch (Exception ex) {
            log.warn("IT asset ledger seeding failed for provisioning {}: {}",
                    prov.getId(), ex.getMessage());
        }

        Candidate candidate = candidateRepo.findById(prov.getCandidateId())
                .orElseThrow(() -> new AppException(ErrorCode.CANDIDATE_NOT_FOUND));
        List<ItAsset> assets = mergeWithAllTypes(prov, assetRepo.findByProvisioningId(prov.getId()));
        return toResponse(prov, candidate, assets);
    }

    // ── Private helpers ───────────────────────────────────────────────────────

    private ItProvisioning findOrThrow(Long id) {
        return itProvRepo.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.IT_PROVISIONING_NOT_FOUND));
    }

    /**
     * Review RH-013: a dossier opened by its id must belong to one of the caller's entities —
     * the lists (/pending, /all) were scoped, the dossier itself was not (any IT_PROVISIONING
     * holder could open, edit or close another country's dossier through the URL).
     */
    private ItProvisioning findInScope(Long id) {
        ItProvisioning prov = findOrThrow(id);
        requireInScope(prov);
        return prov;
    }

    /** Same check for the « Activité » feed (GET /{id}/historique). */
    @Transactional(readOnly = true)
    public void requireInScope(Long id) {
        requireInScope(findOrThrow(id));
    }

    private void requireInScope(ItProvisioning prov) {
        var scope = tenantService.getPaysScope();
        if (scope.unfiltered()) return;
        Long paysId = prov.getCandidateId() == null ? null
                : candidateRepo.findById(prov.getCandidateId()).map(c -> c.getPaysId()).orElse(null);
        if (paysId == null || !scope.paysIds().contains(paysId)) {
            throw new org.springframework.security.access.AccessDeniedException("Dossier hors de votre périmètre");
        }
    }

    private ItAssetDto toAssetDto(ItAsset a) {
        return ItAssetDto.builder()
                .id(a.getId())
                .assetTypeCode(a.getAssetType() != null ? a.getAssetType().getCode() : null)
                .assetTypeLabelFr(a.getAssetType() != null ? a.getAssetType().getLabelFr() : null)
                .provided(a.getProvided())
                .serialNumber(a.getSerialNumber())
                .brandModel(a.getBrandModel())
                .assetTag(a.getAssetTag())
                .status(a.getStatus())
                .build();
    }

    private ProvisioningListItem toListItem(ItProvisioning p, Candidate c, List<ItAsset> assets) {
        return toListItem(p, c, assets, null);
    }

    private ProvisioningListItem toListItem(ItProvisioning p, Candidate c, List<ItAsset> assets,
                                            String completedByName) {
        return ProvisioningListItem.builder()
                .id(p.getId())
                .candidateId(p.getCandidateId())
                .candidateFullName(c != null ? c.getFirstName() + " " + c.getLastName() : null)
                .appliedPosition(c != null ? c.getAppliedPosition() : null)
                .paysId(c != null ? c.getPaysId() : null)
                .expectedStartDate(c != null ? c.getExpectedStartDate() : null)
                .candidateAcceptedAt(c != null ? c.getAcceptedAt() : null)
                .status(p.getStatus())
                .ms365Email(p.getMs365Email())
                .assetsProvided((int) assets.stream().filter(a -> Boolean.TRUE.equals(a.getProvided())).count())
                .licenseOffice365(p.getLicenseOffice365())
                .licenseAutocad(p.getLicenseAutocad())
                .licenseRevit(p.getLicenseRevit())
                .licenseAutodesk(p.getLicenseAutodesk())
                .licenseKaspersky(p.getLicenseKaspersky())
                .licenseOther(p.getLicenseOther())
                .adProfileType(p.getAdProfileType())
                .completedAt(p.getCompletedAt())
                .completedBy(p.getCompletedBy())
                .completedByName(completedByName)
                .createdAt(p.getCreatedAt())
                .build();
    }

    private ProvisioningResponse toResponse(ItProvisioning p, Candidate c, List<ItAsset> assets) {
        return ProvisioningResponse.builder()
                .id(p.getId())
                .candidateId(p.getCandidateId())
                .userId(p.getUserId())
                .status(p.getStatus())
                .ms365Email(p.getMs365Email())
                .ms365EmailCreatedAt(p.getMs365EmailCreatedAt())
                .assets(assets.stream().map(this::toAssetDto).collect(Collectors.toList()))
                .hardwareNotes(p.getHardwareNotes())
                .licenseOffice365(p.getLicenseOffice365())
                .licenseAutocad(p.getLicenseAutocad())
                .licenseRevit(p.getLicenseRevit())
                .licenseAutodesk(p.getLicenseAutodesk())
                .licenseKaspersky(p.getLicenseKaspersky())
                .licenseOther(p.getLicenseOther())
                .adAccountCreated(p.getAdAccountCreated())
                .adProfileType(p.getAdProfileType())
                .adAccountCreatedAt(p.getAdAccountCreatedAt())
                .completedBy(p.getCompletedBy())
                .completedAt(p.getCompletedAt())
                .notes(p.getNotes())
                .createdAt(p.getCreatedAt())
                .updatedAt(p.getUpdatedAt())
                .candidateFullName(c != null ? c.getFirstName() + " " + c.getLastName() : null)
                .appliedPosition(c != null ? c.getAppliedPosition() : null)
                .paysId(c != null ? c.getPaysId() : null)
                .expectedStartDate(c != null ? c.getExpectedStartDate() : null)
                .candidateAcceptedAt(c != null ? c.getAcceptedAt() : null)
                .build();
    }
}
