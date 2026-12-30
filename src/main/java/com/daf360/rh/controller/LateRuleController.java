package com.daf360.rh.controller;

import com.daf360.rh.dto.regime.LateRuleDto;
import com.daf360.rh.service.LateRuleService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Lateness levels per working-time regime and period — tab « Retards » of the Régimes admin screen. */
@RestController
@RequestMapping("/api/hr/late-rules")
@RequiredArgsConstructor
@PreAuthorize("hasAuthority('ADMIN_REGIMES')")
public class LateRuleController {

    private final LateRuleService service;

    /** The rules of every regime of a country, and the built-in values used where none applies. */
    public record LateRules(List<LateRuleDto> rules, List<LateRuleDto.LateLevelDto> defaultLevels) {}

    @GetMapping
    public LateRules list(@RequestParam Long paysId) {
        return new LateRules(service.list(paysId), LateRuleService.DEFAULT_LEVELS);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public LateRuleDto create(@RequestBody LateRuleDto dto, Authentication auth) {
        return service.create(dto, auth);
    }

    @PutMapping("/{id}")
    public LateRuleDto update(@PathVariable Long id, @RequestBody LateRuleDto dto, Authentication auth) {
        return service.update(id, dto, auth);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id, Authentication auth) {
        service.delete(id, auth);
    }
}
