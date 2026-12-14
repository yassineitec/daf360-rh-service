package com.daf360.rh.controller;

import com.daf360.rh.service.MailService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;

/**
 * Code PIN des documents de « Mon profil » (shell, 2026-12-11): the signed contract opens
 * blurred and is shown once the employee types their PIN. The PIN is chosen the first time
 * (POST), then checked (POST /verify). BCrypt hash only (table employee_document_pins,
 * sql/2026-12-11_employee_document_pins.sql); 5 wrong tries lock it for 15 minutes.
 *
 * Change (PUT, 2026-12-11): the current PIN is required and a wrong one counts as a failed try.
 * Forgotten PIN (2026-12-11): POST /forgot mails a 6-digit code to the employee's work
 * address (dbo.Users, else the personal e-mail); POST /reset takes that code and a new PIN.
 * The code is hashed, lives 10 minutes, allows 5 tries and can be re-sent after 60 s.
 * A successful reset also lifts a lock. Locally the mail is only logged (LogMailServiceImpl).
 *
 * Owner only: nobody else — RH included — can read, set or test an employee's PIN.
 * The PIN is a privacy screen for the employee's own page; it does not guard the document
 * download itself (yet).
 */
@Slf4j
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/hr/profiles/{profileId}/document-pin")
public class DocumentPinController {

    private static final int MAX_ATTEMPTS = 5;
    private static final long LOCK_MINUTES = 15;
    private static final String PIN_FORMAT = "\\d{4,6}";

    private static final long RESET_MINUTES = 10;
    private static final long RESEND_SECONDS = 60;
    private static final String RESET_FORMAT = "\\d{6}";

    private static final String EMAIL_SQL =
        "SELECT COALESCE(NULLIF(LTRIM(RTRIM(COALESCE(u.username, u.email))), ''), p.personal_email) "
        + "FROM dbo.employee_profiles p LEFT JOIN dbo.Users u ON u.id = p.user_id WHERE p.id = ?";

    private final JdbcTemplate jdbc;
    private final MailService mail;
    private final SecureRandom random = new SecureRandom();
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();

    public record PinStatus(boolean configured, Instant lockedUntil) {}
    public record PinBody(String pin) {}
    public record VerifyResult(boolean valid, int remainingAttempts, Instant lockedUntil) {}

    public record ChangeBody(String currentPin, String newPin) {}
    public record ForgotResult(String sentTo, Instant expiresAt) {}
    public record ResetBody(String code, String newPin) {}
    public record ResetResult(boolean valid, int remainingAttempts, boolean expired) {}

    /** The bank / social numbers masked in the profile answer (security/PinProtectedFields). */
    public record SensitiveValues(String iban, String bankAccountNumber, String rib,
                                  String socialSecurityNumber, String taxId, String cnssNumber) {}
    public record RevealResult(boolean valid, int remainingAttempts, Instant lockedUntil, SensitiveValues values) {}

    private record Row(String hash, int failed, Instant lockedUntil) {}
    private record ResetRow(String codeHash, Instant expiresAt, int attempts, Instant sentAt) {}

    @GetMapping
    @PreAuthorize("@profileAccess.isOwnProfile(#profileId, authentication)")
    public PinStatus status(@PathVariable Long profileId) {
        Row r = find(profileId);
        return new PinStatus(r != null, r == null ? null : activeLock(r));
    }

    /** First time only: an existing PIN is never overwritten here. */
    @PostMapping
    @PreAuthorize("@profileAccess.isOwnProfile(#profileId, authentication)")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public PinStatus create(@PathVariable Long profileId, @RequestBody PinBody body) {
        String pin = body == null ? null : body.pin();
        if (pin == null || !pin.matches(PIN_FORMAT)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Le code PIN doit contenir 4 à 6 chiffres.");
        }
        if (find(profileId) != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Un code PIN est déjà défini.");
        }
        jdbc.update("INSERT INTO dbo.employee_document_pins (profile_id, pin_hash) VALUES (?, ?)",
                profileId, encoder.encode(pin));
        return new PinStatus(true, null);
    }

