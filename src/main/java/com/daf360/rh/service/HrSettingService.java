package com.daf360.rh.service;

import com.daf360.rh.domain.HrSetting;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.repository.HrSettingRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Paramètres RH globaux (hr_settings, V156). Aujourd'hui : l'horizon « prochainement » du tableau de
 * bord des stages, en jours (1..365, défaut 15 si absent ou illisible). Écriture : ADMIN_LISTS (contrôleur).
 */
@Service
@RequiredArgsConstructor
public class HrSettingService {
    public static final int DEFAULT_UPCOMING_DAYS = 15;
    private final HrSettingRepository repo;

    @Transactional(readOnly = true)
    public int upcomingDays() {
        return repo.findById(HrSetting.INTERNSHIP_UPCOMING_DAYS).map(HrSetting::getValue).map(v -> {
            try { int n = Integer.parseInt(v.trim()); return n >= 1 && n <= 365 ? n : DEFAULT_UPCOMING_DAYS; }
            catch (NumberFormatException e) { return DEFAULT_UPCOMING_DAYS; }
        }).orElse(DEFAULT_UPCOMING_DAYS);
    }

    /** Réunions Teams des stages activées ? Absent ou illisible = oui (comportement d'avant le réglage). */
    @Transactional(readOnly = true)
    public boolean teamsEnabled() {
        return repo.findById(HrSetting.INTERNSHIP_TEAMS_ENABLED).map(HrSetting::getValue)
                .map(v -> !"false".equalsIgnoreCase(v.trim())).orElse(true);
    }

    @Transactional
    public boolean setTeamsEnabled(boolean enabled, Long callerId) {
        HrSetting s = repo.findById(HrSetting.INTERNSHIP_TEAMS_ENABLED).orElseGet(() -> HrSetting.builder()
                .key(HrSetting.INTERNSHIP_TEAMS_ENABLED)
                .description("Stages — réunions de suivi créées dans Outlook avec un lien Teams (true/false)").build());
        s.setValue(String.valueOf(enabled));
        s.setUpdatedBy(callerId);
        repo.save(s);
        return enabled;
    }

    @Transactional
    public int setUpcomingDays(int days, Long callerId) {
        if (days < 1 || days > 365) throw new AppException(ErrorCode.INTERN_INVALID, "Horizon : entre 1 et 365 jours");
        HrSetting s = repo.findById(HrSetting.INTERNSHIP_UPCOMING_DAYS).orElseGet(() -> HrSetting.builder()
                .key(HrSetting.INTERNSHIP_UPCOMING_DAYS)
                .description("Stages — horizon « prochainement » du tableau de bord, en jours").build());
        s.setValue(String.valueOf(days));
        s.setUpdatedBy(callerId);
        repo.save(s);
        return days;
    }
}
