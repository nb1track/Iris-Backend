package com.iris.backend.service;

import com.google.cloud.storage.BlobId;
import com.google.cloud.storage.BlobInfo;
import com.google.cloud.storage.Storage;
import com.google.cloud.storage.StorageException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.net.URL;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class GcsStorageServiceTest {

    private final Storage storage = mock(Storage.class);
    private final GcsStorageService gcs = new GcsStorageService(storage, "photos", "profiles");

    @Test
    void deletesFile() {
        when(storage.delete(any(BlobId.class))).thenReturn(true);
        gcs.deleteFile("photos", "a.jpg");
        verify(storage).delete(BlobId.of("photos", "a.jpg"));
    }

    @Test
    void deletingIsNeverFatal() {
        gcs.deleteFile("photos", null);
        gcs.deleteFile("photos", " ");
        verifyNoInteractions(storage);
        gcs.deleteFile("photos", "weg.jpg"); // gibt es nicht
        when(storage.delete(any(BlobId.class))).thenThrow(new StorageException(500, "kaputt"));
        assertThatCode(() -> gcs.deleteFile("photos", "a.jpg")).doesNotThrowAnyException();
    }

    @Test
    void signsUrl() throws Exception {
        signed();
        assertThat(gcs.generateSignedUrl("photos", "a.jpg", 15, TimeUnit.MINUTES)).isEqualTo("https://signed/x");
        assertThat(signedName()).isEqualTo(BlobId.of("photos", "a.jpg"));
    }

    @Test
    void oldFullUrlsAreReducedToTheName() throws Exception {
        signed();
        gcs.generateSignedUrl("photos", "https://storage.googleapis.com/photos/alt.jpg", 15, TimeUnit.MINUTES);
        assertThat(signedName()).isEqualTo(BlobId.of("photos", "alt.jpg"));
    }

    @Test
    void noUrlInsteadOfAnError() {
        assertThat(gcs.generateSignedUrl("photos", null, 15, TimeUnit.MINUTES)).isNull();
        assertThat(gcs.generateSignedUrl("photos", " ", 15, TimeUnit.MINUTES)).isNull();
        when(storage.signUrl(any(), eq(15L), any(), any(Storage.SignUrlOption[].class))).thenThrow(new StorageException(500, "kaputt"));
        assertThat(gcs.generateSignedUrl("photos", "a.jpg", 15, TimeUnit.MINUTES)).isNull();
    }

    private void signed() throws Exception {
        URL url = new URL("https://signed/x");
        when(storage.signUrl(any(), eq(15L), eq(TimeUnit.MINUTES), any(Storage.SignUrlOption[].class))).thenReturn(url);
    }

    private BlobId signedName() {
        ArgumentCaptor<BlobInfo> c = ArgumentCaptor.forClass(BlobInfo.class);
        verify(storage).signUrl(c.capture(), eq(15L), any(), any(Storage.SignUrlOption[].class));
        return c.getValue().getBlobId();
    }
}
