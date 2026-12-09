package com.daf360.rh.history;

import com.daf360.rh.domain.Autorisation;
import com.daf360.rh.domain.LeaveRequest;
import com.daf360.rh.domain.enums.DemandeEtat;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.repository.AutorisationRepository;
import com.daf360.rh.repository.LeaveModificationRequestRepository;
import com.daf360.rh.repository.LeaveRequestRepository;
import com.daf360.rh.repository.TeletravailRepository;
import com.daf360.rh.security.TenantService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The chronology of a request: steps read from audit_log as RequestHistoryRecorder writes them,
 * the main steps of an older request rebuilt from its own columns, and who may read it.
 */
class RequestHistoryServiceTest {

    private static final long EMPLOYEE = 40224L;
    private static final long MANAGER  = 211L;

    /** audit_log rows: id, action, actor, old, new, timestamp. */
    private final List<Object[]> rows = new ArrayList<>();
    private LeaveRequestRepository leaves;
    private AutorisationRepository autorisations;
    private RequestHistoryService service;

    @BeforeEach
    void setUp() {
        JdbcTemplate jdbc = new JdbcTemplate() {
            @Override
            public <T> List<T> query(String sql, RowMapper<T> mapper, Object... args) {
                List<T> out = new ArrayList<>();
                try {
                    for (int i = 0; i < rows.size(); i++) out.add(mapper.mapRow(resultSet(rows.get(i)), i));
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
                return out;
            }
        };
        HistorySupport support = mock(HistorySupport.class);
        when(support.userNames(any())).thenReturn(Map.of(EMPLOYEE, "Iheb Kaabi", MANAGER, "Khalil Rebhi"));
        TenantService tenant = mock(TenantService.class);
        leaves = mock(LeaveRequestRepository.class);
        autorisations = mock(AutorisationRepository.class);
        LeaveModificationRequestRepository modifications = mock(LeaveModificationRequestRepository.class);
        when(modifications.findByAbsenceIdOrderByCreatedAtDesc(any())).thenReturn(List.of());
        service = new RequestHistoryService(jdbc, support, tenant, leaves, autorisations,
                mock(TeletravailRepository.class), modifications,
                mock(com.daf360.rh.service.LeaveApproverService.class));
    }

    private static ResultSet resultSet(Object[] r) throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getLong("id")).thenReturn((Long) r[0]);
        when(rs.getString("action")).thenReturn((String) r[1]);
        when(rs.getString("actor")).thenReturn((String) r[2]);
        when(rs.getString("old_v")).thenReturn((String) r[3]);
        when(rs.getString("new_v")).thenReturn((String) r[4]);
        when(rs.getObject("timestamp", OffsetDateTime.class)).thenReturn(OffsetDateTime.parse((String) r[5]));
        return rs;
    }

    private static Authentication as(long user, String... perms) {
        return new UsernamePasswordAuthenticationToken(String.valueOf(user), null,
                Arrays.stream(perms).map(SimpleGrantedAuthority::new).toList());
    }

    private void leave(DemandeEtat etat, Long decidedBy, LocalDate decidedOn, String motifRefus) {
        when(leaves.findById(7L)).thenReturn(Optional.of(LeaveRequest.builder()
                .id(7L).collaborateurId(EMPLOYEE).responsableId(MANAGER).createdBy(EMPLOYEE)
                .etatDemande(etat).decidedBy(decidedBy).dateValidation(decidedOn).motifRefus(motifRefus)
                .createdAt(OffsetDateTime.parse("2026-11-02T08:00:00Z"))
                .updatedAt(OffsetDateTime.parse("2026-11-03T09:00:00Z")).build()));
    }

    @Test
    void loggedSteps_areReadInOrder_withTheirChangesAndComment() {
        leave(DemandeEtat.REFUSE, MANAGER, LocalDate.of(2026, 11, 3), "Période chargée");
        rows.add(new Object[]{1L, "SUBMIT", String.valueOf(EMPLOYEE), null,
                "{\"data\":{\"etat\":\"EN_ATTENTE\",\"dateDebut\":\"2026-12-01\"}}", "2026-11-02T08:00:00Z"});
        rows.add(new Object[]{2L, "UPDATE", String.valueOf(EMPLOYEE), "{\"dateDebut\":\"2026-12-01\"}",
                "{\"data\":{\"dateDebut\":\"2026-12-02\"}}", "2026-11-02T10:00:00Z"});
        rows.add(new Object[]{3L, "REJECT", String.valueOf(MANAGER), "{\"etat\":\"EN_ATTENTE\"}",
                "{\"comment\":\"Période chargée\",\"data\":{\"etat\":\"REFUSE\"}}", "2026-11-03T09:00:00Z"});

        var list = service.leave(7L, as(EMPLOYEE, "GET_LEAVES"));

        assertThat(list).extracting(RequestHistoryService.Entry::eventType)
                .containsExactly("SUBMIT", "UPDATE", "REJECT");   // nothing rebuilt: all logged
        assertThat(list.get(1).changes()).containsExactly(
                new RequestHistoryService.Change("dateDebut", "2026-12-01", "2026-12-02"));
        assertThat(list.get(2).comment()).isEqualTo("Période chargée");
        assertThat(list.get(2).userName()).isEqualTo("Khalil Rebhi");
    }

    @Test
    void anOlderRequest_getsItsFilingAndDecisionRebuilt_fromItsColumns() {
        leave(DemandeEtat.VALIDE, MANAGER, LocalDate.of(2026, 11, 3), null);

        var list = service.leave(7L, as(MANAGER, "RESPONSE_LEAVE"));

        assertThat(list).extracting(RequestHistoryService.Entry::eventType).containsExactly("SUBMIT", "APPROVE");
        assertThat(list.get(0).id()).startsWith("R-");
        assertThat(list.get(1).userName()).isEqualTo("Khalil Rebhi");
        assertThat(list.get(1).changes()).containsExactly(
                new RequestHistoryService.Change("etat", "EN_ATTENTE", "VALIDE"));
    }

    @Test
    void anHrRecordedAutorisation_isASettlement_withoutASeparateDecision() {
        when(autorisations.findById(9L)).thenReturn(Optional.of(Autorisation.builder()
                .id(9L).collaborateurId(EMPLOYEE).createdBy(MANAGER).decidedBy(MANAGER)
                .etatDemande(DemandeEtat.VALIDE).dateValidation(LocalDate.of(2026, 11, 4))
                .createdAt(OffsetDateTime.parse("2026-11-04T08:00:00Z")).build()));

        var list = service.autorisation(9L, as(1L, "SETTLE_LEAVES"));

        assertThat(list).extracting(RequestHistoryService.Entry::eventType).containsExactly("SETTLE");
    }

    @Test
    void someoneUnrelated_cannotReadIt() {
        leave(DemandeEtat.EN_ATTENTE, null, null, null);
        assertThatThrownBy(() -> service.leave(7L, as(999L, "GET_LEAVES")))
                .isInstanceOf(AppException.class);
    }
}
