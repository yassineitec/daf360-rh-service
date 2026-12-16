package com.daf360.rh.dto.mission;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDate;

/** « Reporter » (§4) : nouvelles dates et motif, la mission repasse en attente de validation RH. */
@Data
public class PostponeMissionRequest {

    @NotNull
    private LocalDate startDate;

    @NotNull
    private LocalDate endDate;

    /** 900 max: the history note « Mission reportée — {reason} » must fit NVARCHAR(1000). */
    @NotBlank
    @Size(max = 900)
    private String reason;
}
