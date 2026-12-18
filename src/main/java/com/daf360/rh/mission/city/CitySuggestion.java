package com.daf360.rh.mission.city;

/**
 * One city proposed under « Ville de destination ».
 *
 * @param name   what goes into the field (« Paris »)
 * @param region the line under it, to tell two cities of the same name apart (« Île-de-France »); may be null
 */
public record CitySuggestion(String name, String region) {}
