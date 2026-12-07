package com.rheinmetal.tianshu.model;

import com.rheinmetal.tianshu.testkit.ModelDownloadTestServer;
import com.rheinmetal.tianshu.testkit.FakeGameEnvironment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HuggingFaceDownloaderTest {
    @TempDir
    Path tempDir;

    @Test
    void repositoryListingAndSmallFilesReuseOneConnection() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        Set<Integer> clientPorts = ConcurrentHashMap.newKeySet();
        server.createContext("/", exchange -> {
            try (exchange) {
                clientPorts.add(exchange.getRemoteAddress().getPort());
                String body = exchange.getRequestURI().getPath().startsWith("/api/")
                        ? "[{\"type\":\"file\",\"path\":\"a_dict\"},{\"type\":\"file\",\"path\":\"b_dict\"}]"
                        : "data";
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            var env = new FakeGameEnvironment();
            var downloader = new HuggingFaceDownloader(env, new ModelDownloadSourcePolicy(base, base),
                    new ModelDownloadHttpClient(env), () -> base);
            downloader.downloadModelFiles("org/model", tempDir, "main", true, 1);
            assertEquals("data", Files.readString(tempDir.resolve("a_dict")));
            assertEquals("data", Files.readString(tempDir.resolve("b_dict")));
            assertEquals(1, clientPorts.size());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void overlapsFileTransfersAndReportsTheirCombinedBytes() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var handlers = Executors.newCachedThreadPool();
        server.setExecutor(handlers);
        var overlap = new CountDownLatch(2);
        String tree = java.util.stream.IntStream.range(0, 8)
                .mapToObj(i -> "{\"type\":\"file\",\"path\":\"file" + i + "\",\"size\":4}")
                .collect(java.util.stream.Collectors.joining(",", "[", "]"));
        server.createContext("/", exchange -> {
            try (exchange) {
                String body = tree;
                if (!exchange.getRequestURI().getPath().startsWith("/api/")) {
                    overlap.countDown();
                    try {
                        if (!overlap.await(2, TimeUnit.SECONDS)) {
                            exchange.sendResponseHeaders(503, -1);
                            return;
                        }
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    body = "data";
                }
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            var env = new FakeGameEnvironment();
            var downloader = new HuggingFaceDownloader(env, new ModelDownloadSourcePolicy(base, base),
                    new ModelDownloadHttpClient(env), () -> base);
            var received = new AtomicLong();
            downloader.downloadModelFiles("org/model", tempDir, "main", true, 1, null,
                    new HuggingFaceDownloader.DownloadProgressListener() {
                        public void onOverallProgress(long bytes, long total) {
                            assertTrue(bytes >= received.getAndSet(bytes) && bytes <= total);
                        }
                    });
            assertEquals(32L, received.get());
            for (int i = 0; i < 8; i++) {
                assertEquals("data", Files.readString(tempDir.resolve("file" + i)));
            }
        } finally {
            server.stop(0);
            handlers.shutdownNow();
        }
    }

    @Test
    void fallsBackIndependentlyForRepositoryTreeAndFile() throws Exception {
        try (ModelDownloadTestServer official = new ModelDownloadTestServer();
             ModelDownloadTestServer mirror = new ModelDownloadTestServer()) {
            String treePath = "/api/models/org/model/tree/rev%20one";
            String filePath = "/org/model/resolve/rev%20one/folder/model%20file.onnx";
            official.enqueue(treePath, ModelDownloadTestServer.text(503, "official tree unavailable"));
            mirror.enqueue(treePath, ModelDownloadTestServer.text(
                    200,
                    "[{\"type\":\"directory\",\"path\":\"folder\"},"
                            + "{\"type\":\"file\",\"path\":\"folder/model file.onnx\"}]"
            ));
            official.enqueue(filePath, ModelDownloadTestServer.text(503, "official file unavailable"));
            mirror.enqueue(filePath, ModelDownloadTestServer.text(200, "model-content"));

            FakeGameEnvironment env = new FakeGameEnvironment();
            ModelDownloadSourcePolicy sources = new ModelDownloadSourcePolicy(
                    official.baseUrl(),
                    mirror.baseUrl()
            );
            // The production supplier: it reads the host the session has adopted, which is what makes one dead host
            // cost a single failure rather than one per file.
            HuggingFaceDownloader.resetDomainCache();
            HuggingFaceDownloader downloader = new HuggingFaceDownloader(
                    env,
                    sources,
                    new ModelDownloadHttpClient(env),
                    HuggingFaceDownloader::getActiveBaseUrl
            );
            AtomicInteger resolvedFiles = new AtomicInteger();

            downloader.downloadModelFiles(
                    "org/model",
                    tempDir,
                    "rev one",
                    false,
                    1,
                    () -> {},
                    new HuggingFaceDownloader.DownloadProgressListener() {
                        @Override
                        public void onFileListResolved(int totalFiles) {
                            resolvedFiles.set(totalFiles);
                        }
                    }
            );

            assertEquals("model-content", Files.readString(
                    tempDir.resolve("folder/model file.onnx"),
                    StandardCharsets.UTF_8
            ));
            assertEquals(1, resolvedFiles.get());
            assertEquals(1, official.requests(treePath));
            assertEquals(1, mirror.requests(treePath));
            // The tree was answered by the mirror, so the file goes straight there: one dead host costs one failure
            // for the whole model, not one per file.
            assertEquals(0, official.requests(filePath));
            assertEquals(1, mirror.requests(filePath));
        }
    }

    @Test
    void skipExistingDoesNotRequestFileAgain() throws Exception {
        try (ModelDownloadTestServer official = new ModelDownloadTestServer();
             ModelDownloadTestServer mirror = new ModelDownloadTestServer()) {
            String treePath = "/api/models/org/model/tree/main";
            String filePath = "/org/model/resolve/main/model.onnx";
            official.enqueue(treePath, ModelDownloadTestServer.text(
                    200,
                    "[{\"type\":\"file\",\"path\":\"model.onnx\"}]"
            ));
            Files.writeString(tempDir.resolve("model.onnx"), "existing", StandardCharsets.UTF_8);
            FakeGameEnvironment env = new FakeGameEnvironment();
            HuggingFaceDownloader downloader = new HuggingFaceDownloader(
                    env,
                    new ModelDownloadSourcePolicy(official.baseUrl(), mirror.baseUrl()),
                    new ModelDownloadHttpClient(env),
                    official::baseUrl
            );

            downloader.downloadModelFiles("org/model", tempDir, "main", true, 1);

            assertEquals("existing", Files.readString(tempDir.resolve("model.onnx"), StandardCharsets.UTF_8));
            assertEquals(0, official.requests(filePath));
            assertEquals(0, mirror.requests(filePath));
        }
    }

    /**
     * A body shorter than the size the repository declared must not be accepted. The transport can only see
     * the length the server itself claimed, so without this check a truncated proxy response would install a
     * model that fails much later, inside the runtime.
     */
    @Test
    void rejectsAFileShorterThanTheDeclaredSizeAndDeletesIt() throws Exception {
        try (ModelDownloadTestServer official = new ModelDownloadTestServer();
             ModelDownloadTestServer mirror = new ModelDownloadTestServer()) {
            official.enqueue("/api/models/org/model/tree/main", ModelDownloadTestServer.text(200,
                    "[{\"type\":\"file\",\"path\":\"model.onnx\",\"size\":40}]"));
            official.enqueue("/org/model/resolve/main/model.onnx",
                    ModelDownloadTestServer.text(200, "short"));

            IOException failure = assertThrows(IOException.class, () -> downloader(official, mirror)
                    .downloadModelFiles("org/model", tempDir, "main", false, 1));

            assertTrue(failure.getMessage().startsWith("MODEL_FILE_SIZE_MISMATCH"), failure.getMessage());
            assertFalse(Files.exists(tempDir.resolve("model.onnx")),
                    "a file that failed verification must be removed so a retry re-downloads it");
        }
    }

    /**
     * A published digest is the only fact that says what the bytes are, so a body that arrives complete but
     * wrong must not be installed either.
     */
    @Test
    void rejectsAFileWhoseDigestDoesNotMatchAndDeletesIt() throws Exception {
        try (ModelDownloadTestServer official = new ModelDownloadTestServer();
             ModelDownloadTestServer mirror = new ModelDownloadTestServer()) {
            String body = "model-content";
            official.enqueue("/api/models/org/model/tree/main", ModelDownloadTestServer.text(200,
                    "[{\"type\":\"file\",\"path\":\"model.onnx\",\"size\":" + body.length() + ","
                            + "\"lfs\":{\"oid\":\"" + "0".repeat(64) + "\",\"size\":" + body.length() + "}}]"));
            official.enqueue("/org/model/resolve/main/model.onnx",
                    ModelDownloadTestServer.text(200, body));

            IOException failure = assertThrows(IOException.class, () -> downloader(official, mirror)
                    .downloadModelFiles("org/model", tempDir, "main", false, 1));

            assertTrue(failure.getMessage().startsWith("MODEL_FILE_CHECKSUM_MISMATCH"), failure.getMessage());
            assertFalse(Files.exists(tempDir.resolve("model.onnx")),
                    "a checksum mismatch must not leave the file where a retry would skip it");
        }
    }

    @Test
    void acceptsAFileWhoseDigestMatches() throws Exception {
        try (ModelDownloadTestServer official = new ModelDownloadTestServer();
             ModelDownloadTestServer mirror = new ModelDownloadTestServer()) {
            String body = "model-content";
            String digest = sha256(body);
            official.enqueue("/api/models/org/model/tree/main", ModelDownloadTestServer.text(200,
                    "[{\"type\":\"file\",\"path\":\"model.onnx\",\"size\":" + body.length() + ","
                            + "\"lfs\":{\"oid\":\"" + digest + "\",\"size\":" + body.length() + "}}]"));
            official.enqueue("/org/model/resolve/main/model.onnx", ModelDownloadTestServer.text(200, body));

            downloader(official, mirror).downloadModelFiles("org/model", tempDir, "main", false, 1);

            assertEquals(body, Files.readString(tempDir.resolve("model.onnx"), StandardCharsets.UTF_8));
        }
    }

    @Test
    void aCorruptBodyIsRetriedOnTheSameHostInsteadOfFailingTheInstall() throws Exception {
        try (ModelDownloadTestServer official = new ModelDownloadTestServer();
             ModelDownloadTestServer mirror = new ModelDownloadTestServer()) {
            String body = "model-content";
            official.enqueue("/api/models/org/model/tree/main", ModelDownloadTestServer.text(200,
                    "[{\"type\":\"file\",\"path\":\"model.onnx\",\"size\":" + body.length() + ","
                            + "\"lfs\":{\"oid\":\"" + sha256(body) + "\",\"size\":" + body.length() + "}}]"));
            // Same length, different bytes: only the published digest can tell them apart. The first response is the
            // corrupt one, the second is the published file.
            official.enqueue("/org/model/resolve/main/model.onnx",
                    ModelDownloadTestServer.text(200, "wrong-content"),
                    ModelDownloadTestServer.text(200, body));

            downloader(official, mirror).downloadModelFiles("org/model", tempDir, "main", false, 2);

            assertEquals(body, Files.readString(tempDir.resolve("model.onnx"), StandardCharsets.UTF_8));
            assertEquals(2, official.requests("/org/model/resolve/main/model.onnx"),
                    "the corrupt attempt must be retried; verification used to run after the whole retry loop");
            assertEquals(0, mirror.requests("/org/model/resolve/main/model.onnx"),
                    "wrong bytes are not a reason to switch hosts");
        }
    }

    private static HuggingFaceDownloader downloader(ModelDownloadTestServer official, ModelDownloadTestServer mirror) {
        FakeGameEnvironment env = new FakeGameEnvironment();
        HuggingFaceDownloader.resetDomainCache();
        return new HuggingFaceDownloader(
                env,
                new ModelDownloadSourcePolicy(official.baseUrl(), mirror.baseUrl()),
                new ModelDownloadHttpClient(env),
                official::baseUrl
        );
    }

    private static String sha256(String text) throws Exception {
        byte[] hash = java.security.MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder(64);
        for (byte value : hash) {
            hex.append(String.format("%02x", value));
        }
        return hex.toString();
    }
    @Test
    void oneDeadHostCostsOneFailureForTheWholeModelNotOnePerFile() throws Exception {
        try (ModelDownloadTestServer official = new ModelDownloadTestServer();
             ModelDownloadTestServer mirror = new ModelDownloadTestServer()) {
            String treePath = "/api/models/org/model/tree/main";
            official.enqueue(treePath, ModelDownloadTestServer.text(503, "official unreachable"));
            mirror.enqueue(treePath, ModelDownloadTestServer.text(200,
                    "[{\"type\":\"file\",\"path\":\"a.onnx\"},{\"type\":\"file\",\"path\":\"b.onnx\"},"
                            + "{\"type\":\"file\",\"path\":\"c.onnx\"}]"));
            official.enqueue("/org/model/resolve/main/a.onnx", ModelDownloadTestServer.text(503, "unreachable"));
            mirror.enqueue("/org/model/resolve/main/a.onnx", ModelDownloadTestServer.text(200, "a"));
            mirror.enqueue("/org/model/resolve/main/b.onnx", ModelDownloadTestServer.text(200, "b"));
            mirror.enqueue("/org/model/resolve/main/c.onnx", ModelDownloadTestServer.text(200, "c"));

            HuggingFaceDownloader.resetDomainCache();
            FakeGameEnvironment env = new FakeGameEnvironment();
            HuggingFaceDownloader downloader = new HuggingFaceDownloader(
                    env,
                    new ModelDownloadSourcePolicy(official.baseUrl(), mirror.baseUrl()),
                    new ModelDownloadHttpClient(env),
                    HuggingFaceDownloader::getActiveBaseUrl
            );

            downloader.downloadModelFiles("org/model", tempDir, "main", false, 1, () -> {}, null);

            assertEquals("a", Files.readString(tempDir.resolve("a.onnx"), StandardCharsets.UTF_8));
            assertEquals(0, official.requests("/org/model/resolve/main/a.onnx"),
                    "the tree already proved the official host dead, so even the first file skips it");
            assertEquals(0, official.requests("/org/model/resolve/main/b.onnx"),
                    "the second file must start where the first one worked");
            assertEquals(0, official.requests("/org/model/resolve/main/c.onnx"));
            assertEquals(1, mirror.requests("/org/model/resolve/main/c.onnx"));
        }
    }
}