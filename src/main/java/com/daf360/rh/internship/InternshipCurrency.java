package com.daf360.rh.internship;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Devise de la gratification = devise de référence du pays (design décision 8). rh-service n'a pas de
 * colonne devise par pays : le paramètre DEVISE du pays (parameter_sets, Administration › Paramètres)
 * prime ; sinon repli sur les devises de paie de référence (DAF360_PAYROLL.payroll_countries :
 * Tunisie TND, Égypte USD). Aucune devise → null (le service refuse alors un montant).
 *
 * <p>NB : le repli du pipeline candidats ({@code PipelineService.currencyOf} : EG → EGP) diffère ;
 * il n'est pas modifié ici (incohérence existante, signalée).
 */
@Component
@RequiredArgsConstructor
public class InternshipCurrency {

    /** Mirror of payroll_countries.currency_code for the active payroll countries (2026-12-18). */
    static final Map<String, String> PAYROLL_REFERENCE = Map.of("TN", "TND", "EG", "USD");

    private final JdbcTemplate jdbc;

    public String of(Long paysId) {
        if (paysId == null) return null;
        List<String> devise = jdbc.queryForList(
                "SELECT TOP 1 valeur FROM parameter_sets WHERE pays_id = ? AND cle = 'DEVISE'", String.class, paysId);
        if (!devise.isEmpty() && devise.get(0) != null) {
            String code = devise.get(0).trim().toUpperCase(Locale.ROOT);
            // stipend_currency est un nvarchar(3) : seul un code ISO 4217 est retenu.
            if (code.matches("[A-Z]{3}")) return code;
        }
        List<String> iso = jdbc.queryForList("SELECT iso_code FROM pays WHERE id = ?", String.class, paysId);
        return iso.isEmpty() || iso.get(0) == null ? null : PAYROLL_REFERENCE.get(iso.get(0).trim().toUpperCase(Locale.ROOT));
    }
}
