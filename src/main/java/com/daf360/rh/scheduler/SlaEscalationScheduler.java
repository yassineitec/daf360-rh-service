package com.daf360.rh.scheduler;

import com.daf360.rh.domain.EmployeeRequest;
import com.daf360.rh.domain.RequestTypeCatalog;
import com.daf360.rh.domain.enums.RequestStatus;
import com.daf360.rh.notification.NotificationEntityType;
import com.daf360.rh.notification.NotificationRoutingService;
import com.daf360.rh.notification.RoutingContext;
import com.daf360.rh.repository.EmployeeRequestRepository;
import com.daf360.rh.repository.RequestTypeCatalogRepository;
import com.daf360.rh.requests.RequestFieldService;
import com.daf360.rh.service.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Hourly check of the open requests: one still open after 1.5 × the delay of its type is
 * reported ONCE (REQUEST_OVERDUE) — to the HR desk, or to the second approvers when it only
 * waits for them. {@code overdue_notified_at} (V168) keeps it from being reported again.
 *
 * The « more than two bank requests in 30 days » alert is raised when the request is filed, see
 * EmployeeRequestService.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SlaEscalationScheduler {

    private static final List<RequestStatus> OPEN =
            List.of(RequestStatus.SUBMITTED, RequestStatus.IN_REVIEW, RequestStatus.PENDING_L2);

    /** One report per request, even with two instances running; not for one decided meanwhile. */
    private static final String CLAIM_SQL =
            "UPDATE [dbo].[employee_requests] SET overdue_notified_at = SYSDATETIMEOFFSET() "
            + "WHERE id = ? AND overdue_notified_at IS NULL AND status IN ('SUBMITTED', 'IN_REVIEW', 'PENDING_L2')";
    private static final String RELEASE_SQL =
            "UPDATE [dbo].[employee_requests] SET overdue_notified_at = NULL WHERE id = ?";
    private static final String REQUESTER_SQL =
            "SELECT u.id, u.fullName FROM [dbo].[employee_profiles] ep JOIN [dbo].[Users] u ON u.id = ep.user_id WHERE ep.id = ?";

    private final EmployeeRequestRepository    requestRepo;
    private final RequestTypeCatalogRepository typeRepo;
    private final NotificationService          notificationService;
    private final NotificationRoutingService   routingService;
    private final JdbcTemplate                 jdbc;

    private record Requester(Long userId, String name) {}

    @Scheduled(cron = "0 0 * * * *")   // top of every hour
    public void runEscalations() {
        OffsetDateTime now = OffsetDateTime.now();
        // One day is the shortest useful threshold; the delay of each type is checked below.
        List<EmployeeRequest> candidates = requestRepo.findOverduePastThreshold(OPEN, now.minusDays(1));
        Map<Long, RequestTypeCatalog> types = typeRepo.findAllById(
                        candidates.stream().map(EmployeeRequest::getRequestTypeId).distinct().toList())
                .stream().collect(Collectors.toMap(RequestTypeCatalog::getId, Function.identity()));

        for (EmployeeRequest r : candidates) {
            RequestTypeCatalog type = types.get(r.getRequestTypeId());
            if (type == null || type.getDefaultSlaDays() == null) continue;
            double elapsed = Duration.between(r.getSubmissionDate(), now).toSeconds() / 86_400d;
            if (elapsed <= type.getDefaultSlaDays() * 1.5) continue;
            try {
                report(r, type, (long) elapsed);
            } catch (Exception e) {
                // One request must not stop the others.
                log.error("Late request {} not reported: {}", r.getId(), e.getMessage());
            }
        }
    }

    private void report(EmployeeRequest r, RequestTypeCatalog type, long days) {
        if (jdbc.update(CLAIM_SQL, r.getId()) == 0) return;   // already reported, or decided meanwhile
        Requester requester = jdbc.query(REQUESTER_SQL,
                (rs, n) -> new Requester(rs.getLong("id"), rs.getString("fullName")), r.getEmployeeProfileId())
                .stream().findFirst().orElse(new Requester(null, null));

        var result = routingService.dispatchNow(RoutingContext.builder()
                .eventCode("REQUEST_OVERDUE")
                .paysId(r.getPaysId())
                .excludedUserId(requester.userId())
                .dynamicPermission(r.getStatus() == RequestStatus.PENDING_L2 ? RequestFieldService.APPROVE_SENSITIVE : null)
                .entityType(NotificationEntityType.REQUEST)
                .entityId(r.getId())
                .templateVars(Map.of(
                        "requestId", String.valueOf(r.getId()),
                        "requestType", type.getDisplayNameFr(),
                        "employee", requester.name() == null ? "Un collaborateur" : requester.name(),
                        "days", String.valueOf(days),
                        "sla", String.valueOf(type.getDefaultSlaDays())))
                .build());
        if (result.failed()) {
            jdbc.update(RELEASE_SQL, r.getId());   // tried again in an hour
            return;
        }
        // A rule switched off, or nobody to tell, stays reported: the routing engine logs it.
        notificationService.sendToHrManager("⚠ SLA dépassé — demande #" + r.getId(),
                "Demande #" + r.getId() + " (" + type.getDisplayNameFr() + ")\nStatut : " + r.getStatus()
                + "\nOuverte depuis " + days + " jour(s), délai prévu : " + type.getDefaultSlaDays() + " jour(s).");
    }
}
