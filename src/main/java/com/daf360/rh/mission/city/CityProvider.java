package com.daf360.rh.mission.city;

import java.util.List;

/**
 * A source of city names for the mission form. {@link CitySearchService} picks one by
 * configuration and owns validation, caching and error handling: an implementation only
 * translates one request and may throw on any failure.
 */
public interface CityProvider {

    /** Configuration value that selects this provider: {@code google}, {@code geonames}, {@code photon}. */
    String id();

    /** False when a credential it needs is missing — {@code auto} then skips it. */
    boolean configured();

    /**
     * Cities of {@code countryIso} matching {@code query}, most relevant first.
     *
     * @param countryIso ISO 3166-1 alpha-2, upper case (« FR »)
     * @param query      what the user typed, trimmed, never blank
     * @param language   ISO 639-1 language of the names (« fr »)
     * @param limit      maximum number of rows wanted
     */
    List<CitySuggestion> search(String countryIso, String query, String language, int limit);
}
