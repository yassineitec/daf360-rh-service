package com.daf360.rh.dto.mission;

import com.daf360.rh.domain.enums.MissionScope;
import com.daf360.rh.domain.enums.MissionStatus;
import lombok.Data;

import java.time.LocalDate;

/**
 * Calendar feed — the shell's home calendar (the employee's own missions) and the RH
 * « Gestion des missions » calendar. Deliberately minimal and separate from {@link MissionDto}:
 * no expense amounts.
 */
@Data
public class MissionCalendarEventDto {
    private Long          id;
    private String        title;
    private LocalDate     startDate;
    private LocalDate     endDate;
    private MissionScope  scope;
    private MissionStatus status;
    private String        city;
    private String        countryLabel;
    private String        destinationLabel;
    private Long          employeeUserId;
    private String        employeeName;
    /** Face of the employee (photo of their profile, else initials / gendered placeholder). */
    private Long          employeeProfileId;
    private String        employeePhotoUrl;
    private String        employeeGender;
    /**
     * Postponed and waiting to be validated again: PENDING_VALIDATION with an RH decision
     * already stamped — only « Reporter » puts a decided mission back to pending.
     */
    private boolean       postponed;
}
