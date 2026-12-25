package com.daf360.rh.history;

import com.daf360.rh.domain.enums.RequestStatus;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.repository.EmployeeProfileRepository;
import com.daf360.rh.requests.FieldChange;
import com.daf360.rh.requests.RequestFieldService;
import com.daf360.rh.service.EmployeeRequestService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * « Activité » panel of an employee request (/rh/requests/:id): submission, processing
 * decisions, cancellation (action log), level approvals ({@code request_approvals}) and the
 * documents generated for it ({@code generated_documents}) — who, when, before → after.
 *
 * <p>A request older than its log still shows its submission and its outcome, rebuilt from
 * its own columns ({@code submission_date}, {@code resolution_date}, {@code closure_comment}).
 * Profile values (V167) are shown on the submission (current → requested) and on each approval
 * (before → kept), bank data masked like on the request itself.
 * Same shape as the profile's history ({@link ProfileHistoryService.Entry}).
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class EmployeeRequestActivityService {

    private static final Set<String> FINAL_STATUSES = Set.of(
            "APPROVED", "REJECTED", "RESOLVED", "IN_EXECUTION", "CANCELLED");

    private final JdbcTemplate   jdbc;
    private final HistorySupport support;
    private final EmployeeProfileRepository profileRepo;
    private final RequestFieldService       fieldService;

    private record Req(String status, OffsetDateTime submitted, OffsetDateTime resolved, String closure,
                       String channel, Long requesterUserId, String typeLabel,
                       Long profileId, String fieldChanges, String decision) {}

    public List<ProfileHistoryService.Entry> getActivity(Long requestId, Authentication auth) {
        List<Req> found = jdbc.query("""
                SELECT r.status, r.submission_date, r.resolution_date, r.closure_comment, r.submission_channel,
                       r.employee_profile_id, r.field_changes, r.decision_comment, ep.user_id AS requester, COALESCE(t.display_name_fr, t.type_code) AS type_label
                FROM [dbo].[employee_requests] r
                LEFT JOIN [dbo].[employee_profiles] ep ON ep.id = r.employee_profile_id
                LEFT JOIN [dbo].[request_type_catalog] t ON t.id = r.request_type_id
                WHERE r.id = ?
                """, (rs, i) -> new Req(rs.getString("status"),
                        rs.getObject("submission_date", OffsetDateTime.class),
                        rs.getObject("resolution_date", OffsetDateTime.class),
                        rs.getString("closure_comment"), rs.getString("submission_channel"),
                        nullableLong(rs.getObject("requester")), rs.getString("type_label"),
                        nullableLong(rs.getObject("employee_profile_id")), rs.getString("field_changes"),
                        rs.getString("decision_comment")), requestId);
        if (found.isEmpty()) throw new AppException(ErrorCode.NOT_FOUND, "Demande introuvable: id=" + requestId);
        Req req = found.get(0);
        RequestStatus status = statusOf(req.status());
        String message  = blank(EmployeeRequestService.employeeMessage(status, req.closure(), req.decision()));
        String decision = blank(EmployeeRequestService.decisionComment(status, req.closure(), req.decision()));
        List<FieldChange> fields = FieldChange.parse(req.fieldChanges());
        RequestFieldService.Visibility visibility = fields.isEmpty() || req.profileId() == null
                ? RequestFieldService.Visibility.HIDDEN
                : fieldService.visibility(profileRepo.findById(req.profileId()).orElse(null), auth);
        List<ProfileHistoryService.Change> requested = fields.stream().filter(c -> c.requested() != null)
                .map(c -> change(c.field(), c.submittedBefore(), c.requested(), visibility)).toList();
        List<ProfileHistoryService.Change> kept = fields.stream().filter(c -> c.applied() != null)
                .map(c -> change(c.field(), c.before(), c.applied(), visibility)).toList();

        List<ProfileHistoryService.Entry> out = new ArrayList<>();

        // ── Action log ──
        String uid = support.auditCol("al", "userId", "user_id", "NVARCHAR(50)");
        String et  = support.auditCol("al", "entityType", "entity_type", "NVARCHAR(100)");
        String eid = support.auditCol("al", "entityId", "entity_id", "NVARCHAR(100)");
        String ov  = support.auditCol("al", "oldValue", "old_value", "NVARCHAR(MAX)");
        String nv  = support.auditCol("al", "newValue", "new_value", "NVARCHAR(MAX)");
        List<String> actions = new ArrayList<>();
        List<Object[]> takeOvers = new ArrayList<>();
        jdbc.query("SELECT al.id, al.action, " + uid + " AS actor, " + ov + " AS old_v, " + nv + " AS new_v, al.[timestamp] AS at"
                        + " FROM [dbo].[audit_log] al WHERE " + et + " IN ('EmployeeRequest', 'EMPLOYEE_REQUEST')"
                        + " AND " + eid + " = ?",
                rs -> {
                    String action = rs.getString("action");
                    actions.add(action);
                    String oldV = blank(rs.getString("old_v"));
                    String newV = blank(rs.getString("new_v"));
                    List<ProfileHistoryService.Change> changes = new ArrayList<>();
                    String category;
                    String comment = null;
                    if ("SUBMIT_REQUEST".equals(action)) {
                        category = "DEMANDE";
                        changes.add(new ProfileHistoryService.Change("requestType", null,
                                req.typeLabel() != null ? req.typeLabel() : newV));
                        if (req.channel() != null) changes.add(new ProfileHistoryService.Change("channel", null, req.channel()));
                        changes.addAll(requested);
                        comment = message;
                    } else if (action != null && action.startsWith("PROCESS_REQUEST")) {
                        category = "TRAITEMENT";
                        changes.add(new ProfileHistoryService.Change("status", oldV, newV));
                        if (action.endsWith("APPROVED")) changes.addAll(kept);
                    } else if ("TAKE_CHARGE_REQUEST".equals(action)) {
                        category = "TRAITEMENT";
                        changes.add(new ProfileHistoryService.Change("status", oldV, newV));
                    } else if ("TAKE_OVER_REQUEST".equals(action)) {
                        category = "TRAITEMENT";
                        // From one officer to another: ids in the log, names on screen.
                        takeOvers.add(new Object[]{changes, parseUser(oldV), parseUser(newV)});
                    } else if ("CANCEL_REQUEST".equals(action)) {
                        category = "DEMANDE";
                        changes.add(new ProfileHistoryService.Change("status", oldV, newV));
                    } else {
                        category = "DEMANDE";
                        if (newV != null) comment = newV;
                    }
                    out.add(new ProfileHistoryService.Entry("A-" + rs.getLong("id"), category, action,
                            rs.getObject("at", OffsetDateTime.class), parseUser(rs.getString("actor")), null,
                            null, comment, changes));
                }, String.valueOf(requestId));

        if (!takeOvers.isEmpty()) {
            Set<Long> ids = new HashSet<>();
            takeOvers.forEach(t -> { ids.add((Long) t[1]); ids.add((Long) t[2]); });
            ids.remove(null);
            Map<Long, String> officers = support.userNames(ids);
            for (Object[] t : takeOvers) {
                @SuppressWarnings("unchecked")
                List<ProfileHistoryService.Change> changes = (List<ProfileHistoryService.Change>) t[0];
                changes.add(new ProfileHistoryService.Change("officer", officers.get(t[1]), officers.get(t[2])));
            }
        }

        // The decision's comment belongs to the latest processing line.
        if (decision != null) {
            out.stream().filter(e -> e.eventType() != null && e.eventType().startsWith("PROCESS_REQUEST"))
                    .max(Comparator.comparing(ProfileHistoryService.Entry::performedAt, Comparator.nullsFirst(Comparator.naturalOrder())))
                    .ifPresent(e -> {
                        out.remove(e);
                        out.add(new ProfileHistoryService.Entry(e.id(), e.category(), e.eventType(), e.performedAt(),
                                e.userId(), null, null, decision, e.changes()));
                    });
        }

        // ── Older requests: submission and outcome rebuilt from the request's own columns ──
        if (!actions.contains("SUBMIT_REQUEST") && req.submitted() != null) {
            List<ProfileHistoryService.Change> ch = new ArrayList<>();
            if (req.typeLabel() != null) ch.add(new ProfileHistoryService.Change("requestType", null, req.typeLabel()));
            if (req.channel() != null) ch.add(new ProfileHistoryService.Change("channel", null, req.channel()));
            out.add(new ProfileHistoryService.Entry("R-submit", "DEMANDE", "SUBMIT_REQUEST", req.submitted(),
                    req.requesterUserId(), null, null, message, ch));
        }
        boolean decided = actions.stream().anyMatch(a -> a != null
                && (a.startsWith("PROCESS_REQUEST") || "CANCEL_REQUEST".equals(a)));
        if (!decided && req.resolved() != null && FINAL_STATUSES.contains(req.status())) {
            boolean cancelled = "CANCELLED".equals(req.status());
            out.add(new ProfileHistoryService.Entry("R-outcome", cancelled ? "DEMANDE" : "TRAITEMENT",
                    cancelled ? "CANCEL_REQUEST" : "PROCESS_REQUEST_" + req.status(), req.resolved(), null, null, null,
                    decision, List.of(new ProfileHistoryService.Change("status", null, req.status()))));
        }

        // ── Level approvals ──
        jdbc.query("SELECT id, level, approver_id, decision, comment, decision_date FROM [dbo].[request_approvals]"
                        + " WHERE employee_request_id = ?",
                rs -> {
                    out.add(new ProfileHistoryService.Entry("V-" + rs.getLong("id"), "VALIDATION",
                            "APPROVAL_" + rs.getString("decision"), rs.getObject("decision_date", OffsetDateTime.class),
                            nullableLong(rs.getObject("approver_id")), null, null, blank(rs.getString("comment")),
                            List.of(new ProfileHistoryService.Change("level", null, rs.getString("level")))));
                }, requestId);

        // ── Documents generated for the request ──
        jdbc.query("SELECT id, document_type, generated_by, generated_at, verification_code FROM [dbo].[generated_documents]"
                        + " WHERE employee_request_id = ?",
                rs -> {
                    out.add(new ProfileHistoryService.Entry("D-" + rs.getLong("id"), "DOCUMENT",
                            // Only a generated document carries a verification code.
                            blank(rs.getString("verification_code")) != null ? "DOCUMENT_GENERATED" : "DOCUMENT_UPLOADED",
                            rs.getObject("generated_at", OffsetDateTime.class), nullableLong(rs.getObject("generated_by")),
                            null, null, null,
                            List.of(new ProfileHistoryService.Change("documentType", null, rs.getString("document_type")))));
                }, requestId);

        Map<Long, String> names = support.userNames(out.stream().map(ProfileHistoryService.Entry::userId)
                .filter(Objects::nonNull).collect(Collectors.toSet()));
        return out.stream()
                .map(e -> new ProfileHistoryService.Entry(e.id(), e.category(), e.eventType(), e.performedAt(),
                        e.userId(), e.userId() == null ? null : names.get(e.userId()), e.reference(), e.comment(), e.changes()))
                .sorted(Comparator.comparing(ProfileHistoryService.Entry::performedAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
    }

    private static ProfileHistoryService.Change change(String field, String before, String after,
                                                       RequestFieldService.Visibility visibility) {
        return new ProfileHistoryService.Change(field, RequestFieldService.mask(field, before, visibility),
                RequestFieldService.mask(field, after, visibility));
    }

    private static RequestStatus statusOf(String v) {
        try { return RequestStatus.valueOf(v); }
        catch (IllegalArgumentException | NullPointerException e) { return null; }   // older statuses (RESOLVED…)
    }

    private static String blank(String v) {
        return v == null || v.isBlank() || "null".equals(v) ? null : v;
    }

    private static Long nullableLong(Object v) {
        return v instanceof Number n ? n.longValue() : null;
    }

    private static Long parseUser(String actor) {
        if (actor == null) return null;
        try {
            long id = Long.parseLong(actor.trim());
            return id == 0 ? null : id;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
