package com.daf360.rh.service;

import com.daf360.rh.domain.EmployeeProfile;
import com.daf360.rh.domain.Intern;
import com.daf360.rh.domain.Internship;
import com.daf360.rh.domain.enums.InternshipEvent;
import com.daf360.rh.domain.enums.InternshipManualStatus;
import com.daf360.rh.domain.enums.LifecycleStatus;
import com.daf360.rh.dto.internship.InternDossierDto;
import com.daf360.rh.dto.lifecycle.CreateContractRequest;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.internship.InternAccess;
import com.daf360.rh.internship.InternHistoryWriter;
import com.daf360.rh.internship.InternLookups;
import com.daf360.rh.internship.InternMapper;
import com.daf360.rh.lifecycle.EmployeeLifecycleService;
import com.daf360.rh.lists.ContractTypeRefs;
import com.daf360.rh.repository.EmployeeProfileRepository;
import com.daf360.rh.repository.HrDepartmentRepository;
import com.daf360.rh.repository.InternRepository;
import com.daf360.rh.repository.InternshipRepository;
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
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * « Créer son profil » d'un stagiaire (V161) : un compte (dbo.Users, rôle Collaborateur, identifiant = l'e-mail pro), une
 * fiche employee_profiles et un contrat « Stage conventionné » (nature STAGE) aux dates du stage en cours, sans période
 * d'essai. Le stagiaire apparaît alors dans l'annuaire /rh/profiles comme les autres collaborateurs (type de contrat
 * Stage) et sort de la section « Stagiaires en cours ». Hors paie : les listes envoyées à la paie écartent la nature STAGE.
 * Même création de compte que la dotation IT (ItProvisioningService.submitEmail) ; RH_MANAGE_INTERNS + périmètre.
 */
