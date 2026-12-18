package com.daf360.rh.mission.city;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CitySearchServiceTest {

    /** Records every call; answers {@code rows}, or throws when {@code fail}. */
    private static final class FakeProvider implements CityProvider {
        final String id;
        final boolean configured;
        List<CitySuggestion> rows = List.of(new CitySuggestion("Paris", "Île-de-France"));
        boolean fail;
        final List<String> calls = new ArrayList<>();

        FakeProvider(String id, boolean configured) { this.id = id; this.configured = configured; }

        @Override public String id() { return id; }
        @Override public boolean configured() { return configured; }
        @Override public List<CitySuggestion> search(String c, String q, String l, int n) {
            calls.add(c + "|" + q + "|" + l + "|" + n);
            if (fail) throw new IllegalStateException("down");
            return rows;
        }
    }

    private static MissionCityProperties props(String provider) {
        MissionCityProperties p = new MissionCityProperties();
        p.setProvider(provider);
        return p;
    }

    @Test
    void autoPrefersGoogleThenGeoNamesThenPhoton() {
        FakeProvider google = new FakeProvider("google", false);
        FakeProvider geonames = new FakeProvider("geonames", true);
        FakeProvider photon = new FakeProvider("photon", true);
        CitySearchService s = new CitySearchService(props("auto"), List.of(photon, google, geonames));

        assertThat(s.provider()).map(CityProvider::id).contains("geonames");
    }

    @Test
    void explicitProviderWithoutCredentialIsOff() {
        CitySearchService s = new CitySearchService(props("google"), List.of(new FakeProvider("google", false)));

        assertThat(s.provider()).isEmpty();
        assertThat(s.search("FR", "pa")).isEmpty();
    }

    @Test
    void noneTurnsSuggestionsOff() {
        FakeProvider photon = new FakeProvider("photon", true);
        CitySearchService s = new CitySearchService(props("none"), List.of(photon));

        assertThat(s.search("FR", "pa")).isEmpty();
        assertThat(photon.calls).isEmpty();
    }

    @Test
    void normalisesInputAndCachesCaseInsensitively() {
        FakeProvider photon = new FakeProvider("photon", true);
        CitySearchService s = new CitySearchService(props("auto"), List.of(photon));

        assertThat(s.search(" fr ", "  Pa ")).extracting(CitySuggestion::name).containsExactly("Paris");
        s.search("FR", "pa");

        assertThat(photon.calls).containsExactly("FR|Pa|fr|8");
    }

    @Test
    void rejectsBadInputWithoutCallingTheProvider() {
        FakeProvider photon = new FakeProvider("photon", true);
        CitySearchService s = new CitySearchService(props("auto"), List.of(photon));

        assertThat(s.search("FRA", "pa")).isEmpty();
        assertThat(s.search(null, "pa")).isEmpty();
        assertThat(s.search("FR", "   ")).isEmpty();
        assertThat(photon.calls).isEmpty();
    }

    @Test
    void failureAnswersEmptyAndIsNotCached() {
        FakeProvider photon = new FakeProvider("photon", true);
        photon.fail = true;
        CitySearchService s = new CitySearchService(props("auto"), List.of(photon));

        assertThat(s.search("FR", "pa")).isEmpty();
        photon.fail = false;
        assertThat(s.search("FR", "pa")).hasSize(1);
        assertThat(photon.calls).hasSize(2);
    }

    @Test
    void dropsDuplicates() {
        FakeProvider photon = new FakeProvider("photon", true);
        photon.rows = List.of(new CitySuggestion("Paris", "Île-de-France"),
                              new CitySuggestion("paris", "île-de-france"),
                              new CitySuggestion("Paris", "Texas"));
        CitySearchService s = new CitySearchService(props("auto"), List.of(photon));

        assertThat(s.search("FR", "par")).extracting(CitySuggestion::region)
                .containsExactly("Île-de-France", "Texas");
    }
}
