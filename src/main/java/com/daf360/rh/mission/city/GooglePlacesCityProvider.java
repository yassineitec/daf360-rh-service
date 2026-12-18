package com.daf360.rh.mission.city;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Google « Places API (New) » Autocomplete, restricted to cities of one country.
 * POST https://places.googleapis.com/v1/places:autocomplete — the key travels in a header.
 */
@Component
class GooglePlacesCityProvider implements CityProvider {

    private static final String URL = "https://places.googleapis.com/v1/places:autocomplete";

    private final MissionCityProperties props;
    private final RestClient http;

    GooglePlacesCityProvider(MissionCityProperties props) {
        this.props = props;
        this.http = CityHttp.client(props);
    }

    @Override public String id() { return "google"; }

    @Override public boolean configured() { return CityHttp.blankToNull(props.getGoogleApiKey()) != null; }

    @Override
    public List<CitySuggestion> search(String countryIso, String query, String language, int limit) {
        Map<String, Object> body = Map.of(
                "input", query,
                "includedPrimaryTypes", List.of("(cities)"),
                "includedRegionCodes", List.of(countryIso.toLowerCase()),
                "languageCode", language);
        Response resp = http.post()
                .uri(URL)
                .header("X-Goog-Api-Key", props.getGoogleApiKey().trim())
                .header("X-Goog-FieldMask", "suggestions.placePrediction.structuredFormat")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(Response.class);
        if (resp == null || resp.suggestions() == null) return List.of();
        return resp.suggestions().stream()
                .map(Suggestion::placePrediction)
                .filter(Objects::nonNull)
                .map(PlacePrediction::structuredFormat)
                .filter(f -> f != null && f.mainText() != null && CityHttp.blankToNull(f.mainText().text()) != null)
                .map(f -> new CitySuggestion(f.mainText().text().trim(), region(f.secondaryText())))
                .limit(limit)
                .toList();
    }

    /** « Île-de-France, France » → « Île-de-France »; « France » alone → null (the country is already chosen). */
    private static String region(Text secondary) {
        String s = secondary == null ? null : CityHttp.blankToNull(secondary.text());
        if (s == null) return null;
        int comma = s.lastIndexOf(',');
        return comma < 0 ? null : CityHttp.blankToNull(s.substring(0, comma));
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Response(List<Suggestion> suggestions) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Suggestion(PlacePrediction placePrediction) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record PlacePrediction(StructuredFormat structuredFormat) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record StructuredFormat(Text mainText, Text secondaryText) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Text(String text) {}
}
