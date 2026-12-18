package com.daf360.rh.mission.city;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * City suggestions of « Nouvelle mission » ({@code app.mission-cities.*}).
 *
 * {@code provider}: {@code auto} (default) takes Google Places when a key is set, else GeoNames
 * when a username is set, else Photon (OpenStreetMap, keyless, best effort — fine for a local
 * base, not something to lean on in production). {@code none} turns the suggestions off: the
 * field stays plain free text.
 */
@Data
@Component
@ConfigurationProperties(prefix = "app.mission-cities")
public class MissionCityProperties {
    private String provider = "auto";
    /** Google Cloud key with « Places API (New) » enabled. */
    private String googleApiKey = "";
    /** Free account on geonames.org with the web services enabled. */
    private String geonamesUsername = "";
    private String photonUrl = "https://photon.komoot.io";
    /** Language of the city names. */
    private String language = "fr";
    private int maxResults = 8;
    private int timeoutMs = 4000;
    /** City names do not move: a day of cache keeps the provider's quota for new queries. */
    private int cacheTtlMinutes = 1440;
    private int cacheMaxEntries = 5000;
}
