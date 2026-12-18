package com.daf360.rh.mission.city;

import org.springframework.http.HttpHeaders;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** The HTTP client the city providers share: short timeouts, the form is waiting on it. */
final class CityHttp {

    private CityHttp() {}

    static RestClient client(MissionCityProperties props) {
        SimpleClientHttpRequestFactory f = new SimpleClientHttpRequestFactory();
        f.setConnectTimeout(props.getTimeoutMs());
        f.setReadTimeout(props.getTimeoutMs());
        return RestClient.builder()
                .requestFactory(f)
                .defaultHeader(HttpHeaders.USER_AGENT, "DAF360-RH/1.0")
                .build();
    }

    static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
