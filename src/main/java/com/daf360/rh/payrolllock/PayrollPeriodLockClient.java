package com.daf360.rh.payrolllock;

import com.daf360.rh.config.AppProperties;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Asks the payroll service whether the payroll months touched by a date range still accept
 * inputs (spec 2026-12-25 §1.2 / §1.4): {@code GET {payroll}/api/payroll/internal/period-lock}.
 *
 * <p><b>Fail-open, on purpose.</b> No URL, no key, payroll down, an error status or a body
 * that cannot be read → {@link Optional#empty()} and a WARN log: the request is allowed. The
 * strong guarantee is the payroll engine's own lock on a closed month; an outage of the payroll
 * service must not freeze leave validation in RH.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PayrollPeriodLockClient {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(3);
    private static final ObjectMapper JSON = new ObjectMapper()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    private static final AtomicBoolean NOT_CONFIGURED_WARNED = new AtomicBoolean();

    private final AppProperties appProperties;

    private static void notConfigured(String what, Long paysId, LocalDate from, LocalDate to) {
        if (NOT_CONFIGURED_WARNED.compareAndSet(false, true)) {
            log.warn("PayrollPeriodLock: {} — saisie autorisée sans contrôle (logged once; next at DEBUG)", what);
        } else {
            log.debug("PayrollPeriodLock: {} — saisie autorisée (pays {}, {} → {})", what, paysId, from, to);
        }
    }

    public Optional<LockCheck> check(Long paysId, LocalDate from, LocalDate to) {
        String base = appProperties.getPayrollApiBaseUrl();
        String key = appProperties.getInternalApiKey();
        if (base == null || base.isBlank()) {
            notConfigured("payroll-api-base-url non configurée", paysId, from, to);
            return Optional.empty();
        }
        if (key == null || key.isBlank()) {
            notConfigured("app.internal-api-key vide", paysId, from, to);
            return Optional.empty();
        }
        String url = base.replaceAll("/+$", "") + "/api/payroll/internal/period-lock?paysId=" + paysId
                + "&from=" + from + "&to=" + to;
        try {
            SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(CONNECT_TIMEOUT);
            factory.setReadTimeout(READ_TIMEOUT);
            String body = RestClient.builder().requestFactory(factory).build()
                    .get()
                    .uri(url)
                    .header("X-Internal-Key", key)
                    .retrieve()
                    .body(String.class);
            if (body == null || body.isBlank()) {
                log.warn("PayrollPeriodLock: réponse vide de la paie ({}) — saisie autorisée", url);
                return Optional.empty();
            }
            return Optional.of(JSON.readValue(body, LockCheck.class));
        } catch (org.springframework.web.client.RestClientResponseException e) {
            log.warn("PayrollPeriodLock: la paie a répondu {} ({}) — saisie autorisée", e.getStatusCode().value(), url);
            return Optional.empty();
        } catch (Exception e) {
            log.warn("PayrollPeriodLock: paie injoignable ou réponse illisible ({}: {}) — saisie autorisée",
                    e.getClass().getSimpleName(), url);
            return Optional.empty();
        }
    }

    /** Lock state of one payroll month: {@code lock} ∈ OPEN | DEADLINE_PASSED | CLOSED; {@code deadline} yyyy-MM-dd or null. */
    public record MonthLock(int year, int month, String lock, String deadline, Boolean closed) {}

    public record LockCheck(Long paysId, List<MonthLock> months, boolean locked, MonthLock lockedMonth, String message) {}
}
