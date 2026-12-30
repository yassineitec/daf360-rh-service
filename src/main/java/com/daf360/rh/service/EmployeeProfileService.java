package com.daf360.rh.service;

import com.daf360.rh.common.UserScope;
import com.daf360.rh.common.GenderNormalizer;
import com.daf360.rh.domain.EmployeeProfile;
import com.daf360.rh.domain.enums.LifecycleStatus;
import com.daf360.rh.dto.profile.*;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.mapper.EmployeeProfileMapper;
import com.daf360.rh.repository.*;
import com.daf360.rh.service.sharepoint.GraphSharePointService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class EmployeeProfileService {

    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");

    /**
     * Edit codes that may WRITE the sensitive PII and financial fields — together with the
     * right to READ them (canWriteSensitive). Reading is ProfileAccess.canReadSensitive:
     * RH_VIEW_PROFILE_SENSITIVE only since 2026-12-01, these codes alone no longer show them.
     * VIEW_CANDIDATES used to be here and leaked IBAN / CIN / passport.
     */
    private static final Set<String> SENSITIVE_PERMISSIONS =
            Set.of("HR_UPDATE_PROFILE", "HR_CREATE_PROFILE", "HR_ARCHIVE_PROFILE",
                   "HR_ADMIN_ROLES");

    private final com.daf360.rh.security.ProfileAccess profileAccess;
    private final EmployeeProfileRepository profileRepository;
    private final EmployeeProfileMapper     mapper;
    private final AuditService              auditService;
    private final JdbcTemplate              jdbcTemplate;
    private final ObjectMapper              objectMapper;
    private final com.daf360.rh.security.TenantService tenantService;
    /** Keeps the current contract's end dates in step with the profile's (they drive the alerts). */
    private final com.daf360.rh.lifecycle.EmployeeLifecycleService lifecycleService;

    // ── SharePoint (profile photo mirroring, cf. spec 2026-08-18) ─────────────
    // The photo's location now comes from SharePointResolver (V84 config + discovery cache)
    // rather than being derived here from pays.photo_sharepoint_location. That removed this
    // class's private copy of the folder rules, which had drifted into being the third
    // implementation of "where does this employee's documents live".
    private final GraphSharePointService graphSharePointService;
    private final com.daf360.rh.service.sharepoint.SharePointResolver sharePointResolver;
    private final com.daf360.rh.service.photo.ProfilePhotoCache photoCache;
    /** For the cache's identity key — the same fullName the folder convention is built on, so
     *  the marker and the folder name can never describe two different people. */
    private final com.daf360.rh.service.sharepoint.EmployeeFolderResolver employeeFolderResolver;

    // ── Dimension repos injected for FK lookups ───────────────────────────────
    private final GradeRepository        gradeRepo;
    private final DisciplineRepository   disciplineRepo;
    private final NogLevelRepository     nogLevelRepo;
    private final HrDepartmentRepository departmentRepo;
    private final BankRepository         bankRepo;
    private final NationalityRepository        nationalityRepo;
    /** Effective regime (label) + personal assignment window for the profile response. */
    private final RegimeResolutionService          regimeResolution;
    private final EmployeeRegimeAssignmentService  regimeAssignments;
    /** Contract types come from Admin › Listes configurables › Type de contrat (CONTRACT_TYPE). */
    private final com.daf360.rh.lists.ConfigurableListService configurableListService;
    /** employee_profiles.contract_type stores the list row's id — converted here, both ways. */
    private final com.daf360.rh.lists.ContractTypeRefs contractTypeRefs;

    /**
     * The value to store for a contract type sent by the client (a code such as CDI, or a
     * list row id): the id of an active CONTRACT_TYPE value of the profile's pays. Replaces
     * the PERMANENT|FIXED_TERM|INTERN|CONSULTANT regex the DTOs used to carry, so a value
     * added in the admin is accepted without a release. A profile may keep its current
     * value even after it is deactivated — only a *change* to an unknown/inactive one is refused.
     */
    private String resolveContractType(String codeOrId, String currentStored, Long paysId) {
        // Unchanged value: kept as is, even one the list does not hold (a legacy text such as
        // 'contrat' the migration could not map). The edit form echoes it on every save, and
        // refusing it would make the whole profile unsavable over a field nobody touched.
        if (codeOrId != null && currentStored != null && codeOrId.trim().equals(currentStored.trim())) {
            return currentStored;
        }
        String stored = contractTypeRefs.toStored(codeOrId, paysId);
        if (stored == null || stored.equals(contractTypeRefs.find(currentStored, paysId)
                .map(v -> String.valueOf(v.getId())).orElse(null))) {
            return stored;
        }
        boolean active = configurableListService.getListValues(com.daf360.rh.lists.ContractTypeRefs.LIST_CODE, paysId)
                .stream().anyMatch(v -> stored.equals(String.valueOf(v.getId())));
        if (!active) {
            throw new AppException(com.daf360.rh.exception.ErrorCode.CONTRACT_TYPE_INVALID,
                    "Type de contrat inconnu ou désactivé : " + codeOrId);
        }
        return stored;
    }

    // ── Create ────────────────────────────────────────────────────────────────

    public EmployeeProfileResponseDto createProfile(EmployeeProfileCreateDto dto, Authentication auth) {

        if (profileRepository.existsByUserId(dto.getUserId())) {
            throw new AppException(
                    com.daf360.rh.exception.ErrorCode.ALREADY_EXISTS,
                    "Un profil existe déjà pour cet utilisateur (userId=" + dto.getUserId() + ")");
        }

        // The Users.employee_id uniqueness probe that stood here is gone with the column's
        // role: it is NULL for every profile in prod, so the check passed unconditionally
        // and guarded nothing. Uniqueness of the real matricule is checked per pays in
        // applyPayrollMatricule, backed by the filtered unique index.

        String contractTypeId = resolveContractType(dto.getContractType(), null, dto.getPaysId());

        EmployeeProfile profile = mapper.toEntity(dto);
        profile.setContractTypeId(contractTypeId);
        profile.setCreatedAt(OffsetDateTime.now(PARIS));

        // Resolve FK dimension fields from IDs in the create DTO
        applyDimensionFks(profile, dto.getNationalityId(), dto.getGradeId(),
                dto.getDisciplineId(), dto.getNogLevelId(), dto.getDepartmentId(), dto.getBankId());

        // No matricule here: it is the number the accounting firm assigns, typed in once
        // on the Emploi tab when it arrives (see applyPayrollMatricule).

        EmployeeProfile saved = profileRepository.save(profile);

        auditService.log(actorId(auth), "CREATE_PROFILE", "EmployeeProfile", saved.getId(),
                null, safeJson(saved));
        log.info("Created employee profile id={} userId={}", saved.getId(), saved.getUserId());

        return toResponseDto(saved, auth);
    }

    // ── Read ──────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public EmployeeProfileResponseDto getProfile(Long id, Authentication auth) {
        return getProfile(id, auth, false);
    }

    /**
     * selfView = shell « Mon profil » (?view=self): the employee's bank and social numbers stay
     * masked there even for an RH account, until their document PIN is typed (2026-12-11).
     */
    public EmployeeProfileResponseDto getProfile(Long id, Authentication auth, boolean selfView) {
        EmployeeProfile profile = findOrThrow(id);
        EmployeeProfileResponseDto dto = toResponseDto(profile, auth);
        if (selfView && !Boolean.TRUE.equals(dto.getSensitiveMasked())
                && profileAccess.isOwnProfile(profile.getId(), auth)) {
            com.daf360.rh.security.PinProtectedFields.mask(dto);
        }
        return dto;
    }

    /**
     * L'effectif visible par l'appelant.
     *
     * <p>La PORTÉE PAYS vient du jeton, plus d'un identifiant unique. L'ancienne version
     * faisait {@code effectivePaysId != null ? effectivePaysId : filter.getPaysId()} : un
     * seul pays, celui de l'utilisateur, et la liste déroulante « Pays » de l'écran n'avait
     * d'effet que pour les administrateurs. Un rôle en mode LIST (V74) couvrant TN + EG + AE
     * n'en voyait qu'un, alors que son jeton portait les trois.
     *
     * <p>Le filtre de l'écran RESTREINT à l'intérieur de la portée, il ne l'élargit jamais :
     * il est passé en plus des pays autorisés, pas à leur place. Demander un pays hors
     * portée ne renvoie donc rien, au lieu de le révéler.
     */
    @Transactional(readOnly = true)
    public Page<EmployeeProfileSummaryDto> listProfiles(ProfileFilterDto filter, Pageable pageable) {
        com.daf360.rh.security.PaysScopeContext.Scope scope = tenantService.getPaysScope();
        return profileRepository.search(
                filter.getPaysId(),
                scope.unfiltered() ? 1 : 0,
                scope.idsOrPlaceholder(),
                filter.getStatus(),
                filter.isIncludeInactive() ? 1 : 0,
                filter.getDepartment(),
                filter.getGrade(),
                filter.getContract(),
                filter.getHireDateFrom(),
                filter.getHireDateTo(),
                filter.getSearch(),
                pageable
        ).map(p -> {
            EmployeeProfileSummaryDto dto = mapper.toSummaryDto(p);
            dto.setContractType(contractTypeRefs.codeOf(p.getContractTypeId(), p.getPaysId()));
            return dto;
        });
    }

    // ── Update ────────────────────────────────────────────────────────────────

    public EmployeeProfileResponseDto updateProfile(Long id, EmployeeProfileUpdateDto dto, Authentication auth) {
        EmployeeProfile profile = findOrThrow(id);

        // Guard sensitive fields — only HR_MANAGER / FINANCE_OFFICER may update them
        if (!canWriteSensitive(profile, auth)) {
            dto.setIban(null);
            dto.setBankAccountNumber(null);
            dto.setRib(null);
            dto.setBankId(null);
            dto.setSocialSecurityNumber(null);
            dto.setNationalId(null);
            dto.setPassportNumber(null);
            dto.setTaxId(null);
            dto.setCnssNumber(null);
            dto.setCnssAffiliationDate(null);
        }

        // The edit form posts '' for "no selection"; null keeps the PATCH meaning (untouched).
        if (dto.getContractType() != null && dto.getContractType().isBlank()) {
            dto.setContractType(null);
        }
        String contractTypeId = resolveContractType(dto.getContractType(), profile.getContractTypeId(), profile.getPaysId());

        // Readable snapshot (labels, not entities): serialising the entity itself fails on its
        // lazy relations and silently fell back to "{}", so the history had nothing to show.
        Map<String, String> before = historySnapshot(profile);

        // Apply non-dimension scalar fields via MapStruct (PATCH semantics)
        mapper.updateEntityFromDto(dto, profile);
        // PATCH: null leaves the stored contract type untouched, like the scalar fields above.
        if (contractTypeId != null) profile.setContractTypeId(contractTypeId);

        // Keep gender canonical (MALE/FEMALE/OTHER/UNSPECIFIED) regardless of what the
        // client sent — the detail edit form historically posted French labels.
        if (dto.getGender() != null) {
            profile.setGender(GenderNormalizer.normalize(profile.getGender()));
        }

        // Resolve and apply dimension FK fields explicitly.
        // The frontend always echoes the form's full current state for these ids, so an
        // explicit null means "clear this relation", not "leave untouched" — unlike the
        // scalar fields above, which MapStruct ignores when null (see class doc).
        if (dto.getNationalityId() != null) {
            nationalityRepo.findById(dto.getNationalityId()).ifPresent(profile::setNationality);
        } else {
            profile.setNationality(null);
        }
        if (dto.getGradeId() != null) {
            gradeRepo.findById(dto.getGradeId()).ifPresent(profile::setGrade);
        } else {
            profile.setGrade(null);
        }
        if (dto.getDisciplineId() != null) {
            disciplineRepo.findById(dto.getDisciplineId()).ifPresent(profile::setDiscipline);
        } else {
            profile.setDiscipline(null);
        }
        if (dto.getNogLevelId() != null) {
            nogLevelRepo.findById(dto.getNogLevelId()).ifPresent(profile::setNogLevel);
        } else {
            profile.setNogLevel(null);
        }
        if (dto.getDepartmentId() != null) {
            departmentRepo.findById(dto.getDepartmentId()).ifPresent(profile::setDepartment);
        } else {
            profile.setDepartment(null);
        }
        // Bank is sensitive — the guard above always nulls dto.bankId for non-privileged
        // callers, so only treat null as "clear" when the caller actually has sensitive
        // access; otherwise an unrelated field-only edit would silently wipe the bank link.
        if (canWriteSensitive(profile, auth)) {
            if (dto.getBankId() != null) {
                bankRepo.findById(dto.getBankId()).ifPresent(profile::setBank);
            } else {
                profile.setBank(null);
            }
        }

        if (dto.getSalaireNetCandidat() != null && profileAccess.canReadSalary(profile, auth)) profile.setSalaireNetCandidat(dto.getSalaireNetCandidat());
        if (dto.getSalaireNetRh()       != null && profileAccess.canReadSalary(profile, auth)) profile.setSalaireNetRh(dto.getSalaireNetRh());

        applyPayrollMatricule(profile, dto.getPayrollMatricule(), auth);

        profile.setUpdatedAt(OffsetDateTime.now(PARIS));
        EmployeeProfile saved = profileRepository.save(profile);

        // The name lives in [dbo].[Users], not in employee_profiles: write it there, and only
        // when it actually changed so a plain save does not touch the Users row.
        // Prénom + NOM when the client sends them; the single fullName field otherwise.
        String requestedFullName = (dto.getFirstName() != null || dto.getLastName() != null)
                ? com.daf360.rh.common.PersonNameFormatter.compose(dto.getFirstName(), dto.getLastName())
                : com.daf360.rh.common.PersonNameFormatter.format(dto.getFullName());
        String fullNameChange = applyFullName(saved.getUserId(), requestedFullName);

        // The contract-end and trial-end alerts read the contract, not the profile.
        lifecycleService.syncContractDatesFromProfile(saved.getCurrentContractId(),
                dto.getContractEndDate(), dto.getProbationEndDate());

        // Only the fields this save changed, before / after — what the profile's « Historique »
        // tab shows. Same envelope as before ({reason, data}) for the admin audit screen.
        Map<String, String> after = historySnapshot(saved);
        Map<String, String> oldChanged = new java.util.LinkedHashMap<>();
        Map<String, String> newChanged = new java.util.LinkedHashMap<>();
        after.forEach((k, v) -> {
            if (!java.util.Objects.equals(before.get(k), v)) {
                oldChanged.put(k, before.get(k));
                newChanged.put(k, v);
            }
        });
        Map<String, Object> envelope = new java.util.LinkedHashMap<>();
        envelope.put("reason", dto.getReason());
        envelope.put("data", newChanged);
        auditService.log(actorId(auth), "UPDATE_PROFILE", "EmployeeProfile", id,
                safeJson(oldChanged), safeJson(envelope));
        if (fullNameChange != null) {
            auditService.log(actorId(auth), "UPDATE_FULL_NAME", "EmployeeProfile", id,
                    fullNameChange, requestedFullName + " | " + dto.getReason());
        }

        return toResponseDto(saved, auth);
    }

    /**
     * Writes a new {@code Users.fullName} for the profile's user.
     *
     * @param next the name already in "Prénom NOM" form (PersonNameFormatter), or null
     * @return the previous name when the row was changed, or null when nothing was written
     *         (no user, no name, or the same name).
     */
    private String applyFullName(Long userId, String next) {
        if (userId == null || next == null) return null;
        List<String> current = jdbcTemplate.queryForList(
                "SELECT fullName FROM [dbo].[Users] WHERE id = ?", String.class, userId);
        if (current.isEmpty()) return null;
        String previous = current.get(0);
        if (next.equals(previous)) return null;
        jdbcTemplate.update("UPDATE [dbo].[Users] SET fullName = ? WHERE id = ?", next, userId);
        return previous == null ? "" : previous;
    }

    // ── Lifecycle transition ──────────────────────────────────────────────────

    public EmployeeProfileResponseDto transitionLifecycle(Long id, LifecycleTransitionDto dto, Authentication auth) {
        EmployeeProfile profile = findOrThrow(id);
        LifecycleStatus current = profile.getLifecycleStatus();
        LifecycleStatus next    = dto.getNewStatus();

        if (!current.canTransitionTo(next)) {
            throw new AppException(
                    com.daf360.rh.exception.ErrorCode.LIFECYCLE_TRANSITION_INVALID,
                    "Transition interdite: " + current + " → " + next);
        }

        if (next == LifecycleStatus.ARCHIVED) {
            pseudonymise(profile);
        }

        profile.setLifecycleStatus(next);
        profile.setUpdatedAt(OffsetDateTime.now(PARIS));
        EmployeeProfile saved = profileRepository.save(profile);

        auditService.log(actorId(auth), "LIFECYCLE_" + next, "EmployeeProfile", id,
                current.name(), next.name() + " | " + dto.getReason());

        return toResponseDto(saved, auth);
    }

    @Transactional(readOnly = true)
    public Long getProfilePaysId(Long profileId) {
        return findOrThrow(profileId).getPaysId();
    }

    @Transactional(readOnly = true)
    public Long getCandidateId(Long profileId) {
        return findOrThrow(profileId).getCandidateId();
    }

    @Transactional(readOnly = true)
    public Long getUserId(Long profileId) {
        return findOrThrow(profileId).getUserId();
    }

    public void transitionLifecycleByActor(Long id, LifecycleTransitionDto dto, Long actorUserId) {
        EmployeeProfile profile = findOrThrow(id);
        LifecycleStatus current = profile.getLifecycleStatus();
        LifecycleStatus next    = dto.getNewStatus();

        if (!current.canTransitionTo(next)) {
            throw new AppException(
                    com.daf360.rh.exception.ErrorCode.LIFECYCLE_TRANSITION_INVALID,
                    "Transition interdite: " + current + " → " + next);
        }
        if (next == LifecycleStatus.ARCHIVED) {
            pseudonymise(profile);
        }
        profile.setLifecycleStatus(next);
        profile.setUpdatedAt(OffsetDateTime.now(PARIS));
        profileRepository.save(profile);

        String actor = actorUserId != null ? actorUserId.toString() : "SYSTEM";
        auditService.log(actor, "LIFECYCLE_" + next, "EmployeeProfile", id,
                current.name(), next.name() + " | " + dto.getReason());
    }

    // ── Archive (soft delete + pseudonymise) ─────────────────────────────────

    public void archiveProfile(Long id, Authentication auth) {
        LifecycleTransitionDto dto = new LifecycleTransitionDto();
        dto.setNewStatus(LifecycleStatus.ARCHIVED);
        dto.setReason("Archive via DELETE endpoint");
        transitionLifecycle(id, dto, auth);
    }

    // ── Employee list (Users LEFT JOIN employee_profiles) ────────────────────
    // The V23 dimension tables (departments, grades) ARE joined: they are already
    // relied on by DashboardService, PdfDocumentService and getFilterOptions().
    // Filtering is by their French label because that is what filter-options
    // hands the client for those two fields; `pays` filters by numeric id.

    /**
     * The projection and the joins behind {@link EmployeeListItemDto}, shared by the paged
     * list and the single-user lookup below.
     *
     * <p>Shared on purpose: the two answer the same question about the same row, and the
     * lookup exists precisely to feed a screen (profile creation) that the list sent the
     * user to — so a column drifting between them would show one thing in the grid and
     * another on the page it opens.
     */
    private static final String EMPLOYEE_ROW_SELECT =
        "SELECT ep.id AS profile_id, u.id AS user_id, u.fullName AS full_name, " +
        // Aliased employee_id, not payroll_matricule: the column name is the JSON field
        // of EmployeeListItemDto, which daf360-payroll-frontend consumes as the
        // matricule. Only the source moves; the contract is untouched.
        "COALESCE(u.email, u.username) AS email, ep.payroll_matricule AS employee_id, u.pays_id AS pays_id, " +
        "p.french_label AS pays_label, u.role_id AS role_id, r.frenchName AS role_name, " +
        "ep.lifecycle_status AS lifecycle_status, " +
        // contract_type stores the CONTRACT_TYPE row id; the list keeps carrying the code.
        com.daf360.rh.lists.ContractTypeRefs.sqlCode("ep", "ctv") + " AS contract_type, " +
        "ep.hire_date AS hire_date, ep.photo_url AS photo_url, ep.gender AS gender, " +
        "d.label_fr AS department, g.label_fr AS grade, " +
        "disc.label_fr AS discipline, nog.label_fr AS nog_level ";

    private static final String EMPLOYEE_ROW_FROM =
        "FROM [dbo].[Users] u " +
        "LEFT JOIN [dbo].[pays] p ON p.id = u.pays_id " +
        "LEFT JOIN [dbo].[Roles] r ON r.id = u.role_id AND (r.deleted = 0 OR r.deleted IS NULL) " +
        "LEFT JOIN [dbo].[employee_profiles] ep ON ep.user_id = u.id AND ep.deleted = 0 " +
        "LEFT JOIN [dbo].[departments] d ON d.id = ep.department_id " +
        "LEFT JOIN [dbo].[grades] g ON g.id = ep.grade_id " +
        "LEFT JOIN [dbo].[disciplines] disc ON disc.id = ep.discipline_id " +
        "LEFT JOIN [dbo].[nog_levels] nog ON nog.id = ep.nog_level_id " +
        com.daf360.rh.lists.ContractTypeRefs.sqlJoin("ep", "ctv");

    private static final org.springframework.jdbc.core.RowMapper<EmployeeListItemDto>
            EMPLOYEE_ROW_MAPPER = (rs, rowNum) -> {
        java.sql.Date sqlDate = rs.getDate("hire_date");
        return EmployeeListItemDto.builder()
            .profileId(rs.getObject("profile_id") != null ? rs.getLong("profile_id") : null)
            .userId(rs.getLong("user_id"))
            .fullName(rs.getString("full_name"))
            .email(rs.getString("email"))
            .employeeId(rs.getString("employee_id"))
            .paysId(rs.getObject("pays_id") != null ? rs.getLong("pays_id") : null)
            .paysLabel(rs.getString("pays_label"))
            .roleId(rs.getObject("role_id") != null ? rs.getLong("role_id") : null)
            .roleName(rs.getString("role_name"))
            .lifecycleStatus(rs.getString("lifecycle_status"))
            .contractType(rs.getString("contract_type"))
            .department(rs.getString("department"))
            .grade(rs.getString("grade"))
            .discipline(rs.getString("discipline"))
            .nogLevel(rs.getString("nog_level"))
            .hireDate(sqlDate != null ? sqlDate.toLocalDate() : null)
            .photoUrl(rs.getString("photo_url"))
            .gender(rs.getString("gender"))
            .hasProfile(rs.getObject("profile_id") != null)
            .build();
    };

    /**
     * One row of {@link #listAllEmployees}, by user id — including the users who have no
     * HR profile at all.
     *
     * <p>Exists for the "this person has no dossier yet" screen: opening it needs the
     * person's name, entity and role, and every other way in either demands a full profile
     * (which is the thing missing) or the {@code GET_USERS} admin permission, which the
     * profiles directory does not require of its readers.
     *
     * <p>Scoped to the token's pays like the list itself — a user outside the caller's scope
     * is reported as absent rather than disclosed. No {@code lifecycle_status} filter: the
     * point is to reach someone the default list may not be showing.
     */
    @Transactional(readOnly = true)
    public java.util.Optional<EmployeeListItemDto> findEmployeeByUserId(Long userId) {
        if (userId == null) return java.util.Optional.empty();
        com.daf360.rh.security.PaysScopeContext.Scope scope = tenantService.getPaysScope();

        String sql = EMPLOYEE_ROW_SELECT + EMPLOYEE_ROW_FROM +
            "WHERE u.id = ? " +
            // Same two gates as the list: an inactive account or a service/test login is
            // not someone an HR dossier gets opened for, and reaching one by URL should
            // read the same as reaching a user who does not exist.
            "AND (u.isActive = 1 OR u.isActive IS NULL) " +
            "AND " + UserScope.realPeople("u") + " " +
            (scope.unfiltered() ? "" : "AND u.pays_id IN (" + placeholders(scope.paysIds().size()) + ") ") +
            // The employee_profiles join is a LEFT JOIN on user_id with no uniqueness
            // guarantee, so a user carrying two rows would otherwise answer with whichever
            // one the engine happened to return first.
            "ORDER BY ep.id";

        List<Object> args = new ArrayList<>();
        args.add(userId);
        if (!scope.unfiltered()) args.addAll(scope.paysIds());

        List<EmployeeListItemDto> rows = jdbcTemplate.query(sql, EMPLOYEE_ROW_MAPPER, args.toArray());
        return rows.isEmpty() ? java.util.Optional.empty() : java.util.Optional.of(rows.get(0));
    }

    /**
     * Sortable columns of the employee directory (`?sort=key,asc|desc`) → SQL expression.
     * A whitelist, never the raw request value: the query is hand-assembled JDBC, so an
     * unknown key is ignored rather than concatenated into the ORDER BY.
     */
    private static final java.util.Map<String, String> EMPLOYEE_SORT_COLUMNS = java.util.Map.of(
        "fullName",        "u.fullName",
        // Matricule de paie — la colonne « Matricule » de /payroll/engine-results.
        "employeeId",      "ep.payroll_matricule",
        "grade",           "g.label_fr",
        "department",      "d.label_fr",
        "pays",            "p.french_label",
        "contractType",    com.daf360.rh.lists.ContractTypeRefs.sqlCode("ep", "ctv"),
        "lifecycleStatus", "ep.lifecycle_status",
        "hireDate",        "ep.hire_date");

    /**
     * ORDER BY for {@link #listAllEmployees}: the first recognised `sort` key, else the
     * historical order (newest hire first).
     *
     * NULLs always sink to the bottom (SQL Server sorts them *first*, which would park every
     * profile-less row at the top of page 1), and the u.fullName / u.id / ep.id tiebreakers
     * keep OFFSET/FETCH deterministic: neither hire_date nor fullName is unique, and without
     * them the same row can come back on two different pages.
     */
    static String employeeOrderBy(org.springframework.data.domain.Sort sort) {
        for (org.springframework.data.domain.Sort.Order order : sort) {
            String column = EMPLOYEE_SORT_COLUMNS.get(order.getProperty());
            if (column == null) continue;
            String dir = order.isAscending() ? "ASC" : "DESC";
            // SQL Server rejects a column listed twice in ORDER BY (error 169), so the sorted
            // column is dropped from the tiebreakers — sorting by fullName used to repeat it.
            String tiebreakers = java.util.stream.Stream.of("u.fullName", "u.id", "ep.id")
                    .filter(c -> !c.equals(column))
                    .collect(java.util.stream.Collectors.joining(", "));
            return "ORDER BY CASE WHEN " + column + " IS NULL THEN 1 ELSE 0 END, "
                 + column + " " + dir + ", " + tiebreakers + " ";
        }
        return "ORDER BY CASE WHEN ep.hire_date IS NULL THEN 1 ELSE 0 END, "
             + "ep.hire_date DESC, u.fullName, u.id, ep.id ";
    }

    @Transactional(readOnly = true)
    public org.springframework.data.domain.Page<EmployeeListItemDto> listAllEmployees(
            ProfileFilterDto filter, Pageable pageable) {

        EmployeeWhere where = employeeWhere(filter);
        String baseFrom  = EMPLOYEE_ROW_FROM;
        String baseWhere = where.sql();
        List<Object> args = where.args();

        int offset   = (int) pageable.getOffset();
        int pageSize = pageable.getPageSize();

        String listSql =
            EMPLOYEE_ROW_SELECT +
            baseFrom + baseWhere +
            // Newest hire first: the list answers "who joined recently". A user with
            // no profile — or a profile with no hire_date — has nothing to date, and
            // SQL Server sorts NULL *first*, which would park every profile-less row
            // at the top of page 1; the CASE sinks them to the bottom instead.
            //
            // Tiebreakers make OFFSET/FETCH deterministic: hire_date is not unique
            // (a whole intake shares one date), fullName is not unique either
            // (duplicate names exist), and a user could join >1 profile row — without
            // u.id + ep.id the paged order shuffles, so the same row can return a
            // different profile/gender (or null) between identical requests.
            employeeOrderBy(pageable.getSort()) +
            "OFFSET " + offset + " ROWS FETCH NEXT " + pageSize + " ROWS ONLY";

        List<EmployeeListItemDto> rows = jdbcTemplate.query(listSql, EMPLOYEE_ROW_MAPPER, args.toArray());

        Integer count = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) " + baseFrom + baseWhere,
            Integer.class,
            args.toArray());

        long total = count != null ? count : 0;
        return new org.springframework.data.domain.PageImpl<>(rows, pageable, total);
    }

    /**
     * Les cartes KPI de /rh/profiles, comptées sur exactement le même périmètre que
     * {@link #listAllEmployees} — même clause WHERE, mêmes critères (pays, recherche et
     * filtres du panneau) : les cartes comptent tout le résultat filtré, toutes pages comprises.
     *
     * <p>« Arrivées récentes » : embauchés sur les 3 derniers mois, aujourd'hui compris. Une
     * date d'embauche future (contrat signé, personne pas encore arrivée) n'en fait pas partie.
     */
    @Transactional(readOnly = true)
    public com.daf360.rh.dto.profile.EmployeeStatsDto employeeStats(ProfileFilterDto filter) {
        EmployeeWhere where = employeeWhere(filter);
        String sql =
            "SELECT COUNT(*) AS total, " +
            "SUM(CASE WHEN ep.hire_date > DATEADD(month, -3, CAST(GETDATE() AS date)) "
                + "AND ep.hire_date <= CAST(GETDATE() AS date) THEN 1 ELSE 0 END) AS recent_hires, " +
            "SUM(CASE WHEN ep.contract_type IS NOT NULL AND ep.contract_type <> '' THEN 1 ELSE 0 END) AS with_contract, " +
            // By nature, not code: an admin-made type that behaves like a CDI (or a CDD) counts,
            // through lifecycle_nature; a value without nature (or a legacy row) falls back on its code.
            "SUM(CASE WHEN " + CONTRACT_NATURE_SQL + " = 'CDI' THEN 1 ELSE 0 END) AS cdi, " +
            "SUM(CASE WHEN " + CONTRACT_NATURE_SQL + " = 'CDD' THEN 1 ELSE 0 END) AS cdd, " +
            // The three in-service statuses — the list's default perimeter. A profile-less
            // account has no status and counts in none of them.
            "SUM(CASE WHEN ep.lifecycle_status = 'ACTIVE'     THEN 1 ELSE 0 END) AS active, " +
            "SUM(CASE WHEN ep.lifecycle_status = 'ON_LEAVE'   THEN 1 ELSE 0 END) AS on_leave, " +
            "SUM(CASE WHEN ep.lifecycle_status = 'ON_MISSION' THEN 1 ELSE 0 END) AS on_mission " +
            EMPLOYEE_ROW_FROM + where.sql();
        return jdbcTemplate.queryForObject(sql, (rs, i) -> new com.daf360.rh.dto.profile.EmployeeStatsDto(
                rs.getLong("total"), rs.getLong("recent_hires"),
                rs.getLong("with_contract"), rs.getLong("cdi"), rs.getLong("cdd"),
                rs.getLong("active"), rs.getLong("on_leave"), rs.getLong("on_mission")),
            where.args().toArray());
    }

    /** The contract's lifecycle nature (CDI, CDD…): lifecycle_nature, else the value code. */
    private static final String CONTRACT_NATURE_SQL =
        "COALESCE(NULLIF(UPPER(LTRIM(RTRIM(ctv.lifecycle_nature))), ''), "
            + "UPPER(" + com.daf360.rh.lists.ContractTypeRefs.sqlCode("ep", "ctv") + "))";

    /** The WHERE clause of /employees and its positional arguments, kept together. */
    private record EmployeeWhere(String sql, List<Object> args) {}

    /** Shared by {@link #listAllEmployees} and {@link #employeeStats} — one perimeter, two readings. */
    private EmployeeWhere employeeWhere(ProfileFilterDto filter) {
        String search     = (filter.getSearch() != null && !filter.getSearch().isBlank())
                            ? filter.getSearch().trim() : null;
        String searchLike = search != null ? "%" + search + "%" : null;
        // Portée pays du JETON (V74), et non plus le pays unique de l'utilisateur : voir
        // la même bascule dans listProfiles. Le `pays` de l'écran vient EN PLUS de la
        // portée, jamais à sa place — demander un pays hors portée ne renvoie rien.
        com.daf360.rh.security.PaysScopeContext.Scope scope = tenantService.getPaysScope();
        Long   paysId          = filter.getPaysId();
        // Les drapeaux cochés dans la navbar : restreignent eux aussi À L'INTÉRIEUR de la
        // portée (clause ajoutée en plus de celle du jeton).
        List<Long> paysIds = filter.getPaysIds() == null ? List.of()
                : filter.getPaysIds().stream().filter(java.util.Objects::nonNull).distinct().toList();
        // Multi-sélection (2026-12-29) : chaque filtre est une liste « l'une OU l'autre ».
        // Le champ unique historique est fusionné dedans, pour les appelants qui l'envoient encore.
        List<String> statuses    = filterValues(filter.getStatuses(),    filter.getStatus());
        List<String> departments = filterValues(filter.getDepartments(), filter.getDepartment());
        List<String> grades      = filterValues(filter.getGrades(),      filter.getGrade());
        List<String> contracts   = filterValues(filter.getContracts(),   filter.getContract());
        // Par défaut la liste ne montre que les personnes EN SERVICE. Les quatre autres
        // statuts décrivent quelqu'un qui n'est pas (ou plus) à son poste :
        // PRE_ONBOARDING n'a pas encore commencé, OFFBOARDING/TERMINATED/ARCHIVED sont
        // partis. Ils restent atteignables en cochant « inclure les inactifs », ou en
        // demandant le statut explicitement.
        //
        // `IS NULL` reste admis : la jointure sur employee_profiles est un LEFT JOIN, et
        // 155 comptes actifs n'ont pas de fiche RH alors que ce sont de vraies personnes
        // (voir UserScope). Les exclure ici viderait la moitié de l'annuaire.
        boolean inServiceOnly = statuses.isEmpty() && !filter.isIncludeInactive();
        String matriculeLike = (filter.getMatricule() != null && !filter.getMatricule().isBlank())
                            ? "%" + filter.getMatricule().trim() + "%" : null;
        java.time.LocalDate hireFrom = filter.getHireDateFrom();
        java.time.LocalDate hireTo   = filter.getHireDateTo();

        String baseWhere =
            "WHERE (u.isActive = 1 OR u.isActive IS NULL) " +
            // Test logins, duplicated imports and service accounts are not people. NOT a
            // profile requirement: 155 active users have no HR file and nearly all are real
            // (the DRH and the PDG among them) — see UserScope.
            "AND " + UserScope.realPeople("u") + " " +
            // Recherche « nom ou matricule » (barres des écrans paie) : nom, identifiant et
            // matricule cabinet, sans tenir compte des accents ni de la casse. L'e-mail aussi :
            // c'est ce que promet la barre de /rh/profiles (« nom, email… »), et la colonne
            // affichée sous le nom.
            (searchLike != null ? "AND (u.fullName COLLATE Latin1_General_CI_AI LIKE ? "
                                  + "OR u.username COLLATE Latin1_General_CI_AI LIKE ? "
                                  + "OR u.email COLLATE Latin1_General_CI_AI LIKE ? "
                                  + "OR ep.payroll_matricule COLLATE Latin1_General_CI_AI LIKE ?) " : "") +
            (scope.unfiltered() ? "" : "AND u.pays_id IN (" + placeholders(scope.paysIds().size()) + ") ") +
            (paysId     != null ? "AND u.pays_id = ? " : "") +
            (!paysIds.isEmpty() ? "AND u.pays_id IN (" + placeholders(paysIds.size()) + ") " : "") +
            (!statuses.isEmpty() ? "AND ep.lifecycle_status IN (" + placeholders(statuses.size()) + ") " : "") +
            (inServiceOnly ? "AND (ep.lifecycle_status IS NULL OR ep.lifecycle_status IN "
                             + "('ACTIVE','ON_LEAVE','ON_MISSION')) " : "") +
            (matriculeLike != null ? "AND ep.payroll_matricule LIKE ? " : "") +
            (!departments.isEmpty() ? "AND d.label_fr IN (" + placeholders(departments.size()) + ") " : "") +
            (!grades.isEmpty()      ? "AND g.label_fr IN (" + placeholders(grades.size()) + ") " : "") +
            (!contracts.isEmpty()   ? "AND " + com.daf360.rh.lists.ContractTypeRefs.sqlCode("ep", "ctv")
                                      + " IN (" + placeholders(contracts.size()) + ") " : "") +
            (hireFrom   != null ? "AND ep.hire_date >= ? " : "") +
            (hireTo     != null ? "AND ep.hire_date <= ? " : "");

        List<Object> args = new ArrayList<>();
        if (searchLike != null) { args.add(searchLike); args.add(searchLike); args.add(searchLike); args.add(searchLike); }
        // Même ordre que les clauses ci-dessus : la requête est assemblée à la main, et
        // un décalage ici filtrerait sur la mauvaise colonne sans lever d'erreur SQL.
        if (!scope.unfiltered()) { args.addAll(scope.paysIds()); }
        if (paysId     != null) { args.add(paysId); }
        if (!paysIds.isEmpty()) { args.addAll(paysIds); }
        args.addAll(statuses);
        if (matriculeLike != null) { args.add(matriculeLike); }
        args.addAll(departments);
        args.addAll(grades);
        args.addAll(contracts);
        if (hireFrom   != null) { args.add(java.sql.Date.valueOf(hireFrom)); }
        if (hireTo     != null) { args.add(java.sql.Date.valueOf(hireTo)); }

        return new EmployeeWhere(baseWhere, args);
    }

    /** The list values plus the legacy single value, trimmed, blanks and duplicates dropped. */
    private static List<String> filterValues(List<String> many, String one) {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        if (many != null) many.forEach(v -> { if (v != null && !v.isBlank()) out.add(v.trim()); });
        if (one != null && !one.isBlank()) out.add(one.trim());
        return new ArrayList<>(out);
    }

    // ── Filter options for profile list dropdowns ─────────────────────────────

    @Transactional(readOnly = true)
    public com.daf360.rh.dto.profile.FilterOptionsDto getFilterOptions() {
        // Country: value is the numeric pays_id, because /employees filters on
        // `u.pays_id`. Returning the label as the value is what broke this filter.
        //
        // Restreinte à la portée du jeton, comme la liste elle-même : proposer un pays
        // que l'utilisateur n'a pas le droit de voir donne un filtre qui ne renvoie
        // jamais rien, et révèle au passage dans quelles entités le groupe est présent.
        com.daf360.rh.security.PaysScopeContext.Scope scope = tenantService.getPaysScope();
        List<com.daf360.rh.dto.profile.FilterOptionsDto.FilterOptionDto> paysList =
            jdbcTemplate.query(
                "SELECT DISTINCT p.id, p.french_label, p.english_label " +
                "FROM [dbo].[pays] p " +
                "JOIN [dbo].[Users] u ON u.pays_id = p.id " +
                "WHERE (u.isActive = 1 OR u.isActive IS NULL) " +
                "  AND " + UserScope.realPeople("u") + " " +
                "  AND p.french_label IS NOT NULL " +
                (scope.unfiltered() ? "" : "  AND p.id IN (" + placeholders(scope.paysIds().size()) + ") ") +
                "ORDER BY p.french_label",
                (rs, i) -> new com.daf360.rh.dto.profile.FilterOptionsDto.FilterOptionDto(
                    String.valueOf(rs.getLong("id")), rs.getString("french_label"),
                    rs.getString("english_label")),
                scope.unfiltered() ? new Object[0] : scope.paysIds().toArray());

        // Department / grade: value IS the label — /employees matches on label_fr,
        // since employee_profiles rows may predate the dimension FKs. Grouped on
        // label_fr (not DISTINCT over both columns) so one French label stays one
        // entry even if two rows disagree on the English one.
        List<com.daf360.rh.dto.profile.FilterOptionsDto.FilterOptionDto> departmentList =
            jdbcTemplate.query(
                "SELECT d.label_fr, MAX(d.label_en) AS label_en " +
                "FROM [dbo].[departments] d " +
                "WHERE d.is_active = 1 AND d.label_fr IS NOT NULL " +
                "GROUP BY d.label_fr " +
                "ORDER BY d.label_fr",
                (rs, i) -> new com.daf360.rh.dto.profile.FilterOptionsDto.FilterOptionDto(
                    rs.getString("label_fr"), rs.getString("label_fr"),
                    rs.getString("label_en")));

        List<com.daf360.rh.dto.profile.FilterOptionsDto.FilterOptionDto> gradeList =
            jdbcTemplate.query(
                "SELECT g.label_fr, MAX(g.label_en) AS label_en " +
                "FROM [dbo].[grades] g " +
                "WHERE g.is_active = 1 AND g.label_fr IS NOT NULL " +
                "GROUP BY g.label_fr " +
                "ORDER BY g.label_fr",
                (rs, i) -> new com.daf360.rh.dto.profile.FilterOptionsDto.FilterOptionDto(
                    rs.getString("label_fr"), rs.getString("label_fr"),
                    rs.getString("label_en")));

        // Codes only — contract_type stores the CONTRACT_TYPE row id, resolved back to its
        // code (a not-yet-migrated row still holds a legacy code); the client translates.
        String contractCode = com.daf360.rh.lists.ContractTypeRefs.sqlCode("ep", "ctv");
        List<String> contractTypes = jdbcTemplate.queryForList(
            "SELECT DISTINCT " + contractCode + " AS code " +
            "FROM [dbo].[employee_profiles] ep " +
            com.daf360.rh.lists.ContractTypeRefs.sqlJoin("ep", "ctv") +
            "WHERE ep.deleted = 0 AND ep.contract_type IS NOT NULL AND ep.contract_type <> '' " +
            "ORDER BY code",
            String.class);

        return new com.daf360.rh.dto.profile.FilterOptionsDto(
            departmentList, gradeList, paysList, contractTypes);
    }

    // ── Update Users table fields ─────────────────────────────────────────────

    public void updateUserFields(Long userId, java.util.Map<String, Object> body, Long actorId) {
        List<String> updates = new ArrayList<>();
        List<Object> args    = new ArrayList<>();

        if (body.containsKey("fullName")) {
            updates.add("fullName = ?");
            args.add(body.get("fullName"));
        }
        if (body.containsKey("roleId")) {
            Long newRoleId = body.get("roleId") != null
                             ? Long.valueOf(body.get("roleId").toString()) : null;
            updates.add("role_id = ?");
            args.add(newRoleId);
        }

        if (updates.isEmpty()) return;
        args.add(userId);
        jdbcTemplate.update(
            "UPDATE [dbo].[Users] SET " + String.join(", ", updates) + " WHERE id = ?",
            args.toArray());

        auditService.log(
            actorId != null ? actorId.toString() : "SYSTEM",
            "UPDATE_USER_FIELDS", "User", userId, null, body.toString());
    }

    // ── Photo upload / serve ──────────────────────────────────────────────────

    /**
     * Upload a profile photo for an employee.
     * Stores file at {storagePath}/profiles/{profileId}/{uuid}.{ext}
     * Updates employee_profiles.photo_url to the API path /api/hr/profiles/{id}/photo
     */
    public EmployeeProfileResponseDto uploadPhoto(Long profileId,
                                                   org.springframework.web.multipart.MultipartFile file,
                                                   Authentication auth) {
        EmployeeProfile profile = findOrThrow(profileId);

        // Validate content type
        String contentType = file.getContentType();
        if (contentType == null || (!contentType.startsWith("image/jpeg")
                && !contentType.startsWith("image/png")
                && !contentType.startsWith("image/webp"))) {
            throw new AppException(com.daf360.rh.exception.ErrorCode.BUSINESS_RULE_VIOLATION,
                    "Type de fichier non supporté. Formats acceptés : JPEG, PNG, WebP.");
        }

        // Validate size (max 3 MB)
        if (file.getSize() > 3 * 1024 * 1024) {
            throw new AppException(com.daf360.rh.exception.ErrorCode.BUSINESS_RULE_VIOLATION,
                    "Photo trop volumineuse. Taille maximale : 3 Mo.");
        }

        try {
            byte[] bytes = file.getBytes();

            String ext = contentType.contains("png") ? ".png"
                       : contentType.contains("webp") ? ".webp" : ".jpg";

            // Through the cache, so the upload is shrunk on the way in exactly like a photo
            // pulled from SharePoint. It also replaces any previous file rather than adding
            // to a pile of them, which is what the old direct write did.
            photoCache.write(profileId, "upload" + ext, null, bytes, photoIdentity(profileId));

            // Versioned, so browsers holding the previous image for the seven days this
            // endpoint advertises actually see the new one. The query string is inert
            // server-side; its whole job is to change the URL.
            profile.setPhotoUrl(photoUrlFor(profileId));
            profile.setUpdatedAt(java.time.OffsetDateTime.now());

            // Best-effort mirror to SharePoint — mirrorPhotoToSharePoint() never throws
            // (see its own try/catch), so it can never block the save below, even if
            // SharePoint is completely unreachable.
            mirrorPhotoToSharePoint(profile, ext, bytes);

            profileRepository.save(profile);

            auditService.log(actorId(auth), "UPLOAD_PHOTO", "EmployeeProfile", profileId,
                    null, "Photo mise à jour");
            log.info("Photo uploaded for profileId={}", profileId);

            return toResponseDto(profileRepository.findById(profileId).orElseThrow(), auth);

        } catch (java.io.IOException e) {
            log.error("Failed to store photo for profile {}: {}", profileId, e.getMessage());
            throw new AppException(com.daf360.rh.exception.ErrorCode.BUSINESS_RULE_VIOLATION,
                    "Erreur lors du téléversement de la photo.");
        }
    }

    /**
     * A « Mise à jour photo de profil » request (CHANGEMENT_PHOTO) approved: the proposed photo
     * becomes the profile photo — same storage, versioned URL and SharePoint mirror as an upload.
     */
    public void applyApprovedPhoto(Long profileId, byte[] bytes, String ext, String actor) {
        EmployeeProfile profile = findOrThrow(profileId);
        photoCache.write(profileId, "upload" + ext, null, bytes, photoIdentity(profileId));
        profile.setPhotoUrl(photoUrlFor(profileId));
        profile.setUpdatedAt(java.time.OffsetDateTime.now());
        mirrorPhotoToSharePoint(profile, ext, bytes);
        profileRepository.save(profile);
        auditService.logInTransaction(actor, "UPLOAD_PHOTO", "EmployeeProfile", profileId, null,
                "Photo mise à jour (demande approuvée)");
        log.info("Photo of profile {} replaced by an approved request", profileId);
    }

    /**
     * Resolve avatars for a batch of <b>user</b> ids.
     *
     * <p>Exists because every other module stores a person as a user id — facturation's
     * {@code affaires.responsable_user_id}, for one — while the photo hangs off the RH
     * profile and is served by <b>profile</b> id. Without this, a consumer had to either
     * search profiles by name (fragile: homonyms, paging) or fetch a full profile per
     * person just to read one column.
     *
     * <p>Batched on purpose: a card showing a project team asks once for N people rather
     * than firing N requests. Unknown or soft-deleted users are simply absent from the
     * result — callers key by {@code userId} and fall back to initials, so a missing row
     * is a normal outcome, not an error.
     *
     * <p>JdbcTemplate rather than JPA for the same reason as {@code listAllEmployees}:
     * {@code [dbo].[Users]} is not a JPA entity in this service, and {@code fullName}
     * lives there.
     */
    @Transactional(readOnly = true)
    public List<EmployeeAvatarDto> resolveAvatars(List<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) return List.of();

        // Bound the batch: this is called from a page render, and an unbounded IN list
        // would let a caller turn one request into a full table scan.
        List<Long> ids = userIds.stream().filter(java.util.Objects::nonNull).distinct().limit(100).toList();
        if (ids.isEmpty()) return List.of();

        String placeholders = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        String sql =
            "SELECT u.id AS user_id, ep.id AS profile_id, ep.photo_url AS photo_url, " +
            "ep.updated_at AS updated_at, u.fullName AS full_name, ep.gender AS gender " +
            "FROM [dbo].[Users] u " +
            // LEFT JOIN, not JOIN: a user with no RH profile is a legitimate answer
            // (fullName for the initials, no photo) — inner-joining would drop them and
            // the caller would show an empty circle instead of initials.
            "LEFT JOIN employee_profiles ep ON ep.user_id = u.id AND ep.deleted = 0 " +
            "WHERE u.id IN (" + placeholders + ")";

        return jdbcTemplate.query(
            sql,
            (rs, rowNum) -> {
                // getTimestamp rather than getObject(..., OffsetDateTime.class): the column is
                // DATETIMEOFFSET and only the instant matters here, since this is a version token.
                java.sql.Timestamp updatedAt = rs.getTimestamp("updated_at");
                return new EmployeeAvatarDto(
                    rs.getLong("user_id"),
                    rs.getObject("profile_id") != null ? rs.getLong("profile_id") : null,
                    rs.getString("photo_url"),
                    updatedAt != null ? updatedAt.getTime() : null,
                    rs.getString("full_name"),
                    rs.getString("gender")
                );
            },
            ids.toArray());
    }

    /**
     * Serve the profile photo as bytes, or null when there is nothing to serve.
     *
     * <p><b>Null is a normal answer</b>, not a failure: the caller turns it into a cached
     * 404 and the UI falls back to initials. So every failure mode has to come out of here
     * as null — a photo that cannot be read must never become a 500 on a page that merely
     * wanted to draw a face.
     *
     * <p>Two bugs this used to have, both of which surfaced as HTTP 500 once avatars
     * started being requested in bulk (the affaire "Équipe projet" tile):
     * <ul>
     *   <li>{@code Files.list()} returns a stream that <b>must be closed</b> — it holds an
     *       open directory handle. Leaking one per request exhausts file descriptors, and
     *       on Windows it also keeps the directory locked so the next upload cannot write
     *       into it. Now in a try-with-resources.</li>
     *   <li>Lazy traversal of that stream throws {@link java.io.UncheckedIOException},
     *       which is a <b>RuntimeException</b> and therefore walked straight past the old
     *       {@code catch (IOException)} and out of the method. Same for a storage path that
     *       is not a valid path ({@link java.nio.file.InvalidPathException}). The catch is
     *       now on {@code Exception}.</li>
     * </ul>
     */
    // NOT_SUPPORTED, not readOnly: this method can self-heal via a Graph HTTP round-trip
    // (fetchAndCachePhotoFromSharePoint) plus a disk write, and it fires on every avatar
    // render — holding a pooled DB connection open for that whole span (as readOnly would)
    // risks starving the pool under concurrent cache misses, e.g. right after a deploy or
    // a cleared cache. NOT_SUPPORTED suspends any active transaction for the method's
    // duration; profileRepository.findById(...) and jdbcTemplate.queryForObject(...) each
    // still check out and release their own short-lived connection per call.
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public byte[] servePhoto(Long profileId) {
        return servePhoto(profileId, false);
    }

    /**
     * Re-reads one employee's photo from SharePoint now, whatever the cache says.
     *
     * <p>The primitive behind both "this folder changed" (delta sync) and the detail page's
     * always-current avatar. Distinct from {@link #cachePhotoNow}, which is a warmup and skips
     * anything already cached: this one deliberately discards what it has, because the whole
     * premise is that the cached copy is known to be out of date.
     *
     * <p>Bumps the {@code photo_url} token on success — that is what makes the change visible to
     * a browser holding the previous image, and the reason this cannot be a plain cache eviction.
     *
     * @return true when a photo is cached afterwards
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public boolean refreshPhotoFromSharePoint(Long profileId) {
        try {
            photoCache.clear(profileId);
            byte[] bytes = fetchAndCachePhotoFromSharePoint(profileId);
            if (bytes == null || bytes.length == 0) {
                // Nothing there any more: drop the flag so lists fall back to initials instead
                // of requesting a 404 per render.
                clearPhotoUrl(profileId);
                return false;
            }
            stampPhotoUrl(profileId);
            return true;
        } catch (Exception e) {
            log.warn("Rafraichissement de la photo {} impossible: {}", profileId, e.getMessage());
            return false;
        }
    }

    /**
     * Who profile {@code profileId} currently belongs to, as a cache-verification key.
     *
     * <p>{@code {userId}|{fullName}} — the two facts the folder name is derived from. The cache
     * stamps this beside the bytes and rejects a directory whose stamp disagrees, which is what
     * makes an id re-assignment self-correcting instead of silently serving the previous
     * occupant's face.
     *
     * <p>Both halves are needed: a data reload can re-point {@code user_id} without changing a
     * name, and can change a name without moving the id.
     *
     * <p>Null when the profile or its user cannot be read — the caller then reads unverified,
     * which is the pre-marker behaviour. A lookup failure must not blank an avatar.
     */
    private String photoIdentity(Long profileId) {
        try {
            EmployeeProfile profile = profileRepository.findById(profileId).orElse(null);
            if (profile == null || profile.getUserId() == null) return null;
            String fullName = employeeFolderResolver.fullNameOf(profile.getUserId());
            if (fullName == null || fullName.isBlank()) return null;
            return profile.getUserId() + "|" + employeeFolderResolver.normalize(fullName);
        } catch (Exception e) {
            log.debug("Identite photo indisponible pour le profil {}: {}", profileId, e.getMessage());
            return null;
        }
    }

    /**
     * The entity tag for a cached photo, for conditional requests.
     *
     * <p>Deliberately does NOT resolve or fetch anything: a conditional request must be answerable
     * without touching Graph, or the 304 path would cost more than the download it saves. Empty
     * when nothing is cached yet, in which case the caller answers unconditionally and the fetch
     * happens on the normal path.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public java.util.Optional<String> photoEtag(Long profileId, boolean small) {
        return photoCache.etag(profileId, small);
    }

    /**
     * As {@link #servePhoto(Long)}, optionally serving the small list variant.
     *
     * <p>{@code small} changes only which cached file is returned — never what is fetched or
     * revalidated. Both variants are written by the same {@code photoCache.write}, so a list
     * request warms the detail page's copy too and the two can never disagree about whose face
     * is whose.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public byte[] servePhoto(Long profileId, boolean small) {
        try {
            // One indexed lookup per render, and it buys the guarantee that these bytes belong
            // to THIS person. Cheap next to the Graph calls the cache still avoids, and the
            // failure it prevents — one employee's photo on another's record — is a data
            // integrity and privacy problem rather than a performance one.
            String identity = photoIdentity(profileId);

            java.util.Optional<byte[]> cached = small
                    ? photoCache.readSmall(profileId, identity)
                    : photoCache.read(profileId, identity);
            if (cached.isPresent()) {
                // The cached copy used to be trusted forever, which meant a photo replaced in
                // SharePoint never appeared — the cache had silently become the source of
                // truth. Revalidation is rate-limited by the cache's own marker, so this costs
                // one Graph call a day per employee, not one per avatar.
                if (photoCache.needsRevalidation(profileId)) {
                    byte[] refreshed = revalidatePhoto(profileId);
                    // Re-read rather than return `refreshed`: both fetch paths hand back the
                    // FULL-SIZE bytes they just cached, so returning them directly would send
                    // a 512px image to a 32px annuaire cell on exactly the requests that
                    // happened to refresh. The variant is on disk by now.
                    if (refreshed != null) {
                        return small ? photoCache.readSmall(profileId, identity).orElse(refreshed) : refreshed;
                    }
                }
                return cached.get();
            }

            // Nothing cached — resolve and fetch from SharePoint, then cache for next time.
            byte[] fetched = fetchAndCachePhotoFromSharePoint(profileId);
            if (fetched == null) return null;
            return small ? photoCache.readSmall(profileId, identity).orElse(fetched) : fetched;

        } catch (Exception e) {
            // Exception, not IOException: see the class-level note above.
            log.warn("Cannot serve photo for profile {}: {}: {}",
                    profileId, e.getClass().getSimpleName(), e.getMessage());
            return null;
        }
    }

    /**
     * Caches one employee's photo now, off the request path, and stamps {@code photo_url}.
     *
     * <p>Two problems, one method. The first is latency: the profiles page used to pay two Graph
     * round-trips per avatar inside the request, twelve at a time, so the cards rendered and the
     * faces trickled in afterwards. The second is worse and silent — the frontend gates the
     * avatar on {@code photo_url} being non-null ({@code EmployeeAvatarDto} documents it as a
     * presence flag), and nothing wrote that column for a photo dropped into SharePoint by hand.
     * 95 of 101 profiles had it NULL, so the endpoint that would have served their face was
     * never called at all. Fetching without stamping would keep them invisible; stamping
     * without fetching would make the page slow. Both, or neither.
     *
     * @return true when a photo is cached for this profile afterwards
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public boolean cachePhotoNow(Long profileId) {
        if (photoCache.has(profileId)) {
            stampPhotoUrlIfAbsent(profileId);
            return true;
        }
        try {
            byte[] bytes = fetchAndCachePhotoFromSharePoint(profileId);
            if (bytes == null || bytes.length == 0) return false;
            stampPhotoUrlIfAbsent(profileId);
            return true;
        } catch (Exception e) {
            log.debug("Prechargement de la photo {} impossible: {}", profileId, e.getMessage());
            return false;
        }
    }

    /**
     * Stamps {@code photo_url} only when it is NULL.
     *
     * <p>Not {@link #stampPhotoUrl}, which rewrites the version token: that token is what busts
     * a browser's seven-day cache, and bumping it on every warmup pass would make every client
     * re-download every avatar each time the pass runs. An absent value is a bug to fix; a
     * present one is already correct.
     */
    /**
     * Clears {@code photo_url}, so every list stops offering a photo that no longer exists.
     *
     * <p>The column is a presence flag for the frontend ({@code EmployeeAvatarDto} documents it):
     * leaving it set after a deletion means every avatar render requests the endpoint, gets a 404
     * and falls back to initials — the right picture, by the most expensive route available.
     */
    private void clearPhotoUrl(Long profileId) {
        try {
            jdbcTemplate.update(
                    "UPDATE [dbo].[employee_profiles] SET photo_url = NULL WHERE id = ?", profileId);
        } catch (Exception e) {
            log.debug("photo_url non efface pour le profil {}: {}", profileId, e.getMessage());
        }
    }

    private void stampPhotoUrlIfAbsent(Long profileId) {
        try {
            jdbcTemplate.update(
                    "UPDATE [dbo].[employee_profiles] SET photo_url = ? " +
                    "WHERE id = ? AND photo_url IS NULL",
                    photoUrlFor(profileId), profileId);
        } catch (Exception e) {
            log.debug("photo_url non renseigne pour le profil {}: {}", profileId, e.getMessage());
        }
    }

    /**
     * Asks SharePoint whether the cached photo is still current, and replaces it if not.
     *
     * <p>Always marks the check as done, whatever the outcome — an employee whose folder has
     * become unreachable must not re-attempt on every render.
     *
     * @return the new bytes when the photo changed, null when it did not (or could not be
     *         checked), so the caller keeps serving what it already has
     */
    private byte[] revalidatePhoto(Long profileId) {
        photoCache.markChecked(profileId);
        try {
            var location = sharePointResolver.resolve(profileId,
                    com.daf360.rh.service.sharepoint.DocKind.PHOTO);
            if (!location.isFound()) return null;

            // listFilesOrFail, not listFiles: an empty Optional means "could not look" and an
            // empty list means "looked, nothing there". Clearing the cache on the first would
            // discard a good photo because Graph had a bad minute; clearing on the second is the
            // only way a deletion in SharePoint ever reaches the app.
            var listing = graphSharePointService.listFilesOrFail(location.basePath());
            if (listing.isEmpty()) {
                log.debug("Dossier photo du profil {} illisible — copie en cache conservee", profileId);
                return null;
            }

            GraphSharePointService.RemoteFile remote = bestPortrait(listing.get(), location.basePath());
            if (remote == null) {
                // The folder was read and holds no usable portrait: the photo was DELETED (or
                // renamed to something the filter rejects). Until now this was indistinguishable
                // from "nothing newer", so the cached copy was served for ever — a photo removed
                // on purpose, e.g. because an employee withdrew consent, stayed visible
                // indefinitely. Drop the cache and the flag together, so lists fall back to
                // initials instead of requesting a 404 per render.
                if (photoCache.has(profileId)) {
                    log.info("Photo du profil {} supprimee de SharePoint — cache local vide", profileId);
                    photoCache.clear(profileId);
                    clearPhotoUrl(profileId);
                    // markChecked was cleared with the directory; re-stamp it so a folder that
                    // legitimately has no photo is not re-probed on every single render.
                    photoCache.markChecked(profileId);
                }
                return null;
            }
            // The timestamp comparison is a SECOND-order check — it may only decide between two
            // copies of the SAME person's photo. It cannot be allowed to decide whether to keep
            // a photo that belongs to somebody else: a wrongly-cached file written today is
            // "newer" than the correct portrait uploaded weeks ago, so on identity alone the
            // wrong face wins the comparison and gets re-confirmed every 24h, for ever. That is
            // exactly what turned an id re-assignment into a permanent mislink on the test
            // server. An unverifiable cache entry (no marker) also falls through to a refresh,
            // which is the safe direction.
            boolean identityConfirmed = photoCache.hasIdentity(profileId, photoIdentity(profileId));
            if (identityConfirmed && !photoCache.remoteIsNewer(profileId, remote.lastModified())) {
                return null;
            }
            byte[] content = graphSharePointService
                    .downloadFile(location.basePath() + "/" + remote.name()).orElse(null);
            if (content == null || content.length == 0) return null;

            log.info("Photo du profil {} rafraichie depuis SharePoint ('{}', modifiee le {}{})",
                    profileId, remote.name(), remote.lastModified(),
                    identityConfirmed ? "" : ", identite du cache non confirmee");
            byte[] stored = photoCache.write(profileId, remote.name(), remote.lastModified(),
                    content, photoIdentity(profileId));
            // The response is cached by browsers for a week, so a new photo behind an
            // unchanged URL would stay invisible for that week. Bumping the token in
            // photo_url is what actually makes the change visible to someone who already
            // loaded the old one.
            stampPhotoUrl(profileId);
            return stored;

        } catch (Exception e) {
            log.debug("Revalidation de la photo {} impossible: {}", profileId, e.getMessage());
            return null;
        }
    }

    /**
     * The best portrait candidate in a folder, or null.
     *
     * <p>Prefers our own mirror's fixed name, then falls back to whatever HR put there —
     * {@code "Abdellatif_SASSI.jpg"}, {@code "IMG_2381.jpg"}, anything — while still refusing
     * names that look like an identity-document scan.
     */
    private GraphSharePointService.RemoteFile bestPortrait(String basePath) {
        return bestPortrait(graphSharePointService.listFiles(basePath), basePath);
    }

    /**
     * The portrait to use out of an already-fetched listing: the MOST RECENTLY MODIFIED one that
     * qualifies.
     *
     * <p>Newest wins, full stop. This used to prefer our own mirror's fixed {@code Photo.jpg}
     * name over anything else, which meant a newer portrait dropped into the folder by hand was
     * ignored in favour of an older app-uploaded one — the app's copy outranked reality. Since
     * an upload through the app also produces the newest file, preferring recency subsumes the
     * old rule instead of contradicting it.
     *
     * <p>The listing arrives newest-first from {@code listFilesOrFail}, so this is the first
     * qualifying entry.
     */
    private GraphSharePointService.RemoteFile bestPortrait(
            java.util.List<GraphSharePointService.RemoteFile> files, String basePath) {
        // DEUX passes, et l'ordre compte.
        //
        // "Le plus recent gagne, point final" a produit en production des avatars qui etaient
        // des actes de naissance et des contrats : le dossier melange portraits et scans, le
        // filtre ne juge que le NOM, et le dernier document depose l'emportait donc sur un
        // portrait correct depose plus tot. Chaque nouveau scan detournait l'avatar.
        //
        // Un fichier qui se declare "photo" ou "portrait" est le seul cas ou les RH nous ont
        // dit ce qu'est le fichier. Cette declaration doit primer sur la recence, sinon aucune
        // liste noire ne suffira jamais : elle ne peut pas enumerer tous les documents qu'un
        // dossier RH finira par contenir.
        GraphSharePointService.RemoteFile best = files.stream()
                .filter(f -> isDeclaredPortrait(f.name()))
                .findFirst()
                .orElseGet(() -> files.stream()
                        .filter(f -> isLikelyPortrait(f.name()))
                        .findFirst()
                        .orElse(null));

        // Name what was actually there when nothing qualified. Without this the caller can
        // only log the FOLDER, so "empty folder", "rejected extension" and "Graph listing
        // failed" are one indistinguishable message — listFiles returns an empty list for all
        // three. The rejected names are the whole diagnosis, so they belong in the log.
        if (best == null) {
            log.info("Aucun portrait retenu dans {} — {} fichier(s) vu(s): {}",
                    basePath, files.size(),
                    files.isEmpty()
                            ? "aucun (dossier vide, ou listage Graph en echec)"
                            : files.stream().map(GraphSharePointService.RemoteFile::name)
                                    .collect(java.util.stream.Collectors.joining(", ")));
        }
        return best;
    }

    /**
     * Rewrites {@code photo_url} with a fresh version token.
     *
     * <p>Without this the URL is the constant {@code /api/hr/profiles/{id}/photo}, so the
     * seven-day response cache on it can never be invalidated: a corrected photo stayed
     * invisible for a week. A plain jdbc update rather than a repository save because
     * {@code servePhoto} deliberately runs outside a transaction.
     */
    private void stampPhotoUrl(Long profileId) {
        try {
            jdbcTemplate.update(
                    "UPDATE [dbo].[employee_profiles] SET photo_url = ? WHERE id = ?",
                    photoUrlFor(profileId), profileId);
        } catch (Exception e) {
            log.debug("photo_url non horodate pour le profil {}: {}", profileId, e.getMessage());
        }
    }

    /** The versioned photo URL. The query string is ignored by the endpoint and exists purely
     *  to give browsers a new URL when the image behind it changes. */
    private String photoUrlFor(Long profileId) {
        return "/api/hr/profiles/" + profileId + "/photo?v=" + java.time.Instant.now().getEpochSecond();
    }

    /** Auto-réparation du cache local : ne s'exécute que quand aucun fichier local
     * n'existe (nouveau serveur, cache vidé, etc.) — jamais sur le chemin rapide
     * habituel (readMostRecentLocalFile ci-dessus retourne alors directement).
     * Reconstruit le même chemin déterministe que celui utilisé à l'upload
     * (mirrorPhotoToSharePoint) ; l'extension n'étant pas persistée séparément, les
     * trois extensions supportées sont essayées dans l'ordre. Toute exception ici
     * remonte au catch-all de servePhoto() ci-dessus — pas besoin d'un try/catch
     * séparé, contrairement à mirrorPhotoToSharePoint qui est appelé depuis
     * uploadPhoto (dont le catch ne couvre que IOException). */
    private byte[] fetchAndCachePhotoFromSharePoint(Long profileId) {
        // Marked checked up front: every return below is a decision that stands until the
        // revalidation window elapses, including the null ones. Without this, an employee with
        // no photo re-ran the whole probe on every avatar render — roughly five Graph calls,
        // times a hundred such employees on a directory page.
        photoCache.markChecked(profileId);

        var location = sharePointResolver.resolve(profileId,
                com.daf360.rh.service.sharepoint.DocKind.PHOTO);
        if (!location.isFound()) {
            // The resolver has already logged why, once, with the resolved path. That single
            // line is what this method used to be missing: six branches returned bare null,
            // so a blank avatar was indistinguishable from an unconfigured country.
            return null;
        }
        String basePath = location.basePath();

        // One listing instead of the previous three blind probes plus a listing. The fixed
        // names our own mirror writes ("Photo.jpg") are preferred inside bestPortrait, so the
        // common case still wins, at one request rather than four.
        GraphSharePointService.RemoteFile remote = bestPortrait(basePath);
        if (remote == null) {
            log.info("Aucun portrait exploitable pour le profil {} dans {}", profileId, basePath);
            return null;
        }

        byte[] content = graphSharePointService.downloadFile(basePath + "/" + remote.name())
                .orElse(null);
        if (content == null || content.length == 0) return null;

        log.info("Photo du profil {} recuperee depuis SharePoint sous le nom '{}'",
                profileId, remote.name());
        return photoCache.write(profileId, remote.name(), remote.lastModified(), content,
                photoIdentity(profileId));
    }

    /** Image extensions the photo endpoint can serve, matching the upload's own whitelist. */
    private static final java.util.List<String> PHOTO_EXTENSIONS =
            java.util.List.of(".jpg", ".jpeg", ".png", ".webp");

    /**
     * Identity-document names. "Identity Documents" holds ID cards, passports and residence
     * permits alongside the portrait, and those are scans of the SAME person — so nothing but
     * the name distinguishes them. Showing a CIN scan as someone's avatar would be both wrong
     * and a small privacy leak, so a name that looks like one is skipped rather than guessed
     * at; the profile falls back to initials, which is the honest outcome.
     */
    private static final java.util.List<String> NON_PORTRAIT_HINTS = java.util.List.of(
            "cin", "carte", "passport", "passeport", "permit", "permis", "sejour", "séjour",
            "visa", "recto", "verso", "id_card", "id-card", "idcard", "diplome", "diplôme",
            "contrat", "contract", "rib", "cnss", "scan",
            // Ajoutes apres avoir vu des actes de naissance et des contrats servis comme
            // avatars en production : un profil masculin affichait la photo d'une femme,
            // venue d'un document familial scanne dans le meme dossier. Aucun de ces mots
            // n'etait filtre, et l'extension seule ne distingue pas un portrait d'un scan.
            "naissance", "acte", "extrait", "birth", "certificat", "certificate", "attestation",
            "avenant", "cdi", "cdd", "cv", "bulletin", "paie", "salaire", "fiche",
            "medical", "visite", "aptitude", "famille", "familiale", "mariage",
            "domicile", "residence", "résidence", "cheque", "chèque", "facture", "releve",
            "relevé", "justificatif", "demande", "formulaire", "signe", "signé");

    /**
     * Le fichier se DECLARE portrait : son nom contient "photo" ou "portrait".
     *
     * <p>Le seul signal fiable du dossier, parce qu'il est intentionnel. Verifie en premier
     * dans {@link #bestPortrait}, avant toute consideration de date — voir le commentaire
     * la-bas. Un "photo_cin.jpg" reste accepte : la mention explicite l'emporte, comme avant.
     */
    private boolean isDeclaredPortrait(String fileName) {
        if (fileName == null) return false;
        String lower = fileName.toLowerCase(java.util.Locale.ROOT);
        if (PHOTO_EXTENSIONS.stream().noneMatch(lower::endsWith)) return false;
        return lower.contains("photo") || lower.contains("portrait");
    }

    /**
     * Whether a SharePoint file name plausibly names a portrait we can use as an avatar.
     *
     * <p>Repli quand aucun fichier ne se declare portrait. C'est une DEVINETTE sur le nom :
     * la liste noire ne peut pas etre exhaustive, donc un document au nom inattendu
     * (`Doc1.jpg`, `IMG_0421.jpg`) passera encore. Le vrai correctif est de nommer les
     * portraits "Photo...", ou de pointer le `path_template` PHOTO vers un dossier qui ne
     * contient que des portraits.
     */
    private boolean isLikelyPortrait(String fileName) {
        if (fileName == null) return false;
        String lower = fileName.toLowerCase(java.util.Locale.ROOT);
        if (PHOTO_EXTENSIONS.stream().noneMatch(lower::endsWith)) return false;
        // An explicit "photo"/"portrait" in the name wins outright — it is the one case where
        // HR has told us what the file is, even if it also mentions something excluded below.
        if (lower.contains("photo") || lower.contains("portrait")) return true;
        return NON_PORTRAIT_HINTS.stream().noneMatch(lower::contains);
    }


    // ── Private helpers ───────────────────────────────────────────────────────

    private void applyDimensionFks(EmployeeProfile profile,
                                   Long nationalityId, Long gradeId, Long disciplineId,
                                   Long nogLevelId, Long departmentId, Long bankId) {
        if (nationalityId != null) nationalityRepo.findById(nationalityId).ifPresent(profile::setNationality);
        if (gradeId       != null) gradeRepo.findById(gradeId).ifPresent(profile::setGrade);
        if (disciplineId  != null) disciplineRepo.findById(disciplineId).ifPresent(profile::setDiscipline);
        if (nogLevelId    != null) nogLevelRepo.findById(nogLevelId).ifPresent(profile::setNogLevel);
        if (departmentId  != null) departmentRepo.findById(departmentId).ifPresent(profile::setDepartment);
        if (bankId        != null) bankRepo.findById(bankId).ifPresent(profile::setBank);
    }

    // ── SharePoint mirroring (profile photo) ───────────────────────────────────

    /** Best-effort: upload profile photo bytes to SharePoint under the employee's
     * folder, using a FIXED filename per employee ("Photo.jpg"/.png/.webp) so a
     * re-upload cleanly overwrites the previous SharePoint copy instead of
     * accumulating versions the way local disk currently does. Never throws — any
     * failure (unconfigured, no per-pays location, ambiguous employee name,
     * network/auth) just leaves photoSharepointUrl unset; the local save has
     * already succeeded regardless of what happens in here. */
    private void mirrorPhotoToSharePoint(EmployeeProfile profile, String ext, byte[] bytes) {
        try {
            var location = sharePointResolver.resolve(profile.getId(),
                    com.daf360.rh.service.sharepoint.DocKind.PHOTO);
            if (!location.isFound()) return;

            String basePath = location.basePath();
            // Clean up any stale copy left by a PREVIOUS upload in a different format
            // (e.g. first upload was .jpg, this one is .png) — otherwise both files
            // coexist forever, defeating the fixed-filename design goal and leaving two
            // candidates for the portrait picker to choose between.
            for (String otherExt : java.util.List.of(".jpg", ".png", ".webp")) {
                if (!otherExt.equals(ext)) {
                    graphSharePointService.deleteFileIfExists(basePath + "/Photo" + otherExt);
                }
            }
            graphSharePointService.uploadToFolder(basePath, "Photo" + ext, bytes);
        } catch (Exception e) {
            log.warn("Échec du mirroring SharePoint de la photo pour profileId={}: {}",
                    profile.getId(), e.getMessage());
        }
    }

    // resolveEmployeeSharepointFolder / EmployeeSharepointFolder used to live here: a third
    // private copy of "where do this employee's files go", which re-queried
    // pays.photo_sharepoint_location that EmployeeFolderResolver.resolve had just queried.
    // Both are now SharePointResolver.resolve(profileId, DocKind.PHOTO), which additionally
    // reports WHY it failed instead of returning a bare null.

    /**
     * Records the matricule transmitted by the accounting firm — HR_ADMIN_ROLES only.
     *
     * <p>It is the key PayslipBatchService matches the monthly payroll PDF against, so a
     * wrong value detaches the employee from their payslips: setting or correcting it is
     * reserved to HR_ADMIN_ROLES holders, HR_UPDATE_PROFILE alone is not enough.
     * Re-sending the stored value is a no-op (the edit form echoes it back), so other
     * roles can still save the rest of the profile. Uniqueness is per pays, like the
     * external payroll register itself.
     */
    private void applyPayrollMatricule(EmployeeProfile profile, String requested, Authentication auth) {
        if (requested == null || requested.isBlank()) return;
        String value = requested.trim();

        String current = profile.getPayrollMatricule();
        if (value.equals(current)) return;
        if (!canEditMatricule(auth)) {
            throw new AppException(com.daf360.rh.exception.ErrorCode.PAYROLL_MATRICULE_ADMIN_ONLY,
                    "Vous n'avez pas la permission de saisir ou modifier le matricule");
        }

        profileRepository.findByPaysIdAndPayrollMatricule(profile.getPaysId(), value)
                .filter(other -> !other.getId().equals(profile.getId()))
                .ifPresent(other -> {
                    throw new AppException(com.daf360.rh.exception.ErrorCode.PAYROLL_MATRICULE_DUPLICATE,
                            "Le matricule " + value + " est déjà attribué à un autre employé");
                });

        profile.setPayrollMatricule(value);
        log.info("Payroll matricule {} -> {} on profileId={} by userId={}",
                current, value, profile.getId(), auth != null ? auth.getName() : null);
    }

    /** Permission that unlocks the payroll matricule (granted to Administrateur and PDG today). */
    private static final String MATRICULE_EDIT_PERMISSION = "HR_ADMIN_ROLES";

    private boolean canEditMatricule(Authentication auth) {
        if (auth == null) return false;
        return auth.getAuthorities().stream()
                .anyMatch(a -> MATRICULE_EDIT_PERMISSION.equals(a.getAuthority()));
    }

    private EmployeeProfile findOrThrow(Long id) {
        return profileRepository.findById(id).orElseThrow(() ->
                new AppException(com.daf360.rh.exception.ErrorCode.EMPLOYEE_NOT_FOUND,
                        "Profil introuvable: id=" + id));
    }

    private static final String USER_FULLNAME_SQL =
        "SELECT fullName FROM [dbo].[Users] WHERE id = ?";

    private EmployeeProfileResponseDto toResponseDto(EmployeeProfile profile, Authentication auth) {
        EmployeeProfileResponseDto dto = mapper.toResponseDto(profile);
        // The matricule is employee_profiles.payroll_matricule, mapped straight off the
        // entity. It used to be read from Users.employee_id inside the try below, where a
        // miss was swallowed — and since that column is NULL for every profile in prod,
        // the detail page rendered a blank Matricule for all 158 of them, silently.
        dto.setMatricule(profile.getPayrollMatricule());
        dto.setCanEditMatricule(canEditMatricule(auth));
        // The column holds the list row id; the API keeps exposing the code (CDI…) next to it.
        contractTypeRefs.find(profile.getContractTypeId(), profile.getPaysId()).ifPresentOrElse(v -> {
            dto.setContractType(v.getValueCode());
            dto.setContractTypeId(v.getId());
        }, () -> dto.setContractType(profile.getContractTypeId()));
        try {
            dto.setFullName(jdbcTemplate.queryForObject(
                    USER_FULLNAME_SQL, String.class, profile.getUserId()));
        } catch (Exception ignored) {
            // If Users row not found, leave fullName null
        }
        // Set outside the try: the label lookup can fail (missing pays row) but the id is
        // already on the entity, and the page needs it to create contracts.
        dto.setPaysId(profile.getPaysId());
        try {
            String paysLabel = jdbcTemplate.queryForObject(
                    "SELECT french_label FROM [dbo].[pays] WHERE id = ?",
                    String.class, profile.getPaysId());
            dto.setPaysLabel(paysLabel);
        } catch (Exception ignored) {}
        applyRegime(dto, profile);
        // Three groups, three rules (security/ProfileAccess): identity + bank, CNSS (payroll
        // reads it for declarations), and the net salaries (Rémunération readers).
        // Review RH-002: the dossier also opens for single-section codes (IT, contracts,
        // documents, pay…); they get the header data but not the person's private details.
        if (!profileAccess.canReadPersonal(profile, auth)) {
            maskPersonalFields(dto);
        }
        if (!profileAccess.canReadSensitive(profile, auth)) {
            maskSensitiveFields(dto);
        }
        if (!profileAccess.canReadCnss(profile, auth)) {
            dto.setCnssNumber(null);
            dto.setCnssAffiliationDate(null);
        }
        if (!profileAccess.canReadSalary(profile, auth)) {
            dto.setSalaireNetCandidat(null);
            dto.setSalaireNetRh(null);
        }
        // Own record without the sensitive right: bank / social numbers only behind the PIN.
        if (profileAccess.isPinProtected(profile, auth)) {
            com.daf360.rh.security.PinProtectedFields.mask(dto);
        }
        return dto;
    }

    /**
     * Regime fields of the profile response.
     *
     * regimeLabelFr / regimeAssignmentLevel = the regime that APPLIES today (resolver:
     * seasonal → personal → role → default). It used to be the label of the raw
     * regime_template_id column — still shown after a personal regime expired, and empty for
     * everyone on a role or default regime (payroll's engine-results screen displays it).
     *
     * regimeTemplateId / start / end / reason = the employee's personal assignment in force
     * today, else the next scheduled one (employee_regime_assignments, V127); all null when
     * there is none. The profile columns of the same name now only record the onboarding
     * choice and are never shown as "the regime".
     */
    private void applyRegime(EmployeeProfileResponseDto dto, EmployeeProfile profile) {
        dto.setRegimeTemplateId(null);
        dto.setRegimeStartDate(null);
        dto.setRegimeEndDate(null);
        dto.setRegimeReason(null);
        dto.setRegimeLabelFr(null);
        try {
            regimeAssignments.currentOrNext(profile).ifPresent(a -> {
                dto.setRegimeTemplateId(a.getRegime().getId());
                dto.setRegimeStartDate(a.getEffectiveFrom());
                dto.setRegimeEndDate(a.getEffectiveTo());
                dto.setRegimeReason(a.getReason());
            });
            com.daf360.rh.dto.regime.ResolvedRegimeDto r = regimeResolution.resolveForEmployee(profile.getId());
            if (r != null) {
                dto.setRegimeLabelFr(r.getRegimeLabelFr());
                dto.setRegimeAssignmentLevel(r.getAssignmentLevel());
            }
        } catch (Exception e) {
            log.warn("Regime of profile {} could not be resolved for the profile response: {}",
                    profile.getId(), e.getMessage());
        }
    }

    /** Identity, contact and emergency contact — the Identité block and the Contact tab. */
    private void maskPersonalFields(EmployeeProfileResponseDto dto) {
        dto.setDateOfBirth(null);
        dto.setGender(null);
        dto.setNationalityId(null);
        dto.setNationality(null);
        dto.setMaritalStatus(null);
        dto.setNumberOfChildren(null);
        dto.setPersonalEmail(null);
        dto.setPhone(null);
        dto.setPersonalPhone(null);
        dto.setPersonalAddress(null);
        dto.setEmergencyContactName(null);
        dto.setEmergencyContactRelation(null);
        dto.setEmergencyContactPhone(null);
    }

    private void maskSensitiveFields(EmployeeProfileResponseDto dto) {
        dto.setNationalId(null);
        dto.setPassportNumber(null);
        dto.setBankId(null);
        dto.setBankName(null);
        dto.setIban(null);
        dto.setBankAccountNumber(null);
        dto.setRib(null);
        dto.setSocialSecurityNumber(null);
        dto.setTaxId(null);
    }

    private boolean hasSensitiveAccess(Authentication auth) {
        if (auth == null) return false;
        return auth.getAuthorities().stream()
                .anyMatch(a -> SENSITIVE_PERMISSIONS.contains(a.getAuthority()));
    }

    /**
     * Writing bank / identity / CNSS fields: an edit code AND the right to read them
     * (2026-12-01). An editor who cannot see the IBAN must not be able to overwrite it blind.
     */
    private boolean canWriteSensitive(EmployeeProfile profile, Authentication auth) {
        return hasSensitiveAccess(auth) && profileAccess.canReadSensitive(profile, auth);
    }

    private void pseudonymise(EmployeeProfile profile) {
        String token = "ARCHIVED_" + profile.getId();
        profile.setPersonalEmail(null);
        profile.setPersonalPhone(null);
        // profile.setPhone(...) is deliberately left alone: the pro line is a company
        // desk/mobile number, not personal data, and payroll/finance still reference it
        // on archived files. Flip this if legal decides otherwise.
        profile.setPersonalAddress(null);
        profile.setDateOfBirth(null);
        profile.setGender(null);
        profile.setNationalId(null);
        profile.setPassportNumber(null);
        profile.setBank(null);
        profile.setIban(null);
        profile.setBankAccountNumber(null);
        profile.setRib(null);
        profile.setSocialSecurityNumber(null);
        profile.setTaxId(null);
        profile.setEmergencyContactName(null);
        profile.setEmergencyContactPhone(null);
        profile.setEmergencyContactRelation(null);
        jdbcTemplate.update(
                "UPDATE [dbo].[Users] SET fullName = ?, email = NULL WHERE id = ?",
                token, profile.getUserId());
        log.info("Pseudonymised profile id={}", profile.getId());
    }

    private String actorId(Authentication auth) {
        if (auth == null) return "SYSTEM";
        Object p = auth.getPrincipal();
        return p != null ? p.toString() : "SYSTEM";
    }

    private String safeJson(Object obj) {
        try { return objectMapper.writeValueAsString(obj); }
        catch (JsonProcessingException e) { return "{}"; }
    }

    /**
     * The editable fields of a profile as the « Historique » tab shows them: relations by
     * their label, dates as ISO days, blanks as null. Keys are the history's field codes
     * (translated by the screen) — keep them stable.
     */
    private Map<String, String> historySnapshot(EmployeeProfile p) {
        Map<String, String> m = new java.util.LinkedHashMap<>();
        m.put("hireDate",                 str(p.getHireDate()));
        m.put("contractType",             contractTypeRefs.find(p.getContractTypeId(), p.getPaysId())
                .map(v -> v.getLabelFr() != null ? v.getLabelFr() : v.getValueCode())
                .orElse(p.getContractTypeId()));
        m.put("contractEndDate",          str(p.getContractEndDate()));
        m.put("probationEndDate",         str(p.getProbationEndDate()));
        m.put("payrollMatricule",         p.getPayrollMatricule());
        m.put("department",               p.getDepartment()  != null ? p.getDepartment().getLabelFr()  : null);
        m.put("grade",                    p.getGrade()       != null ? p.getGrade().getLabelFr()       : null);
        m.put("discipline",               p.getDiscipline()  != null ? p.getDiscipline().getLabelFr()  : null);
        m.put("nogLevel",                 p.getNogLevel()    != null ? p.getNogLevel().getLabelFr()    : null);
        m.put("regimeStartDate",          str(p.getRegimeStartDate()));
        m.put("regimeEndDate",            str(p.getRegimeEndDate()));
        m.put("regimeReason",             p.getRegimeReason());
        m.put("dateOfBirth",              str(p.getDateOfBirth()));
        m.put("gender",                   p.getGender());
        m.put("nationality",              p.getNationality() != null ? p.getNationality().getLabelFr() : null);
        m.put("maritalStatus",            p.getMaritalStatus());
        m.put("numberOfChildren",         str(p.getNumberOfChildren()));
        m.put("personalEmail",            p.getPersonalEmail());
        m.put("phone",                    p.getPhone());
        m.put("personalPhone",            p.getPersonalPhone());
        m.put("personalAddress",          p.getPersonalAddress());
        m.put("emergencyContactName",     p.getEmergencyContactName());
        m.put("emergencyContactRelation", p.getEmergencyContactRelation());
        m.put("emergencyContactPhone",    p.getEmergencyContactPhone());
        m.put("bank",                     p.getBank() != null ? p.getBank().getLabelFr() : null);
        m.put("iban",                     p.getIban());
        m.put("bankAccountNumber",        p.getBankAccountNumber());
        m.put("rib",                      p.getRib());
        m.put("nationalId",               p.getNationalId());
        m.put("passportNumber",           p.getPassportNumber());
        m.put("socialSecurityNumber",     p.getSocialSecurityNumber());
        m.put("taxId",                    p.getTaxId());
        m.put("cnssNumber",               p.getCnssNumber());
        m.put("cnssAffiliationDate",      str(p.getCnssAffiliationDate()));
        m.put("salaireNetCandidat",       p.getSalaireNetCandidat() == null ? null : p.getSalaireNetCandidat().stripTrailingZeros().toPlainString());
        m.put("salaireNetRh",             p.getSalaireNetRh() == null ? null : p.getSalaireNetRh().stripTrailingZeros().toPlainString());
        m.replaceAll((k, v) -> v == null || v.isBlank() ? null : v);
        return m;
    }

    private static String str(Object v) {
        return v == null ? null : v.toString();
    }

    /**
     * {@code ?, ?, ?} pour un {@code IN} de n valeurs.
     *
     * <p>Le nombre de pays est dérivé de la portée du jeton, jamais d'une entrée
     * utilisateur, et seuls des {@code ?} sont concaténés — aucune valeur n'entre dans
     * le SQL. Appelé uniquement avec {@code n >= 1} : la portée est testée par
     * {@code unfiltered()} avant, et SQL Server refuse un {@code IN ()}.
     */
    private static String placeholders(int n) {
        return String.join(", ", java.util.Collections.nCopies(n, "?"));
    }

    private Object[] buildArgs(String searchLike, Long paysId, String status,
                               Integer offset, Integer limit) {
        List<Object> args = new ArrayList<>();
        if (searchLike != null) { args.add(searchLike); args.add(searchLike); }
        if (paysId     != null) { args.add(paysId); }
        if (status     != null) { args.add(status); }
        if (offset     != null) { args.add(offset); args.add(limit); }
        return args.toArray();
    }
}
