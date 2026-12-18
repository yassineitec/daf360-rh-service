package com.daf360.rh.dto.internship;

import java.time.OffsetDateTime;

/** Report d'une réunion de suivi par l'encadrant : nouveau début (durée conservée) et motif obligatoire. */
public record PostponeRequest(OffsetDateTime startAt, String reason) {}
