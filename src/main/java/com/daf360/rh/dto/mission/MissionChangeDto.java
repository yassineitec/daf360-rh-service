package com.daf360.rh.dto.mission;

import lombok.Data;

import java.time.OffsetDateTime;

/** One field-level change of a mission (RG02, RG10). */
@Data
public class MissionChangeDto {
    private Long           id;
    private String         field;
    private String         oldValue;
    private String         newValue;
    private Long           actorUserId;
    private String         actorName;
    private OffsetDateTime createdAt;
}
