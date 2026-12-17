package com.daf360.rh.internship;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Une valeur de liste paramétrable est-elle portée par un stagiaire, un stage ou un document ?
 * (clés étrangères de V156 vers configurable_list_values). Interrogée avant toute suppression d'une
 * valeur, pour renvoyer un 409 explicite plutôt qu'une violation de clé étrangère.
 */
@Component
@RequiredArgsConstructor
public class InternListUsage {
    private final JdbcTemplate jdbc;

    public boolean isUsed(Long valueId) {
        if (valueId == null) return false;
        Integer n = jdbc.queryForObject("""
                SELECT CASE WHEN EXISTS (SELECT 1 FROM dbo.interns WHERE school_value_id = ? OR study_level_value_id = ?)
                              OR EXISTS (SELECT 1 FROM dbo.internships WHERE type_value_id = ?)
                              OR EXISTS (SELECT 1 FROM dbo.intern_documents WHERE type_value_id = ?)
                            THEN 1 ELSE 0 END""", Integer.class, valueId, valueId, valueId, valueId);
        return n != null && n == 1;
    }
}
