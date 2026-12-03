package com.daf360.rh.history;

import com.daf360.rh.dto.payslip.PayslipBatchResultDto;
import com.daf360.rh.security.TenantService;
import com.daf360.rh.service.AuditService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * « Activité » of /payroll/payslips: every payslip batch processed — who, when, which country
 * and month, which file, and how many pages were filed on SharePoint or need fixing. Written
 * when a batch is processed (the page's own list lives in each browser only); read for the
 * countries the caller may see.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PayslipActivityService {

    public static final String ENTITY = "PayslipBatch";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> HIDDEN = Set.of("paysId", "period", "fileName", "ref");

    private final AuditService        auditService;
    private final AuditActivityReader reader;
    private final TenantService       tenantService;
    private final JdbcTemplate        jdbc;

    /** One line per processed batch. Never fails the processing it describes. */
    public void record(String actor, Long paysId, int year, int month, String fileName, PayslipBatchResultDto r) {
        record(actor, paysId, year, month, fileName, r, null);
    }

    /** {@code ref} : référence du lot générée par l'écran (clé de l'« Activité » de /payroll/payslips/:id). */
    public void record(String actor, Long paysId, int year, int month, String fileName, PayslipBatchResultDto r, String ref) {
        try {
            long filed = r.getDetails() == null ? 0 : r.getDetails().stream()
                    .filter(d -> "SUCCESS".equals(d.getStatus()) && d.getSharePointUrl() != null).count();
            Map<String, String> v = new LinkedHashMap<>();
            v.put("paysId", String.valueOf(paysId));
            v.put("period", String.format("%02d/%d", month, year));
            v.put("fileName", fileName);
            v.put("totalPages", String.valueOf(r.getTotalPages()));
            v.put("filed", String.valueOf(filed));
            v.put("toFix", String.valueOf(r.getTotalPages() - filed));
            v.put("unidentified", String.valueOf(r.getUnidentifiedCount()));
            v.put("duplicates", String.valueOf(r.getDuplicateCount()));
            v.put("errors", String.valueOf(r.getErrorCount()));
            if (clean(ref) != null) v.put("ref", clean(ref));
            auditService.log(actor, "PAYSLIP_BATCH_PROCESSED", ENTITY, paysId, null, JSON.writeValueAsString(v));
        } catch (Exception e) {
            log.warn("Payslip batch activity not logged: {}", e.getMessage());
        }
    }

    /** Export du rapport d'un lot (fait dans le navigateur, journalisé ici). */
    public void recordExport(String actor, String ref, Long paysId, String fileName) {
        String r = clean(ref);
        if (r == null) return;
        try {
            Map<String, String> v = new LinkedHashMap<>();
            v.put("paysId", paysId == null ? null : String.valueOf(paysId));
            v.put("fileName", fileName);
            v.put("ref", r);
            auditService.log(actor, "PAYSLIP_REPORT_EXPORTED", ENTITY, paysId, null, JSON.writeValueAsString(v));
        } catch (Exception e) {
            log.warn("Payslip export activity not logged: {}", e.getMessage());
        }
    }

    /** « Activité » d'UN lot : son traitement, puis ses exports. */
    public List<ProfileHistoryService.Entry> activity(String batchRef) {
        String wanted = clean(batchRef);
        if (wanted == null) return List.of();
        List<Long> scope = tenantService.resolvePaysList(null);
        Map<String, String> iso = new HashMap<>();
        jdbc.query("SELECT id, COALESCE(iso_code, french_label) AS iso FROM [dbo].[pays]",
                rs -> { iso.put(String.valueOf(rs.getLong("id")), rs.getString("iso")); });

        List<ProfileHistoryService.Entry> out = new ArrayList<>();
        for (AuditActivityReader.Row r : reader.rows(List.of(ENTITY), null, 2000)) {
            Map<String, String> v = reader.values(r.newV());
            if (!wanted.equals(v.get("ref"))) continue;
            String pays = v.getOrDefault("paysId", r.entityId());
            if (scope != null && (pays == null || !scope.contains(Long.valueOf(pays)))) continue;
            if ("PAYSLIP_REPORT_EXPORTED".equals(r.action())) {
                out.add(new ProfileHistoryService.Entry("A-" + r.id(), "EXPORT", r.action(), r.at(), r.userId(),
                        null, v.get("fileName"), null, List.of()));
                continue;
            }
            int toFix = parse(v.get("toFix"));
            String ref = (pays != null ? iso.getOrDefault(pays, "#" + pays) + " · " : "")
                    + Objects.toString(v.get("period"), "") + (v.get("fileName") != null ? " · " + v.get("fileName") : "");
            out.add(new ProfileHistoryService.Entry("A-" + r.id(), toFix > 0 ? "A_CORRIGER" : "DISTRIBUE",
                    r.action(), r.at(), r.userId(), null, ref, null, reader.changes(null, r.newV(), HIDDEN)));
        }
        Map<Long, String> names = reader.names(out.stream().map(ProfileHistoryService.Entry::userId).toList());
        return out.stream()
                .map(e -> new ProfileHistoryService.Entry(e.id(), e.category(), e.eventType(), e.performedAt(), e.userId(),
                        e.userId() == null ? null : names.get(e.userId()), e.reference(), e.comment(), e.changes()))
                .toList();
    }

    private static String clean(String ref) {
        if (ref == null || ref.isBlank()) return null;
        String t = ref.trim();
        return t.length() > 64 ? t.substring(0, 64) : t;
    }

    private static int parse(String v) {
        try { return v == null ? 0 : Integer.parseInt(v); } catch (NumberFormatException e) { return 0; }
    }
}
