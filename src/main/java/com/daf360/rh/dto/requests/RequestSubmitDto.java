package com.daf360.rh.dto.requests;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.Map;

@Data
public class RequestSubmitDto {

    @NotNull(message = "Le type de demande est obligatoire")
    private Long typeId;

    @Size(max = 500)
    private String attachmentUrl;

    @Size(max = 500)
    private String comment;

    /**
     * New values proposed for the profile, by field code (the type's targetFields; the bank by
     * its id). Optional: without them HR types the value read in the message.
     */
    private Map<String, String> changes;
}
