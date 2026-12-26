package com.bx.implatform.thirdparty;

import com.bx.implatform.config.WarehouseS3Config;
import com.bx.implatform.config.props.WarehouseProperties;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.FileSystemResource;
import org.springframework.mock.web.MockHttpServletResponse;
import software.amazon.awssdk.services.s3.S3Client;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class WarehouseStorageTest {
    private HttpServer server;
    private WarehouseStorage storage;
    private S3Client client;
    private final AtomicInteger calls = new AtomicInteger();
    private volatile boolean allowDelete = true;
    private volatile boolean allowHead = true;
    private final ConcurrentHashMap<String, byte[]> objects = new ConcurrentHashMap<>();

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/services/social/attachments/", exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                String signature = exchange.getRequestHeaders().getFirst("Authorization");
                if (signature == null || !signature.startsWith("AWS4-HMAC-SHA256 Credential=ak/")
                    || !signature.contains("/us-east-1/s3/aws4_request")) {
                    exchange.sendResponseHeaders(403, -1);
                    return;
                }
                String path = exchange.getRequestURI().getPath();
                switch (exchange.getRequestMethod()) {
                    case "PUT" -> {
                        objects.put(path, exchange.getRequestBody().readAllBytes());
                        exchange.sendResponseHeaders(201, -1);
                    }
                    case "GET" -> {
                        byte[] bytes = objects.get(path);
                        if (bytes == null) {
                            exchange.sendResponseHeaders(404, -1);
                        } else {
                            exchange.sendResponseHeaders(200, bytes.length);
                            exchange.getResponseBody().write(bytes);
                        }
                    }
                    case "HEAD" -> {
                        int status = allowHead ? (objects.containsKey(path) ? 200 : 404) : 403;
                        exchange.sendResponseHeaders(status, -1);
                    }
                    case "DELETE" -> {
                        int status = allowDelete ? (objects.remove(path) == null ? 404 : 204) : 403;
                        exchange.sendResponseHeaders(status, -1);
                    }
                    default -> exchange.sendResponseHeaders(405, -1);
                }
            }
        });
        server.start();
        WarehouseProperties props = new WarehouseProperties();
        props.setEndpoint("http://127.0.0.1:" + server.getAddress().getPort());
        props.setPublicApiUrl("https://social.example/api");
        props.setAccessKey("ak");
        props.setSecretKey("sk");
        client = new WarehouseS3Config().warehouseClient(props);
        storage = new WarehouseStorage(props, client);
    }

    @AfterEach
    void stop() {
        client.close();
        server.stop(0);
    }

    @Test
    void fileRoundTripAndRepeatedExpiry(@TempDir Path directory) throws IOException {
        byte[] bytes = new byte[6 * 1024 * 1024];
        bytes[0] = 42;
        Path file = Files.write(directory.resolve("photo.PNG"), bytes);
        String key = storage.upload("photo.PNG", new FileSystemResource(file), bytes.length);
        assertEquals("https://social.example/api/media/content?id=" + key, storage.publicUrl(key));
        MockHttpServletResponse response = new MockHttpServletResponse();
        storage.read(key, false, null, response);
        assertEquals("image/png", response.getContentType());
        assertArrayEquals(bytes, response.getContentAsByteArray());
        storage.delete(key);
        storage.delete(key);
        response = new MockHttpServletResponse();
        storage.read(key, false, null, response);
        assertEquals(404, response.getStatus());
    }

    @Test
    void reuseRequiresCurrentStoredObjectsAndUrls(@TempDir Path directory) throws IOException {
        Path file = Files.writeString(directory.resolve("sample.wav"), "sample");
        String key = storage.upload("sample.wav", new FileSystemResource(file), Files.size(file));
        String thumb = storage.upload("thumb.png", new FileSystemResource(file), Files.size(file));
        String url = storage.publicUrl(key);
        String preview = storage.publicUrl(thumb);
        assertTrue(storage.canReuse(key, url, null));
        assertTrue(storage.canReuse(key, url, url));
        assertTrue(storage.canReuse(key, url, preview));
        assertFalse(storage.canReuse(key, "https://previous.example/file", null));
        assertFalse(storage.canReuse(key, url, "https://other.example/thumb"));
        storage.delete(thumb);
        assertFalse(storage.canReuse(key, url, preview));
        storage.delete(key);
        assertFalse(storage.canReuse(key, url, null));
    }

    @Test
    void accessFailureIsNotTreatedAsMissing() {
        String key = "0123456789abcdef0123456789abcdef.wav";
        allowHead = false;
        assertThrows(IOException.class, () -> storage.canReuse(key, storage.publicUrl(key), null));
        assertEquals(1, calls.get());
    }

    @Test
    void deniedDeleteIsReportedForRetry() {
        allowDelete = false;
        assertThrows(IOException.class, () -> storage.delete("0123456789abcdef0123456789abcdef"));
        assertEquals(1, calls.get());
    }

    @Test
    void rejectsInvalidKeysWithoutContactingWarehouse() throws IOException {
        MockHttpServletResponse response = new MockHttpServletResponse();
        storage.read("../other", false, null, response);
        assertEquals(404, response.getStatus());
        assertThrows(IllegalArgumentException.class, () -> storage.delete("/"));
        assertEquals(0, calls.get());
    }
}
