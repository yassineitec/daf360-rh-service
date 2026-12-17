package com.daf360.rh.internship;

import com.daf360.rh.domain.HrSetting;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.repository.HrSettingRepository;
import com.daf360.rh.service.HrSettingService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class HrSettingServiceTest {
    HrSettingRepository repo = mock(HrSettingRepository.class);
    HrSettingService service = new HrSettingService(repo);

    void stored(String value) {
        when(repo.findById(HrSetting.INTERNSHIP_UPCOMING_DAYS)).thenReturn(Optional.of(
                HrSetting.builder().key(HrSetting.INTERNSHIP_UPCOMING_DAYS).value(value).build()));
    }

    @Test void absent_isTheDefault() {
        when(repo.findById(any())).thenReturn(Optional.empty());
        assertThat(service.upcomingDays()).isEqualTo(15);
    }

    @Test void unreadable_isTheDefault() {
        stored("abc");
        assertThat(service.upcomingDays()).isEqualTo(15);
        stored("0");
        assertThat(service.upcomingDays()).isEqualTo(15);
    }

    @Test void stored_isRead() {
        stored(" 30 ");
        assertThat(service.upcomingDays()).isEqualTo(30);
    }

    @Test void outOfRange_isRefused() {
        for (int days : new int[]{0, 366}) {
            assertThatThrownBy(() -> service.setUpcomingDays(days, 10L)).isInstanceOf(AppException.class)
                    .hasMessageContaining("Horizon : entre 1 et 365 jours")
                    .extracting("errorCode").isEqualTo(ErrorCode.INTERN_INVALID);
        }
        verify(repo, never()).save(any());
    }

    @Test void set_storesTheValueAndTheAuthor() {
        stored("15");
        assertThat(service.setUpcomingDays(20, 10L)).isEqualTo(20);
        ArgumentCaptor<HrSetting> c = ArgumentCaptor.forClass(HrSetting.class);
        verify(repo).save(c.capture());
        assertThat(c.getValue().getValue()).isEqualTo("20");
        assertThat(c.getValue().getUpdatedBy()).isEqualTo(10L);
    }

    @Test void set_createsTheRowWhenMissing() {
        when(repo.findById(any())).thenReturn(Optional.empty());
        service.setUpcomingDays(7, 10L);
        ArgumentCaptor<HrSetting> c = ArgumentCaptor.forClass(HrSetting.class);
        verify(repo).save(c.capture());
        assertThat(c.getValue().getKey()).isEqualTo(HrSetting.INTERNSHIP_UPCOMING_DAYS);
        assertThat(c.getValue().getValue()).isEqualTo("7");
    }
}
