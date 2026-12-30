package com.daf360.rh.service;

import com.daf360.rh.dto.absence.SoldeCongeRulesDto;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.security.PaysScopeContext;
import com.daf360.rh.security.TenantService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * « Solde congé » per entity (V166): the monthly acquisition of paid leave, sick leave and
 * autorisation, administered in /rh/admin › Listes configurables.
 *
 * Same shape as {@link AutorisationRulesAdminService}: scoped by the role's country perimeter
 * for read and write, and the update takes the whole row so that a value can be cleared
 * (null = not configured).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SoldeCongeAdminService {

    /** 31 days a month is already absurd as an acquisition; anything above is a typo. */
    private static final BigDecimal MAX_JOURS = new BigDecimal("31");
    /** A full month of 24 h days, in minutes. */
    private static final int MAX_MINUTES = 31 * 24 * 60;

    private final JdbcTemplate jdbc;
    private final TenantService tenantService;

    /** The entities this caller may administer (those with people, or already configured). */
    @Transactional(readOnly = true)
    public List<SoldeCongeRulesDto> list() {
        PaysScopeContext.Scope scope = tenantService.getPaysScope();
        boolean all = scope.all();
        List<Long> ids = all || scope.paysIds().isEmpty() ? List.of(-1L) : new ArrayList<>(scope.paysIds());
        String inList = ids.stream().map(String::valueOf).reduce((a, b) -> a + "," + b).orElse("-1");

        String sql = """
                SELECT p.id, p.french_label, p.english_label, p.iso_code,
                       (SELECT COUNT(*) FROM [dbo].[Users] u
                         WHERE u.pays_id = p.id AND u.isActive = 1) AS employees,
                       p.solde_conge_mois, p.solde_maladie_mois, p.solde_autorisation_minutes
                FROM   [dbo].[pays] p
                WHERE  ISNULL(p.deleted, 0) = 0
                  AND  (%s OR p.id IN (%s))
                  AND  (EXISTS (SELECT 1 FROM [dbo].[Users] u WHERE u.pays_id = p.id)
                        OR p.solde_conge_mois IS NOT NULL
                        OR p.solde_maladie_mois IS NOT NULL
                        OR p.solde_autorisation_minutes IS NOT NULL)
                ORDER BY p.french_label
                """.formatted(all ? "1=1" : "1=0", inList);

        return jdbc.query(sql, (rs, n) -> SoldeCongeRulesDto.builder()
                .paysId(rs.getLong("id"))
                .frenchLabel(rs.getString("french_label"))
                .englishLabel(rs.getString("english_label"))
                .isoCode(rs.getString("iso_code"))
                .employees(rs.getLong("employees"))
                .congeJoursParMois(rs.getBigDecimal("solde_conge_mois"))
                .maladieJoursParMois(rs.getBigDecimal("solde_maladie_mois"))
                .autorisationMinutesParMois((Integer) rs.getObject("solde_autorisation_minutes"))
                .build());
    }

    /**
     * « Ajouter un pays » : the reference countries in scope that {@link #list()} does not show
     * yet (no people, nothing configured). Saving one of them makes it appear in the list.
     */
    @Transactional(readOnly = true)
    public List<SoldeCongeRulesDto> available() {
        PaysScopeContext.Scope scope = tenantService.getPaysScope();
        boolean all = scope.all();
        List<Long> ids = all || scope.paysIds().isEmpty() ? List.of(-1L) : new ArrayList<>(scope.paysIds());
        String inList = ids.stream().map(String::valueOf).reduce((a, b) -> a + "," + b).orElse("-1");

        String sql = """
                SELECT p.id, p.french_label, p.english_label, p.iso_code
                FROM   [dbo].[pays] p
                WHERE  ISNULL(p.deleted, 0) = 0
                  AND  (%s OR p.id IN (%s))
                  AND  NOT EXISTS (SELECT 1 FROM [dbo].[Users] u WHERE u.pays_id = p.id)
                  AND  p.solde_conge_mois IS NULL
                  AND  p.solde_maladie_mois IS NULL
                  AND  p.solde_autorisation_minutes IS NULL
                ORDER BY p.french_label
                """.formatted(all ? "1=1" : "1=0", inList);

        return jdbc.query(sql, (rs, n) -> SoldeCongeRulesDto.builder()
                .paysId(rs.getLong("id"))
                .frenchLabel(rs.getString("french_label"))
                .englishLabel(rs.getString("english_label"))
                .isoCode(rs.getString("iso_code"))
                .build());
    }

    /** Writes one entity's monthly balances (nulls are written through: « not configured »). */
    @Transactional
    public SoldeCongeRulesDto update(Long paysId, SoldeCongeRulesDto req, Long actorId) {
        assertInScope(paysId);
        validate(req);

        int rows = jdbc.update("""
                UPDATE [dbo].[pays]
                SET    solde_conge_mois           = ?,
                       solde_maladie_mois         = ?,
                       solde_autorisation_minutes = ?
                WHERE  id = ? AND ISNULL(deleted, 0) = 0
                """,
                req.getCongeJoursParMois(), req.getMaladieJoursParMois(),
                req.getAutorisationMinutesParMois(), paysId);

        if (rows == 0) {
            throw new AppException(ErrorCode.NOT_FOUND, "Entité introuvable : " + paysId);
        }
        log.info("Solde congé updated for pays {} by user {}", paysId, actorId);

        return list().stream()
                .filter(d -> d.getPaysId().equals(paysId))
                .findFirst()
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND));
    }

    private void validate(SoldeCongeRulesDto r) {
        if (outOfRange(r.getCongeJoursParMois()) || outOfRange(r.getMaladieJoursParMois())) {
            throw new AppException(ErrorCode.INVALID_TRANSITION,
                    "Un solde en jours doit être compris entre 0 et 31 par mois. Laissez le champ vide s'il n'est pas configuré.");
        }
        Integer m = r.getAutorisationMinutesParMois();
        if (m != null && (m < 0 || m > MAX_MINUTES)) {
            throw new AppException(ErrorCode.INVALID_TRANSITION,
                    "Le solde d'autorisation mensuel est invalide.");
        }
    }

    private boolean outOfRange(BigDecimal v) {
        return v != null && (v.signum() < 0 || v.compareTo(MAX_JOURS) > 0 || v.stripTrailingZeros().scale() > 2);
    }

    private void assertInScope(Long paysId) {
        PaysScopeContext.Scope scope = tenantService.getPaysScope();
        if (scope.all()) return;
        if (paysId == null || !scope.paysIds().contains(paysId)) {
            throw new AppException(ErrorCode.FORBIDDEN, "Cette entité est hors de votre périmètre.");
        }
    }
}
