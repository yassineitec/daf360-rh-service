package com.daf360.rh.internship;

import com.daf360.rh.service.sharepoint.GraphSharePointService;
import com.daf360.rh.service.sharepoint.SharePointLocationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class InternDocumentMirrorTest {

    GraphSharePointService graph = mock(GraphSharePointService.class);
    SharePointLocationService locations = mock(SharePointLocationService.class);
    InternDocumentStore store = mock(InternDocumentStore.class);
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    InternDocumentMirror mirror = new InternDocumentMirror(graph, locations, store, jdbc);

    @BeforeEach void setUp() {
        when(locations.templateForCode(179L, "INTERN_DOCUMENT")).thenReturn(Optional.of("Tunisia/01_HR/05_Internships/{employeeFolder}"));
        when(jdbc.queryForList(startsWith("SELECT first_name"), eq(179L), anyLong())).thenReturn(List.of());
    }

    @Test void personalDocuments_ignoreTheInternship() {
        assertThat(mirror.folderFor(179L, 1L, "Amira", "Ben  Salah", "ST-TN-2026-001", "CV"))
                .isEqualTo("Tunisia/01_HR/05_Internships/Amira Ben Salah/Personal Documents");
        assertThat(mirror.folderFor(179L, 1L, "Amira", "Ben Salah", null, "ID_COPY"))
                .isEqualTo("Tunisia/01_HR/05_Internships/Amira Ben Salah/Personal Documents");
    }

    @Test void internshipDocuments_goUnderTheReference() {
        assertThat(mirror.folderFor(179L, 1L, "Amira", "Ben Salah", "ST-TN-2026-001", "AGREEMENT"))
                .isEqualTo("Tunisia/01_HR/05_Internships/Amira Ben Salah/ST-TN-2026-001/Agreement & Assignment");
        assertThat(mirror.folderFor(179L, 1L, "Amira", "Ben Salah", "ST-TN-2026-001", "COMPLETION_CERTIFICATE"))
                .isEqualTo("Tunisia/01_HR/05_Internships/Amira Ben Salah/ST-TN-2026-001/Report & Certificates");
        assertThat(mirror.folderFor(179L, 1L, "Amira", "Ben Salah", "ST-TN-2026-001", "NEW_TYPE"))
                .isEqualTo("Tunisia/01_HR/05_Internships/Amira Ben Salah/ST-TN-2026-001/Other Documents");
    }

    @Test void homonym_inTheSameCountry_getsTheInternId() {
        when(jdbc.queryForList(startsWith("SELECT first_name"), eq(179L), eq(1L)))
                .thenReturn(List.of(Map.of("first_name", "amira", "last_name", "Ben Salah")));
        assertThat(mirror.folderFor(179L, 1L, "Amira", "Ben Salah", null, "CV"))
                .isEqualTo("Tunisia/01_HR/05_Internships/Amira Ben Salah (STG-1)/Personal Documents");
    }

    @Test void countryWithoutLocation_isSkipped() {
        assertThat(mirror.folderFor(53L, 1L, "A", "B", null, "CV")).isNull();
    }

    @Test void mirror_storesThePathAfterASuccessfulUpload() {
        when(jdbc.queryForList(InternDocumentMirror.LOAD_SQL, 3L)).thenReturn(List.of(new java.util.HashMap<>(Map.of(
                "deleted", false, "intern_id", 1L, "pays_id", 179L, "first_name", "Amira", "last_name", "Ben Salah",
                "reference", "ST-TN-2026-001", "value_code", "AGREEMENT", "file_name", "Convention.pdf",
                "storage_path", "interns/1/x.pdf", "content_type", "application/pdf"))));
        when(store.read(any(), any(), any())).thenReturn(new InternDocumentStore.Payload(new byte[]{1}, "Convention.pdf", "application/pdf"));
        when(graph.uploadToFolder(any(), any(), any())).thenReturn(Optional.of("https://x"));
        assertThat(mirror.mirror(3L)).isTrue();
        verify(graph).uploadToFolder("Tunisia/01_HR/05_Internships/Amira Ben Salah/ST-TN-2026-001/Agreement & Assignment",
                "3_Convention.pdf", new byte[]{1});
        verify(jdbc).update(anyString(), eq("Tunisia/01_HR/05_Internships/Amira Ben Salah/ST-TN-2026-001/Agreement & Assignment/3_Convention.pdf"), eq(3L));
    }
}
