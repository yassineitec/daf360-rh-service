package com.daf360.rh.service;

import com.daf360.rh.domain.enums.LifecycleStatus;
import com.daf360.rh.common.GenderNormalizer;
import com.daf360.rh.common.PreviewResponse;
import com.daf360.rh.dto.dashboard.*;
import com.daf360.rh.repository.EmployeeProfileRepository;
import com.daf360.rh.security.TenantService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Date;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class DashboardService {

    /*
     * The document types every profile must have on file are chosen by RH, per country
     * (document_types.required_for_completion, V121) — DocumentTypeService#requiredCodes.
     * Same list and same "on file = not deleted, not REJECTED" rule for the per-employee
     * completeness bar and the missing-documents watchlist, so the two can never disagree.
     */

    /**
     * A second code that also fills a required slot. The onboarding wizard files the signed
     * contract as {@code CONTRACT_SIGNED} ({@code OnboardingSideEffects.linkContractDocument}),
     * so checking {@code CONTRACT} alone flagged every wizard-onboarded employee as missing
     * their contract.
     */
    private static final Map<String, String> DOC_TYPE_ALIAS = Map.of("CONTRACT", "CONTRACT_SIGNED");

    /** {@code 'CODE','ALIAS'} — the codes accepted for one required slot, as SQL literals.
     *  Safe to inline: codes are constrained to {@code [A-Z0-9_]} by DocumentTypeService. */
    private static String acceptedDocCodesSql(String docType) {
        return "'" + docType + "','" + DOC_TYPE_ALIAS.getOrDefault(docType, docType) + "'";
    }

    /** Whether {@code onFile} (codes present in a dossier) fills the required slot {@code code}. */
    private static boolean fills(java.util.Set<String> onFile, String code) {
        return onFile.contains(code) || onFile.contains(DOC_TYPE_ALIAS.getOrDefault(code, code));
    }

    /**
     * {@code (VALUES (pays, code, alias), …) AS req(pays_id, doc_type, alias_type)} — every
     * country's required list, to JOIN on {@code ep.pays_id}. Null when nothing is required
     * anywhere in scope (the caller then has nothing to report).
     */
    private String requirementsSql(List<Long> scopedPaysIds) {
        return requirementsSql(scopedPaysIds, false);
    }

    /**
     * Types never reported by the « Tous les documents » view of the pop-up: the alias of
     * CONTRACT (already one slot with it), the departure paperwork — which an employee in
     * service is not supposed to have — and the catch-all OTHER.
     */
    private static final java.util.Set<String> NOT_EXPECTED_IN_SERVICE =
            java.util.Set.of("CONTRACT_SIGNED", "RESIGNATION", "DISCHARGE", "OTHER");

    /**
     * Same as {@link #requirementsSql(List)}, with a 4th column {@code is_required} (1/0).
     *
     * @param scopedPaysIds the countries in scope; {@code null} = every country with a profile
     * @param allTypes false = the country's required list only (card, default);
     *                 true  = every active type of the country, minus {@link #NOT_EXPECTED_IN_SERVICE}
     */
    private String requirementsSql(List<Long> scopedPaysIds, boolean allTypes) {
        List<Long> paysIds = scopedPaysIds != null
                ? scopedPaysIds
                : jdbcTemplate.queryForList(
                        "SELECT DISTINCT pays_id FROM [dbo].[employee_profiles] " +
                        "WHERE deleted = 0 AND pays_id IS NOT NULL", Long.class);
        String rows = paysIds.stream()
                .flatMap(p -> {
                    List<String> required = documentTypeService.requiredCodes(p);
                    List<String> codes = allTypes
                            ? documentTypeService.forPays(p).stream()
                                    .map(com.daf360.rh.service.document.DocumentTypeService.DocumentType::code)
                                    .filter(c -> !NOT_EXPECTED_IN_SERVICE.contains(c) || required.contains(c))
                                    .toList()
                            : required;
                    return codes.stream().map(code -> "(" + p + "," + acceptedDocCodesSql(code) + ","
                            + (required.contains(code) ? 1 : 0) + ")");
                })
                .collect(Collectors.joining(","));
        return rows.isEmpty() ? null : "(VALUES " + rows + ") AS req(pays_id, doc_type, alias_type, is_required) ";
    }

    /**
     * L'EFFECTIF : les trois statuts qui veulent dire « cette personne fait partie de
     * l'équipe ».
     *
     * <p>Les compteurs de cette page ne retenaient qu'{@code ACTIVE}, ce qui était sans
     * conséquence tant qu'aucun code n'écrivait {@code ON_MISSION} ni {@code ON_LEAVE}.
     * Depuis que {@code PresenceStatusJob} les pose chaque matin, un départ en mission
     * faisait sortir la personne de l'effectif, des barres par pays et de la liste des
     * documents manquants — alors qu'elle est simplement en déplacement.
     *
     * <p>Même ensemble que la liste des profils et l'annuaire, à un seul endroit : trois
     * écrans qui répondent « combien sommes-nous ? » doivent répondre pareil.
     */
    private static final List<LifecycleStatus> IN_SERVICE = List.of(
            LifecycleStatus.ACTIVE, LifecycleStatus.ON_LEAVE, LifecycleStatus.ON_MISSION);

    /** Les mêmes trois statuts, en littéraux SQL, pour les requêtes JdbcTemplate. */
    private static final String IN_SERVICE_SQL = "('ACTIVE','ON_LEAVE','ON_MISSION')";

    /**
     * The onboarding wizard's data steps, mapped onto the {@code employee_profiles}
     * columns each step writes. Order matches the frontend's {@code STEPS}, so the
     * dashboard's per-section bars line up with what RH sees in the wizard.
     *
     * <p>Documents are appended as a seventh section from the country's required list
     * ({@code DocumentTypeService#requiredCodes});
     * they live in {@code employee_documents}, not on the profile row.
     *
     * <p>Deliberately <em>not</em> derived from the wizard's own validators: it has
     * none — no step declares required fields — and {@code REQUIRED_DOCUMENT_SLOTS} in
     * {@code OnboardingService} is a list of French display labels for the summary
     * screen, unrelated to {@code document_type}. These column lists are therefore the
     * definition of "filled" for the dashboard, and the place to change it.
     */
    private record OnboardingSection(String key, List<String> columns) {}

    private static final List<OnboardingSection> ONBOARDING_SECTIONS = List.of(
            new OnboardingSection("IDENTITY",  List.of("date_of_birth", "gender", "national_id")),
            new OnboardingSection("CONTRACT",  List.of("hire_date", "contract_type", "grade_id", "department_id")),
            new OnboardingSection("REGIME",    List.of("regime_template_id", "regime_start_date")),
            // personal_phone, not phone: the pro line is filled by RH after activation and
            // is empty for every profile still onboarding — counting it would cap the
            // PERSONAL bar at 3/4 for everyone, permanently.
            new OnboardingSection("PERSONAL",  List.of("cnss_number", "marital_status", "personal_address", "personal_phone")),
            new OnboardingSection("BANK",      List.of("rib", "bank_account_number")),
            new OnboardingSection("EMERGENCY", List.of("emergency_contact_name", "emergency_contact_phone")));

    /** Section key used for the documents bar; not a profile-column section. */
    private static final String DOCUMENTS_SECTION_KEY = "DOCUMENTS";

    private final EmployeeProfileRepository profileRepository;
    private final JdbcTemplate              jdbcTemplate;
    private final TenantService             tenantService;
    private final com.daf360.rh.service.document.DocumentTypeService documentTypeService;

    /**
     * Les pays des cartes de /rh/accueil (les drapeaux cochés dans la navbar). Les pays
     * demandés sont retenus s'ils sont dans le PÉRIMÈTRE DU RÔLE (OWN / LIST / ALL) ; aucun
     * pays demandé (« Tous les pays ») = tout le périmètre. {@code null} = aucun filtre (rôle
     * ALL). Voir {@link TenantService#resolvePaysList}.
     */
    private List<Long> scopePaysIds(List<Long> requestedPaysIds) {
        return tenantService.resolvePaysList(requestedPaysIds);
    }

    /** {@code AND <column> IN (?, …) } pour les pays retenus ; rien quand {@code paysIds} est null. */
    private static String paysIn(String column, List<Long> paysIds) {
        if (paysIds == null) return "";
        return "AND " + column + " IN ("
                + String.join(",", java.util.Collections.nCopies(paysIds.size(), "?")) + ") ";
    }

    /** Ajoute les paramètres de {@link #paysIn}, dans le même ordre. */
    private static void addPays(List<Object> params, List<Long> paysIds) {
        if (paysIds != null) params.addAll(paysIds);
    }

    // ── ① /stats ─────────────────────────────────────────────────────────────

    public DashboardStatsDto getStats(List<Long> requestedPaysIds) {
        LocalDate today      = LocalDate.now();
        LocalDate monthStart = today.withDayOfMonth(1);
        List<Long> paysIds   = scopePaysIds(requestedPaysIds);

        long totalActifs = paysIds != null
                ? profileRepository.countByPaysIdInAndLifecycleStatus(paysIds, LifecycleStatus.ACTIVE)
                : profileRepository.countByLifecycleStatus(LifecycleStatus.ACTIVE);
        long onLeave = paysIds != null
                ? profileRepository.countByPaysIdInAndLifecycleStatus(paysIds, LifecycleStatus.ON_LEAVE)
                : profileRepository.countByLifecycleStatus(LifecycleStatus.ON_LEAVE);

        List<Object> monthParams = new ArrayList<>(List.of(Date.valueOf(monthStart)));
        addPays(monthParams, paysIds);
        Long newThisMonthRaw = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM [dbo].[employee_profiles] " +
                "WHERE hire_date >= ? AND deleted = 0 " + paysIn("pays_id", paysIds),
                Long.class, monthParams.toArray());
        long newThisMonth = newThisMonthRaw != null ? newThisMonthRaw : 0L;

        List<Object> pendingParams = new ArrayList<>();
        addPays(pendingParams, paysIds);
        Long pendingRaw = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM [dbo].[employee_requests] WHERE status = 'SUBMITTED' " +
                paysIn("pays_id", paysIds),
                Long.class, pendingParams.toArray());
        long pendingRequests = pendingRaw != null ? pendingRaw : 0L;

        long contratsARenouveler = paysIds != null
                ? profileRepository.countContractsEndingSoonByPaysIdIn(today, today.plusDays(60), LifecycleStatus.ACTIVE, paysIds)
                : profileRepository.countContractsEndingSoon(today, today.plusDays(60), LifecycleStatus.ACTIVE);

        // Gender percentages — reuse workforce logic (already scoped: resolving twice is a no-op)
        WorkforceStatsDto ws = getWorkforceStats(paysIds);

        return new DashboardStatsDto(
                totalActifs,
                newThisMonth,
                onLeave,
                pendingRequests,
                ws.pctFemmes(),
                ws.pctHommes(),
                0L,           // collaborateursSansManager — no manager concept yet
                contratsARenouveler);
    }

    // ── ② /workforce ─────────────────────────────────────────────────────────

    public WorkforceStatsDto getWorkforceStats(List<Long> requestedPaysIds) {
        return getWorkforceStats(requestedPaysIds, null);
    }

    /**
     * @param departmentId filtre « département » de /rh/accueil : restreint TOUTES les
     *                     cartes d'effectif (total, genre, pays, ingénieurs/projeteurs,
     *                     ancienneté) au même groupe, pour que leurs totaux concordent.
     *                     Ses sous-départements directs ({@code parent_id}) sont inclus.
     *                     {@code null} = pas de filtre.
     */
    public WorkforceStatsDto getWorkforceStats(List<Long> requestedPaysIds, Long departmentId) {
        List<Long> paysIds = scopePaysIds(requestedPaysIds);
        WorkforceFilter filter = workforceFilter(paysIds, departmentId);

        long total;
        List<Object[]> genderRows;
        if (departmentId == null) {
            total = paysIds != null
                    ? profileRepository.countByPaysIdInAndLifecycleStatusIn(paysIds, IN_SERVICE)
                    : profileRepository.countByLifecycleStatusIn(IN_SERVICE);
            genderRows = total == 0 ? List.of() : paysIds != null
                    ? profileRepository.countByGenderAndLifecycleStatusInAndPaysIdIn(IN_SERVICE, paysIds)
                    : profileRepository.countByGenderAndLifecycleStatusIn(IN_SERVICE);
        } else {
            // Les requêtes dérivées du repository ne connaissent pas le département.
            genderRows = jdbcTemplate.query(
                    "SELECT ep.gender, COUNT(*) AS cnt FROM [dbo].[employee_profiles] ep " +
                    filter.where() + "GROUP BY ep.gender",
                    (rs, rowNum) -> new Object[]{ rs.getString("gender"), rs.getLong("cnt") },
                    filter.params());
            total = genderRows.stream().mapToLong(r -> ((Number) r[1]).longValue()).sum();
        }
        if (total == 0) return new WorkforceStatsDto(0, 0, 0, 0, 0.0, 0.0, List.of(), 0, 0, 0.0, 0.0,
                0, 0, 0, 0, 0.0, 0.0, 0.0, WorkforceStatsDto.AgeBreakdown.EMPTY,
                WorkforceStatsDto.AgeBreakdown.EMPTY, Map.of());

        /*
         * La colonne `gender` est du texte libre, sans contrainte en base. Le write-side
         * la normalise ({@link GenderNormalizer}), mais les lignes ecrites avant cette
         * regle — ou par un script SQL — contiennent encore 'Homme', 'M', 'H', 'Masculin'.
         * On applique donc le MEME normalisateur en lecture, et on ADDITIONNE les alias :
         * l'ancien code prenait "MALE" ou, a defaut, "MASCULIN", ce qui affichait 0 %
         * quand la base ne connaissait aucun de ces deux libelles, et perdait les lignes
         * de l'alias non retenu quand les deux coexistaient.
         */
        Map<String, Long> byGender = genderRows.stream()
                .collect(Collectors.toMap(
                        row -> {
                            String code = GenderNormalizer.normalize(
                                    row[0] != null ? row[0].toString() : null);
                            return code != null ? code : "NON_DEFINI";
                        },
                        row -> ((Number) row[1]).longValue(),
                        Long::sum));

        long h = byGender.getOrDefault(GenderNormalizer.MALE,   0L);
        long f = byGender.getOrDefault(GenderNormalizer.FEMALE, 0L);
        long n = Math.max(0L, total - h - f);

        long[] ingProj = getIngenieurProjeteurCounts(filter);
        long ing  = ingProj[0];
        long proj = ingProj[1];
        long ingProjTotal = ing + proj;

        // [juniors, confirmes, seniors, total] — le total inclut les profils sans date
        // d'embauche, comme `total` inclut les genres non définis : les trois % peuvent
        // donc faire moins de 100.
        long[] seniority = getSeniorityCounts(filter);
        long seniorityTotal = seniority[3];

        return new WorkforceStatsDto(
                total, h, f, n,
                Math.round((double) h / total * 1000.0) / 10.0,
                Math.round((double) f / total * 1000.0) / 10.0,
                getHeadcountByCountry(filter),
                ing, proj,
                pct(ing, ingProjTotal),
                pct(proj, ingProjTotal),
                seniority[0], seniority[1], seniority[2],
                Math.max(0L, seniorityTotal - seniority[0] - seniority[1] - seniority[2]),
                pct(seniority[0], seniorityTotal),
                pct(seniority[1], seniorityTotal),
                pct(seniority[2], seniorityTotal),
                getAgeBreakdown(filter, AgeScope.ALL),
                getAgeBreakdown(filter, AgeScope.TECH),
                getGroupAges(filter));
    }

    /** Every clickable tile's age breakdown, keyed as {@link AgeScope#key}. */
    private Map<String, WorkforceStatsDto.AgeBreakdown> getGroupAges(WorkforceFilter filter) {
        Map<String, WorkforceStatsDto.AgeBreakdown> ages = new LinkedHashMap<>();
        for (AgeScope scope : AgeScope.values()) {
            if (scope.key != null) ages.put(scope.key, getAgeBreakdown(filter, scope));
        }
        return ages;
    }

    /** {@code UPPER(TRIM(gender)) IN (…)} over every spelling the normalizer maps to {@code canonical}. */
    private static String genderSql(String canonical) {
        return GenderNormalizer.aliasesOf(canonical).stream()
                .map(a -> "N'" + a.replace("'", "''") + "'")   // constant aliases, quoted defensively
                .sorted()
                .collect(Collectors.joining(", ",
                        "AND UPPER(LTRIM(RTRIM(ep.gender))) IN (", ") "));
    }

    private static final String TECH_GRADE_SQL = "(g.code LIKE 'EN[0-9]%' OR g.code LIKE 'BC[0-9]%')";

    /**
     * Sous-groupe dont {@link #getAgeBreakdown} donne les tranches d'âge, en plus du filtre
     * pays / département. {@code sql} s'ajoute à la clause WHERE ; chacun de ses {@code ?}
     * reçoit la date du jour ({@code todayParams} fois). {@code key} non nul = tuile
     * cliquable de la pop-up, renvoyée dans {@code groupAges}.
     *
     * <p>Chaque groupe reprend la règle de la carte qui le compte : bornes de
     * {@link #getSeniorityCounts}, codes de grade de {@link #getIngenieurProjeteurCounts},
     * alias de {@link GenderNormalizer} — les âges des « Juniors » couvrent donc exactement
     * les juniors affichés sur la tuile.
     */
    private enum AgeScope {
        ALL       (null, "", false, 0),
        TECH      (null, "AND " + TECH_GRADE_SQL + " ", true, 0),
        FEMMES    ("femmes", genderSql(GenderNormalizer.FEMALE), false, 0),
        HOMMES    ("hommes", genderSql(GenderNormalizer.MALE),   false, 0),
        INGENIEURS("ingenieurs", "AND g.code LIKE 'EN[0-9]%' ", true, 0),
        PROJETEURS("projeteurs", "AND g.code LIKE 'BC[0-9]%' ", true, 0),
        AUTRES    ("autres", "AND (g.code IS NULL OR NOT " + TECH_GRADE_SQL + ") ", true, 0),
        JUNIORS   ("juniors", "AND ep.hire_date IS NOT NULL AND DATEADD(year, 5, ep.hire_date) > ? ", false, 1),
        CONFIRMES ("confirmes", "AND DATEADD(year, 5, ep.hire_date) <= ? AND DATEADD(year, 8, ep.hire_date) > ? ", false, 2),
        SENIORS   ("seniors", "AND DATEADD(year, 8, ep.hire_date) <= ? ", false, 1);

        final String  key;
        final String  sql;
        final boolean joinGrades;
        final int     todayParams;

        AgeScope(String key, String sql, boolean joinGrades, int todayParams) {
            this.key = key;
            this.sql = sql;
            this.joinGrades = joinGrades;
            this.todayParams = todayParams;
        }
    }

    /**
     * En dessous de ce nombre de personnes, la répartition par âge n'est pas renvoyée :
     * filtrée sur un petit département, elle permettrait de déduire l'âge de chacun.
     */
    static final int AGE_MIN_GROUP = 5;

    /**
     * Effectif filtré réparti par tranche d'âge, d'après {@code date_of_birth}, en années
     * COMPLÈTES. Même comparaison {@code DATEADD} que {@link #getSeniorityCounts} et pour la
     * même raison : {@code DATEDIFF(year, …)} compte les passages au 1er janvier, si bien
     * qu'une personne née un 31 décembre gagnerait un an le lendemain.
     *
     * @param scope tout l'effectif filtré, ou un sous-groupe : ingénieurs + projeteurs
     *              (mêmes codes de grade que {@link #getIngenieurProjeteurCounts}), ou un
     *              niveau d'ancienneté
     */
    private WorkforceStatsDto.AgeBreakdown getAgeBreakdown(WorkforceFilter filter, AgeScope scope) {
        String sql = "SELECT " +
                     "  SUM(CASE WHEN DATEADD(year, 25, ep.date_of_birth) >  ? THEN 1 ELSE 0 END) AS a1, " +
                     "  SUM(CASE WHEN DATEADD(year, 25, ep.date_of_birth) <= ? AND DATEADD(year, 35, ep.date_of_birth) > ? THEN 1 ELSE 0 END) AS a2, " +
                     "  SUM(CASE WHEN DATEADD(year, 35, ep.date_of_birth) <= ? AND DATEADD(year, 45, ep.date_of_birth) > ? THEN 1 ELSE 0 END) AS a3, " +
                     "  SUM(CASE WHEN DATEADD(year, 45, ep.date_of_birth) <= ? AND DATEADD(year, 55, ep.date_of_birth) > ? THEN 1 ELSE 0 END) AS a4, " +
                     "  SUM(CASE WHEN DATEADD(year, 55, ep.date_of_birth) <= ? THEN 1 ELSE 0 END) AS a5, " +
                     "  SUM(CASE WHEN ep.date_of_birth IS NULL THEN 1 ELSE 0 END) AS nd, " +
                     "  COUNT(*) AS total, " +
                     "  AVG(CAST(DATEDIFF(day, ep.date_of_birth, ?) AS float)) / 365.25 AS avg_age " +
                     "FROM [dbo].[employee_profiles] ep " +
                     (scope.joinGrades ? "LEFT JOIN [dbo].[grades] g ON g.id = ep.grade_id " : "") +
                     filter.where() +
                     scope.sql;

        // Order matters: the 9 dates of the SELECT, then the filter's, then the scope's.
        Date today = Date.valueOf(LocalDate.now());
        List<Object> params = new ArrayList<>(java.util.Collections.nCopies(9, today));
        params.addAll(List.of(filter.params()));
        params.addAll(java.util.Collections.nCopies(scope.todayParams, today));

        return jdbcTemplate.queryForObject(sql,
                (rs, rowNum) -> {
                    long total = rs.getLong("total");
                    if (total < AGE_MIN_GROUP) {
                        return new WorkforceStatsDto.AgeBreakdown(0, 0, 0, 0, 0, 0, total, null, total > 0);
                    }
                    double avg = rs.getDouble("avg_age");   // AVG ignores NULL birth dates
                    Double ageMoyen = rs.wasNull() ? null : Math.round(avg * 10.0) / 10.0;
                    return new WorkforceStatsDto.AgeBreakdown(
                            rs.getLong("a1"), rs.getLong("a2"), rs.getLong("a3"),
                            rs.getLong("a4"), rs.getLong("a5"), rs.getLong("nd"),
                            total, ageMoyen, false);
                },
                params.toArray());
    }

    /** Clause WHERE des cartes d'effectif (alias {@code ep}) et ses paramètres. */
    private record WorkforceFilter(String where, Object[] params) {}

    private static WorkforceFilter workforceFilter(List<Long> paysIds, Long departmentId) {
        StringBuilder where = new StringBuilder(
                "WHERE ep.lifecycle_status IN " + IN_SERVICE_SQL + " AND ep.deleted = 0 ");
        List<Object> params = new ArrayList<>();
        where.append(paysIn("ep.pays_id", paysIds));
        addPays(params, paysIds);
        if (departmentId != null) {
            where.append("AND ep.department_id IN (SELECT dd.id FROM [dbo].[departments] dd " +
                         "WHERE dd.id = ? OR dd.parent_id = ?) ");
            params.add(departmentId);
            params.add(departmentId);
        }
        return new WorkforceFilter(where.toString(), params.toArray());
    }

    /** Pourcentage arrondi à une décimale ; 0 quand il n'y a personne. */
    private static double pct(long part, long total) {
        return total == 0 ? 0.0 : Math.round((double) part / total * 1000.0) / 10.0;
    }

    /**
     * Effectif en service réparti par ancienneté dans l'entreprise, d'après
     * {@code hire_date} — seule donnée d'ancienneté présente sur TOUS les profils
     * ({@code experience_years} n'existe que sur le candidat).
     *
     * <p>Règle métier, en années COMPLÈTES depuis l'embauche :
     * <ul>
     *   <li>moins de 5 ans (moins d'un an inclus, et embauche future) → Junior</li>
     *   <li>5 à 7 ans → Confirmé</li>
     *   <li>8 ans et plus → Senior</li>
     * </ul>
     * Comparé avec {@code DATEADD(year, n, hire_date)} plutôt que {@code DATEDIFF(year, …)} :
     * DATEDIFF compte les passages au 1er janvier, si bien qu'une embauche du 31/12/2021
     * aurait déjà « 5 ans » le 01/01/2026.
     *
     * @return {@code [juniors, confirmes, seniors, total]}
     */
    private long[] getSeniorityCounts(WorkforceFilter filter) {
        String sql = "SELECT " +
                     "  SUM(CASE WHEN ep.hire_date IS NOT NULL AND DATEADD(year, 5, ep.hire_date) > ? THEN 1 ELSE 0 END) AS juniors, " +
                     "  SUM(CASE WHEN DATEADD(year, 5, ep.hire_date) <= ? AND DATEADD(year, 8, ep.hire_date) > ? THEN 1 ELSE 0 END) AS confirmes, " +
                     "  SUM(CASE WHEN DATEADD(year, 8, ep.hire_date) <= ? THEN 1 ELSE 0 END) AS seniors, " +
                     "  COUNT(*) AS total " +
                     "FROM [dbo].[employee_profiles] ep " +
                     filter.where();

        Date today = Date.valueOf(LocalDate.now());
        List<Object> params = new ArrayList<>(List.of(today, today, today, today));
        params.addAll(List.of(filter.params()));

        return jdbcTemplate.queryForObject(sql,
                (rs, rowNum) -> new long[]{
                        rs.getLong("juniors"),     // SUM sur 0 ligne = NULL → getLong = 0
                        rs.getLong("confirmes"),
                        rs.getLong("seniors"),
                        rs.getLong("total") },
                params.toArray());
    }

    /**
     * Effectif en service réparti Ingénieurs / Projeteurs, d'après le code du grade
     * du profil (grille BIM &amp; CAD / Engineering) :
     * <ul>
     *   <li>{@code EN1} … {@code EN8} (Engineering) → Ingénieur</li>
     *   <li>{@code BC1} … {@code BC5} (BIM &amp; CAD, techniciens) → Projeteur</li>
     *   <li>tout autre code, ou pas de grade → compté nulle part</li>
     * </ul>
     * Le {@code [0-9]} après le préfixe évite qu'un code comme « ENGINEER » ou « BCxyz »
     * soit pris pour un grade de la grille.
     *
     * @return {@code [ingenieurs, projeteurs]}
     */
    private long[] getIngenieurProjeteurCounts(WorkforceFilter filter) {
        String sql = "SELECT " +
                     "  SUM(CASE WHEN g.code LIKE 'EN[0-9]%' THEN 1 ELSE 0 END) AS ing, " +
                     "  SUM(CASE WHEN g.code LIKE 'BC[0-9]%' THEN 1 ELSE 0 END) AS proj " +
                     "FROM [dbo].[employee_profiles] ep " +
                     "LEFT JOIN [dbo].[grades] g ON g.id = ep.grade_id " +
                     filter.where();

        Object[] params = filter.params();

        return jdbcTemplate.queryForObject(sql,
                (rs, rowNum) -> new long[]{
                        rs.getLong("ing"),    // SUM sur 0 ligne = NULL → getLong = 0
                        rs.getLong("proj") },
                params);
    }

    /**
     * Active headcount grouped by country, biggest first — the dashboard renders one
     * bar per row. Kept inside /workforce rather than a new endpoint so the dashboard
     * page doesn't pay for an extra round-trip.
     *
     * <p>Counts here use the same `deleted = 0` guard as the rest of this service, so
     * the frontend sizes its bars against the sum of these rows rather than
     * `totalActifs` (which comes from the repository) to stay internally consistent.
     */
    private List<WorkforceStatsDto.CountryHeadcount> getHeadcountByCountry(WorkforceFilter filter) {
        String sql = "SELECT p.id AS pays_id, p.french_label AS pays_label, COUNT(*) AS cnt " +
                     "FROM [dbo].[employee_profiles] ep " +
                     "LEFT JOIN [dbo].[pays] p ON p.id = ep.pays_id " +
                     filter.where() +
                     "GROUP BY p.id, p.french_label " +
                     "ORDER BY cnt DESC, p.french_label ASC";

        Object[] params = filter.params();

        return jdbcTemplate.query(sql,
                (rs, rowNum) -> {
                    long id = rs.getLong("pays_id");
                    return new WorkforceStatsDto.CountryHeadcount(
                            rs.wasNull() ? null : id,
                            rs.getString("pays_label"),
                            rs.getLong("cnt"));
                },
                params);
    }

    // ── ③ /completion ────────────────────────────────────────────────────────

    public ProfileCompletionDto getCompletion(List<Long> requestedPaysIds) {
        List<Long> paysIds = scopePaysIds(requestedPaysIds);
        long done  = paysIds != null
                ? profileRepository.countByPaysIdInAndOnboardingCompletedTrue(paysIds)
                : profileRepository.countByOnboardingCompletedTrue();
        long total = paysIds != null
                ? profileRepository.countByPaysIdIn(paysIds)
                : profileRepository.count();
        long todo  = total - done;
        double rate = total == 0 ? 0.0 : Math.round((double) done / total * 1000.0) / 10.0;
        return new ProfileCompletionDto(rate, done, todo);
    }

    // ── ④ /fin-periode-essai ─────────────────────────────────────────────────

    /** Leaves out the employees whose current contract has not started: no trial is running yet. */
    private static final String CONTRACT_STARTED =
            "  AND NOT EXISTS (SELECT 1 FROM [dbo].[employee_contracts] cc " +
            "                  WHERE cc.id = ep.current_contract_id AND cc.current_status_code = 'RECRUTEMENT') ";

    public PreviewResponse<ProbationAlertDto> getProbationAlerts(int joursMax, List<Long> requestedPaysIds) {
        LocalDate today = LocalDate.now();
        LocalDate limit = today.plusDays(joursMax);
        List<Long> paysIds = scopePaysIds(requestedPaysIds);

        String sql = "SELECT TOP 3 ep.id, u.fullName, ep.photo_url, ep.probation_end_date, " +
                     "       ep.contract_end_date, ep.gender, " +
                     "       d.label_fr AS department_label, r.frenchName AS role_name " +
                     "FROM [dbo].[employee_profiles] ep " +
                     "JOIN [dbo].[Users] u ON u.id = ep.user_id " +
                     "LEFT JOIN [dbo].[departments] d ON d.id = ep.department_id " +
                     "LEFT JOIN [dbo].[Roles] r ON r.id = u.role_id " +
                     "WHERE ep.is_on_probation = 1 " +
                     "  AND ep.probation_end_date >= ? " +
                     "  AND ep.probation_end_date <= ? " +
                     "  AND ep.deleted = 0 " +
                     CONTRACT_STARTED +
                     paysIn("ep.pays_id", paysIds) +
                     "ORDER BY ep.probation_end_date ASC";

        List<Object> params = new ArrayList<>();
        params.add(Date.valueOf(today));
        params.add(Date.valueOf(limit));
        addPays(params, paysIds);

        List<ProbationAlertDto> items = jdbcTemplate.query(sql,
                (rs, rowNum) -> {
                    Date d = rs.getDate("probation_end_date");
                    LocalDate endDate = d != null ? d.toLocalDate() : today;
                    Date ced = rs.getDate("contract_end_date");
                    LocalDate contractEnd = ced != null ? ced.toLocalDate() : null;
                    return new ProbationAlertDto(
                            rs.getLong("id"),
                            rs.getString("fullName"),
                            rs.getString("photo_url"),
                            endDate,
                            ChronoUnit.DAYS.between(today, endDate),
                            contractEnd,
                            rs.getString("department_label"),
                            rs.getString("role_name"),
                            rs.getString("gender"));
                },
                params.toArray());

        String countSql = "SELECT COUNT(*) FROM [dbo].[employee_profiles] ep " +
                          "WHERE ep.is_on_probation = 1 AND ep.probation_end_date >= ? " +
                          "  AND ep.probation_end_date <= ? AND ep.deleted = 0 " +
                          CONTRACT_STARTED +
                          paysIn("ep.pays_id", paysIds);

        long total = items.isEmpty() ? 0L
                : jdbcTemplate.queryForObject(countSql, Long.class, params.toArray());

        return new PreviewResponse<>(items, total);
    }

    // ── ④ bis /fin-contrat ───────────────────────────────────────────────────

    /**
     * Fixed-term contracts ending soon: the active contracts of the Contrats tab, and — for an
     * employee without any active contract row (recorded before the contracts existed) — the end
     * date kept on the profile. A CDI never shows here, even with a leftover end date.
     */
    public PreviewResponse<ContractEndAlertDto> getContractEndAlerts(int joursMax, List<Long> requestedPaysIds) {
        LocalDate today = LocalDate.now();
        LocalDate limit = today.plusDays(joursMax);
        List<Long> paysIds = scopePaysIds(requestedPaysIds);

        String sql = "SELECT TOP 3 ep.id, u.fullName, ep.photo_url, ep.gender, x.end_date, " +
                     "       COALESCE(ctv.value_code, x.type_ref) AS contract_type, " +
                     "       ctv.label_fr AS type_label_fr, ctv.label_en AS type_label_en, " +
                     "       d.label_fr AS department_label, r.frenchName AS role_name, " +
                     "       COUNT(*) OVER () AS total " +
                     "FROM ( " +
                     "  SELECT ec.employee_profile_id AS profile_id, ec.contract_type_code AS type_ref, " +
                     "         ec.date_fin_prevue AS end_date " +
                     "  FROM [dbo].[employee_contracts] ec " +
                     "  WHERE ec.is_active = 1 AND ec.date_fin_prevue >= ? AND ec.date_fin_prevue <= ? " +
                     "  UNION ALL " +
                     "  SELECT p.id, p.contract_type, p.contract_end_date " +
                     "  FROM [dbo].[employee_profiles] p " +
                     "  WHERE p.contract_end_date >= ? AND p.contract_end_date <= ? " +
                     "    AND NOT EXISTS (SELECT 1 FROM [dbo].[employee_contracts] a " +
                     "                    WHERE a.employee_profile_id = p.id AND a.is_active = 1) " +
                     ") x " +
                     "JOIN [dbo].[employee_profiles] ep ON ep.id = x.profile_id " +
                     "JOIN [dbo].[Users] u ON u.id = ep.user_id " +
                     "LEFT JOIN [dbo].[configurable_list_values] ctv ON ctv.id = TRY_CAST(x.type_ref AS BIGINT) " +
                     "LEFT JOIN [dbo].[departments] d ON d.id = ep.department_id " +
                     "LEFT JOIN [dbo].[Roles] r ON r.id = u.role_id " +
                     "WHERE ep.deleted = 0 " +
                     "  AND ep.lifecycle_status IN ('ACTIVE', 'ON_LEAVE', 'ON_MISSION') " +
                     "  AND UPPER(COALESCE(NULLIF(LTRIM(RTRIM(ctv.lifecycle_nature)), ''), ctv.value_code, x.type_ref, '')) <> 'CDI' " +
                     paysIn("ep.pays_id", paysIds) +
                     "ORDER BY x.end_date ASC, ep.id ASC";

        List<Object> params = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            params.add(Date.valueOf(today));
            params.add(Date.valueOf(limit));
        }
        addPays(params, paysIds);

        long[] total = {0L};
        List<ContractEndAlertDto> items = jdbcTemplate.query(sql,
                (rs, rowNum) -> {
                    total[0] = rs.getLong("total");
                    LocalDate end = rs.getDate("end_date").toLocalDate();
                    return new ContractEndAlertDto(
                            rs.getLong("id"),
                            rs.getString("fullName"),
                            rs.getString("photo_url"),
                            rs.getString("contract_type"),
                            rs.getString("type_label_fr"),
                            rs.getString("type_label_en"),
                            end,
                            ChronoUnit.DAYS.between(today, end),
                            rs.getString("department_label"),
                            rs.getString("role_name"),
                            rs.getString("gender"));
                },
                params.toArray());

        return new PreviewResponse<>(items, total[0]);
    }

    // ── ⑤ /anniversaires ─────────────────────────────────────────────────────

    public List<AnniversaireDto> getAnniversaires(int ignored, List<Long> requestedPaysIds) {
        LocalDate today = LocalDate.now();
        List<Long> paysIds = scopePaysIds(requestedPaysIds);

        String sql = "SELECT ep.id, u.fullName, ep.photo_url, ep.date_of_birth " +
                     "FROM [dbo].[employee_profiles] ep " +
                     "JOIN [dbo].[Users] u ON u.id = ep.user_id " +
                     "WHERE ep.date_of_birth IS NOT NULL " +
                     "  AND ep.lifecycle_status = 'ACTIVE' " +
                     "  AND ep.deleted = 0 " +
                     "  AND MONTH(ep.date_of_birth) = MONTH(GETDATE()) " +
                     paysIn("ep.pays_id", paysIds) +
                     "ORDER BY DAY(ep.date_of_birth) ASC";

        List<Object> params = new ArrayList<>();
        addPays(params, paysIds);

        return jdbcTemplate.query(sql,
                (rs, rowNum) -> {
                    Date d = rs.getDate("date_of_birth");
                    LocalDate dob = d != null ? d.toLocalDate() : null;
                    int joursAvant = 0;
                    if (dob != null) {
                        LocalDate next = dob.withYear(today.getYear());
                        if (next.isBefore(today)) next = next.plusYears(1);
                        joursAvant = (int) ChronoUnit.DAYS.between(today, next);
                    }
                    // Day and month only — never the year (review RH-030: the widget is open
                    // to every user, and a full birth date is personal data).
                    return new AnniversaireDto(
                            rs.getLong("id"),
                            rs.getString("fullName"),
                            rs.getString("photo_url"),
                            dob != null ? dob.getMonthValue() : null,
                            dob != null ? dob.getDayOfMonth() : null,
                            joursAvant);
                },
                params.toArray());
    }

    // ── ⑥ /nouveaux-employes ─────────────────────────────────────────────────

    /**
     * A count-of-filled-columns expression for one onboarding section.
     *
     * <p>NULL is the only "not filled" test. An empty-string check would need a
     * per-column type split — several of these columns are dates, ints or FKs, and
     * {@code col = ''} against those errors on SQL Server rather than returning false.
     */
    private static String sectionFilledColumn(OnboardingSection section) {
        return section.columns().stream()
                .map(c -> "CASE WHEN ep." + c + " IS NULL THEN 0 ELSE 1 END")
                .collect(Collectors.joining(" + ", "(", ") AS sec_" + section.key()));
    }

    /** Codes on file (not deleted, not REJECTED) per profile, in one query for the whole page. */
    private Map<Long, java.util.Set<String>> documentsOnFile(List<Long> profileIds) {
        Map<Long, java.util.Set<String>> onFile = new java.util.HashMap<>();
        if (profileIds.isEmpty()) return onFile;
        String in = profileIds.stream().map(String::valueOf).collect(Collectors.joining(","));
        jdbcTemplate.query(
                "SELECT employee_profile_id, document_type FROM [dbo].[employee_documents] " +
                "WHERE employee_profile_id IN (" + in + ") " +
                "  AND is_deleted = 0 AND verification_status <> 'REJECTED'",
                rs -> {
                    onFile.computeIfAbsent(rs.getLong("employee_profile_id"), k -> new java.util.HashSet<>())
                          .add(rs.getString("document_type"));
                });
        return onFile;
    }

    public List<NouvelEmployeDto> getNouveauxEmployes(int limit, List<Long> requestedPaysIds) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        LocalDate threeMonthsAgo = LocalDate.now().minusMonths(3);
        List<Long> paysIds = scopePaysIds(requestedPaysIds);

        String sql = "SELECT ep.id, u.fullName, ep.hire_date, ep.gender, " +
                     com.daf360.rh.lists.ContractTypeRefs.sqlCode("ep", "ctv") + " AS contract_type, " +
                     "       ep.onboarding_completed, " +
                     "       d.label_fr AS department_label, g.label_fr AS grade_label, " +
                     "       disc.label_fr AS discipline_label, p.french_label AS pays_label, " +
                     "       ep.pays_id, " +
                     ONBOARDING_SECTIONS.stream()
                             .map(DashboardService::sectionFilledColumn)
                             .collect(Collectors.joining(", ", "", " ")) +
                     "FROM [dbo].[employee_profiles] ep " +
                     "JOIN [dbo].[Users] u ON u.id = ep.user_id " +
                     "LEFT JOIN [dbo].[departments]  d    ON d.id    = ep.department_id " +
                     "LEFT JOIN [dbo].[grades]        g    ON g.id    = ep.grade_id " +
                     "LEFT JOIN [dbo].[disciplines]   disc ON disc.id = ep.discipline_id " +
                     "LEFT JOIN [dbo].[pays]          p    ON p.id    = ep.pays_id " +
                     com.daf360.rh.lists.ContractTypeRefs.sqlJoin("ep", "ctv") +
                     "WHERE ep.lifecycle_status = 'ACTIVE' " +
                     "  AND ep.deleted = 0 " +
                     "  AND ep.hire_date >= ? " +
                     paysIn("ep.pays_id", paysIds) +
                     "ORDER BY ep.hire_date DESC " +
                     "OFFSET 0 ROWS FETCH NEXT " + safeLimit + " ROWS ONLY";

        List<Object> params = new ArrayList<>();
        params.add(Date.valueOf(threeMonthsAgo));
        addPays(params, paysIds);

        // Two passes: the profile rows, then one documents query for the whole page — the
        // required list is per country now, so it can no longer be a fixed set of columns.
        record Row(long pid, Long paysId, String fullName, Date hireDate, String dept, String grade,
                   String gender, boolean onboardingCompleted, String paysLabel, String discipline,
                   String contractType, List<OnboardingSectionDto> sections) {}
        List<Row> rows = jdbcTemplate.query(sql,
                (rs, rowNum) -> {
                    List<OnboardingSectionDto> sections = new ArrayList<>();
                    for (OnboardingSection section : ONBOARDING_SECTIONS) {
                        sections.add(new OnboardingSectionDto(
                                section.key(),
                                rs.getInt("sec_" + section.key()),
                                section.columns().size()));
                    }
                    long paysRaw = rs.getLong("pays_id");
                    return new Row(rs.getLong("id"), rs.wasNull() ? null : paysRaw,
                            rs.getString("fullName"), rs.getDate("hire_date"),
                            rs.getString("department_label"), rs.getString("grade_label"),
                            rs.getString("gender"), rs.getBoolean("onboarding_completed"),
                            rs.getString("pays_label"), rs.getString("discipline_label"),
                            rs.getString("contract_type"), sections);
                },
                params.toArray());

        Map<Long, java.util.Set<String>> onFile = documentsOnFile(rows.stream().map(Row::pid).toList());
        return rows.stream().map(r -> {
            List<String> required = documentTypeService.requiredCodes(r.paysId());
            java.util.Set<String> present = onFile.getOrDefault(r.pid(), java.util.Set.of());
            List<String> missing = required.stream().filter(c -> !fills(present, c)).toList();

            List<OnboardingSectionDto> sections = new ArrayList<>(r.sections());
            // Documents last: they come from employee_documents, not the profile row.
            sections.add(new OnboardingSectionDto(
                    DOCUMENTS_SECTION_KEY, required.size() - missing.size(), required.size()));

            return new NouvelEmployeDto(
                    r.pid(),
                    r.fullName(),
                    "/api/hr/profiles/" + r.pid() + "/photo",
                    r.hireDate() != null ? r.hireDate().toLocalDate() : null,
                    r.dept(),
                    r.grade(),
                    r.gender(),
                    r.onboardingCompleted(),
                    r.paysLabel(),
                    r.discipline(),
                    r.contractType(),
                    required.size() - missing.size(),
                    required.size(),
                    missing,
                    sections);
        }).toList();
    }

    // ── /missing-documents ────────────────────────────────────────────────────
    // The required doc types of each profile's country (RH's choice, V121)

    public PreviewResponse<MissingDocumentDto> getMissingDocuments(List<Long> requestedPaysIds) {
        return getMissingDocuments(requestedPaysIds, false);
    }

    /** {@code all} = every employee concerned (pop-up « Voir tout »), not the card's top 5. */
    public PreviewResponse<MissingDocumentDto> getMissingDocuments(List<Long> requestedPaysIds, boolean all) {
        return getMissingDocuments(requestedPaysIds, all, false);
    }

    /**
     * @param allTypes false = the country's required documents only (card, default);
     *                 true  = every document type of the country (pop-up filter « Tous les
     *                 documents ») — each item then says which of its missing types are required.
     */
    public PreviewResponse<MissingDocumentDto> getMissingDocuments(List<Long> requestedPaysIds, boolean all,
                                                                   boolean allTypes) {
        List<Long> paysIds = scopePaysIds(requestedPaysIds);
        Object[] params = paysIds != null ? paysIds.toArray() : new Object[0];
        String requirements = requirementsSql(paysIds, allTypes);
        if (requirements == null) return new PreviewResponse<>(List.of(), 0L);
        String fromWhere =
                "FROM [dbo].[employee_profiles] ep " +
                "JOIN [dbo].[Users] u ON u.id = ep.user_id " +
                "JOIN " + requirements + "ON req.pays_id = ep.pays_id " +
                // Même ensemble que l'effectif : un contrat manquant ne cesse pas de
                // manquer parce que la personne est partie en mission ce matin.
                "WHERE ep.lifecycle_status IN " + IN_SERVICE_SQL + " " +
                "  AND ep.deleted = 0 " +
                paysIn("ep.pays_id", paysIds) +
                "  AND NOT EXISTS ( " +
                "    SELECT 1 FROM [dbo].[employee_documents] ed " +
                "    WHERE ed.employee_profile_id = ep.id " +
                "      AND ed.document_type IN (req.doc_type, req.alias_type) " +
                // Soft-deleted (V77) rows stay in the table for the audit trail; they are
                // not on file.
                "      AND ed.is_deleted = 0 " +
                "      AND ed.verification_status <> 'REJECTED' " +
                "  ) ";

        // Count distinct employees (not doc-type rows)
        Long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(DISTINCT ep.id) " + fromWhere, Long.class, params);

        // Flat rows ordered by urgency desc so most-urgent employees come first
        record FlatRow(long pid, long paysId, String fullName, String docType, int months, boolean required) {}
        List<FlatRow> rows = jdbcTemplate.query(
                "SELECT ep.id AS profile_id, ep.pays_id, u.fullName, req.doc_type, req.is_required, " +
                "       DATEDIFF(month, ep.hire_date, GETDATE()) AS months_since_hire " +
                fromWhere +
                // Required types first inside one employee's list.
                "ORDER BY months_since_hire DESC, ep.id ASC, req.is_required DESC",
                (rs, rowNum) -> new FlatRow(
                        rs.getLong("profile_id"),
                        rs.getLong("pays_id"),
                        rs.getString("fullName"),
                        rs.getString("doc_type"),
                        rs.getInt("months_since_hire"),
                        rs.getInt("is_required") == 1),
                params);

        // Group by employee, preserving urgency order; take first 5 employees. Labels come
        // from the country's own vocabulary: the list is configurable, so the card can no
        // longer hold a code → label map of its own.
        LinkedHashMap<Long, MissingDocumentDto> grouped = new LinkedHashMap<>();
        for (FlatRow row : rows) {
            MissingDocumentDto dto = grouped.computeIfAbsent(row.pid(), k -> {
                String urgency = row.months() >= 3 ? "HIGH" : row.months() >= 1 ? "MEDIUM" : "LOW";
                return new MissingDocumentDto(row.pid(), row.fullName(), new ArrayList<>(),
                        new ArrayList<>(), urgency, row.paysId(), new ArrayList<>());
            });
            dto.missingDocs().add(row.docType());
            dto.missingDocRequired().add(row.required());
            dto.missingDocLabels().add(documentTypeService.labelFr(row.paysId(), row.docType()));
        }

        List<MissingDocumentDto> items = grouped.values().stream()
                .limit(all ? Long.MAX_VALUE : 5)
                .collect(Collectors.toList());

        return new PreviewResponse<>(items, total != null ? total : 0L);
    }
}
