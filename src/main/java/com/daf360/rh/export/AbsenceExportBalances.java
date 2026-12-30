package com.daf360.rh.export;

import com.daf360.rh.service.AutorisationService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.*;

/**
 * Colonnes « solde actuel » et « pris cette année » des exports Excel des pages Congés,
 * Autorisations et Télétravail (2026-12-30). Une valeur par COLLABORATEUR, répétée sur chacune
 * de ses lignes : l'export liste des demandes, pas des personnes.
 *
 * Calculé en quelques requêtes groupées (IN par paquets de 1000, sous la limite de 2100
 * paramètres de SQL Server), pas une requête par ligne : un export peut compter 10 000 lignes.
 *
 * « Pris » = demandes VALIDÉES dont la date tombe dans l'année civile en cours. Les soldes sont
 * ceux de {@code Users}, nulls gardés (pas de solde saisi ≠ zéro, voir LeaveBalancesDto).
 */
@Component
@RequiredArgsConstructor
public class AbsenceExportBalances {

    private static final int CHUNK = 1000;

    private final JdbcTemplate jdbcTemplate;
    private final AutorisationService autorisationService;

    /** Solde congé actuel + jours de congé (types suivant le solde CONGE) validés cette année. */
    public record CongeFigures(Double solde, double prisAnnee) {}
    /** Solde télétravail actuel + jours de télétravail validés cette année. */
    public record TeletravailFigures(Double solde, double prisAnnee) {}
    /** Minutes restantes du quota du mois (null = pas de plafond) + minutes validées cette année. */
    public record AutorisationFigures(Integer resteMoisMinutes, long prisAnneeMinutes) {}

    public static int currentYear() {
        return LocalDate.now().getYear();
    }

    @Transactional(readOnly = true)
    public Map<Long, CongeFigures> conges(Collection<Long> collaborateurIds) {
        Map<Long, Double> soldes = soldes(collaborateurIds, "soldeConge");
        Map<Long, Double> pris = sumByCollaborateur(collaborateurIds, """
                SELECT a.collaborateur_id AS id, SUM(a.total_jours) AS total
                FROM   absences a
                JOIN   AbsenceTypes t ON t.code = a.type
                WHERE  a.collaborateur_id IN (:ids)
                  AND  a.etat_demande = 'VALIDE'
                  AND  UPPER(t.balance_field) = 'CONGE'
                  AND  a.date_debut >= :from AND a.date_debut < :to
                GROUP BY a.collaborateur_id
                """);
        Map<Long, CongeFigures> out = new HashMap<>();
        for (Long id : distinct(collaborateurIds)) {
            out.put(id, new CongeFigures(soldes.get(id), pris.getOrDefault(id, 0d)));
        }
        return out;
    }

    @Transactional(readOnly = true)
    public Map<Long, TeletravailFigures> teletravail(Collection<Long> collaborateurIds) {
        Map<Long, Double> soldes = soldes(collaborateurIds, "soldeTeletravail");
        Map<Long, Double> pris = sumByCollaborateur(collaborateurIds, """
                SELECT t.collaborateur_id AS id, SUM(t.jours) AS total
                FROM   teletravails t
                WHERE  t.collaborateur_id IN (:ids)
                  AND  t.etat_demande = 'VALIDE'
                  AND  t.date_teletravail >= :from AND t.date_teletravail < :to
                GROUP BY t.collaborateur_id
                """);
        Map<Long, TeletravailFigures> out = new HashMap<>();
        for (Long id : distinct(collaborateurIds)) {
            out.put(id, new TeletravailFigures(soldes.get(id), pris.getOrDefault(id, 0d)));
        }
        return out;
    }

    @Transactional(readOnly = true)
    public Map<Long, AutorisationFigures> autorisations(Collection<Long> collaborateurIds) {
        Map<Long, Double> pris = sumByCollaborateur(collaborateurIds, """
                SELECT a.collaborateur_id AS id, SUM(a.duree_minutes) AS total
                FROM   autorisations a
                WHERE  a.collaborateur_id IN (:ids)
                  AND  a.etat_demande = 'VALIDE'
                  AND  a.date_autorisation >= :from AND a.date_autorisation < :to
                GROUP BY a.collaborateur_id
                """);
        Map<Long, AutorisationFigures> out = new HashMap<>();
        for (Long id : distinct(collaborateurIds)) {
            // Même calcul que la jauge du formulaire et que le contrôle serveur (attente + validées).
            Integer reste = autorisationService.quotaOf(id).getMonthlyRemainingMinutes();
            out.put(id, new AutorisationFigures(reste, Math.round(pris.getOrDefault(id, 0d))));
        }
        return out;
    }

