package com.daf360.rh.mission;

import com.daf360.rh.service.MissionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

/** RG13 : chaque nuit, les missions validées dont la date de retour est passée deviennent « Terminée ». */
@Slf4j
@Component
@RequiredArgsConstructor
public class MissionCompletionJob {

    private final MissionService missionService;

    @Scheduled(cron = "0 15 0 * * *")
    public void run() {
        try {
            int n = missionService.completeFinished(LocalDate.now());
            if (n > 0) log.info("Missions terminées automatiquement : {}", n);
        } catch (RuntimeException e) {
            log.error("MissionCompletionJob failed: {}", e.getMessage(), e);
        }
    }
}
