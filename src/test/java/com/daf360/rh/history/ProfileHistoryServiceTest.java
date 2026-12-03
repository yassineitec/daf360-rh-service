package com.daf360.rh.history;

import com.daf360.rh.domain.EmployeeProfile;
import com.daf360.rh.lists.ContractTypeRefs;
import com.daf360.rh.repository.EmployeeProfileRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The profile's « Historique » reads the three generations of UPDATE_PROFILE rows found in
 * audit_log (full entity JSON, empty {}, changed fields only), the name and lifecycle rows,
 * and masks confidential fields for a caller without the sensitive authorities. The rows
 * below are copies of real local rows.
 */
class ProfileHistoryServiceTest {

    /** audit_log rows: id, action, actor, old, new, timestamp. */
    private final List<Object[]> rows = new ArrayList<>();

    private ProfileHistoryService service;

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
        when(support.userNames(any())).thenReturn(Map.of(40224L, "Iheb Kaabi"));
        EmployeeProfileRepository repo = mock(EmployeeProfileRepository.class);
        EmployeeProfile profile = EmployeeProfile.builder().id(212L).paysId(53L)
                .createdAt(OffsetDateTime.parse("2026-01-05T10:00:00Z")).build();
        when(repo.findById(212L)).thenReturn(Optional.of(profile));
        ContractTypeRefs refs = mock(ContractTypeRefs.class);
        when(refs.find(anyString(), any())).thenReturn(Optional.empty());
        service = new ProfileHistoryService(jdbc, support, repo, refs);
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

    private static Authentication auth(String... perms) {
        return new UsernamePasswordAuthenticationToken("40224", null,
                java.util.Arrays.stream(perms).map(SimpleGrantedAuthority::new).toList());
    }

    @Test
    void oldFullSnapshot_isDiffedField_byField_withTheReason() {
        rows.add(new Object[]{260169L, "UPDATE_PROFILE", "40224",
                "{\"id\":212,\"contractTypeId\":\"50021\",\"gender\":\"MALE\",\"grade\":{\"labelFr\":\"Junior\"},\"updatedAt\":\"x\"}",
                "{\"reason\":\"hoouba\",\"data\":{\"id\":212,\"contractTypeId\":\"50022\",\"gender\":\"MALE\",\"grade\":{\"labelFr\":\"Senior\"},\"updatedAt\":\"y\"}}",
                "2026-10-15T16:02:49Z"});

        var e = service.getHistory(212L, auth("HR_UPDATE_PROFILE")).get(0);

        assertThat(e.eventType()).isEqualTo("UPDATE_PROFILE");
        assertThat(e.comment()).isEqualTo("hoouba");
        assertThat(e.userName()).isEqualTo("Iheb Kaabi");
        assertThat(e.category()).isEqualTo("EMPLOI");
        assertThat(e.changes()).containsExactlyInAnyOrder(
                new ProfileHistoryService.Change("contractType", "50021", "50022"),
                new ProfileHistoryService.Change("grade", "Junior", "Senior"));
    }

    @Test
    void emptySnapshot_keepsTheReason_withoutFields() {
        rows.add(new Object[]{330188L, "UPDATE_PROFILE", "40224", "{}",
                "{\"reason\":\"test 2 \",\"data\":{}}", "2026-11-27T08:47:15Z"});

        var e = service.getHistory(212L, auth("HR_UPDATE_PROFILE")).get(0);

        assertThat(e.comment()).isEqualTo("test 2 ");
        assertThat(e.changes()).isEmpty();
    }

    @Test
    void changedFieldsOnly_andConfidentialFieldsMasked_forACallerWithoutSensitiveAccess() {
        rows.add(new Object[]{400001L, "UPDATE_PROFILE", "40224",
                "{\"phone\":null,\"iban\":\"TN59 1000\"}",
                "{\"reason\":\"maj\",\"data\":{\"phone\":\"+216 20 000 000\",\"iban\":\"TN59 2000\"}}",
                "2026-11-30T10:00:00Z"});

        var open = service.getHistory(212L, auth("HR_UPDATE_PROFILE")).get(0);
        assertThat(open.changes()).contains(new ProfileHistoryService.Change("iban", "TN59 1000", "TN59 2000"));
        assertThat(open.category()).isEqualTo("PROFIL");   // two sections → generic

        var masked = service.getHistory(212L, auth("ADMIN_ROLES")).get(0);
        assertThat(masked.changes()).contains(
                new ProfileHistoryService.Change("phone", null, "+216 20 000 000"),
                new ProfileHistoryService.Change("iban", "•••", "•••"));
    }

    @Test
    void nameAndLifecycle_rowsAreRead_andCreationIsRebuiltWhenNotLogged() {
        rows.add(new Object[]{330187L, "UPDATE_FULL_NAME", "40224", "Ines Ben Ali", "Ines Ben ALI | test",
                "2026-11-27T08:47:05Z"});
        rows.add(new Object[]{300001L, "LIFECYCLE_OFFBOARDING", "SYSTEM", "ACTIVE",
                "OFFBOARDING | Offboarding initié — RESIGNATION", "2026-11-01T09:00:00Z"});

        var list = service.getHistory(212L, auth("HR_UPDATE_PROFILE"));

        assertThat(list).extracting(ProfileHistoryService.Entry::eventType)
                .containsExactly("UPDATE_FULL_NAME", "LIFECYCLE_OFFBOARDING", "CREATE_PROFILE");
        assertThat(list.get(0).changes()).containsExactly(
                new ProfileHistoryService.Change("fullName", "Ines Ben Ali", "Ines Ben ALI"));
        assertThat(list.get(0).comment()).isEqualTo("test");
        assertThat(list.get(1).changes()).containsExactly(
                new ProfileHistoryService.Change("lifecycleStatus", "ACTIVE", "OFFBOARDING"));
        assertThat(list.get(1).userId()).isNull();   // SYSTEM
        assertThat(list.get(2).id()).isEqualTo("C-212");
    }
}
