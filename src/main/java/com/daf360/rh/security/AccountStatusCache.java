package com.daf360.rh.security;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Is this account still allowed to act? Read on every authenticated request by
 * {@link JwtAuthFilter}, so an archived account (`Users.isActive = 0`, set from
 * Administration › Utilisateurs) is refused even while it still holds a valid token.
 *
 * WHY A CACHE
 * -----------------------------------------------------------------------------
 * A JWT is valid until it expires (1 h): without this check, archiving an account would only
 * take effect at its next refresh. One query per request would be the honest version, but
 * every screen fires a dozen calls — a short-lived per-user cache keeps it to one query per
 * user every {@link #TTL_MS} ms, and {@link #evict} makes an archive made HERE immediate.
 *
 * FAIL OPEN ON A DATABASE ERROR
 * -----------------------------------------------------------------------------
 * If the lookup itself fails the account is treated as active: the request then fails or
 * succeeds on its own merits (the same database is behind it). Refusing every request of
 * every user because one SELECT timed out would turn a hiccup into an outage.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AccountStatusCache {

    static final long TTL_MS = 30_000;

    private record Entry(boolean active, long expiresAt) {}

    private final JdbcTemplate jdbc;
    private final Map<Long, Entry> cache = new ConcurrentHashMap<>();

    public boolean isActive(Long userId) {
        if (userId == null) return true;
        long now = System.currentTimeMillis();
        Entry e = cache.get(userId);
        if (e != null && e.expiresAt() > now) return e.active();
        try {
            List<Boolean> rows = jdbc.queryForList(
                    "SELECT isActive FROM [dbo].[Users] WHERE id = ?", Boolean.class, userId);
            // No row = not an account of this register (service token, deleted row): not ours
            // to refuse. A NULL isActive is read as active, as everywhere else in the app.
            boolean active = rows.isEmpty() || rows.get(0) == null || rows.get(0);
            cache.put(userId, new Entry(active, now + TTL_MS));
            return active;
        } catch (Exception ex) {
            log.warn("Account status lookup failed for user {}: {}", userId, ex.getMessage());
            return true;
        }
    }

    /** Called right after an archive / unarchive so this instance applies it at once. */
    public void evict(Long userId) {
        if (userId != null) cache.remove(userId);
    }
}
