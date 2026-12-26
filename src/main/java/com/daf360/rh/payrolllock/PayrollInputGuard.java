package com.daf360.rh.payrolllock;

import com.daf360.rh.common.PermissionCatalog;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.payrolllock.PayrollPeriodLockClient.LockCheck;
import com.daf360.rh.payrolllock.PayrollPeriodLockClient.MonthLock;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Refuses (409 {@link ErrorCode#PAYROLL_INPUT_LOCKED}) an RH write that changes the payroll
 * inputs of a locked payroll month (spec 2026-12-25 §1.4):
 * <ul>
 *   <li>CLOSED month → always refused (the month must be reopened in payroll);</li>
 *   <li>DEADLINE_PASSED → refused unless the actor holds
 *       {@link PermissionCatalog#PAYROLL_BYPASS_INPUT_DEADLINE};</li>
 *   <li>payroll unreachable / not configured → allowed (see {@link PayrollPeriodLockClient}).</li>
 * </ul>
 * Call it BEFORE any balance or state change.
 */
@Component
@RequiredArgsConstructor
public class PayrollInputGuard {

    static final String CLOSED = "CLOSED";
    static final String DEADLINE_PASSED = "DEADLINE_PASSED";

    private final PayrollPeriodLockClient client;

    /** Memo of one batch (see {@link #beginBatch()}); per thread, so concurrent requests never share it. */
    private static final class Batch {
        final Map<List<Object>, Optional<LockCheck>> memo = new HashMap<>();
        boolean clientFailed;
    }

    private final ThreadLocal<Batch> batch = new ThreadLocal<>();

    /**
     * Starts a batch on this thread: identical (pays, from, to) checks hit payroll once, and after
     * the first failed call no further call is made (fail-open) — a bulk approval must not stack
     * one HTTP timeout per request inside its transaction. Always pair with {@link #endBatch()}
     * in a {@code finally}.
     */
    public void beginBatch() {
        batch.set(new Batch());
    }

    public void endBatch() {
        batch.remove();
    }

    private Optional<LockCheck> lookup(Long paysId, LocalDate start, LocalDate end) {
        Batch b = batch.get();
        if (b == null) return client.check(paysId, start, end);
        List<Object> key = List.of(paysId, start, end);
        Optional<LockCheck> cached = b.memo.get(key);
        if (cached != null) return cached;
        if (b.clientFailed) return Optional.empty();
        Optional<LockCheck> res = client.check(paysId, start, end);
        if (res.isEmpty()) b.clientFailed = true;
        else b.memo.put(key, res);
        return res;
    }

    /** @throws AppException 409 PAYROLL_INPUT_LOCKED when a touched payroll month is locked for this actor. */
    public void requireOpen(Long paysId, LocalDate from, LocalDate to) {
        violation(paysId, from, to).ifPresent(msg -> {
            throw new AppException(ErrorCode.PAYROLL_INPUT_LOCKED, msg);
        });
    }

    /** The refusal message when the range is locked for the current actor, empty when the write may proceed. */
    public Optional<String> violation(Long paysId, LocalDate from, LocalDate to) {
        if (paysId == null || from == null) return Optional.empty();
        LocalDate end = to != null ? to : from;
        LocalDate start = from;
        if (end.isBefore(start)) { LocalDate t = start; start = end; end = t; }

        Optional<LockCheck> res = lookup(paysId, start, end);
        if (res.isEmpty() || !res.get().locked()) return Optional.empty();
        LockCheck check = res.get();

        MonthLock month = firstClosed(check);
        boolean closed = month != null;
        if (!closed) month = check.lockedMonth();
        if (!closed && hasBypass()) return Optional.empty();

        String msg = check.message();
        if (msg == null || msg.isBlank()) msg = fallbackMessage(month, closed);
        return Optional.of(msg);
    }

    private static MonthLock firstClosed(LockCheck check) {
        if (check.lockedMonth() != null && CLOSED.equals(check.lockedMonth().lock())) return check.lockedMonth();
        if (check.months() == null) return null;
        return check.months().stream()
                .filter(m -> CLOSED.equals(m.lock()) || Boolean.TRUE.equals(m.closed()))
                .findFirst().orElse(null);
    }

    private static boolean hasBypass() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> PermissionCatalog.PAYROLL_BYPASS_INPUT_DEADLINE.equals(a.getAuthority())
                        || PermissionCatalog.PAYROLL_SUPER_ADMIN.equals(a.getAuthority()));
    }

    static String fallbackMessage(MonthLock m, boolean closed) {
        if (m == null) return "Saisie verrouillée : la paie de ce mois n'accepte plus de saisie.";
        String period = String.format("%02d/%d", m.month(), m.year());
        if (closed) return "Saisie verrouillée : la paie de " + period + " est clôturée — demandez sa réouverture.";
        String deadline = m.deadline();
        try {
            if (deadline != null) deadline = LocalDate.parse(deadline).format(DateTimeFormatter.ofPattern("dd/MM/yyyy"));
        } catch (Exception ignored) { /* keep raw text */ }
        return "Saisie verrouillée pour la paie de " + period + " : date limite du "
                + (deadline != null ? deadline : "?") + " dépassée.";
    }
}
