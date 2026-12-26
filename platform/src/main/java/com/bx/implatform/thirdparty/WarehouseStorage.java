package com.bx.implatform.thirdparty;

import com.bx.implatform.config.props.WarehouseProperties;
import com.bx.implatform.exception.GlobalException;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamSource;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.ContentStreamProvider;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

@Component
@RequiredArgsConstructor
public class WarehouseStorage {
    private static final Pattern OBJECT_KEY = Pattern.compile("[a-f0-9]{32}(?:\\.[a-z0-9]{1,10})?");
    private final WarehouseProperties properties;
    private final S3Client client;

    private static URI base(String value) {
        if (value == null || value.isBlank()) {
            throw new GlobalException("Warehouse 附件存储未配置");
        }
        URI uri = URI.create(value.endsWith("/") ? value : value + "/");
        boolean loopback = "localhost".equals(uri.getHost()) || "127.0.0.1".equals(uri.getHost());
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null ||
            uri.getFragment() != null || !("https".equals(uri.getScheme()) || (loopback && "http".equals(uri.getScheme())))) {
            throw new GlobalException("Warehouse 附件地址配置无效");
        }
        return uri;
    }

    private String objectPath(String key) {
        if (key == null || !OBJECT_KEY.matcher(key).matches()) {
            throw new IllegalArgumentException("Invalid Warehouse attachment ID");
        }
        return properties.getPrefix() + "/" + key;
    }

    public String publicUrl(String key) {
        return base(properties.getPublicApiUrl()).resolve("media/content?id=" + key).toString();
    }

    public String upload(String filename, InputStreamSource source, long length) throws IOException {
        String key = UUID.randomUUID().toString().replace("-", "");
        int dot = filename.lastIndexOf('.');
        if (dot >= 0) {
            String extension = filename.substring(dot + 1).toLowerCase(Locale.ROOT);
            if (extension.matches("[a-z0-9]{1,10}")) {
                key += "." + extension;
            }
        }
        if (publicUrl(key).length() > 255) {
            throw new GlobalException("附件链接过长");
        }
        String path = objectPath(key);
        try {
            client.putObject(req -> req.bucket(properties.getBucket()).key(path)
                    .contentType("application/octet-stream"),
                RequestBody.fromContentProvider(ContentStreamProvider.fromInputStreamSupplier(() -> {
                    try {
                        return source.getInputStream();
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                }), length, "application/octet-stream"));
        } catch (SdkException e) {
            throw new IOException("Warehouse S3 upload failed", e);
        }
        return key;
    }

    // The database can outlive an object or point to a previous storage deployment.
    public boolean canReuse(String key, String url, String thumbnail) throws IOException {
        if (key == null || !OBJECT_KEY.matcher(key).matches() || !publicUrl(key).equals(url)) return false;
        if (!exists(key)) return false;
        if (thumbnail == null || thumbnail.equals(url)) return true;
        String prefix = publicUrl("");
        if (!thumbnail.startsWith(prefix)) return false;
        String thumbKey = thumbnail.substring(prefix.length());
        return OBJECT_KEY.matcher(thumbKey).matches() && exists(thumbKey);
    }

    private boolean exists(String key) throws IOException {
        try {
            client.headObject(req -> req.bucket(properties.getBucket()).key(objectPath(key)));
            return true;
        } catch (S3Exception e) {
            if (e.statusCode() == 404) return false;
            throw new IOException("Warehouse S3 attachment check failed", e);
        } catch (SdkException e) {
            throw new IOException("Warehouse S3 attachment check failed", e);
        }
    }

    public void delete(String key) throws IOException {
        String path = objectPath(key);
        try {
            client.deleteObject(req -> req.bucket(properties.getBucket()).key(path));
        } catch (S3Exception e) {
            if (e.statusCode() != 404) throw new IOException("Warehouse S3 deletion failed", e);
        } catch (SdkException e) {
            throw new IOException("Warehouse S3 deletion failed", e);
        }
    }

    public void read(String key, boolean head, String range, HttpServletResponse response) throws IOException {
        if (!OBJECT_KEY.matcher(key).matches()) {
            response.sendError(404);
            return;
        }
        String path = objectPath(key);
        try {
            if (head) {
                HeadObjectResponse metadata = client.headObject(req -> req.bucket(properties.getBucket()).key(path));
                readHeaders(response, key, metadata.contentLength());
                return;
            }
            GetObjectRequest.Builder request = GetObjectRequest.builder().bucket(properties.getBucket()).key(path);
            if (range != null && range.matches("bytes=(?:[0-9]+-[0-9]*|-[0-9]+)")) {
                request.range(range);
            }
            try (ResponseInputStream<GetObjectResponse> body = client.getObject(request.build())) {
                GetObjectResponse metadata = body.response();
                response.setStatus(metadata.sdkHttpResponse().statusCode());
                readHeaders(response, key, metadata.contentLength());
                if (metadata.contentRange() != null) response.setHeader("Content-Range", metadata.contentRange());
                body.transferTo(response.getOutputStream());
            }
        } catch (S3Exception e) {
            int status = e.statusCode();
            response.sendError(status == 404 || status == 416 ? status : 502);
        } catch (SdkException e) {
            response.sendError(502);
        }
    }

    private void readHeaders(HttpServletResponse response, String key, Long length) {
        if (length != null) response.setContentLengthLong(length);
        String extension = key.substring(key.lastIndexOf('.') + 1);
        String type = switch (extension) {
            case "wav" -> "audio/wav";
            case "mp3" -> "audio/mpeg";
            case "aac" -> "audio/aac";
            case "jpg", "jpeg" -> "image/jpeg";
            case "png", "webp", "gif", "bmp" -> "image/" + extension;
            default -> "application/octet-stream";
        };
        response.setContentType(type);
        response.setHeader("Accept-Ranges", "bytes");
        response.setHeader("Content-Disposition", "application/octet-stream".equals(type) ? "attachment" : "inline");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Content-Security-Policy", "sandbox; default-src 'none'");
    }
}
