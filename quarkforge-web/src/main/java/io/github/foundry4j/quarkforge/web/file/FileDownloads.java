package io.github.foundry4j.quarkforge.web.file;

import io.github.foundry4j.quarkforge.core.api.CommonErrorCode;
import io.github.foundry4j.quarkforge.core.exception.BizException;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/// 文件下载辅助工具：流式输出，避免把大文件整体读入内存；并按 RFC 5987
/// 生成 `Content-Disposition`，中文文件名在浏览器中可正确显示。
///
/// 带 `size` 的重载支持 HTTP Range：
///
/// - 无 `Range` 头：返回 `200`，并带 `Accept-Ranges: bytes` 与准确的 `Content-Length`
/// - 合法单区间：返回 `206`，带 `Content-Range` 与区间长度
/// - 起点越界：返回 `416`，带 `Content-Range: bytes */{size}`
/// - 语法非法或多区间请求：忽略 Range，按完整文件返回 `200`
///
/// ```java
/// @GET
/// @Path("/{id}/content")
/// public Response download(@RestPath Long id, @HeaderParam("Range") String range) {
///     FileRecord record = repository.requireById(id);
///     return FileDownloads.download(storage, record.key(), record.filename(),
///             record.contentType(), record.size(), range);
/// }
/// ```
public final class FileDownloads {

    private static final String BYTES = "bytes";
    private static final String ACCEPT_RANGES = "Accept-Ranges";
    private static final String CONTENT_RANGE = "Content-Range";

    private FileDownloads() {
    }

    /// 以附件形式下载文件。文件不存在时抛出 404 业务异常。
    public static Response download(FileStorage storage, String key, String filename, String contentType) {
        return build(storage, key, filename, contentType, true, -1, null);
    }

    /// 以内联形式返回文件（浏览器可预览的图片/PDF 等）。
    public static Response inline(FileStorage storage, String key, String filename, String contentType) {
        return build(storage, key, filename, contentType, false, -1, null);
    }

    /// 以附件形式下载文件，并按 `Range` 请求头返回区间内容。
    ///
    /// @param size        文件总字节数，需与存储内容一致；负数表示未知（此时忽略 Range）
    /// @param rangeHeader 客户端 `Range` 请求头，可为 `null`
    public static Response download(FileStorage storage, String key, String filename, String contentType,
                                    long size, String rangeHeader) {
        return build(storage, key, filename, contentType, true, size, rangeHeader);
    }

    /// 以内联形式返回文件，并按 `Range` 请求头返回区间内容。
    public static Response inline(FileStorage storage, String key, String filename, String contentType,
                                  long size, String rangeHeader) {
        return build(storage, key, filename, contentType, false, size, rangeHeader);
    }

    /// 生成兼容 RFC 5987 的 `Content-Disposition`：
    /// `attachment; filename="ascii-fallback"; filename*=UTF-8''percent-encoded`。
    public static String contentDisposition(String filename, boolean attachment) {
        String name = filename == null || filename.isBlank() ? "download" : filename;
        return (attachment ? "attachment" : "inline")
                + "; filename=\"" + asciiFallback(name) + "\""
                + "; filename*=UTF-8''" + encode(name);
    }

    private static Response build(FileStorage storage, String key, String filename, String contentType,
                                  boolean attachment, long size, String rangeHeader) {
        if (size < 0) {
            InputStream in = open(storage, key);
            return base(Response.ok(in), filename, contentType, attachment).build();
        }

        Resolution resolution = resolveRange(rangeHeader, size);
        if (resolution.unsatisfiable()) {
            return Response.status(Response.Status.REQUESTED_RANGE_NOT_SATISFIABLE)
                    .header(ACCEPT_RANGES, BYTES)
                    .header(CONTENT_RANGE, BYTES + " */" + size)
                    .build();
        }

        ByteRange range = resolution.range();
        if (range == null) {
            InputStream in = open(storage, key);
            return base(Response.ok(in), filename, contentType, attachment)
                    .header(ACCEPT_RANGES, BYTES)
                    .header(HttpHeaders.CONTENT_LENGTH, size)
                    .build();
        }

        InputStream in;
        try {
            in = storage.openRange(key, range.start(), range.length());
        } catch (IOException e) {
            throw new BizException(CommonErrorCode.INTERNAL_ERROR, "读取文件失败", e);
        }
        if (in == null) {
            throw new BizException(CommonErrorCode.NOT_FOUND, "文件不存在");
        }
        return base(Response.status(Response.Status.PARTIAL_CONTENT).entity(in), filename, contentType, attachment)
                .header(ACCEPT_RANGES, BYTES)
                .header(CONTENT_RANGE,
                        BYTES + " " + range.start() + "-" + range.end() + "/" + size)
                .header(HttpHeaders.CONTENT_LENGTH, range.length())
                .build();
    }