    // ── Les trois soldes ensemble : mêmes colonnes dans les trois exports ────

    /** Soldes et consommations d'un collaborateur, pour les trois familles. */
    public record AllFigures(CongeFigures conge, AutorisationFigures autorisation, TeletravailFigures teletravail) {}

    /** Calculé une fois par export, pour tous les collaborateurs de ses lignes. */
    @Transactional(readOnly = true)
    public Map<Long, AllFigures> all(Collection<Long> collaborateurIds) {
        Map<Long, CongeFigures> c = conges(collaborateurIds);
        Map<Long, AutorisationFigures> a = autorisations(collaborateurIds);
        Map<Long, TeletravailFigures> t = teletravail(collaborateurIds);
        Map<Long, AllFigures> out = new HashMap<>();
        for (Long id : distinct(collaborateurIds)) out.put(id, new AllFigures(c.get(id), a.get(id), t.get(id)));
        return out;
    }

    /** Les six en-têtes ajoutés en fin de chaque export (Congés, Autorisations, Télétravail). */
    public static List<String> headers(boolean fr) {
        int y = currentYear();
        return fr
                ? List.of("Solde congé actuel", "Jours de congé pris en " + y,
                          "Solde autorisation du mois (min)", "Minutes d'autorisation prises en " + y,
                          "Solde télétravail actuel", "Jours de télétravail pris en " + y)
                : List.of("Current leave balance", "Leave days taken in " + y,
                          "Short-absence balance this month (min)", "Short-absence minutes taken in " + y,
                          "Current remote-work balance", "Remote-work days taken in " + y);
    }

    /** En-têtes d'un export suivis des six colonnes de soldes. */
    public static List<String> withBalancesHeaders(boolean fr, List<String> base) {
        List<String> all = new ArrayList<>(base);
        all.addAll(headers(fr));
        return all;
    }

    /** Les six cellules correspondantes ; vides si le collaborateur est inconnu. */
    public static List<Object> cells(AllFigures f, boolean fr) {
        if (f == null) return Arrays.asList(null, null, null, null, null, null);
        Object resteAutorisation = f.autorisation() == null ? null
                : f.autorisation().resteMoisMinutes() == null ? (fr ? "Sans plafond" : "No cap")
                : f.autorisation().resteMoisMinutes();
        return Arrays.asList(
                f.conge() == null ? null : f.conge().solde(),
                f.conge() == null ? null : f.conge().prisAnnee(),
                resteAutorisation,
                f.autorisation() == null ? null : f.autorisation().prisAnneeMinutes(),
                f.teletravail() == null ? null : f.teletravail().solde(),
                f.teletravail() == null ? null : f.teletravail().prisAnnee());
    }

    // ── internals ────────────────────────────────────────────────────────────

    private Map<Long, Double> soldes(Collection<Long> ids, String column) {
        Map<Long, Double> out = new HashMap<>();
        NamedParameterJdbcTemplate named = new NamedParameterJdbcTemplate(jdbcTemplate);
        for (List<Long> chunk : chunks(ids)) {
            named.query("SELECT id, " + column + " AS solde FROM Users WHERE id IN (:ids)",
                    new MapSqlParameterSource("ids", chunk),
                    rs -> {
                        Object v = rs.getObject("solde");
                        out.put(rs.getLong("id"), v == null ? null : ((Number) v).doubleValue());
                    });
        }
        return out;
    }

    private Map<Long, Double> sumByCollaborateur(Collection<Long> ids, String sql) {
        Map<Long, Double> out = new HashMap<>();
        NamedParameterJdbcTemplate named = new NamedParameterJdbcTemplate(jdbcTemplate);
        int year = currentYear();
        for (List<Long> chunk : chunks(ids)) {
            named.query(sql,
                    new MapSqlParameterSource("ids", chunk)
                            .addValue("from", LocalDate.of(year, 1, 1))
                            .addValue("to", LocalDate.of(year + 1, 1, 1)),
                    rs -> {
                        Object v = rs.getObject("total");
                        out.put(rs.getLong("id"), v == null ? 0d : ((Number) v).doubleValue());
                    });
        }
        return out;
    }

    private static List<Long> distinct(Collection<Long> ids) {
        return ids.stream().filter(Objects::nonNull).distinct().toList();
    }

    private static List<List<Long>> chunks(Collection<Long> ids) {
        List<Long> all = distinct(ids);
        List<List<Long>> out = new ArrayList<>();
        for (int i = 0; i < all.size(); i += CHUNK) out.add(all.subList(i, Math.min(all.size(), i + CHUNK)));
        return out;
    }
}
