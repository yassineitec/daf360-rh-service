package com.daf360.rh.internship;

import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Matricule stagiaire STG-AAAA-NNNN et identifiant de stage ST-AAAA-NNNN (§4.2, RG2, décision 4) :
 * séquences annuelles globales dans dbo.intern_sequences. La ligne (kind, year) est verrouillée
 * (UPDLOCK, HOLDLOCK) jusqu'au commit de la transaction appelante : deux créations simultanées
 * n'obtiennent jamais le même numéro. Un numéro n'est perdu ou réattribué que si la création qui
 * l'a pris est annulée — il n'a alors été porté par aucun stagiaire. L'année est celle du jour
 * dans le fuseau du pays du stagiaire.
 */
@Component
@RequiredArgsConstructor
public class InternSequenceService {

    public enum Kind {
        INTERN("STG"), INTERNSHIP("ST");
        final String prefix;
        Kind(String prefix) { this.prefix = prefix; }
    }

    static final String NEXT_SQL = """
            SET NOCOUNT ON;
            IF NOT EXISTS (SELECT 1 FROM dbo.intern_sequences WITH (UPDLOCK, HOLDLOCK) WHERE kind = ? AND [year] = ?)
                INSERT INTO dbo.intern_sequences (kind, [year], last_value) VALUES (?, ?, 0);
            UPDATE dbo.intern_sequences SET last_value = last_value + 1
            OUTPUT inserted.last_value
            WHERE kind = ? AND [year] = ?;
            """;

    private final JdbcTemplate jdbc;

    @Transactional(propagation = Propagation.MANDATORY)
    public String next(Kind kind, int year) {
        Integer value = jdbc.queryForObject(NEXT_SQL, Integer.class,
                kind.name(), year, kind.name(), year, kind.name(), year);
        if (value == null) throw new AppException(ErrorCode.INTERNAL_ERROR, "Séquence " + kind + " indisponible");
        return format(kind, year, value);
    }

    static String format(Kind kind, int year, int value) {
        return String.format(java.util.Locale.ROOT, "%s-%d-%04d", kind.prefix, year, value);
    }
}