    private static InputStream open(FileStorage storage, String key) {
        InputStream in;
        try {
            in = storage.open(key);
        } catch (IOException e) {
            throw new BizException(CommonErrorCode.INTERNAL_ERROR, "读取文件失败", e);
        }
        if (in == null) {
            throw new BizException(CommonErrorCode.NOT_FOUND, "文件不存在");
        }
        return in;
    }

    private static Response.ResponseBuilder base(Response.ResponseBuilder builder, String filename,
                                                 String contentType, boolean attachment) {
        return builder
                .type(contentType == null || contentType.isBlank()
                        ? MediaType.APPLICATION_OCTET_STREAM : contentType)
                .header(HttpHeaders.CONTENT_DISPOSITION, contentDisposition(filename, attachment));
    }

    /// 解析 `Range` 请求头。
    ///
    /// @return `range` 为空表示按完整文件返回；`unsatisfiable` 为真表示应返回 416
    private static Resolution resolveRange(String header, long size) {
        if (header == null || header.isBlank()) {
            return Resolution.full();
        }
        String value = header.trim();
        int equals = value.indexOf('=');
        if (equals < 0 || !value.substring(0, equals).trim().equalsIgnoreCase(BYTES)) {
            return Resolution.full();
        }
        String spec = value.substring(equals + 1).trim();
        // 多区间请求不拆分，按规范允许降级为完整响应
        if (spec.isEmpty() || spec.indexOf(',') >= 0) {
            return Resolution.full();
        }
        int dash = spec.indexOf('-');
        if (dash < 0) {
            return Resolution.full();
        }
        String rawStart = spec.substring(0, dash).trim();
        String rawEnd = spec.substring(dash + 1).trim();

        if (rawStart.isEmpty()) {
            return suffixRange(rawEnd, size);
        }
        long start;
        try {
            start = Long.parseLong(rawStart);
        } catch (NumberFormatException _) {
            return Resolution.full();
        }
        if (start < 0) {
            return Resolution.full();
        }
        if (start >= size) {
            return Resolution.unsatisfiableRange();
        }
        long end = size - 1;
        if (!rawEnd.isEmpty()) {
            try {
                end = Long.parseLong(rawEnd);
            } catch (NumberFormatException _) {
                return Resolution.full();
            }
            if (end < start) {
                return Resolution.full();
            }
            end = Math.min(end, size - 1);
        }
        return Resolution.of(new ByteRange(start, end));
    }

    /// `bytes=-N`：最后 N 个字节。
    private static Resolution suffixRange(String rawLength, long size) {
        long suffix;
        try {
            suffix = Long.parseLong(rawLength);
        } catch (NumberFormatException _) {
            return Resolution.full();
        }
        if (suffix <= 0 || size == 0) {
            return Resolution.unsatisfiableRange();
        }
        long start = Math.max(0, size - suffix);
        return Resolution.of(new ByteRange(start, size - 1));
    }

    /// 非 ASCII 字符回退为下划线，供不支持 `filename*` 的老客户端使用。
    private static String asciiFallback(String name) {
        StringBuilder sb = new StringBuilder(name.length());
        for (char c : name.toCharArray()) {
            sb.append(c < 0x20 || c > 0x7E || c == '"' ? '_' : c);
        }
        return sb.toString();
    }

    /// 按 RFC 3986 unreserved 集合做百分号编码（空格编码为 `%20`）。
    private static String encode(String value) {
        StringBuilder sb = new StringBuilder(value.length() * 3);
        for (byte b : value.getBytes(StandardCharsets.UTF_8)) {
            char c = (char) (b & 0xFF);
            if (isUnreserved(c)) {
                sb.append(c);
            } else {
                sb.append('%').append(String.format("%02X", b & 0xFF));
            }
        }
        return sb.toString();
    }

    private static boolean isUnreserved(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                || (c >= '0' && c <= '9')
                || c == '-' || c == '.' || c == '_' || c == '~';
    }

    /// 闭区间字节范围（含首尾）。
    private record ByteRange(long start, long end) {

        long length() {
            return end - start + 1;
        }
    }

    /// Range 解析结果。
    ///
    /// @param range         非空表示返回 206 与指定区间
    /// @param unsatisfiable 为真表示区间无法满足，应返回 416
    private record Resolution(ByteRange range, boolean unsatisfiable) {

        static Resolution full() {
            return new Resolution(null, false);
        }

        static Resolution of(ByteRange range) {
            return new Resolution(range, false);
        }

        static Resolution unsatisfiableRange() {
            return new Resolution(null, true);
        }
    }
}
