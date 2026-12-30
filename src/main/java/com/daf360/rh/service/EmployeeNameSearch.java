package com.daf360.rh.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Le texte de la barre de recherche, résolu en ids de collaborateurs — même règle que
 * {@code LeaveRequestService.searchIds} pour les congés.
 *
 * {@code Users} n'est pas une entité JPA dans ce service : un nom ne peut pas être cherché
 * par jointure en JPQL. On résout donc le texte en ids avant la requête, qui garde son
 * {@code Page<…>}.
 */
@Component
@RequiredArgsConstructor
public class EmployeeNameSearch {

    /** Au-delà, la liste {@code IN} dépasserait la limite de paramètres de SQL Server (~2 100). */
    static final int MAX_IDS = 2000;

    private final JdbcTemplate jdbcTemplate;

    /** Vide et espaces ne sont pas une recherche : {@code null}. Sinon le texte nettoyé. */
    public String normalise(String search) {
        return (search == null || search.isBlank()) ? null : search.trim();
    }

    /**
     * Ids des collaborateurs dont le nom contient {@code term}. Jamais vide : {@code -1L} quand
     * personne ne correspond (un {@code IN ()} vide est invalide, et un terme sans résultat
     * doit ne rien trouver plutôt que faire échouer la requête).
     */
    public List<Long> ids(String term) {
        if (term == null) return List.of(-1L);
        List<Long> ids = new ArrayList<>();
        jdbcTemplate.query(
                "SELECT TOP " + MAX_IDS + " id FROM Users WHERE LOWER(fullName) LIKE ?",
                ps -> ps.setString(1, "%" + term.toLowerCase() + "%"),
                rs -> { ids.add(rs.getLong("id")); });
        if (ids.isEmpty()) ids.add(-1L);
        return ids;
    }

    /**
     * Ids de PROFILS ({@code employee_profiles.id}) dont l'utilisateur a un nom, un login ou un
     * e-mail contenant {@code term} — même libellé que celui affiché dans les demandes RH.
     * Jamais vide : {@code -1L} quand personne ne correspond.
     */
    public List<Long> profileIds(String term) {
        if (term == null) return List.of(-1L);
        List<Long> ids = new ArrayList<>();
        jdbcTemplate.query(
                "SELECT TOP " + MAX_IDS + " ep.id FROM [dbo].[employee_profiles] ep "
                        + "JOIN [dbo].[Users] u ON u.id = ep.user_id "
                        + "WHERE LOWER(COALESCE(u.fullName, u.username, u.email)) LIKE ?",
                ps -> ps.setString(1, "%" + term.toLowerCase() + "%"),
                rs -> { ids.add(rs.getLong(1)); });
        if (ids.isEmpty()) ids.add(-1L);
        return ids;
    }
}
