package com.daf360.rh.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;

/**
 * « Mes responsables » of the shell's Mon profil (2026-12-10): the two managers stored on
 * employee_profiles (direct_hierarchical_manager_id, direct_technical_manager_id — both are
 * Users.id, see their foreign keys), with what a colleague may know of them: name, work
 * e-mail, phone, grade, department, the profile photo and the gender (avatar fallback). Read by the profile readers or the
 * employee themself.
 */
@RestController
@RequiredArgsConstructor
public class ProfileManagersController {

    private final JdbcTemplate jdbc;

    public record ManagerDto(String role, Long userId, Long profileId, String fullName, String email,
                             String phone, String gradeFr, String gradeEn,
                             String departmentFr, String departmentEn, String photoUrl,
                             String gender) {}

    private static final String SQL = """
            SELECT x.role, u.id AS user_id, mp.id AS profile_id,
                   COALESCE(NULLIF(LTRIM(RTRIM(u.fullName)), ''),
                            LTRIM(RTRIM(CONCAT(u.first_name, ' ', u.last_name)))) AS full_name,
                   u.email, mp.phone, g.label_fr AS grade_fr, g.label_en AS grade_en,
                   d.label_fr AS dep_fr, d.label_en AS dep_en, mp.photo_url, mp.gender
              FROM employee_profiles ep
             CROSS APPLY (VALUES ('HIERARCHICAL', ep.direct_hierarchical_manager_id),
                                 ('TECHNICAL',    ep.direct_technical_manager_id)) x(role, manager_id)
              JOIN Users u ON u.id = x.manager_id
              LEFT JOIN employee_profiles mp ON mp.user_id = u.id AND COALESCE(mp.deleted, 0) = 0
              LEFT JOIN grades g ON g.id = mp.grade_id
              LEFT JOIN departments d ON d.id = mp.department_id
             WHERE ep.id = ?
            """;

    @GetMapping("/api/hr/profiles/{profileId}/managers")
    @PreAuthorize("@profileAccess.canReadProfile(#profileId, authentication)")
    public List<ManagerDto> managers(@PathVariable Long profileId) {
        List<ManagerDto> out = new ArrayList<>(jdbc.query(SQL, (rs, i) -> new ManagerDto(
                rs.getString("role"), rs.getLong("user_id"),
                (Long) rs.getObject("profile_id", Long.class),
                rs.getString("full_name"), rs.getString("email"), rs.getString("phone"),
                rs.getString("grade_fr"), rs.getString("grade_en"),
                rs.getString("dep_fr"), rs.getString("dep_en"), rs.getString("photo_url"),
                rs.getString("gender")),
                profileId));
        // HIERARCHICAL first, whatever order the engine returns.
        out.sort((a, b) -> a.role().compareTo(b.role()));
        return out;
    }
}
