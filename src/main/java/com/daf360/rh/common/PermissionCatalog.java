package com.daf360.rh.common;

import java.util.*;

public final class PermissionCatalog {
    private PermissionCatalog() {}

    // ── Consultation ──────────────────────────────────────────────────────────
    /** Opens the Accueil RH page (/rh/accueil) and its birthdays (2026-12-11, V151). */
    public static final String VIEW_DASHBOARD          = "VIEW_DASHBOARD";
    public static final String VIEW_CANDIDATES         = "VIEW_CANDIDATES";
    public static final String VIEW_WORKFLOW           = "VIEW_WORKFLOW";
    public static final String VIEW_NOTIFICATIONS      = "VIEW_NOTIFICATIONS";

    // ── Événements ────────────────────────────────────────────────────────────
    public static final String MANAGE_EVENTS           = "MANAGE_EVENTS";

    // ── Utilisateurs ─────────────────────────────────────────────────────────
    public static final String CREATE_USER             = "CREATE_USER";
    public static final String GET_USERS               = "GET_USERS";
    public static final String UPDATE_USER             = "UPDATE_USER";
    public static final String DELETE_USER             = "DELETE_USER";

    // ── Pays ─────────────────────────────────────────────────────────────────
    public static final String GET_PAYS                = "GET_PAYS";
    public static final String CREATE_PAYS             = "CREATE_PAYS";
    public static final String UPDATE_PAYS             = "UPDATE_PAYS";
    public static final String DELETE_PAYS             = "DELETE_PAYS";

    // ── Jours fériés ─────────────────────────────────────────────────────────
    public static final String GET_HOLIDAYS            = "GET_HOLIDAYS";
    public static final String CREATE_HOLIDAY          = "CREATE_HOLIDAY";
    public static final String UPDATE_HOLIDAY          = "UPDATE_HOLIDAY";
    public static final String DELETE_HOLIDAY          = "DELETE_HOLIDAY";

    // ── Rôles & Permissions ───────────────────────────────────────────────────
    public static final String GET_PERMISSIONS         = "GET_PERMISSIONS";
    public static final String GET_ROLES               = "GET_ROLES";
    public static final String CREATE_ROLE             = "CREATE_ROLE";
    public static final String UPDATE_ROLE             = "UPDATE_ROLE";
    public static final String DELETE_ROLE             = "DELETE_ROLE";

    // ── Congés ───────────────────────────────────────────────────────────────
    public static final String GET_LEAVES              = "GET_LEAVES";
    public static final String ADD_LEAVE               = "ADD_LEAVE";
    public static final String RESPONSE_LEAVE          = "RESPONSE_LEAVE";
    public static final String GET_GLOBAL_LEAVES       = "GET_GLOBAL_LEAVES";
    public static final String SETTLE_LEAVES           = "SETTLE_LEAVES";
    /* Carried over with the congé module from the timesheet application (2026-09-28). The
       five above were already declared here; these four govern the screens that had no RH
       equivalent — the team history, the country-wide statistics, bulk approval and archive.
       Codes unchanged so a role already holding them in the timesheet keeps working. */
    public static final String GET_EMPLOYEES_LEAVES    = "GET_EMPLOYEES_LEAVES";
    public static final String GET_HR_STATS            = "GET_HR_STATS";
    public static final String BULK_APPROVE_LEAVES     = "BULK_APPROVE_LEAVES";
    public static final String DELETE_LEAVE            = "DELETE_LEAVE";
    /* Modifying or cancelling a congé that is ALREADY VALIDATED — its own two-stage workflow
       (responsable then RH for a modification, RH alone for an annulation), so its own codes.
       Carried over unchanged from the timesheet with the congé module's second wave
       (2026-10-01); seeded and granted by implication in V111. */
    public static final String REQUEST_LEAVE_MODIFICATION   = "REQUEST_LEAVE_MODIFICATION";
    public static final String RESPOND_MODIFICATION_MANAGER = "RESPOND_MODIFICATION_MANAGER";
    public static final String RESPOND_MODIFICATION_HR      = "RESPOND_MODIFICATION_HR";
    public static final String GET_LEAVE_MODIFICATIONS      = "GET_LEAVE_MODIFICATIONS";
    /* Administering the leave-type catalogue: the screen that decides what a congé IS.
       Separate from DELETE_LEAVE, which is about one request. */
    public static final String CREATE_ABSENCE_TYPE     = "CREATE_ABSENCE_TYPE";
    public static final String GET_CATEGORIES          = "GET_CATEGORIES";
    public static final String CREATE_CATEGORY         = "CREATE_CATEGORY";
    public static final String UPDATE_CATEGORY         = "UPDATE_CATEGORY";
    public static final String DELETE_CATEGORY         = "DELETE_CATEGORY";

