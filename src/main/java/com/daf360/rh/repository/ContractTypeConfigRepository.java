package com.daf360.rh.repository;

import com.daf360.rh.domain.ContractTypeConfig;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

/**
 * contract_type_config holds two kinds of rows since V170:
 * <ul>
 *   <li>one row per (entity, CONTRACT TYPE) — {@code contract_type_value_id} set — the rules RH
 *       edits in Listes configurables › Type de contrat;</li>
 *   <li>one row per (entity, nature) — {@code contract_type_value_id} NULL — the fallback of a
 *       type that has no row of its own yet (and the rules of contracts created before V170).</li>
 * </ul>
 * {@link #findForType} is the lookup for a contract: its type's row, else its nature's.
 */
public interface ContractTypeConfigRepository extends JpaRepository<ContractTypeConfig, Long> {

    /** The NATURE row of an entity (never a type's row). */
    @Query("""
        SELECT c FROM ContractTypeConfig c
        WHERE c.paysId = :paysId AND c.contractTypeCode = :code AND c.contractTypeValueId IS NULL
        """)
    Optional<ContractTypeConfig> findByPaysIdAndContractTypeCode(@Param("paysId") Long paysId,
                                                                @Param("code") String contractTypeCode);

    Optional<ContractTypeConfig> findFirstByContractTypeCodeAndContractTypeValueIdIsNullOrderByIdAsc(String contractTypeCode);

    /** The first nature row of any entity — the reference one (Tunisie, first seeded). */
    default Optional<ContractTypeConfig> findFirstByContractTypeCodeOrderByIdAsc(String contractTypeCode) {
        return findFirstByContractTypeCodeAndContractTypeValueIdIsNullOrderByIdAsc(contractTypeCode);
    }

    /** A contract type's own row in an entity. */
    Optional<ContractTypeConfig> findByPaysIdAndContractTypeValueId(Long paysId, Long contractTypeValueId);

    /**
     * The rules for a contract nature (CDI, CDD…) in a pays. A pays without its own row
     * borrows the reference one — the first seeded, Tunisie (pays 179) — so a hire never
     * fails over missing configuration; an admin can still add a pays-specific row.
     */
    default Optional<ContractTypeConfig> findForNature(Long paysId, String nature) {
        return findByPaysIdAndContractTypeCode(paysId, nature)
                .or(() -> findFirstByContractTypeCodeOrderByIdAsc(nature));
    }

    /**
     * The rules a contract follows: its CONTRACT TYPE's row in the entity (V170), else its
     * nature's ({@link #findForNature}). {@code storedTypeId} is what employee_contracts stores
     * — the list value id as text; a legacy code (« CDI ») has no type row and falls through.
     */
    default Optional<ContractTypeConfig> findForType(Long paysId, String storedTypeId, String nature) {
        Long typeId = null;
        if (storedTypeId != null && !storedTypeId.isBlank() && storedTypeId.trim().chars().allMatch(Character::isDigit)) {
            try { typeId = Long.valueOf(storedTypeId.trim()); } catch (NumberFormatException ignored) { /* legacy */ }
        }
        Optional<ContractTypeConfig> own = typeId == null || paysId == null
            ? Optional.empty() : findByPaysIdAndContractTypeValueId(paysId, typeId);
        return own.isPresent() ? own : findForNature(paysId, nature);
    }

    List<ContractTypeConfig> findByPaysId(Long paysId);

    /** Every contract type's own row of an entity (Listes configurables › Type de contrat). */
    List<ContractTypeConfig> findByPaysIdAndContractTypeValueIdIsNotNull(Long paysId);
}
