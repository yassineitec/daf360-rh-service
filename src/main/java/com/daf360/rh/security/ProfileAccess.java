package com.daf360.rh.security;

import com.daf360.rh.domain.EmployeeProfile;
import com.daf360.rh.repository.EmployeeProfileRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.Set;

/**
 * Who may READ each section of an employee's dossier — the single source of truth.
 *
 * <p>Every section has its own read code, and the codes that let someone WRITE a section
 * also let them read it (so a role holding {@code HR_UPDATE_PROFILE} needs none of the
 * {@code RH_VIEW_*} codes). Where noted, the employee may always read their OWN dossier,
 * which is what the shell's self-service relies on.
 *
 * <p>Used from {@code @PreAuthorize} as {@code @profileAccess.canReadX(#profileId, authentication)}
 * and from services for field masking. The rh-frontend mirrors these lists in
 * {@code modules/profiles/profile-access.ts} — change both together.
 */
@Component("profileAccess")
@RequiredArgsConstructor
public class ProfileAccess {

    // ── Read codes (V142) ────────────────────────────────────────────────────
    public static final String VIEW_PROFILES           = "RH_VIEW_PROFILES";
    public static final String VIEW_PROFILE_SENSITIVE  = "RH_VIEW_PROFILE_SENSITIVE";
    public static final String VIEW_EMPLOYEE_DOCUMENTS = "RH_VIEW_EMPLOYEE_DOCUMENTS";
    public static final String VIEW_IT_ASSETS          = "RH_VIEW_IT_ASSETS";
    /** Valider / Refuser a filed piece of the Documents tab — its own code since review RH-002. */
    public static final String VALIDATE_EMPLOYEE_DOCUMENTS = "RH_VALIDATE_EMPLOYEE_DOCUMENTS";

    /** Codes that edit the dossier itself — each one implies reading it. */
    private static final Set<String> PROFILE_WRITE = Set.of(
            "HR_CREATE_PROFILE", "HR_UPDATE_PROFILE", "HR_ARCHIVE_PROFILE",
            "HR_ADMIN_ROLES", "ADMIN_ROLES");

    /**
     * Payroll codes that work on ONE employee's pay — the engine-results « Détails » card
     * reads the profile. Their sensitive fields stay masked (not in {@link #SENSITIVE}).
     */
    private static final Set<String> PAYROLL_INDIVIDUAL = Set.of(
            "PAYROLL_VIEW_INDIVIDUAL", "PAYROLL_VIEW_RESULTS", "PAYROLL_RUN_ENGINE",
            "PAYROLL_VIEW_EMPLOYEE_CONFIG", "PAYROLL_MANAGE_EMPLOYEE_CONFIG", "PAYROLL_SUPER_ADMIN");

    /**
     * Personal data of the dossier (identity, contact, emergency contact — the Emploi and
     * Contact tabs). Unchanged by review RH-002, so every screen that read them still does;
     * the extra codes of {@link #DETAIL} get these fields masked (see canReadPersonal).
     */
    static final Set<String> PROFILE = union(Set.of(VIEW_PROFILES), PROFILE_WRITE, PAYROLL_INDIVIDUAL);

    /** Contrats tab (review RH-002): the contract codes only. */
    static final Set<String> CONTRACTS = Set.of(
            "RH_VIEW_CONTRACTS", "RH_CREATE_CONTRACT", "RH_MANAGE_LIFECYCLE", "RH_VALIDATE_TRIAL_PERIOD",
            "RH_REQUEST_CDI_CONVERSION");

    /** Matériel IT tab (review RH-002): the IT codes only. */
    static final Set<String> IT_ASSETS = Set.of(VIEW_IT_ASSETS, "RH_MANAGE_IT_ASSETS", "IT_PROVISIONING");

