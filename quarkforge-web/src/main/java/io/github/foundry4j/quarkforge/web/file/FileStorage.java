package io.github.foundry4j.quarkforge.web.file;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

/// 文件存储 SPI。默认实现是本地磁盘 [LocalFileStorage]；业务也可以提供
/// 自己的实现（例如对象存储 OSS/S3/MinIO），只要注册一个普通 Bean 即可
/// 覆盖默认实现。
///
/// ```java
/// @ApplicationScoped
/// public class OssFileStorage implements FileStorage { ... }
/// ```
public interface FileStorage {

    /// 保存文件内容，返回存储元信息。
    ///
    /// 实现需保证：文件名只用于推导扩展名，绝不拼接进路径（避免路径穿越）；
    /// 超出大小限制或不支持的 MIME 类型时抛出 `BizException`。
    ///
    /// @param in               文件内容流，调用方负责关闭
    /// @param originalFilename 原始文件名
    /// @param contentType      MIME 类型，可为 `null`
    StoredFile store(InputStream in, String originalFilename, String contentType);

    /// 按 key 打开文件内容；不存在时返回 `null`。
    InputStream open(String key) throws IOException;

    /// 按 key 打开文件的一段内容（`offset` 起、最多 `length` 字节），用于断点续传。
    ///
    /// 默认实现基于 [open] 跳过前缀并限制读取长度；本地文件场景下 `skip` 通常是
    /// 定位而非逐字节读取。对象存储实现应覆写此方法以使用服务端 Range 请求，
    /// 避免把前缀也下载下来。
    ///
    /// @param offset 起始字节偏移，从 0 开始
    /// @param length 读取长度；`0` 返回空流
    /// @return 区间内容流；文件不存在时返回 `null`
    default InputStream openRange(String key, long offset, long length) throws IOException {
        if (offset < 0 || length < 0) {
            throw new IllegalArgumentException("offset/length must not be negative");
        }
        InputStream in = open(key);
        if (in == null) {
            return null;
        }
        if (length == 0) {
            in.close();
            return InputStream.nullInputStream();
        }
        try {
            in.skipNBytes(offset);
        } catch (IOException | RuntimeException e) {
            in.close();
            throw e;
        }
        class Bounded extends FilterInputStream {

            private long remaining = length;

            Bounded(InputStream source) {
                super(source);
            }

            @Override
            public int read() throws IOException {
                if (remaining <= 0) {
                    return -1;
                }
                int value = super.read();
                if (value >= 0) {
                    remaining--;
                }
                return value;
            }

            @Override
            public int read(byte[] buffer, int off, int len) throws IOException {
                if (remaining <= 0) {
                    return -1;
                }
                int read = super.read(buffer, off, (int) Math.min(len, remaining));
                if (read > 0) {
                    remaining -= read;
                }
                return read;
            }

            @Override
            public long skip(long n) throws IOException {
                long skipped = super.skip(Math.min(n, remaining));
                remaining -= skipped;
                return skipped;
            }

            @Override
            public int available() throws IOException {
                return (int) Math.min(super.available(), remaining);
            }
        }
        return new Bounded(in);
    }

    /// 文件是否存在。
    boolean exists(String key);

    /// 删除文件；不存在时静默返回。
    void delete(String key);
}
