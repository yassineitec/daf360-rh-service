package com.daf360.rh.internship;

import com.daf360.rh.domain.Intern;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.security.TenantService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class InternAccessTest {
    static final long TN = 179L, EG = 53L;
    TenantService tenant = mock(TenantService.class);
    InternAccess access = new InternAccess(tenant);

    @BeforeEach void scope() {
        when(tenant.allows(TN)).thenReturn(true);
        when(tenant.allows(EG)).thenReturn(false);
    }
    @AfterEach void clear() { SecurityContextHolder.clearContext(); }
    static void as(String... a) { SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("x", null, a)); }
    static Intern intern(long pays, boolean archived) { return Intern.builder().id(5L).paysId(pays).archived(archived).build(); }

    @Test void read_anyOfTheFiveCodes() {
        assertThat(InternAccess.READ_CODES).containsExactlyInAnyOrder("RH_VIEW_INTERNS", "RH_MANAGE_INTERNS",
                "RH_DELETE_INTERN_DOCUMENTS", "RH_SET_INTERNSHIP_END_DATE", "RH_MANAGE_INTERN_MEETINGS");
        for (String code : InternAccess.READ_CODES) {
            as(code);
            assertThatCode(() -> access.requireRead(intern(TN, false))).doesNotThrowAnyException();
        }
    }

    @Test void read_withoutCode_is403() {
        as("RH_VIEW_MISSIONS");
        assertThatThrownBy(() -> access.requireRead(intern(TN, false)))
                .isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(ErrorCode.FORBIDDEN);
    }

    @Test void read_outOfScope_is404() {
        as("RH_VIEW_INTERNS");
        assertThatThrownBy(() -> access.requireRead(intern(EG, false)))
                .isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(ErrorCode.INTERN_NOT_FOUND);
    }

    @Test void outOfCountryScope_is404_evenWithTheCode() {
        as("RH_MANAGE_INTERNS");
        assertThatThrownBy(() -> access.require(intern(EG, false), InternAccess.MANAGE))
                .isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(ErrorCode.INTERN_NOT_FOUND);
    }

    @Test void inScope_withoutActionCode_is403() {
        as("RH_VIEW_INTERNS");
        assertThatThrownBy(() -> access.require(intern(TN, false), InternAccess.MANAGE))
                .isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(ErrorCode.FORBIDDEN);
    }

    @Test void inScope_withActionCode_passes() {
        as("RH_MANAGE_INTERNS");
        assertThatCode(() -> access.require(intern(TN, false), InternAccess.MANAGE)).doesNotThrowAnyException();
    }

    @Test void noAuthentication_hasNothing() {
        assertThat(access.canRead()).isFalse();
        assertThat(access.has(InternAccess.MANAGE)).isFalse();
    }

    @Test void archived_isReadOnly() {
        assertThatThrownBy(() -> access.requireWritable(intern(TN, true)))
                .isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(ErrorCode.INTERN_ARCHIVED);
        assertThatCode(() -> access.requireWritable(intern(TN, false))).doesNotThrowAnyException();
    }
}
