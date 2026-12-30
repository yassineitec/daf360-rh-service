package com.daf360.rh.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.UUID;

/**
 * Acquisition mensuelle des soldes (2026-12-30) : le tab « Solde congé » de /rh/admin fixe par
 * pays les jours de congé ({@code pays.solde_conge_mois}) et de maladie
 * ({@code pays.solde_maladie_mois}) acquis chaque mois ; ce service les AJOUTE au solde de
 * chaque collaborateur du pays. Tunisie à 2 j/mois ⇒ +2 sur {@code Users.soldeConge} de chaque
 * collaborateur tunisien, une fois par mois.
 *
 * Règles (choix par défaut, chacune à un seul endroit ci-dessous) :
 * <ul>
 *   <li>Mois complet, pas de prorata. Est concerné tout compte actif ({@code Users.isActive})
 *       rattaché au pays ({@code Users.pays_id}, le même rattachement que le compteur de
 *       collaborateurs du tab), embauché au plus tard le 1er du mois (date d'embauche du profil
 *       RH ; sans profil ou sans date : concerné).</li>
 *   <li>Une valeur vide (« Non renseigné ») ou nulle n'ajoute rien.</li>
 *   <li>Pas de plafond ni de report : le solde s'accumule.</li>
 *   <li>Pas de rattrapage : seul le mois demandé est traité.</li>
 * </ul>
 *
 * UNE FOIS PAR MOIS, GARANTI PAR LA BASE : chaque ajout est une ligne de
 * {@code leave_balance_accruals} (V167, unique par collaborateur × mois × solde). Relancer le
 * mois n'ajoute rien à ceux déjà servis — c'est ce qui permet au traitement de tourner chaque
 * nuit (rattrape un 1er du mois où le service était arrêté) et à l'admin de le lancer à la main.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LeaveAccrualService {

    private final JdbcTemplate jdbc;

    public record AccrualResult(String month, int congeCredited, int maladieCredited) {}

    /** Le mois en cours — appelé chaque nuit par {@code LeaveAccrualJob}. */
    @Transactional
    public AccrualResult accrueCurrentMonth() {
        return accrue(YearMonth.now(), null);
    }

    /** Un mois donné ; {@code actorId} null = traitement automatique. */
    @Transactional
    public AccrualResult accrue(YearMonth month, Long actorId) {
        LocalDate period = month.atDay(1);
        UUID batch = UUID.randomUUID();
        int conge = accrueField(period, batch, actorId, "CONGE", "solde_conge_mois", "soldeConge");
        int maladie = accrueField(period, batch, actorId, "MALADIE", "solde_maladie_mois", "soldeMaladie");
        if (conge > 0 || maladie > 0) {
            log.info("Acquisition {} : congé ajouté à {} collaborateur(s), maladie à {}", month, conge, maladie);
        }
        return new AccrualResult(month.toString(), conge, maladie);
    }

    /**
     * Historise puis crédite, dans la même transaction. Les colonnes viennent d'une liste fixe
     * (appels ci-dessus), jamais d'une saisie.
     */
    private int accrueField(LocalDate period, UUID batch, Long actorId,
                            String field, String paysColumn, String userColumn) {
        int inserted = jdbc.update("""
                INSERT INTO leave_balance_accruals (user_id, pays_id, period, balance_field, days, batch_id, created_by)
                SELECT u.id, p.id, ?, ?, p.%1$s, ?, ?
                FROM   Users u
                JOIN   pays  p ON p.id = u.pays_id
                WHERE  u.isActive = 1
                  AND  p.%1$s IS NOT NULL AND p.%1$s > 0
                  AND  NOT EXISTS (SELECT 1 FROM employee_profiles ep
                                   WHERE ep.user_id = u.id AND ep.hire_date > ?)
                  AND  NOT EXISTS (SELECT 1 FROM leave_balance_accruals a
                                   WHERE a.user_id = u.id AND a.period = ? AND a.balance_field = ?)
                """.formatted(paysColumn),
                period, field, batch.toString(), actorId, period, period, field);
        if (inserted == 0) return 0;

        jdbc.update("""
                UPDATE u SET u.%1$s = COALESCE(u.%1$s, 0) + a.days
                FROM   Users u
                JOIN   leave_balance_accruals a ON a.user_id = u.id
                WHERE  a.batch_id = ? AND a.balance_field = ?
                """.formatted(userColumn),
                batch.toString(), field);
        return inserted;
    }
}
