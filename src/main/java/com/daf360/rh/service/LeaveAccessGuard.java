package com.daf360.rh.service;

import com.daf360.rh.domain.LeaveRequest;
import com.daf360.rh.repository.AbsenceTypeRepository;
import com.daf360.rh.repository.LeaveRequestRepository;
import com.daf360.rh.security.PaysScopeContext;
import com.daf360.rh.security.TenantService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Per-request checks of the congé / autorisation module (permissions review RH-032 … RH-042).
 *
 * The @PreAuthorize gates say WHICH CODE may call an endpoint; they cannot say WHICH ROW. The
 * lists were scoped (queue = my requests as approver, team = my hierarchy, global = my
 * countries), the endpoints taking an id were not: a justificatif, a balance, a decision by
 * the SETTLE_LEAVES override or an archive could reach any employee of any entity by changing
 * the id. This class holds the row rules, once, so every endpoint applies the same ones:
 *
 *   READ a request  — {@link #requireCanRead}: the owner, one of its two approvers, a manager
 *                     whose team it belongs to (GET_EMPLOYEES_LEAVES, minus the types hidden
 *                     from managers), or GET_GLOBAL_LEAVES | SETTLE_LEAVES inside the caller's
 *                     country perimeter. The rule /leave-modifications/by-leave already had,
 *                     with the team and country parts it was missing.
 *   OVERRIDES       — {@link #requireInScope}: SETTLE_LEAVES (decide / edit / file for someone
 *                     else) and DELETE_LEAVE (archive) act only inside the caller's countries.
 *
 * A caller whose perimeter is unfiltered (role « Tous les pays », or a token without a scope)
 * passes the country checks, as everywhere else ({@code PaysScopeContext.Scope#unfiltered}).
 */
@Component
@RequiredArgsConstructor
public class LeaveAccessGuard {

    private final TenantService tenantService;
    private final LeaveApproverService approvers;
    private final AbsenceTypeRepository absenceTypes;
    private final LeaveRequestRepository leaves;
    private final JdbcTemplate jdbc;

    /** Whether the caller's token carries this code. */
    public boolean has(String code) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> code.equals(a.getAuthority()));
    }

    /** Is this entity inside the caller's country perimeter? A null entity only for an unfiltered one. */
    public boolean inScope(Long paysId) {
        PaysScopeContext.Scope scope = tenantService.getPaysScope();
        if (scope.unfiltered()) return true;
        return paysId != null && scope.paysIds().contains(paysId);
    }

    /** 403 when the entity is outside the caller's country perimeter. */
    public void requireInScope(Long paysId) {
        if (!inScope(paysId)) {
            throw new AccessDeniedException("Cette demande concerne une entité hors de votre périmètre.");
        }
    }

    /** Same, for an employee: their entity is {@code Users.pays_id}. */
    public void requireEmployeeInScope(Long userId) {
        requireInScope(paysOfUser(userId));
    }

    /**
     * The entity a request belongs to — its own {@code pays_id}, or the employee's when the row
     * predates the column (rows carried over from the timesheet).
     */
    public Long paysOf(Long rowPaysId, Long collaborateurId) {
        return rowPaysId != null ? rowPaysId : paysOfUser(collaborateurId);
    }

    /** 403 unless the caller may read this congé — see the class comment. */
    public void requireCanRead(LeaveRequest leave, Long callerId) {
        if (!canRead(leave, callerId)) {
            throw new AccessDeniedException("Ce congé ne vous concerne pas.");
        }
    }

    public boolean canRead(LeaveRequest leave, Long callerId) {
        if (callerId == null) return false;
        if (callerId.equals(leave.getCollaborateurId())) return true;
        if (callerId.equals(leave.getResponsableId()) || callerId.equals(leave.getResponsableAdjointId())) {
            return true;
        }
        if (has("GET_EMPLOYEES_LEAVES")
                && !absenceTypes.findCodesHiddenFromManagers().contains(leave.getType())
                && approvers.subordinateUserIds(callerId).contains(leave.getCollaborateurId())) {
            return true;
        }
        return (has("GET_GLOBAL_LEAVES") || has("SETTLE_LEAVES"))
                && inScope(paysOf(leave.getPaysId(), leave.getCollaborateurId()));
    }

    /**
     * 403 unless the caller may read this employee's balances (GET /leave/balances/{id}):
     * themselves, SETTLE_LEAVES inside their countries, a manager of their team
     * (GET_EMPLOYEES_LEAVES), or an approver (RESPONSE_LEAVE) named on one of their congés.
     */
    public void requireCanReadBalances(Long collaborateurId, Long callerId) {
        if (callerId != null && callerId.equals(collaborateurId)) return;
        if (has("SETTLE_LEAVES") && inScope(paysOfUser(collaborateurId))) return;
        if (has("GET_EMPLOYEES_LEAVES") && approvers.subordinateUserIds(callerId).contains(collaborateurId)) return;
        if (has("RESPONSE_LEAVE") && leaves.isApproverOf(collaborateurId, callerId)) return;
        throw new AccessDeniedException("Ce collaborateur ne vous concerne pas.");
    }

    private Long paysOfUser(Long userId) {
        if (userId == null) return null;
        List<Long> rows = jdbc.queryForList("SELECT pays_id FROM Users WHERE id = ?", Long.class, userId);
        return rows.isEmpty() ? null : rows.get(0);
    }
}
