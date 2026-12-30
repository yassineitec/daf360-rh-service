package com.daf360.rh.lifecycle;

import com.daf360.rh.config.AppProperties;
import com.daf360.rh.domain.CdiConversionRequest;
import com.daf360.rh.domain.EmployeeProfile;
import com.daf360.rh.dto.lifecycle.ContractDetailDto;
import com.daf360.rh.repository.CdiConversionRequestRepository;
import com.daf360.rh.repository.EmployeeProfileRepository;
import com.daf360.rh.service.CdiSalaryTransfer;
import com.daf360.rh.service.PayrollInternalClient;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The validated CDI salary goes to payroll as a change to approve; a failure never throws. */
class CdiSalaryTransferTest {

    private final CdiConversionRequestRepository requests = mock(CdiConversionRequestRepository.class);
    private final EmployeeProfileRepository profiles = mock(EmployeeProfileRepository.class);
    private final AppProperties props = new AppProperties();
    private final CdiSalaryTransfer transfer = new CdiSalaryTransfer(requests, profiles, new PayrollInternalClient(props));
    private final CdiConversionRequest request = new CdiConversionRequest();

    private HttpServer payroll;
    private int code = 200;
    private String answer = "{\"status\":\"SUBMITTED\",\"requestId\":5}";
    private String path, body, key;

    @BeforeEach
    void setUp() throws Exception {
        payroll = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        payroll.createContext("/", ex -> {
            path = ex.getRequestURI().toString();
            key = ex.getRequestHeaders().getFirst("X-Internal-Key");
            body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            byte[] out = answer.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(code, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        payroll.start();
        props.setPayrollApiBaseUrl("http://127.0.0.1:" + payroll.getAddress().getPort());
        props.setInternalApiKey("k");

        request.setId(3L);
        request.setContractId(11L);
        request.setEmployeeProfileId(300L);
        request.setPaysId(179L);
        request.setValidatedNetSalary(new BigDecimal("2500.000"));
        request.setConvertedContractId(12L);
        when(requests.findFirstByContractIdOrderByCreatedAtDescIdDesc(11L)).thenReturn(Optional.of(request));
        when(profiles.findById(300L)).thenReturn(Optional.of(EmployeeProfile.builder().id(300L).userId(200L).build()));
    }

    @AfterEach
    void stop() {
        payroll.stop(0);
    }

    private String send() {
        return transfer.transfer(11L, ContractDetailDto.builder().id(12L).dateDebut(LocalDate.of(2027, 1, 1)).build(), 99L);
    }

    @Test
    void validatedSalary_isSubmitted() {
        assertThat(send()).isEqualTo("SUBMITTED");
        assertThat(path).isEqualTo("/api/payroll/internal/salary-changes/200/cdi-conversion?actorUserId=99");
        assertThat(key).isEqualTo("k");
        assertThat(body).contains("\"netSalary\":2500.000", "\"paysId\":179", "\"effectiveDate\":\"2027-01-01\"");
    }

    @Test
    void payrollAnswer_isReported() {
        answer = "{\"status\":\"PENDING_EXISTS\"}";
        assertThat(send()).isEqualTo("PENDING_EXISTS");
        answer = "{\"status\":\"NO_SALARY\"}";
        assertThat(send()).isEqualTo("NO_SALARY");
        answer = "<html>";
        assertThat(send()).isEqualTo("FAILED");
    }

    @Test
    void refusedOrDown_neverThrows() {
        code = 400;
        assertThat(send()).isEqualTo("FAILED");
        payroll.stop(0);
        assertThat(send()).isEqualTo("FAILED");
    }

    @Test
    void noValidatedRequestBehindThisCdi_sendsNothing() {
        request.setConvertedContractId(99L);
        assertThat(send()).isNull();
        when(requests.findFirstByContractIdOrderByCreatedAtDescIdDesc(11L)).thenReturn(Optional.empty());
        assertThat(send()).isNull();
        assertThat(path).isNull();
    }
}
