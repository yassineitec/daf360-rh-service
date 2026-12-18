package com.daf360.rh.dto.internship;

import java.math.BigDecimal;
import java.time.LocalDate;

/** Bloc C : le stage (§4.2). La devise de la gratification est celle du pays du stagiaire. */
public record InternshipRequest(Long typeId, String subject, Long departmentId, Long supervisorUserId,
        LocalDate startDate, LocalDate endDate, BigDecimal stipendAmount, String comment) {}
