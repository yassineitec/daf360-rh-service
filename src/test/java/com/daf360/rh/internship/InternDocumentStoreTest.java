package com.daf360.rh.internship;

import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.*;

/** Documents on disk: allowed formats, signature check, size, 404 when missing, path traversal, deletions. */
class InternDocumentStoreTest {

    static final byte[] PDF  = {'%', 'P', 'D', 'F', '-', '1', '.', '7'};
    static final byte[] DOCX = zip("[Content_Types].xml", "word/document.xml");
    static final byte[] XLSX = zip("[Content_Types].xml", "xl/workbook.xml");

    static byte[] zip(String... entries) {
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            try (java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(out)) {
                for (String e : entries) { z.putNextEntry(new java.util.zip.ZipEntry(e)); z.write('x'); z.closeEntry(); }
            }
            return out.toByteArray();
        } catch (java.io.IOException e) { throw new IllegalStateException(e); }
    }
    static final byte[] DOC  = {(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1, 0};
    static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0x10};

    @TempDir Path root;
    InternDocumentStore store = new InternDocumentStore();

    @BeforeEach void setUp() { ReflectionTestUtils.setField(store, "storagePath", root.toString()); }

    @AfterEach void clearSync() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) TransactionSynchronizationManager.clearSynchronization();
    }

    static void fails(Runnable r, ErrorCode code, String fragment) {
        assertThatThrownBy(r::run).isInstanceOf(AppException.class).hasMessageContaining(fragment)
                .extracting("errorCode").isEqualTo(code);
    }

    @Test void pdf_isStoredUnderTheInternFolder_withItsName() {
        InternDocumentStore.Stored s = store.save(5L, new MockMultipartFile("file", "cv.pdf", "application/pdf", PDF));
        assertThat(s.relativePath()).matches("interns/5/[0-9a-f-]{36}\\.pdf");
        assertThat(s.name()).isEqualTo("cv.pdf");
        assertThat(s.contentType()).isEqualTo("application/pdf");
        assertThat(s.size()).isEqualTo(PDF.length);
        assertThat(Files.exists(root.resolve(s.relativePath()))).isTrue();
    }

    @Test void docx_withAGenericBrowserType_isAccepted_typeFromExtension() {
        InternDocumentStore.Stored s = store.save(5L, new MockMultipartFile("file", "convention.docx", "application/octet-stream", DOCX));
        assertThat(s.contentType()).isEqualTo("application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        assertThat(s.relativePath()).endsWith(".docx");
    }

    @Test void doc_isAccepted() {
        InternDocumentStore.Stored s = store.save(5L, new MockMultipartFile("file", "ancien.DOC", null, DOC));
        assertThat(s.contentType()).isEqualTo("application/msword");
    }

    @Test void jpeg_isStoredAsJpg() {
        InternDocumentStore.Stored s = store.save(5L, new MockMultipartFile("file", "photo.jpeg", "image/jpeg", JPEG));
        assertThat(s.relativePath()).endsWith(".jpg");
        assertThat(s.contentType()).isEqualTo("image/jpeg");
    }

    @Test void exe_isRefused() {
        fails(() -> store.save(5L, new MockMultipartFile("file", "virus.exe", "application/pdf", PDF)),
                ErrorCode.INTERN_DOCUMENT_INVALID, "Formats acceptés : PDF, JPG, PNG, DOC, DOCX");
    }

    @Test void pdfWithZipContent_isRefused() {
        fails(() -> store.save(5L, new MockMultipartFile("file", "faux.pdf", "application/pdf", DOCX)),
                ErrorCode.INTERN_DOCUMENT_INVALID, "Le contenu du fichier ne correspond pas à son type");
    }

    @Test void tooBig_isRefused() {
        byte[] big = Arrays.copyOf(PDF, (int) InternDocumentStore.MAX_BYTES + 1);
        fails(() -> store.save(5L, new MockMultipartFile("file", "gros.pdf", "application/pdf", big)),
                ErrorCode.INTERN_DOCUMENT_INVALID, "10 Mo maximum");
    }

    @Test void empty_isRefused() {
        fails(() -> store.save(5L, new MockMultipartFile("file", "vide.pdf", "application/pdf", new byte[0])),
                ErrorCode.INTERN_DOCUMENT_INVALID, "Aucun fichier reçu");
        fails(() -> store.save(5L, null), ErrorCode.INTERN_DOCUMENT_INVALID, "Aucun fichier reçu");
    }

    @Test void read_roundTrip_andMissingFile() {
        InternDocumentStore.Stored s = store.save(5L, new MockMultipartFile("file", "cv.pdf", "application/pdf", PDF));
        InternDocumentStore.Payload p = store.read(s.relativePath(), "cv.pdf", "application/pdf");
        assertThat(p.bytes()).isEqualTo(PDF);
        assertThat(p.name()).isEqualTo("cv.pdf");
        fails(() -> store.read("interns/5/absent.pdf", "x.pdf", "application/pdf"), ErrorCode.INTERN_DOCUMENT_NOT_FOUND, "introuvable");
    }

    @Test void read_pathTraversal_isForbidden() {
        fails(() -> store.read("../x", "x", "application/pdf"), ErrorCode.FORBIDDEN, "invalide");
    }

    @Test void delete_outsideATransaction_isImmediate() {
        InternDocumentStore.Stored s = store.save(5L, new MockMultipartFile("file", "cv.pdf", "application/pdf", PDF));
        store.delete(s.relativePath());
        assertThat(Files.exists(root.resolve(s.relativePath()))).isFalse();
    }

    @Test void delete_insideATransaction_waitsForTheCommit() {
        InternDocumentStore.Stored s = store.save(5L, new MockMultipartFile("file", "cv.pdf", "application/pdf", PDF));
        TransactionSynchronizationManager.initSynchronization();
        store.delete(s.relativePath());
        assertThat(Files.exists(root.resolve(s.relativePath()))).isTrue();
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        assertThat(Files.exists(root.resolve(s.relativePath()))).isFalse();
    }

    @Test void writtenFile_isRemovedOnRollback() {
        TransactionSynchronizationManager.initSynchronization();
        InternDocumentStore.Stored s = store.save(5L, new MockMultipartFile("file", "cv.pdf", "application/pdf", PDF));
        assertThat(Files.exists(root.resolve(s.relativePath()))).isTrue();
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        assertThat(Files.exists(root.resolve(s.relativePath()))).isFalse();
    }

    @Test void docx_withoutAWordPart_isRefused() {
        fails(() -> store.save(5L, new MockMultipartFile("file", "classeur.docx", "application/octet-stream", XLSX)),
                ErrorCode.INTERN_DOCUMENT_INVALID, "ne correspond pas");
        fails(() -> store.save(5L, new MockMultipartFile("file", "tronque.docx", "application/octet-stream", new byte[]{'P', 'K', 3, 4, 0x14, 0})),
                ErrorCode.INTERN_DOCUMENT_INVALID, "ne correspond pas");
    }
}
