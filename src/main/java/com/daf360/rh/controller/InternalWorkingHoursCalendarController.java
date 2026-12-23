package com.daf360.rh.controller;

import com.daf360.rh.config.AppProperties;
import com.daf360.rh.service.WorkingHoursCalendarService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Expected working hours of one full-time employee per month, for facturation-service's P&amp;L
 * "Average FTE" (Template row 4 = month's Timesheet hours / these hours). RH owns the work
 * regimes, weekends and public holidays, so the figure is computed here
 * ({@link WorkingHoursCalendarService}) rather than copied there.
 *
 * <p>Service-to-service, read-only, authenticated by the platform's shared
 * {@code X-Internal-Key} like the other /api/hr/internal endpoints (GET permitted by path in
 * SecurityConfig, key checked here so a blank key fails closed).
 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class InternalWorkingHoursCalendarController {

    private static final String HEADER = "X-Internal-Key";

    private final WorkingHoursCalendarService service;
    private final AppProperties appProperties;

    /**
     * GET /api/hr/internal/working-hours-calendar?paysId=&amp;year=
     * {@code {"1": 168.00, ...}} -- months with no applicable regime are absent.
     */
    @GetMapping("/api/hr/internal/working-hours-calendar")
    public Map<Integer, BigDecimal> workingHoursCalendar(
            @RequestParam Long paysId,
            @RequestParam int year,
            @RequestHeader(value = HEADER, required = false) String key) {
        requireInternalKey(key);
        if (year < 2000 || year > 2100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "year out of range");
        }
        return service.expectedHoursByMonth(paysId, year);
    }

    private void requireInternalKey(String provided) {
        String expected = appProperties.getInternalApiKey();
        if (expected == null || expected.isBlank()) {
            log.warn("Internal API called but app.internal-api-key is not configured — denying.");
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Internal API disabled");
        }
        byte[] x = expected.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] y = provided == null ? new byte[0] : provided.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (!java.security.MessageDigest.isEqual(x, y)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Invalid internal key");
        }
    }
}
