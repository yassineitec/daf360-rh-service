package com.daf360.rh.dto.admin;

/**
 * One line of GET /api/hr/admin/roles/options — what a role PICKER needs, nothing more
 * (permissions review RH-050). The full list (GET /api/hr/admin/roles) also carries each
 * role's permissions and country scope, and stays reserved to role administration.
 *
 * @param userCount active accounts holding the role — the regime « Assignation rôles » tab
 *                  shows how many people a change affects.
 */
public record RoleOptionDto(Long id, String frenchName, String englishName, int userCount) {}
