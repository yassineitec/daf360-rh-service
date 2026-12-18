package com.daf360.rh.internship;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class InternshipCurrencyTest {
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    InternshipCurrency currency = new InternshipCurrency(jdbc);

    void devise(long pays, String value) {
        when(jdbc.queryForList(contains("parameter_sets"), eq(String.class), eq(pays)))
                .thenReturn(value == null ? List.of() : List.of(value));
    }
    void iso(long pays, String iso) {
        when(jdbc.queryForList(contains("FROM pays"), eq(String.class), eq(pays)))
                .thenReturn(iso == null ? List.of() : List.of(iso));
    }

    @Test void deviseParameter_wins() {
        devise(179L, " eur ");
        iso(179L, "TN");
        assertThat(currency.of(179L)).isEqualTo("EUR");
    }

    @Test void noParameter_tunisia_isTnd() {
        devise(179L, null);
        iso(179L, "TN");
        assertThat(currency.of(179L)).isEqualTo("TND");
    }

    @Test void noParameter_egypt_isUsd() {
        devise(53L, null);
        iso(53L, "eg");
        assertThat(currency.of(53L)).isEqualTo("USD");
    }

    @Test void blankParameter_fallsBackToIso() {
        devise(53L, "  ");
        iso(53L, "EG");
        assertThat(currency.of(53L)).isEqualTo("USD");
    }

    @Test void nonIsoParameter_isIgnored() {
        devise(179L, "Dinar");
        iso(179L, "TN");
        assertThat(currency.of(179L)).isEqualTo("TND");
    }

    @Test void otherCountryWithoutParameter_isNull() {
        devise(70L, null);
        iso(70L, "FR");
        assertThat(currency.of(70L)).isNull();
    }

    @Test void unknownCountry_isNull() {
        devise(71L, null);
        iso(71L, null);
        assertThat(currency.of(71L)).isNull();
    }

    @Test void nullCountry_isNull_withoutQuery() {
        assertThat(currency.of(null)).isNull();
        verifyNoInteractions(jdbc);
    }
}
