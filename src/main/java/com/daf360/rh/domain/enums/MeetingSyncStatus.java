package com.daf360.rh.domain.enums;

/**
 * État de la synchronisation Teams/Outlook d'une réunion (V157). PENDING : enregistrée, pas encore poussée (le push a lieu
 * juste après le commit) ; DISABLED : Graph non configuré (local) — pas une erreur.
 */
public enum MeetingSyncStatus { PENDING, OK, FAILED, DISABLED }
