package com.daf360.rh.onboarding;

import com.daf360.rh.config.AppProperties;
import com.daf360.rh.domain.CandidateCostApproval;
import com.daf360.rh.domain.EmployeeProfile;
import com.daf360.rh.domain.JobOffer;
import com.daf360.rh.domain.enums.OfferStatus;
import com.daf360.rh.lists.ContractTypeRefs;
import com.daf360.rh.repository.CandidateCostApprovalRepository;
import com.daf360.rh.repository.JobOfferRepository;
import com.daf360.rh.service.HiringSalaryTransfer;
import com.daf360.rh.service.PayrollInternalClient;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The agreed salary reaches payroll on its own only when it is the figure finance approved. */
class HiringSalaryTransferTest {

    private final JobOfferRepository offers = mock(JobOfferRepository.class);
    private final CandidateCostApprovalRepository approvals = mock(CandidateCostApprovalRepository.class);
    private final ContractTypeRefs refs = mock(ContractTypeRefs.class);
    private final AppProperties props = new AppProperties();
    private final HiringSalaryTransfer transfer = new HiringSalaryTransfer(offers, approvals, refs, new PayrollInternalClient(props));

    private HttpServer payroll;
    private int answer = 200;
    private String path, body, key;

    @BeforeEach
    void setUp() throws Exception {
        payroll = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        payroll.createContext("/", ex -> {
            path = ex.getRequestURI().toString();
            key = ex.getRequestHeaders().getFirst("X-Internal-Key");
            body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            ex.sendResponseHeaders(answer, -1);
            ex.close();
        });
        payroll.start();
        props.setPayrollApiBaseUrl("http://127.0.0.1:" + payroll.getAddress().getPort());
        props.setInternalApiKey("k");

        when(refs.natureOf(eq("7"), any())).thenReturn("CDI");
        when(refs.natureOf(eq("8"), any())).thenReturn("CIVP");
        when(offers.findFirstByCandidateIdAndStatusOrderByDecidedAtDesc(20L, OfferStatus.ACCEPTED))
                .thenReturn(Optional.of(JobOffer.builder().id(5L).proposedSalary(new BigDecimal("2000.000")).build()));
        approvedFor("7");
    }

    @AfterEach
    void stop() {
        payroll.stop(0);
    }

    private void approvedFor(String contractTypeId) {
        when(approvals.findByJobOfferIdOrderBySubmittedAtDesc(5L)).thenReturn(List.of(
                CandidateCostApproval.builder().status("APPROVED").contractTypeId(contractTypeId).build()));
    }

    private String transfer(String net) {
        EmployeeProfile p = EmployeeProfile.builder().id(300L).userId(200L).paysId(1L)
                .contractTypeId("7").hireDate(LocalDate.of(2026, 12, 26)).build();
        return transfer.transfer(p, 20L, net == null ? null : new BigDecimal(net), 99L);
    }

    @Test
    void approvedFigure_isSent() {
        assertThat(transfer("2000")).isEqualTo(HiringSalaryTransfer.SAVED);
        assertThat(path).isEqualTo("/api/payroll/internal/employee-configs/200/hiring-salary?actorUserId=99");
        assertThat(key).isEqualTo("k");
        assertThat(body).contains("\"netSalary\":2000", "\"contractType\":\"CDI\"", "\"effectiveDate\":\"2026-12-26\"");
    }

    @Test
    void changedAmount_orOtherContract_isLeftToConfirm() {
        assertThat(transfer("2100")).isEqualTo(HiringSalaryTransfer.TO_CONFIRM);
        approvedFor("8");
        assertThat(transfer("2000")).isEqualTo(HiringSalaryTransfer.TO_CONFIRM);
        assertThat(path).isNull();
    }

    @Test
    void payrollRefusesOrIsDown_neverThrows() {
        answer = 400;
        assertThat(transfer("2000")).isEqualTo(HiringSalaryTransfer.FAILED);
        payroll.stop(0);
        assertThat(transfer("2000")).isEqualTo(HiringSalaryTransfer.FAILED);
        props.setPayrollApiBaseUrl("");
        assertThat(transfer("2000")).isEqualTo(HiringSalaryTransfer.FAILED);
    }

    @Test
    void noSalary_nothingToReport() {
        assertThat(transfer(null)).isNull();
    }
}
