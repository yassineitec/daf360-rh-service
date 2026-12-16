package com.daf360.rh.mission;

import com.daf360.rh.domain.Mission;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.security.PaysScopeContext;
import com.daf360.rh.security.TenantService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Set;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class MissionAccessTest {
    static final long ME = 10L, OTHER = 11L, TN = 179L, EG = 53L;
    TenantService tenant = mock(TenantService.class);
    MissionAccess access = new MissionAccess(tenant);

    @BeforeEach void scope() { when(tenant.getPaysScope()).thenReturn(new PaysScopeContext.Scope(false, Set.of(TN))); }
    @AfterEach void clear() { SecurityContextHolder.clearContext(); }
    static void as(String... a) { SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("x", null, a)); }
    static Mission m(long createdBy, long pays) { return Mission.builder().id(1L).createdBy(createdBy).paysId(pays).build(); }

    @Test void personal_seesOnlyWhatTheyCreated() {
        as("RH_VIEW_MISSIONS");
        assertThat(access.canSee(m(ME, TN), ME)).isTrue();
        assertThat(access.canSee(m(OTHER, TN), ME)).isFalse();
    }

    @Test void byCountry_seesEveryMissionOfTheRoleCountries() {
        as("RH_VIEW_ALL_MISSIONS");
        assertThat(access.canSee(m(OTHER, TN), ME)).isTrue();
        assertThat(access.canSee(m(OTHER, EG), ME)).isFalse();
    }

    @Test void allCountries_whenScopeUnfiltered() {
        when(tenant.getPaysScope()).thenReturn(new PaysScopeContext.Scope(true, Set.of()));
        as("RH_VIEW_ALL_MISSIONS");
        assertThat(access.canSee(m(OTHER, EG), ME)).isTrue();
    }

    @Test void noViewCode_seesNothing() {
        as("RH_VALIDATE_MISSION");
        assertThat(access.canSee(m(ME, TN), ME)).isFalse();
    }

    @Test void action_needsTheCodeAndThePerimeter() {
        as("RH_VIEW_MISSIONS", "RH_VALIDATE_MISSION");
        assertThatCode(() -> access.require(m(ME, TN), ME, "RH_VALIDATE_MISSION")).doesNotThrowAnyException();
        assertThatThrownBy(() -> access.require(m(OTHER, TN), ME, "RH_VALIDATE_MISSION"))
                .isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(ErrorCode.MISSION_NOT_FOUND);
        assertThatThrownBy(() -> access.require(m(ME, TN), ME, "RH_REFUSE_MISSION"))
                .isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(ErrorCode.FORBIDDEN);
    }

    @Test void desk_billeterieAndFinance_useTheCountryScope() {
        as("RH_MANAGE_MISSION_BILLETERIE");
        assertThat(access.inCountryScope(m(OTHER, TN))).isTrue();
        assertThat(access.inCountryScope(m(OTHER, EG))).isFalse();
        assertThatThrownBy(() -> access.requireDesk(m(OTHER, EG), "RH_MANAGE_MISSION_BILLETERIE"))
                .isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(ErrorCode.MISSION_NOT_FOUND);
        assertThatThrownBy(() -> access.requireDesk(m(OTHER, TN), "FACT_APPROVE_MISSION_COST"))
                .isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(ErrorCode.FORBIDDEN);
    }

    @Test void actionCode_withoutAnyViewCode_isAClear403_notA404() {
        as("RH_VALIDATE_MISSION");
        assertThatThrownBy(() -> access.require(m(OTHER, TN), ME, "RH_VALIDATE_MISSION"))
                .isInstanceOf(AppException.class)
                .hasMessageContaining("droit de consultation des missions")
                .extracting("errorCode").isEqualTo(ErrorCode.FORBIDDEN);
    }
}