    @PostMapping("/verify")
    @PreAuthorize("@profileAccess.isOwnProfile(#profileId, authentication)")
    @Transactional
    public VerifyResult verify(@PathVariable Long profileId, @RequestBody PinBody body) {
        Row r = find(profileId);
        if (r == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Aucun code PIN défini.");

        Instant lock = activeLock(r);
        if (lock != null) return new VerifyResult(false, 0, lock);

        String pin = body == null ? null : body.pin();
        if (pin != null && pin.matches(PIN_FORMAT) && encoder.matches(pin, r.hash())) {
            jdbc.update("UPDATE dbo.employee_document_pins SET failed_attempts = 0, locked_until = NULL, "
                    + "updated_at = SYSUTCDATETIME() WHERE profile_id = ?", profileId);
            return new VerifyResult(true, MAX_ATTEMPTS, null);
        }

        // A lock that has expired starts a fresh count.
        int failed = (r.lockedUntil() != null ? 0 : r.failed()) + 1;
        Instant newLock = failed >= MAX_ATTEMPTS ? Instant.now().plus(LOCK_MINUTES, ChronoUnit.MINUTES) : null;
        jdbc.update("UPDATE dbo.employee_document_pins SET failed_attempts = ?, locked_until = ?, "
                + "updated_at = SYSUTCDATETIME() WHERE profile_id = ?",
                newLock != null ? 0 : failed, newLock == null ? null : Timestamp.from(newLock), profileId);
        return new VerifyResult(false, newLock != null ? 0 : MAX_ATTEMPTS - failed, newLock);
    }

    /**
     * Reveal: the PIN, checked like /verify (same tries, same lock), then the employee's bank
     * and social numbers in clear — the profile answer only carries them masked.
     */
    @PostMapping("/reveal")
    @PreAuthorize("@profileAccess.isOwnProfile(#profileId, authentication)")
    @Transactional
    public RevealResult reveal(@PathVariable Long profileId, @RequestBody PinBody body) {
        VerifyResult check = verify(profileId, body);
        if (!check.valid()) return new RevealResult(false, check.remainingAttempts(), check.lockedUntil(), null);
        List<SensitiveValues> rows = jdbc.query(
                "SELECT iban, bank_account_number, rib, social_security_number, tax_id, cnss_number "
                + "FROM dbo.employee_profiles WHERE id = ?",
                (rs, i) -> new SensitiveValues(rs.getString("iban"), rs.getString("bank_account_number"),
                        rs.getString("rib"), rs.getString("social_security_number"), rs.getString("tax_id"),
                        rs.getString("cnss_number")), profileId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Profil introuvable.");
        log.info("Sensitive numbers revealed with the document PIN for profile {}", profileId);
        return new RevealResult(true, check.remainingAttempts(), null, rows.get(0));
    }

    /** Change: current PIN + new one. A wrong current PIN counts like a failed /verify. */
    @PutMapping
    @PreAuthorize("@profileAccess.isOwnProfile(#profileId, authentication)")
    @Transactional
    public VerifyResult change(@PathVariable Long profileId, @RequestBody ChangeBody body) {
        String next = body == null ? null : body.newPin();
        if (next == null || !next.matches(PIN_FORMAT)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Le code PIN doit contenir 4 à 6 chiffres.");
        }
        VerifyResult check = verify(profileId, new PinBody(body.currentPin()));
        if (!check.valid()) return check;
        jdbc.update("UPDATE dbo.employee_document_pins SET pin_hash = ?, failed_attempts = 0, locked_until = NULL, "
                + "updated_at = SYSUTCDATETIME() WHERE profile_id = ?", encoder.encode(next), profileId);
        return check;
    }

    /** Forgotten PIN: mails a 6-digit code (10 min) to the employee's work address. */
    @PostMapping("/forgot")
    @PreAuthorize("@profileAccess.isOwnProfile(#profileId, authentication)")
    @Transactional
    public ForgotResult forgot(@PathVariable Long profileId) {
        if (find(profileId) == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Aucun code PIN défini.");
        ResetRow r = findReset(profileId);
        if (r != null && r.sentAt() != null && r.sentAt().plusSeconds(RESEND_SECONDS).isAfter(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Un code vient d'être envoyé. Patientez une minute avant d'en demander un autre.");
        }
        List<String> emails = jdbc.queryForList(EMAIL_SQL, String.class, profileId);
        String to = emails.stream().filter(Objects::nonNull).map(String::trim).filter(e -> e.contains("@")).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "Aucune adresse e-mail n'est connue pour votre profil. Contactez les RH."));

        String code = String.format("%06d", random.nextInt(1_000_000));
        Instant expires = Instant.now().plus(RESET_MINUTES, ChronoUnit.MINUTES);
        jdbc.update("UPDATE dbo.employee_document_pins SET reset_code_hash = ?, reset_expires_at = ?, reset_attempts = 0, "
                + "reset_sent_at = SYSUTCDATETIME(), updated_at = SYSUTCDATETIME() WHERE profile_id = ?",
                encoder.encode(code), Timestamp.from(expires), profileId);
        mail.sendRoutedEmail(List.of(to), List.of(), List.of(),
                "DAF360 — Réinitialisation de votre code PIN", resetMail(code));
        log.info("Document PIN reset code sent for profile {}", profileId);
        return new ForgotResult(mask(to), expires);
    }

    /** Forgotten PIN, second step: the mailed code + the new PIN. Also lifts a lock. */
    @PostMapping("/reset")
    @PreAuthorize("@profileAccess.isOwnProfile(#profileId, authentication)")
    @Transactional
    public ResetResult reset(@PathVariable Long profileId, @RequestBody ResetBody body) {
        String next = body == null ? null : body.newPin();
        if (next == null || !next.matches(PIN_FORMAT)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Le code PIN doit contenir 4 à 6 chiffres.");
        }
        ResetRow r = findReset(profileId);
        if (r == null || r.codeHash() == null || r.expiresAt() == null || r.expiresAt().isBefore(Instant.now())
                || r.attempts() >= MAX_ATTEMPTS) {
            clearReset(profileId);
            return new ResetResult(false, 0, true);
        }
        String code = body.code();
        if (code != null && code.matches(RESET_FORMAT) && encoder.matches(code, r.codeHash())) {
            jdbc.update("UPDATE dbo.employee_document_pins SET pin_hash = ?, failed_attempts = 0, locked_until = NULL, "
                    + "reset_code_hash = NULL, reset_expires_at = NULL, reset_attempts = 0, "
                    + "updated_at = SYSUTCDATETIME() WHERE profile_id = ?", encoder.encode(next), profileId);
            return new ResetResult(true, MAX_ATTEMPTS, false);
        }
        int attempts = r.attempts() + 1;
        if (attempts >= MAX_ATTEMPTS) {
            clearReset(profileId);
            return new ResetResult(false, 0, true);
        }
        jdbc.update("UPDATE dbo.employee_document_pins SET reset_attempts = ?, updated_at = SYSUTCDATETIME() "
                + "WHERE profile_id = ?", attempts, profileId);
        return new ResetResult(false, MAX_ATTEMPTS - attempts, false);
    }

    private void clearReset(Long profileId) {
        jdbc.update("UPDATE dbo.employee_document_pins SET reset_code_hash = NULL, reset_expires_at = NULL, "
                + "reset_attempts = 0 WHERE profile_id = ?", profileId);
    }

    private ResetRow findReset(Long profileId) {
        List<ResetRow> rows = jdbc.query(
                "SELECT reset_code_hash, reset_expires_at, reset_attempts, reset_sent_at "
                + "FROM dbo.employee_document_pins WHERE profile_id = ?",
                (rs, i) -> {
                    Timestamp e = rs.getTimestamp("reset_expires_at");
                    Timestamp s = rs.getTimestamp("reset_sent_at");
                    return new ResetRow(rs.getString("reset_code_hash"), e == null ? null : e.toInstant(),
                            rs.getInt("reset_attempts"), s == null ? null : s.toInstant());
                }, profileId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** i***@arx.ing — enough to recognise the address, not to read it. */
    private static String mask(String email) {
        int at = email.indexOf('@');
        if (at <= 0) return "***";
        return email.charAt(0) + "***" + email.substring(at);
    }

    private static String resetMail(String code) {
        return """
            <div style="font-family:Arial,sans-serif;font-size:14px;color:#1f2937;max-width:480px">
              <p>Bonjour,</p>
              <p>Vous avez demandé à réinitialiser le code PIN qui protège vos documents dans <b>Mon profil</b>.</p>
              <p>Votre code de vérification :</p>
              <p style="font-size:28px;font-weight:bold;letter-spacing:6px;margin:16px 0">%s</p>
              <p>Il est valable %d minutes. Saisissez-le dans DAF360 puis choisissez un nouveau code PIN.</p>
              <p style="color:#6b7280;font-size:12px">Si vous n'êtes pas à l'origine de cette demande, ignorez ce message :
              votre code PIN actuel reste inchangé.</p>
              <p>L'équipe DAF360</p>
            </div>
            """.formatted(code, RESET_MINUTES);
    }

    private Row find(Long profileId) {
        List<Row> rows = jdbc.query(
                "SELECT pin_hash, failed_attempts, locked_until FROM dbo.employee_document_pins WHERE profile_id = ?",
                (rs, i) -> {
                    Timestamp t = rs.getTimestamp("locked_until");
                    return new Row(rs.getString("pin_hash"), rs.getInt("failed_attempts"), t == null ? null : t.toInstant());
                }, profileId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static Instant activeLock(Row r) {
        return r.lockedUntil() != null && r.lockedUntil().isAfter(Instant.now()) ? r.lockedUntil() : null;
    }
}
