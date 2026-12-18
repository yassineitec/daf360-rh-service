package com.daf360.rh.internship;

import com.daf360.rh.service.PaysTimezoneService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * « Aujourd'hui » d'un stage = la date du jour dans le fuseau du pays du stagiaire (design §5) ; UTC si le
 * pays n'a pas de fuseau. {@link #todayTable} donne la même date au SQL : une table dérivée
 * (pays_id, today) construite uniquement à partir d'identifiants Long et de dates ISO, rien du client.
 */
@Component
@RequiredArgsConstructor
public class InternshipClock {

    private final PaysTimezoneService timezones;
    private Clock clock = Clock.systemUTC();

    /** Tests only. */
    void setClock(Clock clock) { this.clock = clock; }

    public LocalDate today(Long paysId) {
        return LocalDate.now(clock.withZone(zone(paysId)));
    }

    /** Fuseau du pays (UTC si aucun) : la récurrence des réunions se calcule en heure murale du pays. */
    public ZoneId zone(Long paysId) {
        ZoneId zone = paysId == null ? null : timezones.zoneFor(paysId);
        return zone != null ? zone : ZoneOffset.UTC;
    }

    /** Maintenant (instant), sur l'horloge injectable. */
    public OffsetDateTime now() { return OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.UTC); }

    public String todayTable(Collection<Long> paysIds) {
        List<Long> ids = paysIds == null ? List.of() : paysIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return "(VALUES (CAST(-1 AS bigint), CAST('" + today(null) + "' AS date))) AS d(pays_id, today)";
        }
        return ids.stream()
                .map(id -> "(CAST(" + id + " AS bigint), CAST('" + today(id) + "' AS date))")
                .collect(Collectors.joining(", ", "(VALUES ", ") AS d(pays_id, today)"));
    }
}
