package com.daf360.rh.mission.city;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Set;

/**
 * Photon (komoot, OpenStreetMap data): keyless, the fallback of {@code auto}. The public server
 * promises nothing (fair use, no SLA) — good enough for a local base; set a Google key or a
 * GeoNames username anywhere it matters, or point {@code photon-url} at a self-hosted Photon.
 */
@Component
class PhotonCityProvider implements CityProvider {

    /** The only languages the public Photon index carries; anything else falls back to the default names. */
    private static final Set<String> LANGUAGES = Set.of("fr", "en", "de");

    private final MissionCityProperties props;
    private final RestClient http;

    PhotonCityProvider(MissionCityProperties props) {
        this.props = props;
        this.http = CityHttp.client(props);
    }

    @Override public String id() { return "photon"; }

    @Override public boolean configured() { return CityHttp.blankToNull(props.getPhotonUrl()) != null; }

    @Override
    public List<CitySuggestion> search(String countryIso, String query, String language, int limit) {
        String base = props.getPhotonUrl().trim().replaceAll("/+$", "");
        String lang = LANGUAGES.contains(language) ? language : "default";
        // Ask for a few more: the country filter is re-checked below, and duplicates are dropped upstream.
        Response resp = http.get()
                .uri(base + "/api/?q={q}&limit={n}&lang={l}&layer=city&countrycode={c}",
                        query, limit * 2, lang, countryIso)
                .retrieve()
                .body(Response.class);
        if (resp == null || resp.features() == null) return List.of();
        return resp.features().stream()
                .map(Feature::properties)
                .filter(p -> p != null && CityHttp.blankToNull(p.name()) != null
                        && countryIso.equalsIgnoreCase(p.countrycode()))
                .map(p -> new CitySuggestion(p.name().trim(), CityHttp.blankToNull(p.state())))
                .limit(limit)
                .toList();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Response(List<Feature> features) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Feature(Properties properties) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Properties(String name, String state, String countrycode) {}
}
