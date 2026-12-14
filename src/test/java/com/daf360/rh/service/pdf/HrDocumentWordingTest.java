package com.daf360.rh.service.pdf;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class HrDocumentWordingTest {

    @Test
    void dePosition_elidesBeforeAVowelOrMuteH() {
        assertThat(HrDocumentWording.dePosition("Ingénieur structure")).isEqualTo("d’Ingénieur structure");
        assertThat(HrDocumentWording.dePosition("assistante")).isEqualTo("d’assistante");
        assertThat(HrDocumentWording.dePosition("Économiste")).isEqualTo("d’Économiste");
        assertThat(HrDocumentWording.dePosition("Hydraulicien")).isEqualTo("d’Hydraulicien");
    }

    @Test
    void dePosition_keepsDeBeforeAConsonant_andHandlesBlank() {
        assertThat(HrDocumentWording.dePosition("Chef de projet")).isEqualTo("de Chef de projet");
        assertThat(HrDocumentWording.dePosition("  Dessinateur ")).isEqualTo("de Dessinateur");
        assertThat(HrDocumentWording.dePosition(null)).isEqualTo("de ________");
        assertThat(HrDocumentWording.dePosition("")).isEqualTo("de ________");
    }

    @Test
    void contractDurationLabel_isIndetermineeForCdi_andDetermineeForFixedTerms() {
        assertThat(HrDocumentWording.contractDurationLabel("PERMANENT", false)).isEqualTo("indéterminée");
        assertThat(HrDocumentWording.contractDurationLabel("CDI", false)).isEqualTo("indéterminée");
        assertThat(HrDocumentWording.contractDurationLabel(null, false)).isEqualTo("indéterminée");
        assertThat(HrDocumentWording.contractDurationLabel("FIXED_TERM", false)).isEqualTo("déterminée");
        assertThat(HrDocumentWording.contractDurationLabel("cdd", false)).isEqualTo("déterminée");
        assertThat(HrDocumentWording.contractDurationLabel("CIVP", false)).isEqualTo("déterminée");
        assertThat(HrDocumentWording.contractDurationLabel("STAGE", false)).isEqualTo("déterminée");
        assertThat(HrDocumentWording.contractDurationLabel("PERMANENT", true)).isEqualTo("indefinite");
        assertThat(HrDocumentWording.contractDurationLabel("CDD", true)).isEqualTo("fixed");
    }

    @Test
    void civiliteLongue_followsGender() {
        assertThat(HrDocumentWording.civiliteLongue("FEMALE", false)).isEqualTo("Madame");
        assertThat(HrDocumentWording.civiliteLongue("MALE", false)).isEqualTo("Monsieur");
        assertThat(HrDocumentWording.civiliteLongue(null, false)).isEqualTo("Monsieur");
        assertThat(HrDocumentWording.civiliteLongue("FEMALE", true)).isEqualTo("Ms");
        assertThat(HrDocumentWording.civiliteLongue("MALE", true)).isEqualTo("Mr");
    }

    @Test
    void gerantSignatory_usesGerantKeys_whenFilled() {
        Map<String, String> p = new HashMap<>();
        p.put("GERANT_NAME", "G NAME");
        p.put("GERANT_CIN", "G CIN");
        p.put("GERANT_CIN_CITY", "G CITY");
        p.put("GERANT_CIN_DATE", "G DATE");
        p.put("GERANT_TITLE", "Gérant");
        p.put("DG_NAME", "D NAME");
        p.put("DG_TITLE", "D TITLE");

        HrDocumentWording.Signatory s = HrDocumentWording.gerantSignatory(p);

        assertThat(s.name()).isEqualTo("G NAME");
        assertThat(s.cin()).isEqualTo("G CIN");
        assertThat(s.cinCity()).isEqualTo("G CITY");
        assertThat(s.cinDate()).isEqualTo("G DATE");
        assertThat(s.title()).isEqualTo("Gérant");
    }

    @Test
    void gerantSignatory_fallsBackToDg_keyByKey_whenGerantKeysAreBlankOrMissing() {
        Map<String, String> p = new HashMap<>();
        p.put("GERANT_NAME", "  ");          // created empty by the V152 script
        p.put("GERANT_CIN", "");
        p.put("DG_NAME", "D NAME");
        p.put("DG_CIN", "D CIN");
        p.put("DG_CIN_CITY", "D CITY");
        p.put("DG_CIN_DATE", "D DATE");
        p.put("DG_TITLE", "D TITLE");

        HrDocumentWording.Signatory s = HrDocumentWording.gerantSignatory(p);

        assertThat(s.name()).isEqualTo("D NAME");
        assertThat(s.cin()).isEqualTo("D CIN");
        assertThat(s.cinCity()).isEqualTo("D CITY");
        assertThat(s.cinDate()).isEqualTo("D DATE");
        assertThat(s.title()).isEqualTo("D TITLE");
    }

    @Test
    void gerantSignatory_titleDefaultsToGerant_whenOnlyTheGerantNameIsFilled() {
        // A gérant's name next to the DG's title would misstate who signs.
        Map<String, String> p = new HashMap<>();
        p.put("GERANT_NAME", "G NAME");
        p.put("DG_TITLE", "D TITLE");

        assertThat(HrDocumentWording.gerantSignatory(p).title()).isEqualTo("Gérant");
    }

    @Test
    void gerantSignatory_placeholders_whenNothingIsConfigured() {
        HrDocumentWording.Signatory s = HrDocumentWording.gerantSignatory(Map.of());
        assertThat(s.name()).isEqualTo("________");
        assertThat(s.title()).isEqualTo("________");
    }
}
