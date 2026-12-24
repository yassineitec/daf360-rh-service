package com.daf360.rh.requests;

import com.daf360.rh.domain.EmployeeProfile;

import java.util.Arrays;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * The ONLY profile fields a request may change (V167). An administrator picks among them per
 * request type; a name absent from here is refused, so a type can never be set up to write a
 * salary, a grade or a role.
 *
 * <p>{@link #code} is the field's name everywhere: DTO, request_type_catalog.target_fields,
 * profile history. Lengths are those of EmployeeProfileUpdateDto.
 */
public enum RequestField {

    PERSONAL_ADDRESS("personalAddress", 500, false,
            EmployeeProfile::getPersonalAddress, EmployeeProfile::setPersonalAddress),
    PERSONAL_EMAIL("personalEmail", 255, false,
            EmployeeProfile::getPersonalEmail, EmployeeProfile::setPersonalEmail),
    PERSONAL_PHONE("personalPhone", 50, false,
            EmployeeProfile::getPersonalPhone, EmployeeProfile::setPersonalPhone),
    EMERGENCY_NAME("emergencyContactName", 255, false,
            EmployeeProfile::getEmergencyContactName, EmployeeProfile::setEmergencyContactName),
    EMERGENCY_RELATION("emergencyContactRelation", 100, false,
            EmployeeProfile::getEmergencyContactRelation, EmployeeProfile::setEmergencyContactRelation),
    EMERGENCY_PHONE("emergencyContactPhone", 50, false,
            EmployeeProfile::getEmergencyContactPhone, EmployeeProfile::setEmergencyContactPhone),
    /** Value = the id of an active bank of the employee's country; written by RequestFieldService. */
    BANK("bank", 20, true, p -> p.getBank() == null ? null : p.getBank().getLabelFr(), null),
    IBAN("iban", 50, true, EmployeeProfile::getIban, EmployeeProfile::setIban),
    RIB("rib", 100, true, EmployeeProfile::getRib, EmployeeProfile::setRib),
    BANK_ACCOUNT("bankAccountNumber", 100, true,
            EmployeeProfile::getBankAccountNumber, EmployeeProfile::setBankAccountNumber),
    /** The picture itself travels through PendingPhotoStore, never as a value. */
    PHOTO("photo", 0, false, p -> null, null);

    private final String code;
    private final int maxLength;
    private final boolean sensitive;
    private final Function<EmployeeProfile, String> reader;
    private final BiConsumer<EmployeeProfile, String> writer;

    RequestField(String code, int maxLength, boolean sensitive,
                 Function<EmployeeProfile, String> reader, BiConsumer<EmployeeProfile, String> writer) {
        this.code = code;
        this.maxLength = maxLength;
        this.sensitive = sensitive;
        this.reader = reader;
        this.writer = writer;
    }

    public String code()       { return code; }
    public int maxLength()     { return maxLength; }
    /** Bank data: two approvals, and masked for whoever may not read it on the profile. */
    public boolean sensitive() { return sensitive; }

    /** The value as people read it (the bank's name, not its id). Blank = null. */
    public String read(EmployeeProfile p) {
        String v = reader.apply(p);
        return v == null || v.isBlank() ? null : v;
    }

    void write(EmployeeProfile p, String value) {
        writer.accept(p, value);
    }

    public static Optional<RequestField> byCode(String code) {
        return Arrays.stream(values()).filter(f -> f.code.equals(code)).findFirst();
    }
}
