package com.daf360.rh.payrolllock;

import com.daf360.rh.config.AppProperties;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class PayrollPeriodLockClientTest {

    private HttpServer server;

    @AfterEach
    void stop() { if (server != null) server.stop(0); }

    private AppProperties props(String url, String key) {
        AppProperties p = new AppProperties();
        p.setPayrollApiBaseUrl(url);
        p.setInternalApiKey(key);
        return p;
    }

    private String serve(int status, String body, AtomicReference<String> seenQuery, AtomicReference<String> seenKey) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/payroll/internal/period-lock", ex -> {
            if (seenQuery != null) seenQuery.set(ex.getRequestURI().getQuery());
            if (seenKey != null) seenKey.set(ex.getRequestHeaders().getFirst("X-Internal-Key"));
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(status, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Test
    void blankUrl_failsOpen() {
        var c = new PayrollPeriodLockClient(props("", "k"));
        assertThat(c.check(1L, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 3))).isEmpty();
    }

    @Test
    void blankKey_failsOpen() {
        var c = new PayrollPeriodLockClient(props("http://127.0.0.1:1", " "));
        assertThat(c.check(1L, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 3))).isEmpty();
    }

    @Test
    void unreachable_failsOpen() {
        var c = new PayrollPeriodLockClient(props("http://127.0.0.1:1", "k"));
        assertThat(c.check(1L, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 3))).isEmpty();
    }

    @Test
    void errorStatus_failsOpen() throws Exception {
        String url = serve(500, "{}", null, null);
        var c = new PayrollPeriodLockClient(props(url, "k"));
        assertThat(c.check(1L, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 3))).isEmpty();
    }

    @Test
    void unreadableBody_failsOpen() throws Exception {
        String url = serve(200, "not json", null, null);
        var c = new PayrollPeriodLockClient(props(url, "k"));
        assertThat(c.check(1L, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 3))).isEmpty();
    }

    @Test
    void lockedResponse_isParsed_andKeyAndQuerySent() throws Exception {
        AtomicReference<String> q = new AtomicReference<>();
        AtomicReference<String> k = new AtomicReference<>();
        String url = serve(200, """
            {"paysId":1,"months":[{"year":2026,"month":11,"lock":"DEADLINE_PASSED","deadline":"2026-11-25","closed":false}],
             "locked":true,"lockedMonth":{"year":2026,"month":11,"lock":"DEADLINE_PASSED","deadline":"2026-11-25"},
             "message":"Saisie verrouillée pour la paie de 11/2026 : date limite du 25/11/2026 dépassée.","extra":1}
            """, q, k);
        var c = new PayrollPeriodLockClient(props(url + "/", "secret-k"));
        Optional<PayrollPeriodLockClient.LockCheck> r = c.check(1L, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 3));
        assertThat(r).isPresent();
        assertThat(r.get().locked()).isTrue();
        assertThat(r.get().lockedMonth().lock()).isEqualTo("DEADLINE_PASSED");
        assertThat(r.get().lockedMonth().month()).isEqualTo(11);
        assertThat(r.get().months()).hasSize(1);
        assertThat(r.get().message()).contains("11/2026");
        assertThat(q.get()).isEqualTo("paysId=1&from=2026-11-01&to=2026-11-03");
        assertThat(k.get()).isEqualTo("secret-k");
    }
}
