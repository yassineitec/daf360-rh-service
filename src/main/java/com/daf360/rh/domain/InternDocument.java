package com.daf360.rh.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;

/**
 * [dbo].[intern_documents] (V156) — pièce d'un dossier stagiaire (RG7), éventuellement liée à un
 * stage précis. Fichier sur le disque du service (InternDocumentStore) ; suppression logique.
 */
@Entity
@Table(name = "intern_documents")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class InternDocument {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "intern_id", nullable = false)
    private Long internId;

    @Column(name = "internship_id")
    private Long internshipId;

    @Column(name = "type_value_id", nullable = false)
    private Long typeValueId;

    @Column(name = "file_name", nullable = false, length = 255, columnDefinition = "nvarchar(255)")
    private String fileName;

    @Column(name = "content_type", nullable = false, length = 150, columnDefinition = "nvarchar(150)")
    private String contentType;

    @Column(name = "size_bytes", nullable = false)
    private Long sizeBytes;

    @Column(name = "storage_path", nullable = false, length = 500, columnDefinition = "nvarchar(500)")
    private String storagePath;

    @Column(name = "uploaded_by", nullable = false)
    private Long uploadedBy;

    @Column(name = "uploaded_at", nullable = false, columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime uploadedAt;

    @Builder.Default
    @Column(name = "deleted", nullable = false)
    private Boolean deleted = false;

    @Column(name = "deleted_by")
    private Long deletedBy;

    @Column(name = "deleted_at", columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime deletedAt;

    /** Copie SharePoint (V162), écrite par InternDocumentMirror après un dépôt réussi ; null = pas de copie. */
    @Column(name = "sharepoint_path", length = 1000, columnDefinition = "nvarchar(1000)")
    private String sharepointPath;

    @PrePersist
    void prePersist() { if (uploadedAt == null) uploadedAt = OffsetDateTime.now(); }
}