    // ── Timesheets (TSR) ──────────────────────────────────────────────────────
    public static final String GET_TSR                 = "GET_TSR";
    public static final String CREATE_TSR              = "CREATE_TSR";
    public static final String RESPOND_TSR             = "RESPOND_TSR";
    public static final String GET_GLOBAL_TSR          = "GET_GLOBAL_TSR";
    /* The rest of the timesheet module's codes (2026-10-20). They existed only in the
       timesheet's own role tables, so no CORE360 role could hold them and the pages they gate
       were unreachable from the platform token. Codes unchanged, so a role already holding them
       in the timesheet keeps working. All are timesheet-only — the shell excludes them from
       its RH link test. */
    public static final String DELETE_TSR              = "DELETE_TSR";
    public static final String GET_EMPLOYEES_TSR       = "GET_EMPLOYEES_TSR";
    public static final String GET_TSR_AFFAIRE         = "GET_TSR_AFFAIRE";

    // ── Timesheet — pilotage ──────────────────────────────────────────────────
    public static final String VIEW_PRODUCTIVITY_DASHBOARD = "VIEW_PRODUCTIVITY_DASHBOARD";
    public static final String VIEW_ATTENDANCE_DASHBOARD   = "VIEW_ATTENDANCE_DASHBOARD";
    /* The timesheet's employees page — NOT the RH employee directory, despite the name. */
    public static final String GET_EMPLOYEES           = "GET_EMPLOYEES";
    public static final String GET_ASSIGNMENTS         = "GET_ASSIGNMENTS";
    public static final String ASSIGN_USER_AFFAIRE     = "ASSIGN_USER_AFFAIRE";
    public static final String VIEW_AUDIT_LOG          = "VIEW_AUDIT_LOG";

    // ── Module RH ────────────────────────────────────────────────────────────
    public static final String HR_CREATE_PROFILE       = "HR_CREATE_PROFILE";
    public static final String HR_UPDATE_PROFILE       = "HR_UPDATE_PROFILE";
    public static final String HR_ARCHIVE_PROFILE      = "HR_ARCHIVE_PROFILE";
    public static final String HR_ONBOARDING           = "HR_ONBOARDING";
    public static final String HR_ADMIN_ROLES          = "HR_ADMIN_ROLES";
    public static final String CREATE_CANDIDATE        = "CREATE_CANDIDATE";
    public static final String EDIT_CANDIDATE          = "EDIT_CANDIDATE";
    public static final String ACCEPT_REJECT_CANDIDATE = "ACCEPT_REJECT_CANDIDATE";
    public static final String RH_HIRE_CANDIDATE       = "RH_HIRE_CANDIDATE";
    /** Upload the monthly multi-page payslip PDF, match each page to an employee by the
     * external payroll software's matricule, and file the split-out single-page PDFs into
     * SharePoint (see PayslipBatchService). Separate from HR_UPDATE_PROFILE: touches every
     * employee's salary document in one action, not one profile at a time. */
    public static final String RH_MANAGE_PAYSLIPS      = "RH_MANAGE_PAYSLIPS";
    public static final String RH_VIEW_RECRUITMENT_DEMAND   = "RH_VIEW_RECRUITMENT_DEMAND";
    public static final String RH_CREATE_RECRUITMENT_DEMAND = "RH_CREATE_RECRUITMENT_DEMAND";
    public static final String RH_APPROVE_RECRUITMENT_DEMAND= "RH_APPROVE_RECRUITMENT_DEMAND";
    public static final String APPROVE_HIRING_COST          = "APPROVE_HIRING_COST";
    /**
     * Read codes of the salarié dossier, one per section (V142). The codes that WRITE a
     * section also read it — the full lists live in security.ProfileAccess.
     */
    public static final String RH_VIEW_PROFILES             = "RH_VIEW_PROFILES";
    public static final String RH_VIEW_PROFILE_SENSITIVE    = "RH_VIEW_PROFILE_SENSITIVE";
    public static final String RH_VIEW_EMPLOYEE_DOCUMENTS   = "RH_VIEW_EMPLOYEE_DOCUMENTS";
    /** Valider / Refuser a filed piece of the Documents tab (permissions review RH-002, V144). */
    public static final String RH_VALIDATE_EMPLOYEE_DOCUMENTS = "RH_VALIDATE_EMPLOYEE_DOCUMENTS";

