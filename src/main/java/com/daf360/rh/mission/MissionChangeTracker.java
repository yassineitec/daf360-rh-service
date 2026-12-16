package com.daf360.rh.mission;

import com.daf360.rh.domain.Mission;
import com.daf360.rh.domain.MissionChange;
import com.daf360.rh.repository.MissionChangeRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.function.Function;

/**
 * Traçabilité champ par champ des missions (RG02, RG10) : utilisateur, date-heure, ancienne et
 * nouvelle valeur. Une ligne par champ réellement modifié. Les champs suivis sont ceux du
 * formulaire de la spécification (§3.2).
 */
@Component
@RequiredArgsConstructor
public class MissionChangeTracker {

    private static final Map<String, Function<Mission, Object>> FIELDS = new LinkedHashMap<>();
    static {
        FIELDS.put("employeeUserId",    Mission::getEmployeeUserId);
        FIELDS.put("scope",             Mission::getScope);
        FIELDS.put("destinationPaysId", Mission::getDestinationPaysId);
        FIELDS.put("countryLabel",      Mission::getCountryLabel);
        FIELDS.put("city",              Mission::getCity);
        FIELDS.put("startDate",         Mission::getStartDate);
        FIELDS.put("endDate",           Mission::getEndDate);
        FIELDS.put("title",             Mission::getTitle);
        FIELDS.put("details",           Mission::getDetails);
    }

    private final MissionChangeRepository repo;

    /** Valeurs des champs suivis, AVANT modification. */
    public record Snapshot(Map<String, String> values) {}

    public Snapshot snapshot(Mission m) {
        Map<String, String> values = new LinkedHashMap<>();
        FIELDS.forEach((name, getter) -> values.put(name, str(getter.apply(m))));
        return new Snapshot(values);
    }

    public void record(Snapshot before, Mission after, Long actorId) {
        List<MissionChange> rows = new ArrayList<>();
        FIELDS.forEach((name, getter) -> {
            String oldValue = before.values().get(name);
            String newValue = str(getter.apply(after));
            if (!Objects.equals(oldValue, newValue)) {
                rows.add(MissionChange.builder().missionId(after.getId()).field(name)
                        .oldValue(oldValue).newValue(newValue).actorUserId(actorId).build());
            }
        });
        if (!rows.isEmpty()) repo.saveAll(rows);
    }

    private static String str(Object v) {
        if (v == null) return null;
        String s = v.toString().trim();
        if (s.isEmpty()) return null;
        // mission_changes.old_value / new_value are NVARCHAR(1000); details can be longer.
        return s.length() > 1000 ? s.substring(0, 999) + "…" : s;
    }
}
