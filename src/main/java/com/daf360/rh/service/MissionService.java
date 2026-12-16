package com.daf360.rh.service;

import com.daf360.rh.common.PermissionCatalog;
import com.daf360.rh.domain.Mission;
import com.daf360.rh.domain.enums.MissionExpenseStatus;
import com.daf360.rh.domain.enums.MissionScope;
import com.daf360.rh.domain.enums.MissionStatus;
import com.daf360.rh.dto.mission.*;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.history.HistorySupport;
import com.daf360.rh.mission.MissionAccess;
import com.daf360.rh.mission.MissionChangeTracker;
import com.daf360.rh.mission.MissionHistoryWriter;
import com.daf360.rh.mission.MissionMapper;
import com.daf360.rh.notification.NotificationEntityType;
import com.daf360.rh.notification.NotificationRoutingService;
import com.daf360.rh.notification.RoutingContext;
import com.daf360.rh.repository.MissionRepository;
import com.daf360.rh.security.TenantService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Cycle de vie d'une mission (spécification v3, §3–§4, §7, RG01–RG13) : création, décision RH
 * (valider / refuser / reporter), modification tracée, clôture automatique, lecture
 * Self-Service. Les frais sont dans {@link MissionExpenseService}.
 *
 * Deux contrôles vivent ici et non dans {@code @PreAuthorize}, parce qu'ils ont besoin de la
 * ligne : le périmètre + le droit d'action ({@link MissionAccess}), et « pour qui peut-on
 * planifier » ({@link #assertInScope} : un collaborateur actif d'un pays du rôle).
 * Pas de contrôle à quatre yeux sur la décision RH (décision 2026-12-16) : le créateur peut valider.
 */
@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class MissionService {

    private static final DateTimeFormatter DATE_FR = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private final MissionRepository          missionRepo;
    private final MissionHistoryWriter       history;
    private final MissionAccess              access;
    private final MissionChangeTracker       tracker;
    private final MissionMapper              mapper;
    private final TenantService              tenantService;
    private final JdbcTemplate               jdbcTemplate;
    private final NotificationRoutingService notificationRoutingService;

    // ── Création ──────────────────────────────────────────────────────────────

    /**
     * The people the caller may plan a mission for: every active employee of the countries
     * their role covers (« Périmètre pays »), whatever their place in the org chart. The
     * caller themselves is left out.
     */
    @Transactional(readOnly = true)
    public List<MissionEligibleEmployeeDto> eligibleEmployees(Long callerId) {
        String sql = """
                SELECT u.id, u.fullName, COALESCE(u.email, u.username) AS email,
                       r.frenchName AS role_name, u.pays_id
                FROM Users u
                LEFT JOIN Roles r ON r.id = u.role_id
                WHERE u.isActive = 1
                  AND u.is_employee = 1
                  AND u.id <> ?
                """ + HistorySupport.paysFilter(tenantService.getPaysScope(), "u.pays_id") + """

                ORDER BY u.fullName
                """;
        return jdbcTemplate.query(sql, (rs, rn) -> new MissionEligibleEmployeeDto(
                rs.getLong("id"),
                rs.getString("fullName"),
                rs.getString("email"),
                rs.getString("role_name"),
                rs.getObject("pays_id", Long.class)
        ), callerId);
    }

    public MissionDto create(CreateMissionRequest req, Long callerId) {
        assertInScope(callerId, req.getEmployeeUserId());
        assertPeriod(req.getStartDate(), req.getEndDate());
        assertDestination(req.getScope(), req.getDestinationPaysId(), req.getCountryLabel());
        assertNoOverlap(req.getEmployeeUserId(), req.getStartDate(), req.getEndDate(), null);

        Mission m = Mission.builder()
                .paysId(paysIdOf(req.getEmployeeUserId()))
                .employeeUserId(req.getEmployeeUserId())
                .createdBy(callerId)
                .title(req.getTitle().trim())
                .details(trimToNull(req.getDetails()))
                .startDate(req.getStartDate())
                .endDate(req.getEndDate())
                .scope(req.getScope())
                .destinationPaysId(req.getDestinationPaysId())
                .countryLabel(trimToNull(req.getCountryLabel()))
                .city(req.getCity().trim())
                .status(MissionStatus.PENDING_VALIDATION)
                .build();
        Mission saved = missionRepo.save(m);
        history.mission(saved, null, MissionStatus.PENDING_VALIDATION, callerId, "Mission créée");
        return mapper.toDto(saved, false);
    }

    // ── Lecture RH ────────────────────────────────────────────────────────────

    /**
     * « Gestion des missions » / « Historique des missions » : le périmètre de l'appelant
     * (RH_VIEW_ALL_MISSIONS = pays du rôle × drapeaux ; sinon missions qu'il a créées), puis les
     * filtres en mémoire.
     */
    @Transactional(readOnly = true)
    public List<MissionDto> list(MissionFilter f, Long callerId) {
        return mapper.toDtos(visible(f, callerId));
    }

    /** Calendrier RH : mêmes règles que {@link #list}, missions qui chevauchent [from, to]. */
    @Transactional(readOnly = true)
    public List<MissionCalendarEventDto> calendar(MissionFilter f, Long callerId) {
        List<Mission> rows = new ArrayList<>(visible(f, callerId));
        rows.sort(Comparator.comparing(Mission::getStartDate));
        return mapper.toEvents(rows);
    }

    /**
     * Detail. RH : périmètre de consultation ; « Frais des missions » : pays du rôle ; finance
     * seule : pays du rôle ET frais soumis ou validés (RG03). Sinon la mission « n'existe pas » (404).
     */
    @Transactional(readOnly = true)
    public MissionDto getById(Long id, Long callerId) {
        Mission m = load(id);
        if (!access.canSee(m, callerId) && !access.canReadAsDesk(m)) throw MissionAccess.notFound(m);
        return mapper.toDto(m, true);
    }

    // ── Modification et décisions RH ─────────────────────────────────────────

    /**
    * Modifier (RH_EDIT_MISSION) : tout en attente de validation ; une mission validée garde
    * son collaborateur et ses dates (passer par « Reporter »). Chaque champ modifié est tracé.
    */
    public MissionDto update(Long id, CreateMissionRequest req, Long callerId) {
        Mission m = load(id);
        access.require(m, callerId, PermissionCatalog.RH_EDIT_MISSION);
        if (m.getStatus() != MissionStatus.PENDING_VALIDATION && m.getStatus() != MissionStatus.VALIDATED) {
            throw new AppException(ErrorCode.MISSION_INVALID_TRANSITION,
                    "Mission non modifiable au statut " + m.getStatus());
        }
        if (m.getStatus() == MissionStatus.VALIDATED
                && (!Objects.equals(m.getStartDate(), req.getStartDate())
                    || !Objects.equals(m.getEndDate(), req.getEndDate())
                    || !Objects.equals(m.getEmployeeUserId(), req.getEmployeeUserId()))) {
            throw new AppException(ErrorCode.MISSION_INVALID_TRANSITION,
                    "Mission validée : utilisez « Reporter » pour changer les dates ; le collaborateur ne change plus");
        }
        boolean employeeChanged = !Objects.equals(m.getEmployeeUserId(), req.getEmployeeUserId());
        if (employeeChanged) assertInScope(callerId, req.getEmployeeUserId());
        assertPeriod(req.getStartDate(), req.getEndDate());
        assertDestination(req.getScope(), req.getDestinationPaysId(), req.getCountryLabel());
        assertNoOverlap(req.getEmployeeUserId(), req.getStartDate(), req.getEndDate(), m.getId());

        MissionChangeTracker.Snapshot before = tracker.snapshot(m);
        if (employeeChanged) {
            m.setEmployeeUserId(req.getEmployeeUserId());
            m.setPaysId(paysIdOf(req.getEmployeeUserId()));
        }
        m.setTitle(req.getTitle().trim());
        m.setDetails(trimToNull(req.getDetails()));
        m.setStartDate(req.getStartDate());
        m.setEndDate(req.getEndDate());
        m.setScope(req.getScope());
        m.setDestinationPaysId(req.getDestinationPaysId());
        m.setCountryLabel(trimToNull(req.getCountryLabel()));
        m.setCity(req.getCity().trim());
        m.setUpdatedAt(OffsetDateTime.now());
        Mission saved = missionRepo.save(m);
        tracker.record(before, saved, callerId);
        return mapper.toDto(saved, true);
    }

    /** Valider (RH_VALIDATE_MISSION) : PENDING_VALIDATION → VALIDATED, le collaborateur est notifié (RG06, RG09). */
    public MissionDto validate(Long id, Long callerId) {
        Mission m = load(id);
        access.require(m, callerId, PermissionCatalog.RH_VALIDATE_MISSION);
        requireStatus(m, MissionStatus.PENDING_VALIDATION);
        m.setStatus(MissionStatus.VALIDATED);
        stampDecision(m, callerId, null);
        Mission saved = missionRepo.save(m);
        history.mission(saved, MissionStatus.PENDING_VALIDATION, MissionStatus.VALIDATED, callerId, "Mission validée");
        notifyValidated(saved, callerId);
        return mapper.toDto(saved, true);
    }

    /**
     * Refuser (RH_REFUSE_MISSION) : PENDING_VALIDATION → REFUSED, motif obligatoire. Bloqué si les
     * frais sont déjà validés par la finance (cas d'une mission validée puis reportée) ; des frais
     * en brouillon restent en base, verrouillés (une mission refusée n'accepte plus de frais).
     */
    public MissionDto refuse(Long id, String reason, Long callerId) {
        Mission m = load(id);
        access.require(m, callerId, PermissionCatalog.RH_REFUSE_MISSION);
        requireStatus(m, MissionStatus.PENDING_VALIDATION);
        assertReason(reason, "Motif de refus obligatoire");
        if (m.getExpenseStatus() == MissionExpenseStatus.FINANCE_VALIDATED) {
            // RG01: a refused mission carries no expenses, and finance already accepted these.
            throw new AppException(ErrorCode.MISSION_INVALID_TRANSITION,
                    "Frais déjà validés par la finance : revalidez la mission ou modifiez d'abord les frais");
        }
        m.setStatus(MissionStatus.REFUSED);
        stampDecision(m, callerId, reason.trim());
        Mission saved = missionRepo.save(m);
        history.mission(saved, MissionStatus.PENDING_VALIDATION, MissionStatus.REFUSED, callerId,
                "Mission refusée — " + reason.trim());
        return mapper.toDto(saved, true);
    }

    /**
     * Reporter (RH_POSTPONE_MISSION) : nouvelles dates + motif, la mission repasse en attente de
     * validation. Des frais en attente de validation financière sortent de la file finance
     * (retour en brouillon) ; des frais validés financièrement restent tels quels.
     */
    public MissionDto postpone(Long id, PostponeMissionRequest req, Long callerId) {
        Mission m = load(id);
        access.require(m, callerId, PermissionCatalog.RH_POSTPONE_MISSION);
        if (m.getStatus() != MissionStatus.PENDING_VALIDATION && m.getStatus() != MissionStatus.VALIDATED) {
            throw new AppException(ErrorCode.MISSION_INVALID_TRANSITION, "Report impossible au statut " + m.getStatus());
        }
        assertReason(req.getReason(), "Motif de report obligatoire");
        assertPeriod(req.getStartDate(), req.getEndDate());
        assertNoOverlap(m.getEmployeeUserId(), req.getStartDate(), req.getEndDate(), m.getId());

        MissionStatus from = m.getStatus();
        MissionChangeTracker.Snapshot before = tracker.snapshot(m);
        m.setStartDate(req.getStartDate());
        m.setEndDate(req.getEndDate());
        m.setStatus(MissionStatus.PENDING_VALIDATION);
        // The postponement is the latest RH decision: « décidée par » must not show a stale validation.
        stampDecision(m, callerId, req.getReason().trim());
        m.setUpdatedAt(OffsetDateTime.now());
        if (m.getExpenseStatus() == MissionExpenseStatus.PENDING_FINANCE) {
            m.setExpenseStatus(MissionExpenseStatus.DRAFT);
            history.expenses(m, MissionExpenseStatus.PENDING_FINANCE, MissionExpenseStatus.DRAFT, callerId,
                    "Frais retirés de la validation financière : mission reportée");
        }
        Mission saved = missionRepo.save(m);
        tracker.record(before, saved, callerId);
        history.mission(saved, from, MissionStatus.PENDING_VALIDATION, callerId,
                "Mission reportée — " + req.getReason().trim());
        return mapper.toDto(saved, true);
    }

    // ── Collaborateur (Self-Service, lecture seule) ─────────────────────────────

    @Transactional(readOnly = true)
    public List<MissionDto> listMine(Long callerId) {
        return mapper.toDtos(missionRepo.findVisibleToEmployee(callerId)).stream()
                .map(MissionMapper::toEmployeeView).toList();
    }

    /** The employee's own mission, only once validated or completed (§7); anything else is 404. */
    @Transactional(readOnly = true)
    public MissionDto getForEmployee(Long id, Long callerId) {
        Mission m = load(id);
        if (!Objects.equals(m.getEmployeeUserId(), callerId) || m.getStatus() == null || !m.getStatus().acceptsExpenses()) {
            throw MissionAccess.notFound(m);
        }
        // Self-service is read-only and shows the mission, not the money (§7).
        return MissionMapper.toEmployeeView(mapper.toDto(m, false));
    }

    @Transactional(readOnly = true)
    public List<MissionCalendarEventDto> myCalendar(Long callerId, LocalDate from, LocalDate to) {
        return mapper.toEvents(missionRepo.findEmployeeCalendar(callerId, from, to));
    }

    // ── Clôture automatique (RG13) ─────────────────────────────────────────────

    /** Appelé par MissionCompletionJob. Retourne le nombre de missions terminées. */
    public int completeFinished(LocalDate today) {
        List<Mission> done = missionRepo.findByStatusAndEndDateBefore(MissionStatus.VALIDATED, today);
        for (Mission m : done) {
            m.setStatus(MissionStatus.COMPLETED);
            missionRepo.save(m);
            history.mission(m, MissionStatus.VALIDATED, MissionStatus.COMPLETED, null,
                    "Terminée automatiquement après la date de retour");
        }
        return done.size();
    }

    // ── Internals ─────────────────────────────────────────────────────────────

    private List<Mission> visible(MissionFilter f, Long callerId) {
        List<Mission> base;
        if (access.seesAllOfScope()) {
            List<Long> paysIds = tenantService.resolvePaysList(f == null ? null : f.paysId());
            base = paysIds == null ? missionRepo.findAllByOrderByStartDateDesc()
                                   : missionRepo.findByPaysIdInOrderByStartDateDesc(paysIds);
        } else {
            base = missionRepo.findByCreatedByOrderByStartDateDesc(callerId);
        }
        return base.stream().filter(m -> matches(m, f)).toList();
    }

    private static boolean matches(Mission m, MissionFilter f) {
        if (f == null) return true;
        if (f.employeeId() != null && !f.employeeId().equals(m.getEmployeeUserId())) return false;
        if (f.scope() != null && f.scope() != m.getScope()) return false;
        if (f.status() != null && !f.status().isEmpty() && !f.status().contains(m.getStatus())) return false;
        if (f.from() != null && m.getEndDate() != null && m.getEndDate().isBefore(f.from())) return false;
        if (f.to() != null && m.getStartDate() != null && m.getStartDate().isAfter(f.to())) return false;
        return true;
    }

    private Mission load(Long id) {
        return missionRepo.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.MISSION_NOT_FOUND, "Mission introuvable : id=" + id));
    }

    private static void requireStatus(Mission m, MissionStatus expected) {
        if (m.getStatus() != expected) {
            throw new AppException(ErrorCode.MISSION_INVALID_TRANSITION, "Action impossible au statut " + m.getStatus());
        }
    }

    private static void stampDecision(Mission m, Long actorId, String reason) {
        m.setDecidedBy(actorId);
        m.setDecidedAt(OffsetDateTime.now());
        m.setDecisionReason(reason);
    }

    /**
     * The employee must be an active employee of a country the caller's role covers. Reuses
     * {@link #eligibleEmployees} so the picker and the set the server accepts cannot drift apart.
     */
    private void assertInScope(Long callerId, Long employeeUserId) {
        boolean allowed = eligibleEmployees(callerId).stream().anyMatch(e -> Objects.equals(e.id(), employeeUserId));
        if (!allowed) {
            throw new AppException(ErrorCode.FORBIDDEN, "Ce collaborateur est hors de votre périmètre pays");
        }
    }

    private static void assertPeriod(LocalDate start, LocalDate end) {
        if (start == null || end == null || end.isBefore(start)) {
            throw new AppException(ErrorCode.MISSION_INVALID_PERIOD,
                    "La date de retour doit être postérieure ou égale à la date de départ");
        }
    }

    /** An international mission has to say WHERE — the city alone is not enough. */
    private static void assertDestination(MissionScope scope, Long destinationPaysId, String countryLabel) {
        if (scope == MissionScope.INTERNATIONAL && destinationPaysId == null && !StringUtils.hasText(countryLabel)) {
            throw new AppException(ErrorCode.MISSION_DESTINATION_REQUIRED,
                    "Précisez le pays de destination pour une mission internationale");
        }
    }

    /** Nobody can be in two places at once (a refused mission blocks nothing). */
    private void assertNoOverlap(Long employeeUserId, LocalDate start, LocalDate end, Long excludeId) {
        List<Mission> clashes = missionRepo.findOverlapping(employeeUserId, start, end,
                excludeId == null ? MissionRepository.NO_EXCLUSION : excludeId);
        if (clashes != null && !clashes.isEmpty()) {
            Mission first = clashes.get(0);
            throw new AppException(ErrorCode.MISSION_OVERLAP,
                    "Cette personne est déjà en mission du " + first.getStartDate()
                            + " au " + first.getEndDate() + " (« " + first.getTitle() + " »)");
        }
    }

    /** Max reason length: the history note (« Mission reportée — » + reason) must fit NVARCHAR(1000). */
    public static final int MAX_REASON = 900;

    private static void assertReason(String notes, String message) {
        if (!StringUtils.hasText(notes)) throw new AppException(ErrorCode.MISSION_REASON_REQUIRED, message);
        if (notes.trim().length() > MAX_REASON) {
            throw new AppException(ErrorCode.MISSION_REASON_TOO_LONG, "Motif trop long (" + MAX_REASON + " caractères maximum)");
        }
    }

    private Long paysIdOf(Long userId) {
        List<Long> found = jdbcTemplate.query("SELECT pays_id FROM Users WHERE id = ?",
                (rs, rn) -> rs.getObject("pays_id", Long.class), userId);
        return found == null || found.isEmpty() ? null : found.get(0);
    }

    private static String trimToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    // ── Notification ──────────────────────────────────────────────────────────

    /**
     * MISSION_APPROVED to the employee, after the commit, at EVERY validation (a postponed then
     * re-validated mission is announced again with its new dates — RG09). Templates and
     * recipients live in the notification routing admin; this only fills the variables.
     */
    private void notifyValidated(Mission m, Long actorId) {
        Set<Long> ids = new LinkedHashSet<>();
        if (m.getEmployeeUserId() != null) ids.add(m.getEmployeeUserId());
        if (actorId != null) ids.add(actorId);
        Map<Long, MissionMapper.UserRow> users = mapper.userRows(ids);
        Map<Long, String> pays = m.getDestinationPaysId() == null ? Map.of()
                : mapper.paysNames(List.of(m.getDestinationPaysId()));
        if (users == null) users = Map.of();
        if (pays == null) pays = Map.of();

        Map<String, String> vars = new HashMap<>();
        vars.put("employeeName", dash(MissionMapper.nameOf(users, m.getEmployeeUserId())));
        vars.put("title",        dash(m.getTitle()));
        vars.put("type",         m.getScope() == MissionScope.INTERNATIONAL ? "Internationale" : "Nationale");
        vars.put("destination",  dash(MissionMapper.destinationLabel(m, pays)));
        vars.put("startDate",    m.getStartDate().format(DATE_FR));
        vars.put("endDate",      m.getEndDate().format(DATE_FR));
        vars.put("duration",     String.valueOf(ChronoUnit.DAYS.between(m.getStartDate(), m.getEndDate()) + 1));
        vars.put("details",      dash(m.getDetails()));
        vars.put("actorName",    dash(MissionMapper.nameOf(users, actorId)));
        notificationRoutingService.dispatchAfterCommit(RoutingContext.builder()
                .eventCode("MISSION_APPROVED")
                .paysId(m.getPaysId())
                .subjectUserId(m.getEmployeeUserId())
                .actorUserId(actorId)
                .entityType(NotificationEntityType.MISSION)
                .entityId(m.getId())
                .link("/self-service")
                .templateVars(vars)
                .build());
    }

    private static String dash(String v) {
        return StringUtils.hasText(v) ? v.trim() : "—";
    }
}