    /**
     * Second approval of a self-service request (bank details): a different person from the first
     * approver, who also reads the values. Granted again by V167.
     */
    public static final String RH_APPROVE_SENSITIVE_REQUESTS = "RH_APPROVE_SENSITIVE_REQUESTS";

    // ── Entretiens (V37) ──────────────────────────────────────────────────────
    public static final String RH_ADMIN_INTERVIEW_TYPES     = "RH_ADMIN_INTERVIEW_TYPES";
    public static final String RH_MANAGE_INTERVIEWS         = "RH_MANAGE_INTERVIEWS";
    /**
     * Interview PVs (V132). Writing a PV is NOT a permission: it belongs to whoever sits on
     * the interview's panel, RH code or not. These two cover the RH side — reading every
     * PV of a candidate, and turning them into the PASS / FAIL decision that lets the
     * candidature move on.
     */
    public static final String RH_VALIDATE_INTERVIEW        = "RH_VALIDATE_INTERVIEW";
    public static final String RH_VIEW_INTERVIEW_REPORTS    = "RH_VIEW_INTERVIEW_REPORTS";

    // ── Employee Lifecycle Engine (V32) ───────────────────────────────────────
    public static final String RH_VIEW_CONTRACTS            = "RH_VIEW_CONTRACTS";
    public static final String RH_CREATE_CONTRACT           = "RH_CREATE_CONTRACT";
    public static final String RH_MANAGE_LIFECYCLE          = "RH_MANAGE_LIFECYCLE";
    public static final String RH_VALIDATE_TRIAL_PERIOD     = "RH_VALIDATE_TRIAL_PERIOD";
    public static final String RH_MANAGE_ALERTS             = "RH_MANAGE_ALERTS";
    public static final String RH_MANAGE_OFFBOARDING           = "RH_MANAGE_OFFBOARDING";
    public static final String RH_VALIDATE_OFFBOARDING         = "RH_VALIDATE_OFFBOARDING";
    public static final String RH_COMPLETE_OFFBOARDING_TASK    = "RH_COMPLETE_OFFBOARDING_TASK";
    public static final String RH_CONDUCT_EXIT_INTERVIEW       = "RH_CONDUCT_EXIT_INTERVIEW";
    public static final String RH_SUSPEND_PROFILE              = "RH_SUSPEND_PROFILE";
    /**
     * CIVP → CDI conversion (V119), modelled as roles rather than names: who files the
     * request, the technical &amp; salary validator, and the escalation level that decides an
     * escalated request. RH (RH_MANAGE_LIFECYCLE) is notified and carries out the conversion.
     */
    public static final String RH_REQUEST_CDI_CONVERSION       = "RH_REQUEST_CDI_CONVERSION";
    public static final String RH_VALIDATE_CDI_CONVERSION      = "RH_VALIDATE_CDI_CONVERSION";
    public static final String RH_ARBITRATE_CDI_CONVERSION     = "RH_ARBITRATE_CDI_CONVERSION";
    /**
     * Per-stage rights on the offboarding wizard (V58). Stages 1, 2, 5 and 7 are RH
     * and reuse the four codes above; these three let the departments that OWN stages
     * 3, 4 and 6 act on them without handing out RH_MANAGE_OFFBOARDING.
     */
    public static final String RH_OFFBOARDING_STAGE_HANDOVER   = "RH_OFFBOARDING_STAGE_HANDOVER";
    public static final String RH_OFFBOARDING_STAGE_IT         = "RH_OFFBOARDING_STAGE_IT";
    public static final String RH_OFFBOARDING_STAGE_PAYROLL    = "RH_OFFBOARDING_STAGE_PAYROLL";

