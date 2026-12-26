package com.daf360.rh.dto.dashboard;

import java.time.LocalDate;

/** One fixed-term contract about to end — the lower half of the home « échéances » card. */
public record ContractEndAlertDto(
        Long      profileId,
        String    fullName,
        String    photoUrl,
        /** CONTRACT_TYPE value code (CDD, CIVP…), and its labels in both languages. */
        String    contractType,
        String    contractTypeLabelFr,
        String    contractTypeLabelEn,
        LocalDate finContrat,
        long      joursRestants,
        String    department,
        String    roleName,
        String    gender
) {}
