package com.daf360.rh.service;

import com.daf360.rh.dto.internship.InternshipSettingsDto;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.internship.MeetingSync;
import com.daf360.rh.service.calendar.GraphCalendarService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Admin › Stages › Réglages — réunions Teams des réunions de suivi : état, test de connexion, resynchronisation.
 * Les identifiants Microsoft Graph restent des variables d'environnement du serveur (MS_GRAPH_*) : jamais en base
 * ni à l'écran ; l'interrupteur (hr_settings.INTERNSHIP_TEAMS_ENABLED) coupe ou rétablit la création des événements.
 */
@Service
@RequiredArgsConstructor
public class InternTeamsService {

    static final String UPCOMING_SQL = """
            SELECT id FROM dbo.internship_meetings
            WHERE status IN ('PLANNED', 'POSTPONED') AND end_at > SYSDATETIMEOFFSET()
              AND sync_status IN ('DISABLED', 'FAILED')""";

    private final HrSettingService settings;
    private final GraphCalendarService graph;
    private final MeetingSync meetingSync;
    private final JdbcTemplate jdbc;

    public record TestResult(String result, String email, String detail) {}

    public InternshipSettingsDto settings() {
        return new InternshipSettingsDto(settings.upcomingDays(), settings.teamsEnabled(), graph.isConfigured());
    }

    public TestResult test(Long callerId) {
        List<String> emails = jdbc.queryForList(
                "SELECT COALESCE(NULLIF(email, ''), username) FROM dbo.Users WHERE id = ?", String.class, callerId);
        String email = emails.isEmpty() ? null : emails.get(0);
        GraphCalendarService.ConnectionTest t = graph.testMailbox(email);
        return new TestResult(t.result(), email, t.detail());
    }

    /** Nombre de réunions repoussées (en asynchrone : leur statut passe à OK ou FAILED dans les secondes qui suivent). */
    public int resyncUpcoming() {
        if (!graph.isConfigured()) throw new AppException(ErrorCode.INTERN_INVALID, "Microsoft Graph n'est pas configuré sur le serveur");
        if (!settings.teamsEnabled()) throw new AppException(ErrorCode.INTERN_INVALID, "Les réunions Teams sont désactivées");
        List<Long> ids = jdbc.queryForList(UPCOMING_SQL, Long.class);
        meetingSync.pushAfterCommit(ids);
        return ids.size();
    }
}
