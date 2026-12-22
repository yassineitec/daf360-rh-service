package com.daf360.rh.history;

import com.daf360.rh.dto.candidate.CandidateHistoryItem;
import com.daf360.rh.service.CandidateHistoryService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * « Activité » panel of a candidate (/rh/candidates/:id) and of its onboarding file
 * (/rh/onboarding/:candidateId): the whole road of
 * the new arrival — candidature, interviews, finance decisions, offer, IT provisioning, RH
 * file — in the shape of the profile's history ({@link ProfileHistoryService.Entry}), so the
 * screen reuses the same feed.
 *
 * <p>Read from {@link CandidateHistoryService#history(Long)} (same sources and the same
 * salary rule); this class only reshapes: the IT steps get their own area, the status move
 * becomes a before → after change, the facts become changes.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CandidateActivityService {

    private static final Set<String> IT_ACTIONS = Set.of(
            "UPDATE_IT_PROVISIONING", "SUBMIT_MS365_EMAIL", "COMPLETE_IT_PROVISIONING", "REMIND_IT_PROVISIONING");

    /** Facts that repeat another one or mean nothing on screen. */
    private static final Set<String> HIDDEN_FACTS = Set.of("interviewTypeEn", "text");

    private static final String DRAFT_SAVE = "SAVE_ONBOARDING_DRAFT";

    /** Lines whose values are a JSON diff {field: value} (before / after) rather than "k=v". */
    private static final Set<String> JSON_DIFF_ACTIONS = Set.of(DRAFT_SAVE, "UPDATE", "UPDATE_CANDIDATE");

    private final CandidateHistoryService candidateHistory;
    private final JdbcTemplate            jdbc;
    private final HistorySupport          support;
    private final ObjectMapper            objectMapper;

    public List<ProfileHistoryService.Entry> getActivity(Long candidateId) {
        List<CandidateHistoryItem> items = candidateHistory.history(candidateId);
        Map<Long, String[]> drafts = draftDiffs(items);
        return items.stream().map(h -> {
            ProfileHistoryService.Entry e = toEntry(h);
            String[] diff = JSON_DIFF_ACTIONS.contains(h.getAction()) ? drafts.get(logId(h.getId())) : null;
            if (diff == null || !isJson(diff[1])) return e;
            return new ProfileHistoryService.Entry(e.id(), e.category(), e.eventType(), e.performedAt(),
                    e.userId(), e.userName(), e.reference(), e.comment(), draftChanges(diff[0], diff[1]));
        }).toList();
    }

    /** Before / after JSON of each draft save, read from the action log by line id. */
    private Map<Long, String[]> draftDiffs(List<CandidateHistoryItem> items) {
        List<Long> ids = items.stream().filter(h -> JSON_DIFF_ACTIONS.contains(h.getAction()))
                .map(h -> logId(h.getId())).filter(Objects::nonNull).toList();
        Map<Long, String[]> out = new HashMap<>();
        if (ids.isEmpty()) return out;
        String in = ids.stream().map(String::valueOf).collect(Collectors.joining(","));
        jdbc.query("SELECT al.id, "
                        + support.auditCol("al", "oldValue", "old_value", "NVARCHAR(MAX)") + " AS old_v, "
                        + support.auditCol("al", "newValue", "new_value", "NVARCHAR(MAX)") + " AS new_v"
                        + " FROM [dbo].[audit_log] al WHERE al.id IN (" + in + ")",
                rs -> { out.put(rs.getLong("id"), new String[]{rs.getString("old_v"), rs.getString("new_v")}); });
        return out;
    }

    /** {"firstName":"X"} / {"firstName":"Y"} → firstName : X → Y, in the order of the form. */
    private List<ProfileHistoryService.Change> draftChanges(String oldJson, String newJson) {
        Map<String, String> before = parse(oldJson);
        Map<String, String> after  = parse(newJson);
        List<ProfileHistoryService.Change> out = new ArrayList<>();
        after.forEach((k, v) -> out.add(new ProfileHistoryService.Change(k, before.get(k), v)));
        return out;
    }

    private static boolean isJson(String v) {
        return v != null && v.trim().startsWith("{");
    }

    private Map<String, String> parse(String json) {
        if (json == null || !json.trim().startsWith("{")) return Map.of();
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, String>>() {});
        } catch (Exception e) {
            return Map.of();
        }
    }

    /** {@code log-123} → 123 (lines from other sources have other prefixes). */
    private static Long logId(String id) {
        if (id == null || !id.startsWith("log-")) return null;
        try { return Long.parseLong(id.substring(4)); } catch (NumberFormatException e) { return null; }
    }

    static ProfileHistoryService.Entry toEntry(CandidateHistoryItem h) {
        String category = IT_ACTIONS.contains(h.getAction()) ? "IT" : h.getCategory();
        List<ProfileHistoryService.Change> changes = new ArrayList<>();
        if (h.getStatus() != null && !Objects.equals(h.getStatus(), h.getPreviousStatus())) {
            changes.add(new ProfileHistoryService.Change("status", h.getPreviousStatus(), h.getStatus()));
        }
        if (h.getDetails() != null) {
            h.getDetails().forEach((k, v) -> {
                if (!HIDDEN_FACTS.contains(k)) changes.add(new ProfileHistoryService.Change(k, null, v));
            });
        }
        OffsetDateTime at = h.getTimestamp() == null ? null
                : Instant.parse(h.getTimestamp()).atOffset(ZoneOffset.UTC);
        return new ProfileHistoryService.Entry(h.getId(), category, h.getAction(), at,
                h.getPerformedByUserId(), h.getPerformedByName(), null, h.getComment(), changes);
    }
}
