package com.daf360.rh.internship;

import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Matricule stagiaire STG-{CC}-AAAA-NNN et identifiant de stage ST-{CC}-AAAA-NNN (design V1.1 §1) : séquences par
 * (type, pays, année) dans dbo.intern_sequences ; CC = code ISO à 2 lettres du pays de rattachement (pays.iso_code).
 * La ligne est verrouillée (UPDLOCK, HOLDLOCK) jusqu'au commit de la transaction appelante : deux créations simultanées
 * n'obtiennent jamais le même numéro. Le code pays est contrôlé AVANT de prendre un numéro. Au-delà de 999 le numéro
 * s'allonge (jamais tronqué). L'année est celle du jour dans le fuseau du pays.
 */
@Component
@RequiredArgsConstructor
public class InternSequenceService {

    public enum Kind {
        INTERN("STG"), INTERNSHIP("ST");
        final String prefix;
        Kind(String prefix) { this.prefix = prefix; }
    }

    static final String CODE_SQL = "SELECT UPPER(LTRIM(RTRIM(iso_code))) FROM dbo.pays WHERE id = ?";

    static final String NEXT_SQL = """
            SET NOCOUNT ON;
            IF NOT EXISTS (SELECT 1 FROM dbo.intern_sequences WITH (UPDLOCK, HOLDLOCK) WHERE kind = ? AND pays_id = ? AND [year] = ?)
                INSERT INTO dbo.intern_sequences (kind, pays_id, [year], last_value) VALUES (?, ?, ?, 0);
            UPDATE dbo.intern_sequences SET last_value = last_value + 1
            OUTPUT inserted.last_value
            WHERE kind = ? AND pays_id = ? AND [year] = ?;
            """;

    private static final java.util.regex.Pattern ISO2 = java.util.regex.Pattern.compile("[A-Z]{2}");

    private final JdbcTemplate jdbc;

    @Transactional(propagation = Propagation.MANDATORY)
    public String next(Kind kind, Long paysId, int year) {
        String cc = countryCode(paysId);
        Integer value = jdbc.queryForObject(NEXT_SQL, Integer.class,
                kind.name(), paysId, year, kind.name(), paysId, year, kind.name(), paysId, year);
        if (value == null) throw new AppException(ErrorCode.INTERNAL_ERROR, "Séquence " + kind + " indisponible");
        return format(kind, cc, year, value);
    }

    String countryCode(Long paysId) {
        List<String> codes = paysId == null ? List.of() : jdbc.queryForList(CODE_SQL, String.class, paysId);
        String cc = codes.isEmpty() ? null : codes.get(0);
        if (cc == null || !ISO2.matcher(cc).matches()) {
            throw new AppException(ErrorCode.INTERN_PAYS_CODE_MISSING,
                    "Le pays de rattachement n'a pas de code ISO à 2 lettres (Administration › Pays) : numérotation impossible");
        }
        return cc;
    }

    static String format(Kind kind, String cc, int year, int value) {
        return String.format(java.util.Locale.ROOT, "%s-%s-%d-%03d", kind.prefix, cc, year, value);
    }
}
