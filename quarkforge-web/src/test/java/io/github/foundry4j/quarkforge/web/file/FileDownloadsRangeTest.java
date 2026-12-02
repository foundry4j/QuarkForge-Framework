package io.github.foundry4j.quarkforge.web.file;

import io.github.foundry4j.quarkforge.core.api.CommonErrorCode;
import io.github.foundry4j.quarkforge.core.exception.BizException;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// [FileDownloads] 的 HTTP Range（断点续传）行为。
class FileDownloadsRangeTest {

    private static final byte[] CONTENT = "0123456789".getBytes(StandardCharsets.UTF_8);
    private static final long SIZE = CONTENT.length;

    private final FileStorage storage = new FileStorage() {

        @Override
        public StoredFile store(InputStream in, String originalFilename, String contentType) {
            throw new UnsupportedOperationException();
        }

        @Override
        public InputStream open(String key) {
            return "missing".equals(key) ? null : new ByteArrayInputStream(CONTENT);
        }

        @Override
        public boolean exists(String key) {
            return !"missing".equals(key);
        }

        @Override
        public void delete(String key) {
        }
    };

    @Test
    void returnsWholeFileWhenNoRangeHeader() throws Exception {
        Response response = FileDownloads.download(storage, "k", "a.txt", "text/plain", SIZE, null);

        assertEquals(200, response.getStatus());
        assertEquals("bytes", response.getHeaderString("Accept-Ranges"));
        assertEquals("10", response.getHeaderString(HttpHeaders.CONTENT_LENGTH));
        assertTrue(response.getHeaderString(HttpHeaders.CONTENT_DISPOSITION).startsWith("attachment;"));
        assertArrayEquals(CONTENT, body(response));
    }

    @Test
    void servesClosedRange() throws Exception {
        Response response = FileDownloads.download(storage, "k", "a.txt", "text/plain", SIZE, "bytes=2-5");

        assertEquals(206, response.getStatus());
        assertEquals("bytes 2-5/10", response.getHeaderString("Content-Range"));
        assertEquals("4", response.getHeaderString(HttpHeaders.CONTENT_LENGTH));
        assertEquals("2345", text(response));
    }

    @Test
    void servesOpenEndedRange() throws Exception {
        Response response = FileDownloads.download(storage, "k", "a.txt", "text/plain", SIZE, "bytes=7-");

        assertEquals(206, response.getStatus());
        assertEquals("bytes 7-9/10", response.getHeaderString("Content-Range"));
        assertEquals("789", text(response));
    }

    @Test
    void servesSuffixRange() throws Exception {
        Response response = FileDownloads.download(storage, "k", "a.txt", "text/plain", SIZE, "bytes=-3");

        assertEquals(206, response.getStatus());
        assertEquals("bytes 7-9/10", response.getHeaderString("Content-Range"));
        assertEquals("789", text(response));
    }

    @Test
    void clampsEndBeyondFileLength() throws Exception {
        Response response = FileDownloads.download(storage, "k", "a.txt", "text/plain", SIZE, "bytes=0-100");

        assertEquals(206, response.getStatus());
        assertEquals("bytes 0-9/10", response.getHeaderString("Content-Range"));
        assertArrayEquals(CONTENT, body(response));
    }

    @Test
    void returns416WhenStartBeyondFileLength() {
        Response response = FileDownloads.download(storage, "k", "a.txt", "text/plain", SIZE, "bytes=10-");

        assertEquals(416, response.getStatus());
        assertEquals("bytes */10", response.getHeaderString("Content-Range"));
        assertNull(response.getEntity());
    }

    @Test
    void returns416ForZeroLengthSuffix() {
        Response response = FileDownloads.download(storage, "k", "a.txt", "text/plain", SIZE, "bytes=-0");

        assertEquals(416, response.getStatus());
    }

    @Test
    void ignoresMalformedRange() throws Exception {
        Response response = FileDownloads.download(storage, "k", "a.txt", "text/plain", SIZE, "bytes=abc");

        assertEquals(200, response.getStatus());
        assertArrayEquals(CONTENT, body(response));
    }

    @Test
    void ignoresMultipleRanges() throws Exception {
        Response response = FileDownloads.download(storage, "k", "a.txt", "text/plain", SIZE, "bytes=0-1,4-5");

        assertEquals(200, response.getStatus());
        assertArrayEquals(CONTENT, body(response));
    }

    @Test
    void ignoresUnknownUnit() throws Exception {
        Response response = FileDownloads.download(storage, "k", "a.txt", "text/plain", SIZE, "items=0-1");

        assertEquals(200, response.getStatus());
        assertArrayEquals(CONTENT, body(response));
    }

    @Test
    void keepsInlineDispositionOnPartialContent() {
        Response response = FileDownloads.inline(storage, "k", "a.txt", "text/plain", SIZE, "bytes=0-1");

        assertEquals(206, response.getStatus());
        assertTrue(response.getHeaderString(HttpHeaders.CONTENT_DISPOSITION).startsWith("inline;"));
    }

    @Test
    void unknownSizeSkipsRangeHandling() throws Exception {
        Response response = FileDownloads.download(storage, "k", "a.txt", "text/plain", -1, "bytes=2-5");

        assertEquals(200, response.getStatus());
        assertNull(response.getHeaderString(HttpHeaders.CONTENT_LENGTH));
        assertArrayEquals(CONTENT, body(response));
    }

    @Test
    void missingFileReturns404() {
        BizException error = assertThrows(BizException.class,
                () -> FileDownloads.download(storage, "missing", "a.txt", "text/plain", SIZE, "bytes=0-1"));

        assertEquals(CommonErrorCode.NOT_FOUND, error.errorCode());
    }

    @Test
    void openRangeLimitsLengthAndSkipsPrefix() throws Exception {
        try (InputStream in = storage.openRange("k", 3, 4)) {
            assertEquals("3456", new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test
    void openRangeReturnsEmptyStreamForZeroLength() throws Exception {
        try (InputStream in = storage.openRange("k", 2, 0)) {
            assertEquals(-1, in.read());
        }
    }

    @Test
    void openRangeReturnsNullForMissingFile() throws IOException {
        assertNull(storage.openRange("missing", 0, 5));
    }

    private byte[] body(Response response) throws IOException {
        Object entity = response.getEntity();
        assertInstanceOf(InputStream.class, entity, "响应体应为流");
        try (InputStream in = (InputStream) entity) {
            return in.readAllBytes();
        }
    }

    private String text(Response response) throws IOException {
        return new String(body(response), StandardCharsets.UTF_8);
    }
}
