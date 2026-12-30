package com.daf360.rh.controller;

import com.daf360.rh.config.AppProperties;
import com.daf360.rh.domain.EmployeeProfile;
import com.daf360.rh.domain.enums.LifecycleStatus;
import com.daf360.rh.notification.NotificationEntityType;
import com.daf360.rh.notification.NotificationRoutingService;
import com.daf360.rh.notification.RoutingContext;
import com.daf360.rh.repository.EmployeeProfileRepository;
import com.daf360.rh.service.EmployeeDocumentService;
import com.daf360.rh.service.PaysTimezoneService;
import com.daf360.rh.service.SalaryAdvanceContractService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.*;

/**
 * What payroll-service needs from RH to run salary advances — which payroll owns (DAF360_PAYROLL
 * V25) — but cannot know itself:
 *
 *  - the employee facts behind the eligibility rules and the monthly export: entity, hire
 *    date, lifecycle status, a departure in progress, the payroll matricule, and the current
 *    payroll month in the entity's own time zone;
 *  - sending the in-app notifications, since the routing engine (rules, recipients, the bell)
 *    lives here.
 *
 * Service-to-service only, authenticated by the {@code X-Internal-Key} shared secret like
 * {@link InternalRegimeController} — fails closed when the key is unset. Paths are opened in
 * SecurityConfig (GET for the facts, POST for the notification).
 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class InternalSalaryAdvanceController {

    private static final String HEADER = "X-Internal-Key";

    /** A person on leave or on a mission is still paid, so still able to repay. */
    private static final Set<LifecycleStatus> ACTIVE =
            EnumSet.of(LifecycleStatus.ACTIVE, LifecycleStatus.ON_LEAVE, LifecycleStatus.ON_MISSION);

    /** Offboarding statuses that mean the person is leaving — CANCELLED/ARCHIVED do not. */
    private static final String OPEN_OFFBOARDING_SQL =
            "SELECT COUNT(*) FROM [dbo].[offboarding_workflow_instances] "
            + "WHERE employee_profile_id = ? AND status IN ('PENDING','IN_PROGRESS','BLOCKED','VALIDATED')";

    private final EmployeeProfileRepository  profileRepo;
    private final PaysTimezoneService        timezoneService;
    private final NotificationRoutingService notificationRoutingService;
    private final JdbcTemplate               jdbcTemplate;
    private final AppProperties              appProperties;
    private final SalaryAdvanceContractService contractService;

    /** The facts one employee's advance request is checked against. 204 = no employee profile. */
    @GetMapping("/api/hr/internal/salary-advances/employees/{userId}")
    public ResponseEntity<EmployeeFacts> employee(@PathVariable Long userId,
                                                  @RequestHeader(value = HEADER, required = false) String key) {
        requireInternalKey(key);
        return profileRepo.findByUserId(userId)
                .filter(p -> !Boolean.TRUE.equals(p.getDeleted()))
                .map(this::facts)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.noContent().build());
    }

    /** The same facts for a batch — names and matricules of the monthly deduction export. */
    @GetMapping("/api/hr/internal/salary-advances/employees")
    public List<EmployeeFacts> employees(@RequestParam List<Long> userIds,
                                         @RequestHeader(value = HEADER, required = false) String key) {
        requireInternalKey(key);
        List<EmployeeFacts> out = new ArrayList<>();
        for (Long id : new LinkedHashSet<>(userIds)) {
            profileRepo.findByUserId(id)
                    .filter(p -> !Boolean.TRUE.equals(p.getDeleted()))
                    .map(this::facts)
                    .ifPresent(out::add);
        }
        return out;
    }

    /**
     * Dispatches one notification from another service through the routing engine — the
     * salary-advance events (payroll-service), the payroll closing events PAYROLL_PERIOD_* /
     * PAYROLL_CLOSING_* (payroll-service), the TIMESHEET_* events (timesheet app, V131) and the
     * budget / P&L approval events FACT_BUDGET_* / FACT_PL_REPORT_* (facturation-service, V175).
     * Fire-and-forget on this side too: the engine is async and never throws, so the caller's
     * own transaction is never at the mercy of a mail server.
     */
    @PostMapping("/api/hr/internal/notifications")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void notify(@RequestBody NotificationRequest req,
                       @RequestHeader(value = HEADER, required = false) String key) {
        requireInternalKey(key);
        String code = req.eventCode();
        NotificationEntityType kind;
        String link = null;
        // Only these families: this endpoint must not become a way for any holder of the
        // key to notify anyone about anything.
        if (code != null && code.startsWith("SALARY_ADVANCE_")) {
            kind = NotificationEntityType.SALARY_ADVANCE;
        } else if (code != null && (code.startsWith("PAYROLL_PERIOD_") || code.startsWith("PAYROLL_CLOSING_"))) {
            // Payroll closing reminders and the auto-close notice (payroll closure step 3).
            // The kind is fixed here, never taken from the request.
            kind = NotificationEntityType.PAYROLL_PERIOD;
        } else if (code != null && (code.startsWith("FACT_BUDGET_") || code.startsWith("FACT_PL_REPORT_"))) {
            kind = code.startsWith("FACT_BUDGET_")
                ? NotificationEntityType.FINANCE_BUDGET : NotificationEntityType.FINANCE_PL_REPORT;
            // Only the reporting pages: the caller cannot point an alert anywhere else.
            if (req.link() != null && req.link().startsWith("/finance/reporting/")) link = req.link();
        } else if (code != null && code.startsWith("TIMESHEET_")) {
            // The timesheet names the list to open; anything but its own kinds is refused, so
            // it cannot point an alert at an RH record.
            kind = NotificationEntityType.fromNullable(req.entityType());
            if (kind != null && !NotificationEntityType.isTimesheet(kind)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported entity type");
            }
        } else {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported event");
        }
        notificationRoutingService.resolveAndDispatch(RoutingContext.builder()
                .eventCode(code)
                .paysId(req.paysId())
                .subjectUserId(req.subjectUserId())
                .actorUserId(req.actorUserId())
                .templateVars(req.templateVars() == null ? Map.of() : req.templateVars())
                .entityType(kind)
                .entityId(req.entityId())
                .link(link)
                .build());
    }

    // ── Debt contract (spec §5–6, rh V128) ───────────────────────────────────

    /** Renders the contract from the country template and files it in the employee's folder. */
    @PostMapping("/api/hr/internal/salary-advances/{advanceId}/contract")
    public SalaryAdvanceContractService.DocumentRef generateContract(
            @PathVariable Long advanceId,
            @RequestBody SalaryAdvanceContractService.ContractRequest req,
            @RequestHeader(value = HEADER, required = false) String key) throws IOException {
        requireInternalKey(key);
        if (req.userId() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "userId required");
        return contractService.generate(advanceId, req);
    }

    /** Files the signed, legalised scan the DAF uploaded (forwarded by payroll). */
    @PostMapping(value = "/api/hr/internal/salary-advances/{advanceId}/signed-contract",
                 consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public SalaryAdvanceContractService.DocumentRef archiveSignedContract(
            @PathVariable Long advanceId,
            @RequestParam("file") MultipartFile file,
            @RequestParam("userId") Long userId,
            @RequestParam(value = "uploadedBy", required = false) Long uploadedBy,
            @RequestHeader(value = HEADER, required = false) String key) throws IOException {
        requireInternalKey(key);
        return contractService.archiveSigned(advanceId, userId, uploadedBy,
                file.getBytes(), file.getOriginalFilename(), file.getContentType());
    }

    /** One salary-advance contract of this employee — never any other document type. */
    @GetMapping("/api/hr/internal/salary-advances/employees/{userId}/contracts/{documentId}")
    public ResponseEntity<Resource> downloadContract(@PathVariable Long userId,
                                                     @PathVariable Long documentId,
                                                     @RequestHeader(value = HEADER, required = false) String key) {
        requireInternalKey(key);
        EmployeeDocumentService.DownloadPayload payload = contractService.download(userId, documentId);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, payload.contentType())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline()
                        .filename(payload.fileName(), StandardCharsets.UTF_8).build().toString())
                .body(payload.resource());
    }

    private EmployeeFacts facts(EmployeeProfile p) {
        ZoneId zone = p.getPaysId() == null ? null : timezoneService.zoneFor(p.getPaysId());
        LocalDate today = zone != null ? LocalDate.now(zone) : LocalDate.now();
        Integer offboarding = jdbcTemplate.queryForObject(OPEN_OFFBOARDING_SQL, Integer.class, p.getId());
        String name = jdbcTemplate.query(
                "SELECT fullName FROM [dbo].[Users] WHERE id = ?",
                rs -> rs.next() ? rs.getString(1) : null, p.getUserId());
        return new EmployeeFacts(
                p.getUserId(),
                p.getId(),
                name,
                p.getPaysId(),
                p.getHireDate(),
                p.getLifecycleStatus() == null ? null : p.getLifecycleStatus().name(),
                p.getLifecycleStatus() != null && ACTIVE.contains(p.getLifecycleStatus()),
                offboarding != null && offboarding > 0,
                p.getPayrollMatricule(),
                YearMonth.from(today).toString());
    }

    private void requireInternalKey(String provided) {
        String expected = appProperties.getInternalApiKey();
        if (expected == null || expected.isBlank()) {
            log.warn("Internal API called but app.internal-api-key is not configured — denying.");
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Internal API disabled");
        }
        if (provided == null || !java.security.MessageDigest.isEqual(
                expected.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                provided.getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Invalid internal key");
        }
    }

    /** What payroll reads. {@code currentMonth} is "yyyy-MM" in the entity's own zone. */
    public record EmployeeFacts(
            Long      userId,
            Long      profileId,
            String    fullName,
            Long      paysId,
            LocalDate hireDate,
            String    lifecycleStatus,
            boolean   active,
            boolean   offboardingInProgress,
            String    payrollMatricule,
            String    currentMonth
    ) {}

    /**
     * {@code entityType} and {@code actorUserId} are optional (payroll sends neither): the
     * kind is only read for TIMESHEET_* events, and the actor is left out of the audience so a
     * manager approving their own entries is not told about it. {@code link} is only read for
     * the finance approval events.
     */
    public record NotificationRequest(
            String              eventCode,
            Long                paysId,
            Long                subjectUserId,
            Long                entityId,
            Map<String, String> templateVars,
            String              entityType,
            Long                actorUserId,
            String              link
    ) {}
}
