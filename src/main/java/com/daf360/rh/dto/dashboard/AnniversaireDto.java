package com.daf360.rh.dto.dashboard;

public record AnniversaireDto(
        Long profileId,
        String fullName,
        String photoUrl,
        /** Day and month of birth only — the year is never sent (review RH-030). */
        Integer birthMonth,
        Integer birthDay,
        int joursAvant
) {}