    // ── Missions (ordres de mission & billeterie) ─────────────────────────────
    /**
     * A manager plans missions for their OWN team — the role-descendant check lives in
     * MissionService, this code only says "may plan missions at all". Being an un-prefixed
     * RH code, it is also what makes the RH module appear in the shell navbar.
     */
    public static final String RH_CREATE_MISSION            = "RH_CREATE_MISSION";
    /** « Frais des missions » : lignes de dépense, justificatifs, soumission à la finance (V155). */
    public static final String RH_MANAGE_MISSION_BILLETERIE = "RH_MANAGE_MISSION_BILLETERIE";
    /** Consulter ses missions personnelles = celles qu'on a créées (V155, §2.2). */
    public static final String RH_VIEW_MISSIONS             = "RH_VIEW_MISSIONS";
    /** Consulter toutes les missions du périmètre pays du rôle (mode ALL = toutes) — V154. */
    public static final String RH_VIEW_ALL_MISSIONS         = "RH_VIEW_ALL_MISSIONS";
    /** Modifier une mission (V155). */
    public static final String RH_EDIT_MISSION              = "RH_EDIT_MISSION";
    /** Valider une mission en attente (V155). */
    public static final String RH_VALIDATE_MISSION          = "RH_VALIDATE_MISSION";
    /** Refuser une mission en attente, motif obligatoire (V155). */
    public static final String RH_REFUSE_MISSION            = "RH_REFUSE_MISSION";
    /** Reporter une mission (nouvelles dates + motif) — V155. */
    public static final String RH_POSTPONE_MISSION          = "RH_POSTPONE_MISSION";

    // ── Stages (V156) ─────────────────────────────────────────────────────────
    /** Consulter les stagiaires, stages, documents, planning et tableau de bord du périmètre pays du rôle. */
    public static final String RH_VIEW_INTERNS              = "RH_VIEW_INTERNS";
    /** Créer / modifier les dossiers et les stages, statuts manuels, clôture, appréciation RH, archivage, documents. */
    public static final String RH_MANAGE_INTERNS            = "RH_MANAGE_INTERNS";
    /** Supprimer un document d'un dossier stagiaire (§4.3 « selon les droits »). */
    public static final String RH_DELETE_INTERN_DOCUMENTS   = "RH_DELETE_INTERN_DOCUMENTS";
    /** Saisir la date effective de fin d'un stage (§4.5 : RH ou Responsable RH). */
    public static final String RH_SET_INTERNSHIP_END_DATE   = "RH_SET_INTERNSHIP_END_DATE";
    /** Planifier, ajouter, annuler et resynchroniser les réunions de suivi encadrant (Teams) — V157. */
    public static final String RH_MANAGE_INTERN_MEETINGS    = "RH_MANAGE_INTERN_MEETINGS";

    // ── Temps de travail (régimes & pauses) ───────────────────────────────────
    public static final String ADMIN_REGIMES           = "ADMIN_REGIMES";
    public static final String ADMIN_BREAKS            = "ADMIN_BREAKS";

    // ── Module IT ────────────────────────────────────────────────────────────
    public static final String IT_PROVISIONING         = "IT_PROVISIONING";
    /**
     * Equipment ledger (V76) — assign / correct / close a line on a profile's "Matériel IT"
     * tab. Separate from IT_PROVISIONING because the ledger keeps moving long after the
     * hire: IT hands the hardware over, RH keeps the record straight. READ is not its own
     * code — the tab reuses the profile-edit authorities (see ItAssetAssignmentController).
     */
    public static final String RH_MANAGE_IT_ASSETS     = "RH_MANAGE_IT_ASSETS";
    /** Read side of the "Matériel IT" tab (V142) — RH_MANAGE_IT_ASSETS also reads it. */
    public static final String RH_VIEW_IT_ASSETS       = "RH_VIEW_IT_ASSETS";

    // ── Administration ────────────────────────────────────────────────────────
    public static final String ADMIN_ROLES             = "ADMIN_ROLES";
    public static final String ADMIN_LISTS             = "ADMIN_LISTS";
    public static final String ADMIN_EVENTS            = "ADMIN_EVENTS";
    public static final String ADMIN_NOTIFICATIONS     = "ADMIN_NOTIFICATIONS";
    /**
     * Cross-country override for admin screens that otherwise default to the caller's own
     * pays (Jours fériés "Ajouter", Gestion de pause filter): pick any country instead of
     * only the one you're logged in under. Kept separate from HR_ADMIN_ROLES so it can be
     * withheld from admins who only manage their own country's data.
     */
    public static final String RH_SUPER_ADMIN          = "RH_SUPER_ADMIN";

