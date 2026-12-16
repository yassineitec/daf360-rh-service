package com.daf360.rh.mission;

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

import static org.assertj.core.api.Assertions.*;

/** Receipts on disk: type sniffing, 404 when missing, deletions after commit, cleanup on rollback. */
class MissionAttachmentStoreTest {

    static final byte[] PDF  = {'%', 'P', 'D', 'F', '-', '1', '.', '4'};
    static final byte[] PNG  = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0x10};

    @TempDir Path root;
    MissionAttachmentStore store = new MissionAttachmentStore();

    @BeforeEach void setUp() { ReflectionTestUtils.setField(store, "storagePath", root.toString()); }

    @AfterEach void clearSync() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) TransactionSynchronizationManager.clearSynchronization();
    }

    static ErrorCode codeOf(Throwable t) { return ((AppException) t).getErrorCode(); }

    @Test
    void save_acceptsRealPdfPngJpeg() {
        assertThat(Files.exists(root.resolve(store.save(5L, 1L, new MockMultipartFile("f", "a.pdf", "application/pdf", PDF)).relativePath()))).isTrue();
        assertThat(Files.exists(root.resolve(store.save(5L, 2L, new MockMultipartFile("f", "a.png", "image/png", PNG)).relativePath()))).isTrue();
        assertThat(Files.exists(root.resolve(store.save(5L, 3L, new MockMultipartFile("f", "a.jpg", "image/jpeg", JPEG)).relativePath()))).isTrue();
    }

    @Test
    void save_rejectsContentThatDoesNotMatchTheDeclaredType() {
        assertThatThrownBy(() -> store.save(5L, 1L, new MockMultipartFile("f", "a.pdf", "application/pdf", PNG)))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_ATTACHMENT_INVALID));
        assertThatThrownBy(() -> store.save(5L, 1L, new MockMultipartFile("f", "a.png", "image/png", "<html>".getBytes())))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_ATTACHMENT_INVALID));
        assertThatThrownBy(() -> store.save(5L, 1L, new MockMultipartFile("f", "a.jpg", "image/jpeg", PDF)))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_ATTACHMENT_INVALID));
    }

    @Test
    void read_missingFile_is404() {
        assertThatThrownBy(() -> store.read("missions/5/nope.pdf", "nope.pdf", "application/pdf"))
                .satisfies(e -> {
                    assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_ATTACHMENT_NOT_FOUND);
                    assertThat(codeOf(e).getStatus().value()).isEqualTo(404);
                });
    }

    @Test
    void delete_withoutTransaction_isImmediate() throws Exception {
        String rel = store.save(5L, 1L, new MockMultipartFile("f", "a.pdf", "application/pdf", PDF)).relativePath();
        store.delete(rel);
        assertThat(Files.exists(root.resolve(rel))).isFalse();
    }

    @Test
    void delete_insideTransaction_waitsForTheCommit() {
        String rel = store.save(5L, 1L, new MockMultipartFile("f", "a.pdf", "application/pdf", PDF)).relativePath();
        TransactionSynchronizationManager.initSynchronization();

        store.delete(rel);
        assertThat(Files.exists(root.resolve(rel))).isTrue();

        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        assertThat(Files.exists(root.resolve(rel))).isFalse();
    }

    @Test
    void delete_insideTransaction_rolledBack_keepsTheFile() {
        String rel = store.save(5L, 1L, new MockMultipartFile("f", "a.pdf", "application/pdf", PDF)).relativePath();
        TransactionSynchronizationManager.initSynchronization();

        store.delete(rel);
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        assertThat(Files.exists(root.resolve(rel))).isTrue();
    }

    @Test
    void save_insideTransaction_rolledBack_removesTheNewFile_committedKeepsIt() {
        TransactionSynchronizationManager.initSynchronization();
        String rolledBack = store.save(5L, 1L, new MockMultipartFile("f", "a.pdf", "application/pdf", PDF)).relativePath();
        assertThat(Files.exists(root.resolve(rolledBack))).isTrue();
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        assertThat(Files.exists(root.resolve(rolledBack))).isFalse();
        TransactionSynchronizationManager.clearSynchronization();

        TransactionSynchronizationManager.initSynchronization();
        String committed = store.save(5L, 2L, new MockMultipartFile("f", "a.pdf", "application/pdf", PDF)).relativePath();
        TransactionSynchronizationManager.getSynchronizations().forEach(s -> {
            s.afterCommit();
            s.afterCompletion(TransactionSynchronization.STATUS_COMMITTED);
        });
        assertThat(Files.exists(root.resolve(committed))).isTrue();
    }
}
