package com.daf360.rh.service;

import com.daf360.rh.config.AppProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;

/** Calls to payroll-service's internal endpoints, authenticated by the shared X-Internal-Key. */
@Slf4j
@Component
@RequiredArgsConstructor
public class PayrollInternalClient {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    /** Longer than a plain read: payroll reads the family situation back from this service. */
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(10);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final AppProperties appProperties;

    /**
     * The response body ("" when there is none), or empty when payroll is not configured,
     * unreachable, or refused. Never throws.
     *
     * @param what the subject of the call, for the log
     */
    public Optional<String> post(String path, Map<String, ?> body, String what) {
        String base = appProperties.getPayrollApiBaseUrl();
        String key = appProperties.getInternalApiKey();
        if (base == null || base.isBlank() || key == null || key.isBlank()) {
            log.warn("{} not sent: app.payroll-api-base-url or app.internal-api-key is empty.", what);
            return Optional.empty();
        }
        try {
            SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(CONNECT_TIMEOUT);
            factory.setReadTimeout(READ_TIMEOUT);
            String answer = RestClient.builder().requestFactory(factory).build()
                    .post().uri(base.replaceAll("/+$", "") + path)
                    .header("X-Internal-Key", key)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(JSON.writeValueAsString(body))
                    .retrieve()
                    .body(String.class);
            log.info("{} received by payroll.", what);
            return Optional.of(answer == null ? "" : answer);
        } catch (RestClientResponseException ex) {
            log.warn("{} refused by payroll: {} {}", what, ex.getStatusCode().value(), ex.getResponseBodyAsString());
        } catch (Exception ex) {
            log.warn("{} not sent to payroll", what, ex);
        }
        return Optional.empty();
    }
}