    /**
     * Configure SharePoint document paths, and browse the site's folder tree to pick them.
     *
     * <p>Its own code rather than reusing HR_ADMIN_ROLES: whoever holds this can enumerate
     * every employee folder on the HR site through the folder browser, which is a different
     * capability from editing roles even though the same people happen to hold both today.
     */
    public static final String ADMIN_SHAREPOINT        = "ADMIN_SHAREPOINT";

    /**
     * « Voir en tant que » (V143): a TECHNICAL account (Users.is_employee = 0) borrows another
     * role's permissions to see the platform as that role. Enforced by the portal
     * (ViewAsService), always on the account's real role. Useless on a person's account.
     */
    public static final String ADMIN_VIEW_AS_ROLE      = "ADMIN_VIEW_AS_ROLE";

    /**
     * Permissions review RH-050: three /rh/admin cards that hung on HR_ADMIN_ROLES (the role
     * administration code) or on the profile-edit codes get their own code.
     * <ul>
     *   <li>« Maquettes documents » — every /api/hr/admin/document-templates endpoint (they had
     *       no permission check at all: any signed-in user could render a template with
     *       another employee's salary in it);</li>
     *   <li>« Assistant &amp; FAQ » — writing the help questions (HelpFaqService);</li>
     *   <li>« Journal d'audit » — reading the RH audit timeline (AuditController).</li>
     * </ul>
     */
    public static final String RH_ADMIN_DOCUMENT_TEMPLATES = "RH_ADMIN_DOCUMENT_TEMPLATES";
    public static final String RH_ADMIN_HELP_FAQ           = "RH_ADMIN_HELP_FAQ";
    public static final String RH_VIEW_AUDIT_LOG           = "RH_VIEW_AUDIT_LOG";

    // ── Module Payroll (must stay in sync with daf360-payroll-service PermissionCatalog) ─
    public static final String PAYROLL_RUN_SIMULATION              = "PAYROLL_RUN_SIMULATION";
    public static final String PAYROLL_VIEW_INDIVIDUAL             = "PAYROLL_VIEW_INDIVIDUAL";
    public static final String PAYROLL_APPROVE_PARAMSET            = "PAYROLL_APPROVE_PARAMSET";
    public static final String PAYROLL_RUN_CALIBRATION             = "PAYROLL_RUN_CALIBRATION";
    public static final String PAYROLL_EXPORT_BUDGET               = "PAYROLL_EXPORT_BUDGET";
    public static final String PAYROLL_IMPORT_PARTNER              = "PAYROLL_IMPORT_PARTNER";
    public static final String PAYROLL_VIEW_AGGREGATE              = "PAYROLL_VIEW_AGGREGATE";
    public static final String PAYROLL_APPROVE_PARAMSET_FAST_TRACK = "PAYROLL_APPROVE_PARAMSET_FAST_TRACK";
    public static final String PAYROLL_VIEW_PARAMSET               = "PAYROLL_VIEW_PARAMSET";
    public static final String PAYROLL_UPLOAD_ACTUAL               = "PAYROLL_UPLOAD_ACTUAL";
    public static final String PAYROLL_SUPER_ADMIN                 = "PAYROLL_SUPER_ADMIN";
    public static final String PAYROLL_RUN_ENGINE                  = "PAYROLL_RUN_ENGINE";
    public static final String PAYROLL_VIEW_RESULTS                = "PAYROLL_VIEW_RESULTS";
    public static final String PAYROLL_MANAGE_RUBRIQUES            = "PAYROLL_MANAGE_RUBRIQUES";
    public static final String PAYROLL_MANAGE_COUNTRIES            = "PAYROLL_MANAGE_COUNTRIES";
    public static final String PAYROLL_IMPORT_CALIBRATION          = "PAYROLL_IMPORT_CALIBRATION";
    public static final String PAYROLL_VIEW_EMPLOYEE_CONFIG        = "PAYROLL_VIEW_EMPLOYEE_CONFIG";
    public static final String PAYROLL_MANAGE_EMPLOYEE_CONFIG      = "PAYROLL_MANAGE_EMPLOYEE_CONFIG";
    /** Salary advances (payroll V25): payout, monthly deductions, follow-up, per-country rules. */
    public static final String PAYROLL_MANAGE_SALARY_ADVANCES      = "PAYROLL_MANAGE_SALARY_ADVANCES";
    /** Monthly payroll closing (payroll V46): close a month, set the closing calendar. */
    public static final String PAYROLL_CLOSE_PERIOD                = "PAYROLL_CLOSE_PERIOD";
    /** Reopen a closed payroll month — reason required, kept in history. */
    public static final String PAYROLL_REOPEN_PERIOD               = "PAYROLL_REOPEN_PERIOD";
    /** Write payroll inputs (leaves, autorisations, primes, advances) after the country's input deadline — never on a closed month. */
    public static final String PAYROLL_BYPASS_INPUT_DEADLINE       = "PAYROLL_BYPASS_INPUT_DEADLINE";

