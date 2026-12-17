package com.daf360.rh.dto.internship;

import java.time.LocalDate;

/** Blocs A (personnel) + B (académique) du dossier stagiaire (§4.2). {@code paysId} : création seulement. */
public record InternIdentityRequest(Long paysId, String lastName, String firstName, String phone, String email,
        String idNumber, LocalDate birthDate, String address, Long schoolValueId, String schoolLabel,
        String specialty, Long studyLevelId, String academicYear) {}