    /**
     * Opening the dossier (GET /profiles/{id}) — review RH-002: every code one of the page's
     * sections or actions uses, so a holder of a single section code (IT, contracts, pay,
     * documents…) can reach that section. Its personal fields stay masked unless the caller is
     * also in {@link #PROFILE}. ADMIN_ROLES no longer opens a dossier.
     * Mirror: PROFILE_ACCESS.DETAIL in the rh-frontend (+ the payroll codes, whose screens read it).
     */
    static final Set<String> DETAIL = union(
            minus(PROFILE, "ADMIN_ROLES"),
            Set.of(VIEW_PROFILE_SENSITIVE, VIEW_EMPLOYEE_DOCUMENTS, VALIDATE_EMPLOYEE_DOCUMENTS,
                   "RH_VALIDATE_CDI_CONVERSION", "RH_ARBITRATE_CDI_CONVERSION",
                   "RH_MANAGE_OFFBOARDING", "ADMIN_REGIMES"),
            CONTRACTS, IT_ASSETS);

    /**
     * The directory (name, grade, department, entity, status) — also the employee picker of
     * the congé settlement, the offboarding wizard and every payroll screen, so those
     * screens' own codes open it. Any {@code PAYROLL_*} code counts (see {@link #canReadDirectory}).
     * Since 2026-12-10 also every {@link #DETAIL} code: the « Profils » list is how a holder of a
     * single section code (IT, contracts, documents…) finds the dossier it may open.
     */
    static final Set<String> DIRECTORY = union(PROFILE, DETAIL, Set.of("SETTLE_LEAVES", "RH_MANAGE_OFFBOARDING"));

    /*
     * SENSITIVE, CNSS and SALARY are the EXCEPTION to "a write code implies reading" (decision
     * 2026-12-01): editing a dossier no longer shows its salaries or its sensitive data. Only
     * the explicit read codes do — so RH editors keep their job (edit, onboard, archive)
     * without seeing pay, bank or identity data.
     */

    /**
     * Bancaire tab + national id, passport, IBAN, tax id, the sensitive document types (CIN,
     * passport, RIB, CNSS, tax form, titre de séjour) and the Historique documents (payslips).
     * RH_VIEW_PROFILE_SENSITIVE only. VIEW_CANDIDATES and the write codes deliberately absent.
     */
    static final Set<String> SENSITIVE = Set.of(VIEW_PROFILE_SENSITIVE);

    /** CNSS number + affiliation date: same readers as the other sensitive fields. */
    static final Set<String> CNSS = SENSITIVE;

    /**
     * Net salaries carried on the profile (salaireNetCandidat, salaireNetRh): the Rémunération
     * readers only.
     */
    static final Set<String> SALARY = Set.of(
            "PAYROLL_VIEW_EMPLOYEE_CONFIG", "PAYROLL_MANAGE_EMPLOYEE_CONFIG");

    /**
     * Documents tab — the non-sensitive pieces. Sensitive TYPES inside it need
     * {@link #SENSITIVE} too (see {@link #SENSITIVE_DOCUMENT_TYPES}); the Historique documents
     * (SharePoint dossier, payslips included) needs {@link #SENSITIVE}.
     */
    static final Set<String> DOCUMENTS = Set.of(VIEW_EMPLOYEE_DOCUMENTS, "HR_UPDATE_PROFILE");

    /**
     * Opening a filed piece and the « Présents sur SharePoint uniquement » block — review
     * RH-002: the documents read code only (the employee still opens their own).
     */
    static final Set<String> DOCUMENT_FILES = Set.of(VIEW_EMPLOYEE_DOCUMENTS);

    /** « Activité » (profile change log) — the dossier's editors. */
    static final Set<String> HISTORY = Set.of(
            "HR_UPDATE_PROFILE", "HR_CREATE_PROFILE", "HR_ADMIN_ROLES", "ADMIN_ROLES");

    /** Photo upload — the dossier's editors. */
    static final Set<String> PHOTO_WRITE = HISTORY;

    /** Leave balances shown on the profile: the profile readers plus the leave desks. */
    static final Set<String> LEAVE_BALANCES = union(PROFILE,
            Set.of("GET_EMPLOYEES_LEAVES", "GET_GLOBAL_LEAVES", "SETTLE_LEAVES", "RESPONSE_LEAVE"));

