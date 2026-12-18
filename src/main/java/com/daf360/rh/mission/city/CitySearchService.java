package com.daf360.rh.mission.city;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * « Ville de destination » suggestions: picks the provider ({@link MissionCityProperties}),
 * validates the input, caches the answers and swallows provider failures.
 *
 * The field stays free text whatever happens here — a suggestion is a convenience, never a
 * condition: an outage, a quota hit or a misconfigured key answers an empty list (logged), not
 * an error that would put a red banner on the mission form.
 */
@Slf4j
@Service
public class CitySearchService {

    private static final Pattern ISO2 = Pattern.compile("^[A-Za-z]{2}$");
    private static final int MAX_QUERY = 80;

    private final MissionCityProperties props;
    private final List<CityProvider> providers;
    private final Map<String, CacheEntry> cache;

    private record CacheEntry(List<CitySuggestion> rows, Instant expiresAt) {}

    public CitySearchService(MissionCityProperties props, List<CityProvider> providers) {
        this.props = props;
        this.providers = providers;
        int max = Math.max(100, props.getCacheMaxEntries());
        // Access-ordered LinkedHashMap = a small LRU; synchronized on every access below.
        this.cache = new LinkedHashMap<>(256, 0.75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<String, CacheEntry> eldest) {
                return size() > max;
            }
        };
    }

    public List<CitySuggestion> search(String country, String query) {
        if (country == null || !ISO2.matcher(country.trim()).matches()) return List.of();
        String q = query == null ? "" : query.strip();
        if (q.isEmpty()) return List.of();
        if (q.length() > MAX_QUERY) q = q.substring(0, MAX_QUERY);

        Optional<CityProvider> provider = provider();
        if (provider.isEmpty()) return List.of();
        CityProvider p = provider.get();

        String iso = country.trim().toUpperCase(Locale.ROOT);
        String lang = props.getLanguage() == null || props.getLanguage().isBlank() ? "fr" : props.getLanguage().trim();
        int limit = Math.max(1, Math.min(props.getMaxResults(), 20));
        String key = p.id() + '|' + iso + '|' + lang + '|' + q.toLowerCase(Locale.ROOT);

        synchronized (cache) {
            CacheEntry hit = cache.get(key);
            if (hit != null && hit.expiresAt().isAfter(Instant.now())) return hit.rows();
        }
        try {
            List<CitySuggestion> rows = dedupe(p.search(iso, q, lang, limit), limit);
            synchronized (cache) {
                cache.put(key, new CacheEntry(rows, Instant.now().plus(Duration.ofMinutes(Math.max(1, props.getCacheTtlMinutes())))));
            }
            return rows;
        } catch (RuntimeException e) {
            // Not cached: the next keystroke tries again.
            log.warn("City suggestions failed provider={} country={}: {}", p.id(), iso, e.getMessage());
            return List.of();
        }
    }

    /** The provider in use, for the logs and the response header. Empty = suggestions off. */
    public Optional<CityProvider> provider() {
        String wanted = props.getProvider() == null ? "auto" : props.getProvider().trim().toLowerCase(Locale.ROOT);
        if (wanted.equals("none") || wanted.isEmpty()) return Optional.empty();
        if (!wanted.equals("auto")) {
            return providers.stream().filter(p -> p.id().equals(wanted) && p.configured()).findFirst();
        }
        for (String id : List.of("google", "geonames", "photon")) {
            Optional<CityProvider> p = providers.stream().filter(x -> x.id().equals(id) && x.configured()).findFirst();
            if (p.isPresent()) return p;
        }
        return Optional.empty();
    }

    /** Same name + same region once (providers repeat a city split into several entries). */
    private static List<CitySuggestion> dedupe(List<CitySuggestion> rows, int limit) {
        if (rows == null || rows.isEmpty()) return List.of();
        Set<String> seen = new LinkedHashSet<>();
        return rows.stream()
                .filter(r -> seen.add((r.name() + '|' + (r.region() == null ? "" : r.region())).toLowerCase(Locale.ROOT)))
                .limit(limit)
                .toList();
    }
}