    // ── Groups for catalog API ────────────────────────────────────────────────
    public record PermGroup(String label, List<String> codes) {}

    public static final List<PermGroup> GROUPS = List.of(
        new PermGroup("Consultation",        List.of(VIEW_DASHBOARD, VIEW_CANDIDATES, VIEW_WORKFLOW, VIEW_NOTIFICATIONS)),
        new PermGroup("Événements",          List.of(MANAGE_EVENTS, ADMIN_EVENTS)),
        new PermGroup("Utilisateurs",        List.of(GET_USERS, CREATE_USER, UPDATE_USER, DELETE_USER)),
        new PermGroup("Pays",                List.of(GET_PAYS, CREATE_PAYS, UPDATE_PAYS, DELETE_PAYS)),
        new PermGroup("Jours fériés",        List.of(GET_HOLIDAYS, CREATE_HOLIDAY, UPDATE_HOLIDAY, DELETE_HOLIDAY)),
        new PermGroup("Rôles & Permissions", List.of(GET_PERMISSIONS, GET_ROLES, CREATE_ROLE, UPDATE_ROLE, DELETE_ROLE, HR_ADMIN_ROLES)),
        new PermGroup("Congés",              List.of(GET_LEAVES, ADD_LEAVE, RESPONSE_LEAVE, GET_GLOBAL_LEAVES, SETTLE_LEAVES,
                                                     GET_EMPLOYEES_LEAVES, GET_HR_STATS, BULK_APPROVE_LEAVES, DELETE_LEAVE,
                                                     CREATE_ABSENCE_TYPE)),
        new PermGroup("Modifications de congé",
                                             List.of(REQUEST_LEAVE_MODIFICATION, RESPOND_MODIFICATION_MANAGER,
                                                     RESPOND_MODIFICATION_HR, GET_LEAVE_MODIFICATIONS)),
        new PermGroup("Catégories",          List.of(GET_CATEGORIES, CREATE_CATEGORY, UPDATE_CATEGORY, DELETE_CATEGORY)),
        new PermGroup("Timesheets",          List.of(GET_TSR, CREATE_TSR, RESPOND_TSR, GET_GLOBAL_TSR,
                                                     DELETE_TSR, GET_EMPLOYEES_TSR, GET_TSR_AFFAIRE)),
        new PermGroup("Timesheet — pilotage", List.of(VIEW_PRODUCTIVITY_DASHBOARD, VIEW_ATTENDANCE_DASHBOARD,
                                                     GET_EMPLOYEES, GET_ASSIGNMENTS, ASSIGN_USER_AFFAIRE,
                                                     VIEW_AUDIT_LOG)),
        new PermGroup("Dossier salarié (lecture)",
                                             List.of(RH_VIEW_PROFILES, RH_VIEW_PROFILE_SENSITIVE, RH_VIEW_EMPLOYEE_DOCUMENTS)),
        new PermGroup("Dossier salarié (documents)",
                                             List.of(RH_VALIDATE_EMPLOYEE_DOCUMENTS)),
        new PermGroup("Module RH",           List.of(HR_CREATE_PROFILE, HR_UPDATE_PROFILE, HR_ARCHIVE_PROFILE, HR_ONBOARDING, CREATE_CANDIDATE, EDIT_CANDIDATE, ACCEPT_REJECT_CANDIDATE, RH_VIEW_RECRUITMENT_DEMAND, RH_CREATE_RECRUITMENT_DEMAND, RH_APPROVE_RECRUITMENT_DEMAND, RH_HIRE_CANDIDATE, APPROVE_HIRING_COST, RH_MANAGE_PAYSLIPS, RH_APPROVE_SENSITIVE_REQUESTS)),
        new PermGroup("Cycle de vie",        List.of(RH_VIEW_CONTRACTS, RH_CREATE_CONTRACT, RH_MANAGE_LIFECYCLE, RH_VALIDATE_TRIAL_PERIOD, RH_MANAGE_ALERTS, RH_MANAGE_OFFBOARDING, RH_VALIDATE_OFFBOARDING, RH_COMPLETE_OFFBOARDING_TASK, RH_CONDUCT_EXIT_INTERVIEW, RH_OFFBOARDING_STAGE_HANDOVER, RH_OFFBOARDING_STAGE_IT, RH_OFFBOARDING_STAGE_PAYROLL, RH_SUSPEND_PROFILE,
                                                     RH_REQUEST_CDI_CONVERSION, RH_VALIDATE_CDI_CONVERSION, RH_ARBITRATE_CDI_CONVERSION)),
        new PermGroup("Entretiens",          List.of(RH_ADMIN_INTERVIEW_TYPES, RH_MANAGE_INTERVIEWS,
                                                     RH_VALIDATE_INTERVIEW, RH_VIEW_INTERVIEW_REPORTS)),
        // FACT_APPROVE_MISSION_COST is the third code of this process but it is NOT listed
        // here: FACT_* codes belong to the facturation catalog (FactPermissionCatalog), and
        // duplicating it would make it show up twice in role administration.
        new PermGroup("Missions",            List.of(RH_CREATE_MISSION, RH_VIEW_MISSIONS, RH_VIEW_ALL_MISSIONS,
                                                     RH_EDIT_MISSION, RH_VALIDATE_MISSION, RH_REFUSE_MISSION,
                                                     RH_POSTPONE_MISSION, RH_MANAGE_MISSION_BILLETERIE)),
        new PermGroup("Stages",              List.of(RH_VIEW_INTERNS, RH_MANAGE_INTERNS,
                                                     RH_DELETE_INTERN_DOCUMENTS, RH_SET_INTERNSHIP_END_DATE,
                                                     RH_MANAGE_INTERN_MEETINGS)),
        new PermGroup("Temps de travail",    List.of(ADMIN_REGIMES, ADMIN_BREAKS)),
        new PermGroup("Module IT",           List.of(IT_PROVISIONING, RH_VIEW_IT_ASSETS, RH_MANAGE_IT_ASSETS)),
        new PermGroup("Administration",      List.of(ADMIN_LISTS, ADMIN_NOTIFICATIONS, ADMIN_ROLES, ADMIN_SHAREPOINT, ADMIN_VIEW_AS_ROLE,
                                                     RH_ADMIN_DOCUMENT_TEMPLATES, RH_ADMIN_HELP_FAQ, RH_VIEW_AUDIT_LOG)),
        new PermGroup("Module Payroll",      List.of(
            PAYROLL_RUN_SIMULATION, PAYROLL_VIEW_INDIVIDUAL,
            PAYROLL_APPROVE_PARAMSET, PAYROLL_APPROVE_PARAMSET_FAST_TRACK,
            PAYROLL_RUN_CALIBRATION, PAYROLL_IMPORT_CALIBRATION,
            PAYROLL_EXPORT_BUDGET, PAYROLL_IMPORT_PARTNER,
            PAYROLL_VIEW_AGGREGATE, PAYROLL_VIEW_PARAMSET,
            PAYROLL_UPLOAD_ACTUAL, PAYROLL_SUPER_ADMIN,
            PAYROLL_RUN_ENGINE, PAYROLL_VIEW_RESULTS,
            PAYROLL_MANAGE_RUBRIQUES, PAYROLL_MANAGE_COUNTRIES,
            PAYROLL_VIEW_EMPLOYEE_CONFIG, PAYROLL_MANAGE_EMPLOYEE_CONFIG,
            PAYROLL_MANAGE_SALARY_ADVANCES,
            PAYROLL_CLOSE_PERIOD, PAYROLL_REOPEN_PERIOD,
            PAYROLL_BYPASS_INPUT_DEADLINE
        ))
    );

    public static final Set<String> ALL_CODES;
    static {
        ALL_CODES = new LinkedHashSet<>();
        GROUPS.forEach(g -> ALL_CODES.addAll(g.codes()));
    }
}
