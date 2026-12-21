package com.daf360.rh.service;

import com.daf360.rh.domain.Intern;
import com.daf360.rh.domain.InternDocument;
import com.daf360.rh.domain.Internship;
import com.daf360.rh.domain.enums.InternshipEvent;
import com.daf360.rh.dto.internship.InternDocumentDto;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.internship.*;
import com.daf360.rh.lists.ConfigurableListType;
import com.daf360.rh.lists.ConfigurableListTypeRepository;
import com.daf360.rh.lists.ConfigurableListValue;
import com.daf360.rh.lists.ConfigurableListValueRepository;
import com.daf360.rh.repository.InternDocumentRepository;
import com.daf360.rh.repository.InternRepository;
import com.daf360.rh.repository.InternshipRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Documents du dossier stagiaire (§4.3, RG7) : ajout (RH_MANAGE_INTERNS), suppression
 * (RH_DELETE_INTERN_DOCUMENTS, fichier effacé après le commit), consultation (l'un des 4 codes).
 * Dossier archivé = lecture seule. La liste « Documents et conventions » est dans InternshipQueryService.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class InternDocumentService {

    static final String DOCUMENT_TYPE_LIST = "INTERN_DOCUMENT_TYPE";

    private final InternDocumentRepository docRepo;
    private final InternRepository internRepo;
    private final InternshipRepository internshipRepo;
    private final InternDocumentStore store;
    private final InternAccess access;
    private final ConfigurableListTypeRepository listTypeRepo;
    private final ConfigurableListValueRepository listValueRepo;
    private final InternHistoryWriter history;
    private final InternMapper mapper;
    private final InternLookups lookups;
    private final com.daf360.rh.internship.InternDocumentMirror mirror;

    public InternDocumentDto upload(Long internId, Long typeId, Long internshipId, MultipartFile file, Long callerId) {
        Intern intern = internRepo.findByIdForUpdate(internId).orElseThrow(() -> InternAccess.notFound(internId));
        access.require(intern, InternAccess.MANAGE);
        access.requireWritable(intern);
        assertDocumentType(typeId);
        Map<Long, String> refs = new HashMap<>();
        if (internshipId != null) {
            Internship s = internshipRepo.findById(internshipId)
                    .filter(x -> Objects.equals(x.getInternId(), internId))
                    .orElseThrow(() -> invalid("Ce stage n'appartient pas à ce stagiaire"));
            refs.put(s.getId(), s.getReference());
        }
        InternDocumentStore.Stored stored = store.save(internId, file);
        InternDocument d = docRepo.save(InternDocument.builder().internId(internId).internshipId(internshipId)
                .typeValueId(typeId).fileName(stored.name()).contentType(stored.contentType()).sizeBytes(stored.size())
                .storagePath(stored.relativePath()).uploadedBy(callerId).uploadedAt(OffsetDateTime.now()).deleted(false).build());
        Map<Long, String> lists = lookups.listLabels(List.of(typeId));
        history.write(internId, internshipId, InternshipEvent.DOCUMENT_ADDED, label(lists, d), callerId);
        mirror.mirrorAfterCommit(d.getId());   // copie SharePoint, après le commit, sans jamais bloquer l'ajout
        return mapper.document(d, intern, refs, lists, lookups.userNames(List.of(callerId)));
    }

    public void delete(Long docId, Long callerId) {
        // Stagiaire verrouillé puis document verrouillé (chargé ici pour la première fois) : deux suppressions
        // simultanées ne tracent jamais deux DOCUMENT_DELETED.
        Long internId = docRepo.findInternIdById(docId).orElseThrow(() -> notFound(docId));
        Intern intern = internRepo.findByIdForUpdate(internId).orElseThrow(() -> notFound(docId));
        access.require(intern, InternAccess.DELETE_DOCS);
        access.requireWritable(intern);
        InternDocument d = docRepo.findByIdForUpdate(docId).filter(x -> !Boolean.TRUE.equals(x.getDeleted()))
                .orElseThrow(() -> notFound(docId));
        d.setDeleted(true);
        d.setDeletedBy(callerId);
        d.setDeletedAt(OffsetDateTime.now());
        docRepo.save(d);
        store.delete(d.getStoragePath());
        history.write(intern.getId(), d.getInternshipId(), InternshipEvent.DOCUMENT_DELETED,
                label(lookups.listLabels(List.of(d.getTypeValueId())), d), callerId);
    }

    @Transactional(readOnly = true)
    public InternDocumentStore.Payload download(Long docId) {
        InternDocument d = docRepo.findById(docId).orElseThrow(() -> notFound(docId));
        Intern intern = internRepo.findById(d.getInternId()).orElseThrow(() -> notFound(docId));
        access.requireRead(intern);
        if (Boolean.TRUE.equals(d.getDeleted())) throw notFound(docId);
        try {
            return store.read(d.getStoragePath(), d.getFileName(), d.getContentType());
        } catch (AppException e) {
            // Fichier local disparu (conteneur recréé…) : la copie SharePoint, remise en cache sur le disque.
            if (e.getErrorCode() != ErrorCode.INTERN_DOCUMENT_NOT_FOUND) throw e;
            byte[] bytes = mirror.fetch(d.getSharepointPath()).orElseThrow(() -> e);
            store.restore(d.getStoragePath(), bytes);
            return new InternDocumentStore.Payload(bytes, d.getFileName(), d.getContentType());
        }
    }

    private void assertDocumentType(Long typeId) {
        if (typeId == null) throw invalid("Type de document obligatoire");
        Long listId = listTypeRepo.findByCode(DOCUMENT_TYPE_LIST).map(ConfigurableListType::getId)
                .orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR, "Liste " + DOCUMENT_TYPE_LIST + " absente (V156 non appliquée)"));
        ConfigurableListValue v = listValueRepo.findById(typeId).filter(x -> listId.equals(x.getListTypeId()))
                .orElseThrow(() -> invalid("Type de document inconnu"));
        if (!Boolean.TRUE.equals(v.getIsActive())) throw invalid("Type de document désactivé");
    }

    private static String label(Map<Long, String> lists, InternDocument d) {
        String type = lists.get(d.getTypeValueId());
        return (type != null ? type : "Document") + " — " + d.getFileName();
    }

    private static AppException invalid(String message) { return new AppException(ErrorCode.INTERN_DOCUMENT_INVALID, message); }

    private static AppException notFound(Long docId) {
        return new AppException(ErrorCode.INTERN_DOCUMENT_NOT_FOUND, "Document introuvable : id=" + docId);
    }
}
