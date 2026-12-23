package com.daf360.rh.service.sharepoint;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/** V166 — where a candidate CV lands in « 06_Talents Acquisation », and under which name. */
class CandidateCvMirrorTest {

    static final String ROOT = "Tunisia/01_HR/06_Talents Acquisation/{employeeFolder}";

    GraphSharePointService graph = mock(GraphSharePointService.class);
    SharePointLocationService locations = mock(SharePointLocationService.class);
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    CandidateCvMirror mirror = new CandidateCvMirror(graph, locations, jdbc);

    @Test void folder_isThePrenomNomFolder_underTheCountryRoot() {
        when(locations.templateForCode(179L, "CANDIDATE_CV")).thenReturn(Optional.of(ROOT));
        assertThat(mirror.folderFor(179L, 482L, "Sami", "BEN  ALI"))
                .isEqualTo("Tunisia/01_HR/06_Talents Acquisation/Sami BEN ALI");
    }

    @Test void homonyms_shareOneFolder() {
        // Decision 2026-12-22: a re-application (new record, same person) joins the earlier CVs.
        when(locations.templateForCode(179L, "CANDIDATE_CV")).thenReturn(Optional.of(ROOT));
        assertThat(mirror.folderFor(179L, 482L, "Sami", "BEN ALI"))
                .isEqualTo(mirror.folderFor(179L, 615L, "Sami", "BEN ALI"));
    }

    @Test void countryWithoutPath_isSkipped() {
        when(locations.templateForCode(53L, "CANDIDATE_CV")).thenReturn(Optional.empty());
        assertThat(mirror.folderFor(53L, 482L, "Sami", "BEN ALI")).isNull();
        assertThat(mirror.folderFor(null, 482L, "Sami", "BEN ALI")).isNull();
    }

    @Test void blankName_fallsBackToTheCandidateId() {
        when(locations.templateForCode(179L, "CANDIDATE_CV")).thenReturn(Optional.of(ROOT));
        assertThat(mirror.folderFor(179L, 482L, null, " "))
                .isEqualTo("Tunisia/01_HR/06_Talents Acquisation/CAND-482");
    }

    @Test void fileName_carriesIdAndUploadTime_soAReplacedCvIsKept() {
        OffsetDateTime at = OffsetDateTime.of(2026, 12, 22, 11, 5, 9, 0, ZoneOffset.UTC);
        assertThat(CandidateCvMirror.fileName(482L, "CV Sami.pdf", "/app/uploads/hr/candidates/482/u_CV Sami.pdf", at))
                .isEqualTo("482_20261222-110509_CV Sami.pdf");
    }

    @Test void fileName_withoutOriginalName_usesTheStoredOne_withoutItsUuid() {
        assertThat(CandidateCvMirror.fileName(482L, null, "/app/uploads/hr/candidates/482/3f2a-uuid_cv#final.pdf", null))
                .isEqualTo("482_cv_final.pdf");
    }

    @Test void mirror_withoutSharePoint_reportsFailedAndTouchesNothing() {
        when(graph.isConfigured()).thenReturn(false);
        mirror.mirrorAfterCommit(482L);
        verifyNoInteractions(jdbc);
    }
}