    /** Document types that carry identity / bank / social-security data. */
    public static final Set<String> SENSITIVE_DOCUMENT_TYPES = Set.of(
            "ID_CARD", "PASSPORT", "RESIDENCE_PERMIT", "RIB", "CNSS", "TAX_FORM");

    private final EmployeeProfileRepository profileRepository;
    private final TenantService tenantService;

    // ── Checks (owner = the employee the dossier belongs to) ─────────────────

    public boolean canReadDirectory(Authentication auth) {
        return hasAny(auth, DIRECTORY) || hasPrefix(auth, "PAYROLL_");
    }

    public boolean canReadProfile(Long profileId, Authentication auth) {
        return hasAny(auth, DETAIL) || isOwner(profileId, auth);
    }

    /** Identity / contact / emergency fields of a dossier the caller may open (review RH-002). */
    public boolean canReadPersonal(EmployeeProfile profile, Authentication auth) {
        return hasAny(auth, PROFILE)
                || (profile != null && isUser(profile.getUserId(), auth));
    }

    /** Same rule by id — the personal regimes listed on the Emploi tab. */
    public boolean canReadPersonal(Long profileId, Authentication auth) {
        return hasAny(auth, PROFILE) || isOwner(profileId, auth);
    }

    /** Salary amounts outside the profile itself (contract log) — no owner rule, an RH tool. */
    public boolean canReadSalary(Authentication auth) {
        return hasAny(auth, SALARY);
    }

    /** A filed piece's bytes, and the SharePoint folder of a type (review RH-002). */
    public boolean canOpenDocumentFiles(Long profileId, Authentication auth) {
        return hasAny(auth, DOCUMENT_FILES) || isOwner(profileId, auth);
    }

    public boolean canReadSensitive(Long profileId, Authentication auth) {
        return hasAny(auth, SENSITIVE) || isOwner(profileId, auth);
    }

    /** Same rule, when the caller already holds the entity (no extra query). */
    public boolean canReadSensitive(EmployeeProfile profile, Authentication auth) {
        return hasAny(auth, SENSITIVE)
                || (profile != null && isUser(profile.getUserId(), auth));
    }

    /**
     * The employee's own record, read without the sensitive right: bank and social numbers
     * go out masked and are revealed with the document PIN (PinProtectedFields, 2026-12-11).
     */
    public boolean isPinProtected(EmployeeProfile profile, Authentication auth) {
        return profile != null && isUser(profile.getUserId(), auth) && !hasAny(auth, SENSITIVE);
    }

    public boolean canReadCnss(EmployeeProfile profile, Authentication auth) {
        return hasAny(auth, CNSS)
                || (profile != null && isUser(profile.getUserId(), auth));
    }

    public boolean canReadSalary(EmployeeProfile profile, Authentication auth) {
        return hasAny(auth, SALARY)
                || (profile != null && isUser(profile.getUserId(), auth));
    }

    /**
     * The whole SharePoint dossier (Historique documents): it holds the payroll tree, i.e.
     * every payslip — salary data, so the sensitive rule, not the documents one.
     */
    public boolean canReadDocumentHistory(Long profileId, Authentication auth) {
        return canReadSensitive(profileId, auth);
    }

    /** Opening one document of {@code type}: a sensitive type needs the sensitive rule. */
    public boolean canReadDocumentType(Long profileId, String type, Authentication auth) {
        if (type != null && SENSITIVE_DOCUMENT_TYPES.contains(type.trim().toUpperCase())) {
            return canReadSensitive(profileId, auth);
        }
        return canReadDocuments(profileId, auth);
    }

    public boolean canReadDocuments(Long profileId, Authentication auth) {
        return hasAny(auth, DOCUMENTS) || isOwner(profileId, auth);
    }

    /** Permission only — the dossier view of contracts is an RH tool, not self-service. */
    public boolean canReadContracts(Authentication auth) {
        return hasAny(auth, CONTRACTS);
    }

