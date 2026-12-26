package com.daf360.rh.dto.lifecycle;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor   // @Builder alone leaves no public constructor: Jackson could not read the body (500)
@AllArgsConstructor
public class TransitionRequest {

    @NotBlank
    private String newStatus;

    @NotBlank
    private String actionCode;

    private String commentaire;
    private String documentReference;
    private String endReasonCode;
}