@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class InternProfileService {

    static final String CHECK_USERNAME_SQL = "SELECT COUNT(*) FROM [dbo].[Users] WHERE username = ? OR email = ?";
    static final String COLLABORATEUR_ROLE_SQL =
            "SELECT id FROM [dbo].[Roles] WHERE frenchName = 'Collaborateur' AND (deleted = 0 OR deleted IS NULL)";
    static final String INSERT_USER_SQL =
            "INSERT INTO [dbo].[Users] (fullName, username, email, azure_upn, pays_id, isActive, role_id, created_at, soldeConge, soldeMaladie, soldeTeletravail) "
                    + "VALUES (?, ?, ?, ?, ?, 1, ?, SYSDATETIMEOFFSET(), 0, 0, 0)";
    static final String UPDATE_MATRICULE_SQL = "UPDATE [dbo].[Users] SET employee_id = ? WHERE id = ?";
    private static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");

    private final InternRepository internRepo;
    private final InternshipRepository internshipRepo;
    private final EmployeeProfileRepository profileRepo;
    private final HrDepartmentRepository departmentRepo;
    private final EmployeeLifecycleService lifecycleService;
    private final ContractTypeRefs contractTypeRefs;
    private final EmployeeIdGeneratorService idGenerator;
    private final InternAccess access;
    private final InternLookups lookups;
    private final InternHistoryWriter history;
    private final InternMapper mapper;
    private final JdbcTemplate jdbc;

    public InternDossierDto createProfile(Long internId, String rawEmail, Long callerId) {
        Intern intern = internRepo.findByIdForUpdate(internId).orElseThrow(() -> InternAccess.notFound(internId));
        access.require(intern, InternAccess.MANAGE);
        if (Boolean.TRUE.equals(intern.getArchived())) throw new AppException(ErrorCode.INTERN_ARCHIVED, "Dossier archivé : lecture seule");
        if (intern.getUserId() != null) {
            throw new AppException(ErrorCode.BUSINESS_RULE_VIOLATION, "Ce stagiaire a déjà un profil collaborateur");
        }
        Internship s = internshipRepo.findByInternIdOrderByStartDateDescIdDesc(internId).stream()
                .filter(x -> x.getManualStatus() != InternshipManualStatus.CANCELLED).findFirst()
                .orElseThrow(() -> new AppException(ErrorCode.BUSINESS_RULE_VIOLATION,
                        "Aucun stage (non annulé) : le contrat de stage reprend ses dates"));

        String email = rawEmail == null ? "" : rawEmail.trim().toLowerCase(Locale.ROOT);
        if (!EMAIL.matcher(email).matches() || email.length() > 255) {
            throw new AppException(ErrorCode.INTERN_INVALID, "Adresse e-mail professionnelle invalide");
        }
        Integer used = jdbc.queryForObject(CHECK_USERNAME_SQL, Integer.class, email, email);
        if (used != null && used > 0) {
            throw new AppException(ErrorCode.IT_EMAIL_ALREADY_IN_USE, "L'e-mail " + email + " est déjà utilisé comme identifiant");
        }
        Long roleId = jdbc.queryForList(COLLABORATEUR_ROLE_SQL, Long.class).stream().findFirst()
                .orElseThrow(() -> new AppException(ErrorCode.IT_COLLABORATEUR_ROLE_NOT_FOUND));

        // 1. Le compte (même INSERT que la dotation IT), puis son matricule.
        String fullName = (Objects.toString(intern.getFirstName(), "") + " " + Objects.toString(intern.getLastName(), "")).trim();
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.update(c -> {
            PreparedStatement ps = c.prepareStatement(INSERT_USER_SQL, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, fullName);
            ps.setString(2, email);
            ps.setString(3, email);
            ps.setString(4, email);
            ps.setLong(5, intern.getPaysId());
            ps.setLong(6, roleId);
            return ps;
        }, key);
        Long userId = Objects.requireNonNull(key.getKey()).longValue();
        jdbc.update(UPDATE_MATRICULE_SQL, idGenerator.generate(intern.getLastName(), intern.getFirstName(), userId), userId);

        // 2. La fiche collaborateur, reprise du dossier stagiaire.
        String stageType = contractTypeRefs.toStored("STAGE", intern.getPaysId());
        EmployeeProfile profile = EmployeeProfile.builder()
                .userId(userId)
                .paysId(intern.getPaysId())
                .hireDate(s.getStartDate())
                .contractTypeId(stageType)
                .contractEndDate(s.effectiveEndDate())
                .isOnProbation(false)
                .lifecycleStatus(LifecycleStatus.ACTIVE)
                .onboardingCompleted(true)
                .onboardingCompletedAt(OffsetDateTime.now())
                .dateOfBirth(intern.getBirthDate())
                .nationalId(intern.getIdNumber())
                .personalEmail(intern.getEmail())
                .phone(intern.getPhone())
                .personalAddress(intern.getAddress())
                .department(s.getDepartmentId() == null ? null : departmentRepo.findById(s.getDepartmentId()).orElse(null))
                .deleted(false)
                .createdAt(OffsetDateTime.now())
                .updatedAt(OffsetDateTime.now())
                .build();
        profile = profileRepo.save(profile);

        // 3. Le contrat « Stage conventionné » aux dates du stage (statut CONVENTION_SIGNEE, sans période d'essai).
        CreateContractRequest c = new CreateContractRequest();
        c.setEmployeeProfileId(profile.getId());
        c.setPaysId(intern.getPaysId());
        c.setContractTypeCode(stageType);
        c.setDateDebut(s.getStartDate());
        c.setDateFinPrevue(s.effectiveEndDate());
        c.setNoTrialPeriod(true);
        c.setStageEcole(school(intern));
        c.setStageConventionSignee(true);
        c.setReferenceContrat(s.getReference());
        lifecycleService.createContractFromBridge(c, callerId);

        intern.setUserId(userId);
        intern.setUpdatedBy(callerId);
        intern.setUpdatedAt(OffsetDateTime.now());
        internRepo.save(intern);
        history.write(intern.getId(), s.getId(), InternshipEvent.INTERN_UPDATED,
                "Profil collaborateur créé (" + email + ") — contrat Stage conventionné du "
                        + s.getStartDate() + " au " + s.effectiveEndDate(), callerId);
        log.info("Intern {} → user {} / profile {} (STAGE contract)", internId, userId, profile.getId());
        return mapper.dossier(internId);
    }

    private String school(Intern i) {
        if (i.getSchoolValueId() != null) return lookups.listLabels(List.of(i.getSchoolValueId())).get(i.getSchoolValueId());
        return i.getSchoolLabel();
    }
}
