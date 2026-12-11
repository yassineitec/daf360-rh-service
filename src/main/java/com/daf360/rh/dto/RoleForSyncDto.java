package com.daf360.rh.dto;

import java.util.List;

/**
 * One role as replicated into the timesheet's `roles_ref` shadow table (task categories are
 * restricted to roles). `deleted` is carried rather than filtered: a category may still name a
 * deleted role, and the replica must keep the row its foreign key points at.
 *
 * @param paysScopeMode the role's country scope, already resolved the way the portal resolves
 *                      it when minting a token: OWN | LIST | ALL, a blank mode falling back to
 *                      the legacy {@code showAll} (1 = ALL, else OWN). Read by log-service to
 *                      know which employees an « always notified » role covers.
 * @param paysScopeIds  the role's RolePaysScope rows — meaningful only for LIST (empty LIST
 *                      means OWN, as in the portal).
 */
public record RoleForSyncDto(
        Long id,
        String frenchName,
        String englishName,
        Long parentRoleId,
        Boolean deleted,
        String paysScopeMode,
        List<Long> paysScopeIds
) {}
