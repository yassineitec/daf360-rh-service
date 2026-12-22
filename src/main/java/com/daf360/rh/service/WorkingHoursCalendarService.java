package com.daf360.rh.service;

import com.daf360.rh.domain.WorkingTimeRegime;
import com.daf360.rh.repository.WorkingTimeRegimeRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The hours ONE full-time employee of a country is expected to work in each month of a year --
 * the denominator of the P&amp;L "Average FTE" (facturation-service divides the month's Timesheet
 * hours by it).
 *
 * <p>For every day of the month: the country's rest days ({@code pays_weekends}, the same ones
 * leave requests use -- Tunisia Saturday/Sunday, Egypt Friday/Saturday) and its public holidays
 * (recurring ones included, {@link WorkingDayCalculator}) are skipped; every other day adds
 * {@code hours_per_week / days_per_week} of the regime ACTIVE that day: an active seasonal regime
 * whose window covers the date (e.g. Tunisia's summer "séance unique") wins over the country's
 * active default regime -- the same precedence as {@link RegimeResolutionService}, without the
 * per-employee levels (this is a country figure).
 *
 * <p>A month with even one working day that no regime covers is left out rather than given a
 * partial figure: the caller then falls back to the period's manual Average FTE.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class WorkingHoursCalendarService {

    private final WorkingDayCalculator workingDayCalculator;
    private final WorkingTimeRegimeRepository regimeRepository;

    /** Month (1-12) -&gt; expected hours per full-time employee; months without a regime absent. */
    public Map<Integer, BigDecimal> expectedHoursByMonth(Long paysId, int year) {
        Set<DayOfWeek> weekend = workingDayCalculator.weekendFor(paysId);
        Set<LocalDate> holidays = workingDayCalculator.holidaysBetween(paysId,
                LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31));
        List<WorkingTimeRegime> regimes = regimeRepository.findByPaysIdAndIsActiveTrue(paysId);
        Map<Integer, BigDecimal> out = expectedHoursByMonth(year, weekend, holidays, regimes);
        if (out.size() < 12) {
            log.warn("Working-hours calendar paysId={} year={}: no regime for {} month(s) -- "
                    + "no default regime configured for the country?", paysId, year, 12 - out.size());
        }
        return out;
    }

    static Map<Integer, BigDecimal> expectedHoursByMonth(int year, Set<DayOfWeek> weekend,
                                                         Set<LocalDate> holidays,
                                                         Collection<WorkingTimeRegime> regimes) {
        List<WorkingTimeRegime> active = regimes.stream()
                .filter(r -> Boolean.TRUE.equals(r.getIsActive()))
                .toList();
        // Same order as WorkingTimeRegimeRepository#findActiveSeasonalForPays: the most recently
        // started window wins when several overlap.
        List<WorkingTimeRegime> seasonal = active.stream()
                .filter(r -> r.getSeasonalFrom() != null)
                .sorted(Comparator.comparing(WorkingTimeRegime::getSeasonalFrom)
                        .thenComparing(WorkingTimeRegime::getId, Comparator.nullsFirst(Comparator.naturalOrder()))
                        .reversed())
                .toList();
        WorkingTimeRegime defaultRegime = active.stream()
                .filter(r -> Boolean.TRUE.equals(r.getIsDefault()) && r.getSeasonalFrom() == null)
                .findFirst().orElse(null);

        Map<Integer, BigDecimal> out = new LinkedHashMap<>();
        for (int m = 1; m <= 12; m++) {
            YearMonth ym = YearMonth.of(year, m);
            BigDecimal total = BigDecimal.ZERO;
            boolean complete = true;
            for (int d = 1; d <= ym.lengthOfMonth(); d++) {
                LocalDate day = ym.atDay(d);
                if (weekend.contains(day.getDayOfWeek()) || holidays.contains(day)) continue;
                WorkingTimeRegime r = regimeOn(day, seasonal, defaultRegime);
                BigDecimal daily = r != null ? dailyHours(r) : null;
                if (daily == null) {
                    complete = false;
                    break;
                }
                total = total.add(daily);
            }
            if (complete) out.put(m, total.setScale(2, RoundingMode.HALF_UP));
        }
        return out;
    }

    private static WorkingTimeRegime regimeOn(LocalDate day, List<WorkingTimeRegime> seasonal,
                                              WorkingTimeRegime defaultRegime) {
        for (WorkingTimeRegime r : seasonal) {
            if (!r.getSeasonalFrom().isAfter(day) && (r.getSeasonalTo() == null || !r.getSeasonalTo().isBefore(day))) {
                return r;
            }
        }
        return defaultRegime;
    }

    /** hours_per_week / days_per_week; null for a regime that cannot say. */
    private static BigDecimal dailyHours(WorkingTimeRegime r) {
        if (r.getHoursPerWeek() == null || r.getDaysPerWeek() == null || r.getDaysPerWeek() <= 0) return null;
        return r.getHoursPerWeek().divide(BigDecimal.valueOf(r.getDaysPerWeek()), 6, RoundingMode.HALF_UP);
    }
}