    /**
     * READ of one dossier's contract log: the contract readers, or the employee themself —
     * the shell's « Mon profil » › Contrats tab (2026-12-10). Writes stay permission-only.
     */
    public boolean canReadOwnContracts(Long profileId, Authentication auth) {
        return hasAny(auth, CONTRACTS) || isOwner(profileId, auth);
    }

    /** Permission only, like {@link #canReadContracts}. */
    public boolean canReadItAssets(Authentication auth) {
        return hasAny(auth, IT_ASSETS);
    }

    /** Matériel IT read for the shell's « Mon profil » (2026-12-10): RH readers or the employee. */
    public boolean canReadOwnItAssets(Long profileId, Authentication auth) {
        return hasAny(auth, IT_ASSETS) || isOwner(profileId, auth);
    }

    /** « Activité » of a dossier: its RH editors, or the employee reading their own (2026-12-10). */
    public boolean canReadHistory(Long profileId, Authentication auth) {
        return hasAny(auth, HISTORY) || isOwner(profileId, auth);
    }

    /** Is the caller the employee this dossier belongs to? (masking decisions in services) */
    public boolean isOwnProfile(Long profileId, Authentication auth) {
        return isOwner(profileId, auth);
    }

    /**
     * Photo upload: the RH editors only. The employee proposes a new picture through a
     * « Mise à jour photo de profil » request instead (CHANGEMENT_PHOTO, 2026-12-14).
     */
    public boolean canUpdatePhoto(Long profileId, Authentication auth) {
        return hasAny(auth, PHOTO_WRITE);
    }

    public boolean canReadLeaveBalances(Long profileId, Authentication auth) {
        return hasAny(auth, LEAVE_BALANCES) || isOwner(profileId, auth);
    }

    /**
     * Review RH-015: the onboarding wizard sends the photo and the RIB right after /complete
     * created the profile. HR_ONBOARDING may do it on a profile that came from a candidate
     * (onboarded) of one of the caller's entities — nothing else of the dossier.
     */
    public boolean canUploadOnboardingFile(Long profileId, Authentication auth) {
        if (!hasAny(auth, Set.of("HR_ONBOARDING")) || profileId == null) return false;
        return profileRepository.findById(profileId)
                .filter(p -> p.getCandidateId() != null)
                .map(p -> {
                    var scope = tenantService.getPaysScope();
                    return scope.unfiltered()
                            || (p.getPaysId() != null && scope.paysIds().contains(p.getPaysId()));
                })
                .orElse(false);
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private boolean isOwner(Long profileId, Authentication auth) {
        Long me = userId(auth);
        if (me == null || profileId == null) return false;
        return profileRepository.findById(profileId)
                .map(p -> Objects.equals(p.getUserId(), me))
                .orElse(false);
    }

    private static boolean isUser(Long userId, Authentication auth) {
        Long me = userId(auth);
        return me != null && me.equals(userId);
    }

    private static Long userId(Authentication auth) {
        if (auth == null || auth.getPrincipal() == null) return null;
        try { return Long.valueOf(auth.getPrincipal().toString()); }
        catch (NumberFormatException e) { return null; }
    }

    private static boolean hasAny(Authentication auth, Set<String> codes) {
        if (auth == null || !auth.isAuthenticated()) return false;
        for (GrantedAuthority a : auth.getAuthorities()) {
            if (codes.contains(a.getAuthority())) return true;
        }
        return false;
    }

    private static boolean hasPrefix(Authentication auth, String prefix) {
        if (auth == null || !auth.isAuthenticated()) return false;
        for (GrantedAuthority a : auth.getAuthorities()) {
            String code = a.getAuthority();
            if (code != null && code.startsWith(prefix)) return true;
        }
        return false;
    }

    private static Set<String> minus(Set<String> set, String code) {
        java.util.Set<String> out = new java.util.HashSet<>(set);
        out.remove(code);
        return Set.copyOf(out);
    }

    @SafeVarargs
    private static Set<String> union(Set<String>... sets) {
        java.util.Set<String> all = new java.util.HashSet<>();
        for (Set<String> s : sets) all.addAll(s);
        return Set.copyOf(all);
    }
}
