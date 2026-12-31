package com.daf360.rh.service;

import com.daf360.rh.common.UserScope;
import com.daf360.rh.domain.enums.ApproverResolutionStrategy;
import com.daf360.rh.dto.leave.LeaveApproverDto;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Who may approve this employee's leave.
 *
 * THERE IS NO MANAGER COLUMN
 * -----------------------------------------------------------------------------
 * Not in DAF360_HR and not in the timesheet — portal {@code Users.manager_id} exists only
 * as a commented-out field. The approver set is DERIVED from the role hierarchy, walking
 * {@code Roles.parent_role_id} upward from the employee's own role, and collecting the
 * holders of each ancestor role within the same country. That is what the timesheet's
 * {@code UserServiceImpl.getManagers} does, and it is reproduced here as a single recursive
 * CTE rather than a loop issuing one query per level.
 *
 * The role trees were compared across both databases on 2026-09-28: 21 roles each, and every
 * parent relationship matches by name except one — {@code Administrateur} is a child of
 * {@code Responsable planner} in the timesheet and a root in DAF360_HR. Being a root is the
 * more sensible shape, so the walk simply stops earlier for those users here. No other role
 * resolves differently.
 *
 * THREE RULES BEYOND THE PLAIN WALK, all carried across:
 *
 *   1. ROOT ROLES IGNORE COUNTRY. Holders of a role with no parent are offered as approvers
 *      regardless of their pays. A company with one PDG must not leave the employees of
 *      every other country with no one above them.
 *
 *   2. showAll MAKES PEERS APPROVERS. When the employee's OWN role carries showAll, everyone
 *      holding that same role in that country joins the set — a flat team where members
 *      cover for each other.
 *
 *   3. EGYPT IS SPECIAL, and questionably so. See {@link #EGYPT_ISO}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LeaveApproverService {

    /**
     * The timesheet adds, for Egyptian employees only, every user whose role has NO
     * subordinate roles in that country — {@code SIZE(u.role.subordinateRoles) = 0}.
     *
     * That is the definition of a LEAF role, which is the opposite of a manager. It reads
     * like a workaround for an org chart that did not fit the tree rather than an intended
     * rule. It is ported unchanged so the move changes nothing an Egyptian employee sees,
     * and flagged here because it is the first thing to revisit if Egyptian approver lists
     * look wrong.
     */
    private static final String EGYPT_ISO = "EG";

    private final JdbcTemplate jdbcTemplate;

    /**
     * The approver list the request form offers.
     *
     * Excludes the employee themselves. The timesheet intended to as well, but filtered with
     * {@code m.getEmail() != user.getEmail()} — reference comparison on String, which is
     * almost never true for two separately-loaded rows, so employees could and did appear in
     * their own approver list. Compared by id here.
     */
    @Transactional(readOnly = true)
    public List<LeaveApproverDto> approversFor(Long userId) {
        String sql = """
                WITH ancestors AS (
                    -- The employee's own role, seeded so that rule 2 (showAll) can see it.
                    SELECT r.id, r.parent_role_id, r.showAll, 0 AS depth
                    FROM Roles r
                    WHERE r.id = (SELECT cu.role_id FROM Users cu WHERE cu.id = ?)
                      AND (r.deleted = 0 OR r.deleted IS NULL)
                    UNION ALL
                    -- …then every role above it.
                    SELECT p.id, p.parent_role_id, p.showAll, a.depth + 1
                    FROM Roles p
                    JOIN ancestors a ON a.parent_role_id = p.id
                    WHERE (p.deleted = 0 OR p.deleted IS NULL)
                )
                SELECT DISTINCT u.id, u.fullName, COALESCE(u.email, u.username) AS email,
                       r.frenchName AS role_name
                FROM Users u
                JOIN ancestors a ON a.id = u.role_id
                LEFT JOIN Roles r ON r.id = u.role_id
                WHERE u.isActive = 1
                  AND u.id <> ?
                  AND (
                        -- rule 1: a root role's holders, wherever they are
                        a.parent_role_id IS NULL
                        -- an ancestor proper, same country
                     OR (a.depth > 0 AND u.pays_id = (SELECT c2.pays_id FROM Users c2 WHERE c2.id = ?))
                        -- rule 2: peers, but only when the employee's own role says showAll
                     OR (a.depth = 0 AND a.showAll = 1
                         AND u.pays_id = (SELECT c3.pays_id FROM Users c3 WHERE c3.id = ?))
                  )
                ORDER BY u.fullName
                """;

        List<LeaveApproverDto> walked = jdbcTemplate.query(
                sql,
                (rs, n) -> new LeaveApproverDto(
                        rs.getLong("id"),
                        rs.getString("fullName"),
                        rs.getString("email"),
                        rs.getString("role_name")),
                userId, userId, userId, userId);

        List<LeaveApproverDto> egypt = egyptFallback(userId);
        if (egypt.isEmpty()) {
            return walked;
        }
        // Union by id, preserving the walked order first.
        java.util.LinkedHashMap<Long, LeaveApproverDto> merged = new java.util.LinkedHashMap<>();
        walked.forEach(a -> merged.put(a.userId(), a));
        egypt.forEach(a -> merged.putIfAbsent(a.userId(), a));
        return List.copyOf(merged.values());
    }

    /**
     * The same approver list as {@link #approversFor}, narrowed to the holders of roles that
     * are ASSIGNED a given permission — the module-level equivalent of the approver roles a
     * congé type names (RoleApprovableAbsenceTypes).
     *
     * Used by the pointage module with POINTAGE_RESPOND_REQUESTS: offering a manager who
     * cannot open the "demandes de mon équipe" inbox would send the request nowhere.
     *
     * Same "no configuration means no restriction" rule as {@link #approverRoleCount}: while
     * NO role holds the permission, the full hierarchy list is returned unchanged, so a
     * module that has not been configured yet keeps working. Once at least one role holds
     * it, an empty result is meaningful (nobody above this employee may answer) and is
     * returned as such.
     */
    @Transactional(readOnly = true)
    public List<LeaveApproverDto> approversWithPermission(Long userId, String permission) {
        List<LeaveApproverDto> all = approversFor(userId);
        if (permission == null || permission.isBlank() || all.isEmpty()) {
            return all;
        }
        Integer assigned = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM RolePermissions WHERE permission = ?", Integer.class, permission);
        if (assigned == null || assigned == 0) {
            return all;
        }
        String placeholders = String.join(",", java.util.Collections.nCopies(all.size(), "?"));
        Object[] args = new Object[all.size() + 1];
        args[0] = permission;
        for (int i = 0; i < all.size(); i++) args[i + 1] = all.get(i).userId();
        java.util.Set<Long> allowed = new java.util.HashSet<>(jdbcTemplate.queryForList(
                "SELECT u.id FROM Users u "
              + "JOIN RolePermissions rp ON rp.role_id = u.role_id AND rp.permission = ? "
              + "WHERE u.id IN (" + placeholders + ")",
                Long.class, args));
        return all.stream().filter(a -> allowed.contains(a.userId())).toList();
    }

    /**
     * Everyone who holds a permission and whose country scope covers this employee, wherever
     * they sit in the role tree — HR for a pointage correction, not the line manager.
     *
     * Same country rule as the token's scope and as NotificationRoutingService: ALL, the
     * role's list, else the holder's own country. The employee is never in the list.
     */
    @Transactional(readOnly = true)
    public List<LeaveApproverDto> permissionHoldersFor(Long userId, String permission) {
        String sql = """
                SELECT DISTINCT u.id, u.fullName, COALESCE(u.email, u.username) AS email,
                       ro.frenchName AS role_name
                FROM Users u
                JOIN Roles ro ON ro.id = u.role_id AND (ro.deleted = 0 OR ro.deleted IS NULL)
                JOIN RolePermissions rp ON rp.role_id = ro.id AND rp.permission = ?
                JOIN Users e ON e.id = ?
                WHERE u.isActive = 1
                  AND u.id <> e.id
                  AND (
                        ro.pays_scope_mode = 'ALL'
                     OR (ro.pays_scope_mode = 'LIST' AND EXISTS (
                            SELECT 1 FROM RolePaysScope s WHERE s.role_id = ro.id AND s.pays_id = e.pays_id))
                     OR (u.pays_id = e.pays_id AND NOT (ro.pays_scope_mode = 'LIST' AND EXISTS (
                            SELECT 1 FROM RolePaysScope s2 WHERE s2.role_id = ro.id)))
                  )
                  AND """ + " " + UserScope.realPeople("u") + " ORDER BY u.fullName";
        return jdbcTemplate.query(sql, this::approverRow, permission, userId);
    }

    /** Rule 3 — see {@link #EGYPT_ISO}. Returns empty for every other country. */
    private List<LeaveApproverDto> egyptFallback(Long userId) {
        String sql = """
                SELECT u.id, u.fullName, COALESCE(u.email, u.username) AS email,
                       r.frenchName AS role_name
                FROM Users u
                LEFT JOIN Roles r ON r.id = u.role_id
                WHERE u.isActive = 1
                  AND u.id <> ?
                  AND u.pays_id = (SELECT c.pays_id FROM Users c WHERE c.id = ?)
                  AND EXISTS (SELECT 1 FROM pays p
                              WHERE p.id = u.pays_id AND UPPER(p.iso_code) = ?)
                  AND NOT EXISTS (SELECT 1 FROM Roles child
                                  WHERE child.parent_role_id = u.role_id
                                    AND (child.deleted = 0 OR child.deleted IS NULL))
                ORDER BY u.fullName
                """;
        try {
            return jdbcTemplate.query(
                    sql,
                    (rs, n) -> new LeaveApproverDto(
                            rs.getLong("id"),
                            rs.getString("fullName"),
                            rs.getString("email"),
                            rs.getString("role_name")),
                    userId, userId, EGYPT_ISO);
        } catch (Exception e) {
            // Never let the country-specific rule break the form for everyone else.
            log.warn("Egypt approver fallback failed for user {} — continuing with the role walk only: {}",
                    userId, e.getMessage());
            return List.of();
        }
    }

    /**
     * The approvers for ONE leave type, when that type names its own approver roles.
     *
     * A type may restrict who signs it off — sick leave to HR, ordinary leave to the line
     * manager. `RoleApprovableAbsenceTypes` holds that mapping; the type's strategy decides
     * which holders of those roles this employee is offered (see ApproverResolutionStrategy):
     *
     *   TOP_OF_HIERARCHY   ancestors only, starting at the PARENT role (a peer in the same
     *                      role is not an approver); same country, except a ROOT role whose
     *                      holders count anywhere — rule 1 of approversFor. That exception was
     *                      missing, so a PDG in another entity was never offered for a type
     *                      that names PDG.
     *   ROLE_MATCH         every holder in the employee's country, hierarchy ignored.
     *   SAME_COUNTRY_FIRST the employee's country; any country when it has nobody.
     *
     * An empty result is meaningful — the type names roles and nobody qualifies — see
     * LeaveTypeOptionDto; it must not be quietly replaced with the generic manager list.
     * The caller tells it apart from "no roles configured" by approverRoleCount.
     */
    @Transactional(readOnly = true)
    public List<LeaveApproverDto> eligibleApproversFor(String typeCode, Long userId,
                                                       ApproverResolutionStrategy strategy) {
        ApproverResolutionStrategy mode = strategy == null ? ApproverResolutionStrategy.TOP_OF_HIERARCHY : strategy;
        return switch (mode) {
            case TOP_OF_HIERARCHY -> upTheHierarchy(typeCode, userId);
            case ROLE_MATCH -> roleHolders(typeCode, userId, true);
            case SAME_COUNTRY_FIRST -> {
                List<LeaveApproverDto> local = roleHolders(typeCode, userId, true);
                yield local.isEmpty() ? roleHolders(typeCode, userId, false) : local;
            }
        };
    }

    private List<LeaveApproverDto> upTheHierarchy(String typeCode, Long userId) {
        String sql = """
                WITH ancestors AS (
                    -- Start at the PARENT: a peer in the same role is not an approver.
                    SELECT r.id, r.parent_role_id
                    FROM Roles r
                    WHERE r.id = (SELECT p.parent_role_id
                                  FROM Roles p
                                  WHERE p.id = (SELECT cu.role_id FROM Users cu WHERE cu.id = ?))
                      AND (r.deleted = 0 OR r.deleted IS NULL)
                    UNION ALL
                    SELECT p.id, p.parent_role_id
                    FROM Roles p
                    JOIN ancestors a ON a.parent_role_id = p.id
                    WHERE (p.deleted = 0 OR p.deleted IS NULL)
                )
                SELECT DISTINCT u.id, u.fullName, COALESCE(u.email, u.username) AS email,
                       r.frenchName AS role_name
                FROM Users u
                JOIN ancestors a ON a.id = u.role_id
                LEFT JOIN Roles r ON r.id = u.role_id
                JOIN RoleApprovableAbsenceTypes rat ON rat.role_id = u.role_id
                JOIN AbsenceTypes t ON t.id = rat.absence_type_id
                WHERE u.isActive = 1
                  AND u.id <> ?
                  AND t.code = ?
                  AND (t.deleted = 0 OR t.deleted IS NULL)
                  AND (a.parent_role_id IS NULL
                       OR u.pays_id = (SELECT c.pays_id FROM Users c WHERE c.id = ?))
                ORDER BY u.fullName
                """;
        return jdbcTemplate.query(sql, this::approverRow, userId, userId, typeCode, userId);
    }

    /** Holders of a role the type names, ignoring the hierarchy; in the employee's country or anywhere. */
    private List<LeaveApproverDto> roleHolders(String typeCode, Long userId, boolean sameCountry) {
        String sql = """
                SELECT DISTINCT u.id, u.fullName, COALESCE(u.email, u.username) AS email,
                       r.frenchName AS role_name
                FROM Users u
                JOIN Roles r ON r.id = u.role_id AND (r.deleted = 0 OR r.deleted IS NULL)
                JOIN RoleApprovableAbsenceTypes rat ON rat.role_id = u.role_id
                JOIN AbsenceTypes t ON t.id = rat.absence_type_id
                WHERE u.isActive = 1
                  AND u.id <> ?
                  AND t.code = ?
                  AND (t.deleted = 0 OR t.deleted IS NULL)
                """ + (sameCountry ? "  AND u.pays_id = (SELECT c.pays_id FROM Users c WHERE c.id = ?)\n" : "")
                + "ORDER BY u.fullName";
        return sameCountry
                ? jdbcTemplate.query(sql, this::approverRow, userId, typeCode, userId)
                : jdbcTemplate.query(sql, this::approverRow, userId, typeCode);
    }

    private LeaveApproverDto approverRow(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new LeaveApproverDto(
                rs.getLong("id"),
                rs.getString("fullName"),
                rs.getString("email"),
                rs.getString("role_name"));
    }

    /** How many roles a type names as approvers. Zero means "no restriction configured". */
    @Transactional(readOnly = true)
    public int approverRoleCount(String typeCode) {
        Integer n = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM RoleApprovableAbsenceTypes rat
                JOIN AbsenceTypes t ON t.id = rat.absence_type_id
                WHERE t.code = ? AND (t.deleted = 0 OR t.deleted IS NULL)
                """, Integer.class, typeCode);
        return n == null ? 0 : n;
    }

    /**
     * Whether this user may decide on that request — the server-side counterpart of the
     * approver dropdown, checked again at decision time because the dropdown is a
     * convenience and not a control.
     */
    @Transactional(readOnly = true)
    public boolean canDecide(Long userId, Long responsableId, Long responsableAdjointId) {
        return userId != null
                && (userId.equals(responsableId) || userId.equals(responsableAdjointId));
    }

    /**
     * Everyone reporting into this user, for the team-history screen: the mirror of the walk
     * above, downward. Same shape as MissionService.eligibleEmployees, which answers the
     * equivalent question for missions.
     */
    @Transactional(readOnly = true)
    public List<Long> subordinateUserIds(Long managerId) {
        String sql = """
                WITH descendants AS (
                    SELECT r.id
                    FROM Roles r
                    WHERE r.parent_role_id = (SELECT cu.role_id FROM Users cu WHERE cu.id = ?)
                      AND (r.deleted = 0 OR r.deleted IS NULL)
                    UNION ALL
                    SELECT c.id
                    FROM Roles c
                    JOIN descendants d ON c.parent_role_id = d.id
                    WHERE (c.deleted = 0 OR c.deleted IS NULL)
                )
                SELECT u.id
                FROM Users u
                WHERE u.isActive = 1
                  AND u.role_id IN (SELECT id FROM descendants)
                  AND u.id <> ?
                  AND u.pays_id = (SELECT c2.pays_id FROM Users c2 WHERE c2.id = ?)
                """;
        return jdbcTemplate.queryForList(sql, Long.class, managerId, managerId, managerId);
    }
}
