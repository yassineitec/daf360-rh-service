package com.daf360.rh.mission.city;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;

/**
 * GeoNames « search » web service: populated places (featureClass P) whose name starts with
 * the query, largest first. Needs a free geonames.org account with the web services enabled.
 */
@Component
class GeoNamesCityProvider implements CityProvider {

    private static final String URL = "https://secure.geonames.org/searchJSON";

    private final MissionCityProperties props;
    private final RestClient http;

    GeoNamesCityProvider(MissionCityProperties props) {
        this.props = props;
        this.http = CityHttp.client(props);
    }

    @Override public String id() { return "geonames"; }

    @Override public boolean configured() { return CityHttp.blankToNull(props.getGeonamesUsername()) != null; }

    @Override
    public List<CitySuggestion> search(String countryIso, String query, String language, int limit) {
        Response resp = http.get()
                .uri(URL + "?name_startsWith={q}&country={c}&featureClass=P&orderby=population"
                        + "&maxRows={n}&lang={l}&username={u}",
                        query, countryIso, limit, language, props.getGeonamesUsername().trim())
                .retrieve()
                .body(Response.class);
        if (resp == null) return List.of();
        // GeoNames answers 200 with a « status » object on errors (quota, unknown user…).
        if (resp.status() != null) {
            throw new IllegalStateException("GeoNames: " + resp.status().message());
        }
        if (resp.geonames() == null) return List.of();
        return resp.geonames().stream()
                .filter(g -> CityHttp.blankToNull(g.name()) != null)
                .map(g -> new CitySuggestion(g.name().trim(), CityHttp.blankToNull(g.adminName1())))
                .limit(limit)
                .toList();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Response(List<Place> geonames, Status status) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Place(String name, String adminName1) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Status(String message, Integer value) {}
}
