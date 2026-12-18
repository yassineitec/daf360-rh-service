package com.daf360.rh.domain.enums;

/**
 * Statut d'une réunion de suivi (V157). DONE est posé par le job dès que la fin est passée (ou par le retour) ;
 * MeetingRules.effectiveStatus donne la même lecture entre deux passages du job.
 */
public enum MeetingStatus { PLANNED, POSTPONED, DONE, CANCELLED }
