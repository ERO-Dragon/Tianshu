package com.rheinmetal.tianshu.model;

import com.rheinmetal.tianshu.api.IGameEnvironment;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.concurrent.ConcurrentHashMap;

/** Executes model-download HTTP requests while keeping source selection outside transport. */
public final class ModelDownloadHttpClient {
    private static final int BUFFER_SIZE = 8192;
    // An unreachable address can consume this budget once per DNS address. Give a connected
    // mirror its full header deadline, even when probing TCP reachability should be quick.
    private static final int SOURCE_PROBE_CONNECT_MILLIS = 300;
    private static final long CONTROL_POLL_MILLIS = 100L;
    private static final Pattern CONTENT_RANGE = Pattern.compile("bytes\\s+(\\d+)-(\\d+)/(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern UNSATISFIED_CONTENT_RANGE = Pattern.compile("bytes\\s+\\*/(\\d+)", Pattern.CASE_INSENSITIVE);

    private final IGameEnvironment env;
    private final Set<ModelDownloadResponse> activeConnections = ConcurrentHashMap.newKeySet();

    // Each synchronous batch owns its connections. Cancellation still reaches requests from any thread.
    private final ThreadLocal<ModelDownloadResponse.Transport> batchTransport = new ThreadLocal<>();

    @FunctionalInterface
    interface TransferBatch {
        void run() throws IOException;
    }

    void withReusableConnections(TransferBatch batch) throws IOException {
        if (batchTransport.get() != null) {
            batch.run();
            return;
        }
        try (var transport = new ModelDownloadResponse.Transport()) {
            batchTransport.set(transport);
            try {
                batch.run();
            } finally {
                batchTransport.remove();
            }
        }
    }

    public ModelDownloadHttpClient(IGameEnvironment env) {
        this.env = Objects.requireNonNull(env, "env");
    }

    public String readUtf8(List<URI> candidates, RetryPolicy policy, DownloadControl control) throws IOException {
        return executeCandidates(candidates, policy, control, this::readUtf8Once).value();
    }

    /** One page of text, where its next page is (null on the last), and which source served it. */
    public record Page(String body, URI next, URI source) {
    }

    /**
     * Reads one page of a paginated collection and reports where the next one is.
     *
     * <p>The tree listing is paginated, and the caller used to take the first response as the whole list: a model whose
     * weights landed on page two downloaded as configuration only and the download reported success. Following the
     * header here keeps the transport the only place that knows HTTP.</p>
     */
    public Page readUtf8Page(List<URI> candidates, RetryPolicy policy, DownloadControl control) throws IOException {
        Fetched<Page> fetched = executeCandidates(candidates, policy, control, this::readUtf8PageOnce);
        // The body alone does not say which host answered; the caller needs that to stop retrying a dead one.
        return new Page(fetched.value().body(), fetched.value().next(), fetched.source());
    }

    private Page readUtf8PageOnce(URI candidate, RetryPolicy policy) throws IOException {
        ModelDownloadResponse connection = open(candidate, policy);
        try {
            requireSuccessful(connection, candidate);
            long expectedLength = connection.contentLength();
            byte[] bytes;
            try (InputStream input = connection.body();
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[BUFFER_SIZE];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    output.write(buffer, 0, read);
                }
                bytes = output.toByteArray();
            }
            validateLength(candidate, expectedLength, bytes.length, false);
            return new Page(new String(bytes, StandardCharsets.UTF_8),
                    nextPage(candidate, connection.header("Link")), candidate);
        } finally {
            close(connection);
        }
    }

    /** The {@code rel="next"} target of a Link header, resolved against the page it came with. */
    static URI nextPage(URI current, String linkHeader) {
        if (linkHeader == null || linkHeader.isBlank()) {
            return null;
        }
        for (String part : linkHeader.split(",")) {
            int open = part.indexOf('<');
            int close = part.indexOf('>');
            if (open < 0 || close < open) {
                continue;
            }
            String parameters = part.substring(close + 1);
            if (!parameters.contains("rel=\"next\"") && !parameters.contains("rel=next")) {
                continue;
            }
            try {
                return current.resolve(part.substring(open + 1, close).trim()).normalize();
            } catch (IllegalArgumentException malformed) {
                return null;
            }
        }
        return null;
    }

    /** Downloads {@code target} and reports which source served it, so the next request can start there. */
    public URI download(
            List<URI> candidates,
            Path target,
            RetryPolicy policy,
            DownloadControl control,
            ProgressListener progress
    ) throws IOException {
        return download(candidates, target, policy, control, progress, null);
    }

    /**
     * Downloads {@code target}, running {@code verifier} on the bytes while they are still the temporary file.
     *
     * <p>The verification therefore happens before the file is promoted, and inside the retry loop: a truncated or
     * proxied body is a failed attempt that re-downloads from scratch (the verifier deletes what it rejected), while a
     * file that never verified never reaches the final path where a concurrent model load could read it.</p>
     */
    public URI download(
            List<URI> candidates,
            Path target,
            RetryPolicy policy,
            DownloadControl control,
            ProgressListener progress,
            Verifier verifier
    ) throws IOException {
        Objects.requireNonNull(target, "target");
        Path absoluteTarget = target.toAbsolutePath().normalize();
        Path parent = absoluteTarget.getParent();
        if (parent == null) {
            throw new IOException("MODEL_DOWNLOAD_TARGET_HAS_NO_PARENT target=" + target);
        }
        Files.createDirectories(parent);
        Path temporary = absoluteTarget.resolveSibling(absoluteTarget.getFileName() + ".downloading");
        Path metadataFile = absoluteTarget.resolveSibling(absoluteTarget.getFileName() + ".downloading.meta");
        try {
            return executeCandidates(candidates, policy, control, (candidate, retryPolicy) -> {
                downloadOnce(candidate, temporary, metadataFile, retryPolicy, control, progress);
                if (verifier != null) {
                    verifier.verify(temporary);
                }
                moveIntoPlace(temporary, absoluteTarget);
                Files.deleteIfExists(metadataFile);
                return Boolean.TRUE;
            }).source();
        } catch (IOException failure) {
            cleanupUntrustedPartial(temporary, metadataFile, validateCandidates(candidates));
            throw failure;
        }
    }

    /** Checks the bytes while they are still the {@code .downloading} file; throws to reject the attempt. */
    public interface Verifier {
        void verify(Path file) throws IOException;
    }

    public void cancelActiveTransfers() {
        for (ModelDownloadResponse connection : activeConnections) {
            if (connection != null) {
                connection.abort();
            }
        }
    }

    private String readUtf8Once(URI candidate, RetryPolicy policy) throws IOException {
        ModelDownloadResponse connection = open(candidate, policy);
        try {
            requireSuccessful(connection, candidate);
            long expectedLength = connection.contentLength();
            byte[] bytes;
            try (InputStream input = connection.body();
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[BUFFER_SIZE];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    output.write(buffer, 0, read);
                }
                bytes = output.toByteArray();
            }
            validateLength(candidate, expectedLength, bytes.length, false);
            return new String(bytes, StandardCharsets.UTF_8);
        } finally {
            close(connection);
        }
    }

    private void downloadOnce(
            URI candidate,
            Path temporary,
            Path metadataFile,
            RetryPolicy policy,
            DownloadControl control,
            ProgressListener progress
    ) throws IOException {
        ResumeState resume = loadResumeState(candidate, temporary, metadataFile).orElse(null);
        ModelDownloadResponse connection = open(candidate, policy, resume);
        try {
            int status = connection.status();
            if (resume != null && status == 416 && completePartialConfirmed(connection, resume)) {
                return;
            }
            if (resume != null && status == 416) {
                restartFull(candidate, temporary, metadataFile, policy, control, progress, connection, "range_not_satisfiable");
                return;
            }
            if (resume != null && status == HttpURLConnection.HTTP_PARTIAL) {
                try {
                    appendPartial(candidate, temporary, connection, resume, control, progress);
                } catch (ResumeRejectedException rejected) {
                    restartFull(candidate, temporary, metadataFile, policy, control, progress, connection, rejected.getMessage());
                }
                return;
            }
            if (resume != null && status == HttpURLConnection.HTTP_OK) {
                env.info("MODEL_DOWNLOAD_RESUME_RESTART source=" + candidate + " reason=range_not_honored");
                downloadFull(candidate, temporary, metadataFile, connection, control, progress);
                return;
            }
            requireSuccessfulStatus(status, candidate);
            if (status != HttpURLConnection.HTTP_OK) {
                throw new IOException("MODEL_DOWNLOAD_UNEXPECTED_PARTIAL_RESPONSE source=" + candidate + " status=" + status);
            }
            downloadFull(candidate, temporary, metadataFile, connection, control, progress);
        } finally {
            close(connection);
        }
    }

    private void restartFull(
            URI candidate,
            Path temporary,
            Path metadataFile,
            RetryPolicy policy,
            DownloadControl control,
            ProgressListener progress,
            ModelDownloadResponse previousConnection,
            String reason
    ) throws IOException {
        env.info("MODEL_DOWNLOAD_RESUME_RESTART source=" + candidate + " reason=" + reason);
        Files.deleteIfExists(metadataFile);
        Files.deleteIfExists(temporary);
        close(previousConnection);
        ModelDownloadResponse fresh = open(candidate, policy);
        try {
            requireSuccessful(fresh, candidate);
            if (fresh.status() != HttpURLConnection.HTTP_OK) {
                throw new IOException("MODEL_DOWNLOAD_EXPECTED_FULL_RESPONSE source=" + candidate
                        + " status=" + fresh.status());
            }
            downloadFull(candidate, temporary, metadataFile, fresh, control, progress);
        } finally {
            close(fresh);
        }
    }

    private void downloadFull(
            URI candidate,
            Path temporary,
            Path metadataFile,
            ModelDownloadResponse connection,
            DownloadControl control,
            ProgressListener progress
    ) throws IOException {
        long expectedLength = connection.contentLength();
        Optional<ModelDownloadResumeMetadata> metadata = ModelDownloadResumeMetadata.fromResponse(candidate, connection);
        Files.deleteIfExists(temporary);
        Files.deleteIfExists(metadataFile);
        // The metadata carries the transfer's identity (url, etag, total length), not how much arrived: the
        // resume length is read back from the file itself. Writing it first therefore makes a crash leave a
        // resumable pair, and it is the file that is forced below so the length it reports is real.
        if (metadata.isPresent()) {
            metadata.get().write(metadataFile);
        }
        long downloaded = 0L;
        try (InputStream input = connection.body();
             FileChannel channel = FileChannel.open(
                     temporary,
                     StandardOpenOption.CREATE,
                     StandardOpenOption.TRUNCATE_EXISTING,
                     StandardOpenOption.WRITE
             );
             OutputStream output = Channels.newOutputStream(channel)) {
            downloaded = copy(input, output, 0L, expectedLength, control, progress);
            // The bytes are on the platter before anything claims the file is complete; a resume that later
            // trusts this length must not be able to start from a file whose tail only lived in the page
            // cache when the power went.
            channel.force(true);
        } catch (IOException failure) {
            cleanupIfNotResumable(temporary, metadataFile);
            throw failure;
        }
        try {
            validateLength(candidate, expectedLength, downloaded, true);
        } catch (IOException failure) {
            cleanupIfNotResumable(temporary, metadataFile);
            throw failure;
        }
    }

    private void appendPartial(
            URI candidate,
            Path temporary,
            ModelDownloadResponse connection,
            ResumeState resume,
            DownloadControl control,
            ProgressListener progress
    ) throws IOException {
        ContentRange range = parseContentRange(connection.header("Content-Range"));
        if (range == null
                || range.start() != resume.localLength()
                || range.total() != resume.metadata().totalLength()
                || !resume.metadata().matchesResponse(connection)) {
            throw new ResumeRejectedException("response_mismatch");
        }
        long expectedRemaining = resume.metadata().totalLength() - resume.localLength();
        if (connection.contentLength() >= 0L && connection.contentLength() != expectedRemaining) {
            throw new ResumeRejectedException("length_mismatch");
        }
        long downloaded;
        try (InputStream input = connection.body();
             FileChannel channel = FileChannel.open(
                     temporary,
                     StandardOpenOption.CREATE,
                     StandardOpenOption.APPEND,
                     StandardOpenOption.WRITE
             );
             OutputStream output = Channels.newOutputStream(channel)) {
            downloaded = copy(
                    input,
                    output,
                    resume.localLength(),
                    resume.metadata().totalLength(),
                    control,
                    progress
            );
            // Same rule as a full download: the appended bytes are durable before the length is trusted.
            channel.force(true);
        }
        validateLength(candidate, resume.metadata().totalLength(), downloaded, true);
    }

    private long copy(
            InputStream input,
            OutputStream output,
            long initialLength,
            long totalLength,
            DownloadControl control,
            ProgressListener progress
    ) throws IOException {
        long downloaded = initialLength;
        byte[] buffer = new byte[BUFFER_SIZE];
        int read;
        while ((read = input.read(buffer)) != -1) {
            checkControl(control);
            output.write(buffer, 0, read);
            downloaded += read;
            if (progress != null) {
                try {
                    progress.onProgress(downloaded, totalLength);
                } catch (RuntimeException listenerBug) {
                    // A progress listener is a display concern. Letting it throw aborted the transfer with an
                    // unclassified RuntimeException that skipped every cleanup path in this class (they only catch
                    // IOException), leaving the partial file in an unknown state.
                }
            }
        }
        return downloaded;
    }
    /**
     * Whether this failure came from the local filesystem rather than from the source.
     *
     * <p>{@link java.nio.file.FileSystemException} and its subclasses (access denied, read-only, a target held open)
     * only come from local file operations. A full disk arrives as a plain {@code IOException} whose message is the
     * only signal the JVM offers, so the text is checked as a last resort — a wrong answer here costs one retry, while
     * missing it costs a several-gigabyte re-download of a file that cannot possibly be written.</p>
     */
    static boolean isLocalStorageFailure(IOException failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof java.nio.file.FileSystemException) {
                return true;
            }
        }
        String message = failure.getMessage();
        if (message == null) {
            return false;
        }
        return message.contains("No space left") || message.contains("not enough space")
                || message.contains("Read-only file system") || message.contains("Too many open files");
    }

    /** A value and the source that produced it: a caller that retries later should start where this one worked. */
    public record Fetched<T>(T value, URI source) {
    }

    private <T> Fetched<T> executeCandidates(
            List<URI> candidates,
            RetryPolicy policy,
            DownloadControl control,
            CandidateOperation<T> operation
    ) throws IOException {
        List<URI> sources = validateCandidates(candidates);
        RetryPolicy retryPolicy = Objects.requireNonNull(policy, "policy");
        // Probe alternate sources promptly, but keep a slow source's remaining attempts. A mirror
        // that already served other files may need the normal header timeout for this one.
        record Attempt(URI source, int number) {}
        var pending = new ArrayDeque<Attempt>();
        sources.forEach(source -> pending.addLast(new Attempt(source, 1)));
        IOException aggregate = new IOException("MODEL_DOWNLOAD_ALL_SOURCES_FAILED sources=" + sources.size());
        while (!pending.isEmpty()) {
            Attempt attempt = pending.removeFirst();
            boolean probe = retryPolicy.sourceTimeoutMillis() > 0 && sources.size() > 1
                    && attempt.number() == 1 && (!pending.isEmpty() || retryPolicy.maxAttempts() > 1);
            RetryPolicy timeouts = probe ? retryPolicy : retryPolicy.withSourceTimeout(0);
            checkControl(control);
            if (attempt.number() > 1) {
                awaitBackoff(retryPolicy.backoffMillis(), control);
            }
            try {
                return new Fetched<>(operation.run(attempt.source(), timeouts), attempt.source());
            } catch (DownloadCancelledException cancelled) {
                throw cancelled;
            } catch (IOException failure) {
                checkControl(control);
                if (isLocalStorageFailure(failure)) {
                    throw new IOException("MODEL_DOWNLOAD_LOCAL_STORAGE_FAILED file=" + failure.getMessage(), failure);
                }
                aggregate.addSuppressed(new IOException("MODEL_DOWNLOAD_SOURCE_ATTEMPT_FAILED source="
                        + attempt.source() + " attempt=" + attempt.number(), failure));
                env.warn("MODEL_DOWNLOAD_RETRY source=" + attempt.source()
                        + " attempt=" + attempt.number() + "/" + retryPolicy.maxAttempts()
                        + " cause=" + failure.getMessage());
                if (attempt.number() < retryPolicy.maxAttempts()) {
                    Attempt retry = new Attempt(attempt.source(), attempt.number() + 1);
                    if (probe && failure instanceof SourceUnavailableException) {
                        pending.addLast(retry);
                    } else {
                        pending.addFirst(retry);
                    }
                }
            }
        }
        throw aggregate;
    }

    private ModelDownloadResponse open(URI candidate, RetryPolicy policy) throws IOException {
        return open(candidate, policy, null);
    }

    private ModelDownloadResponse open(URI candidate, RetryPolicy policy, ResumeState resume) throws IOException {
        URI target = candidate;
        for (int redirects = 0; redirects <= 10; redirects++) {
            int startup = policy.sourceTimeoutMillis();
            ModelDownloadResponse connection = new ModelDownloadResponse(target,
                    policy.effectiveConnectTimeoutMillis(),
                    startup == 0 ? policy.readTimeoutMillis() : Math.min(startup, policy.readTimeoutMillis()), batchTransport.get());
            activeConnections.add(connection);
            try {
                if (resume != null && redirects == 0) {
                    connection.resume(resume.localLength(), resume.metadata().validator());
                }
                try {
                    connection.start(policy.readTimeoutMillis());
                } catch (IOException unavailable) {
                    throw new SourceUnavailableException(unavailable);
                }
                int status = connection.status();
                if (!isRedirect(status)) {
                    return connection;
                }
                String location = connection.header("Location");
                if (location == null || location.isBlank()) {
                    throw new IOException("MODEL_DOWNLOAD_REDIRECT_WITHOUT_LOCATION source=" + target);
                }
                URI redirected;
                try {
                    redirected = requireHttpTarget(target.resolve(location).normalize());
                } catch (IllegalArgumentException invalidLocation) {
                    throw new IOException("MODEL_DOWNLOAD_INVALID_REDIRECT source=" + target, invalidLocation);
                }
                close(connection);
                target = redirected;
            } catch (IOException | RuntimeException failure) {
                close(connection);
                throw failure;
            }
        }
        throw new IOException("MODEL_DOWNLOAD_TOO_MANY_REDIRECTS source=" + candidate);
    }

    private static boolean isRedirect(int status) {
        return status == HttpURLConnection.HTTP_MOVED_PERM
                || status == HttpURLConnection.HTTP_MOVED_TEMP
                || status == HttpURLConnection.HTTP_SEE_OTHER
                || status == 307 || status == 308;
    }

    private static void requireSuccessful(ModelDownloadResponse connection, URI candidate) throws IOException {
        int status = connection.status();
        requireSuccessfulStatus(status, candidate);
    }

    private static void requireSuccessfulStatus(int status, URI candidate) throws IOException {
        if (status < 200 || status >= 300) {
            throw new IOException("MODEL_DOWNLOAD_HTTP_STATUS source=" + candidate + " status=" + status);
        }
    }

    private Optional<ResumeState> loadResumeState(URI candidate, Path temporary, Path metadataFile) throws IOException {
        Optional<ModelDownloadResumeMetadata> metadata = ModelDownloadResumeMetadata.read(metadataFile);
        if (metadata.isEmpty()) {
            if (Files.isRegularFile(metadataFile)) {
                // The sidecar exists but could not be parsed; the download restarts from zero, which is fine,
                // but the reason used to disappear silently.
                env.warn("MODEL_DOWNLOAD_RESUME_METADATA_UNREADABLE file=" + metadataFile);
            }
            if (Files.exists(metadataFile) || Files.exists(temporary)) {
                Files.deleteIfExists(metadataFile);
                Files.deleteIfExists(temporary);
            }
            return Optional.empty();
        }
        if (!metadata.get().source().equals(candidate)) {
            return Optional.empty();
        }
        long localLength = Files.isRegularFile(temporary) ? Files.size(temporary) : -1L;
        if (localLength <= 0L || localLength > metadata.get().totalLength()) {
            Files.deleteIfExists(metadataFile);
            Files.deleteIfExists(temporary);
            return Optional.empty();
        }
        return Optional.of(new ResumeState(metadata.get(), localLength));
    }

    private void cleanupIfNotResumable(Path temporary, Path metadataFile) throws IOException {
        Optional<ModelDownloadResumeMetadata> metadata = ModelDownloadResumeMetadata.read(metadataFile);
        long localLength = Files.isRegularFile(temporary) ? Files.size(temporary) : 0L;
        if (metadata.isEmpty() || localLength <= 0L || localLength >= metadata.get().totalLength()) {
            Files.deleteIfExists(metadataFile);
            Files.deleteIfExists(temporary);
        }
    }

    private void cleanupUntrustedPartial(Path temporary, Path metadataFile, List<URI> candidates) throws IOException {
        Optional<ModelDownloadResumeMetadata> metadata = ModelDownloadResumeMetadata.read(metadataFile);
        long localLength = Files.isRegularFile(temporary) ? Files.size(temporary) : 0L;
        boolean trusted = metadata.isPresent()
                && candidates.contains(metadata.get().source())
                && localLength > 0L
                && localLength <= metadata.get().totalLength();
        if (!trusted) {
            Files.deleteIfExists(metadataFile);
            Files.deleteIfExists(temporary);
        }
    }

    private ContentRange parseContentRange(String value) {
        if (value == null) {
            return null;
        }
        Matcher matcher = CONTENT_RANGE.matcher(value.trim());
        if (!matcher.matches()) {
            return null;
        }
        try {
            long start = Long.parseLong(matcher.group(1));
            long end = Long.parseLong(matcher.group(2));
            long total = Long.parseLong(matcher.group(3));
            return start >= 0L && end >= start && total > end ? new ContentRange(start, end, total) : null;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    private boolean completePartialConfirmed(ModelDownloadResponse connection, ResumeState resume) {
        if (resume.localLength() != resume.metadata().totalLength()
                || !resume.metadata().matchesResponse(connection)) {
            return false;
        }
        String value = connection.header("Content-Range");
        if (value == null) {
            return false;
        }
        Matcher matcher = UNSATISFIED_CONTENT_RANGE.matcher(value.trim());
        if (!matcher.matches()) {
            return false;
        }
        try {
            return Long.parseLong(matcher.group(1)) == resume.metadata().totalLength();
        } catch (NumberFormatException invalid) {
            return false;
        }
    }

    private static void validateLength(
            URI candidate,
            long expectedLength,
            long actualLength,
            boolean requireNonEmpty
    ) throws IOException {
        if (expectedLength >= 0L && actualLength != expectedLength) {
            throw new IOException(
                    "MODEL_DOWNLOAD_LENGTH_MISMATCH source=" + candidate
                            + " expected=" + expectedLength + " actual=" + actualLength
            );
        }
        if (requireNonEmpty && actualLength == 0L) {
            throw new IOException("MODEL_DOWNLOAD_EMPTY_FILE source=" + candidate);
        }
    }

    private static void checkControl(DownloadControl control) throws DownloadCancelledException {
        if (Thread.currentThread().isInterrupted()) {
            throw new DownloadCancelledException("MODEL_DOWNLOAD_INTERRUPTED");
        }
        if (control == null) {
            return;
        }
        try {
            control.awaitReady();
        } catch (DownloadCancelledException cancelled) {
            throw cancelled;
        } catch (IOException cancelled) {
            throw new DownloadCancelledException("MODEL_DOWNLOAD_CANCELLED", cancelled);
        }
    }

    private static void awaitBackoff(long millis, DownloadControl control) throws DownloadCancelledException {
        long remaining = millis;
        while (remaining > 0L) {
            checkControl(control);
            long slice = Math.min(remaining, CONTROL_POLL_MILLIS);
            try {
                Thread.sleep(slice);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new DownloadCancelledException("MODEL_DOWNLOAD_INTERRUPTED", interrupted);
            }
            remaining -= slice;
        }
    }

    private static void moveIntoPlace(Path temporary, Path target) throws IOException {
        ModelDownloadFileMover.moveReplacing(temporary, target);
    }

    private void close(ModelDownloadResponse connection) throws IOException {
        if (connection == null) {
            return;
        }
        if (activeConnections.remove(connection)) {
            connection.close();
        }
    }

    private static List<URI> validateCandidates(List<URI> candidates) {
        Objects.requireNonNull(candidates, "candidates");
        List<URI> result = candidates.stream().filter(Objects::nonNull).distinct().toList();
        if (result.isEmpty()) {
            throw new IllegalArgumentException("candidates must not be empty");
        }
        for (URI candidate : result) {
            requireHttpTarget(candidate);
        }
        return result;
    }

    private static URI requireHttpTarget(URI target) {
        String scheme = target.getScheme();
        if (target.getHost() == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
            throw new IllegalArgumentException("model download requires an absolute HTTP(S) URL: " + target);
        }
        return target;
    }

    public record RetryPolicy(
            int maxAttempts,
            int connectTimeoutMillis,
            int readTimeoutMillis,
            long backoffMillis,
            int sourceTimeoutMillis
    ) {
        public RetryPolicy(int maxAttempts, int connectTimeoutMillis, int readTimeoutMillis, long backoffMillis) {
            this(maxAttempts, connectTimeoutMillis, readTimeoutMillis, backoffMillis, 0);
        }

        int effectiveConnectTimeoutMillis() {
            return sourceTimeoutMillis == 0 ? connectTimeoutMillis
                    : Math.min(connectTimeoutMillis, Math.min(sourceTimeoutMillis, SOURCE_PROBE_CONNECT_MILLIS));
        }

        RetryPolicy withSourceTimeout(int millis) {
            return millis == sourceTimeoutMillis ? this
                    : new RetryPolicy(maxAttempts, connectTimeoutMillis, readTimeoutMillis, backoffMillis, millis);
        }

        public RetryPolicy {
            if (sourceTimeoutMillis < 0) throw new IllegalArgumentException("sourceTimeoutMillis must not be negative");
            if (maxAttempts < 1) throw new IllegalArgumentException("maxAttempts must be positive");
            if (connectTimeoutMillis < 1) throw new IllegalArgumentException("connectTimeoutMillis must be positive");
            if (readTimeoutMillis < 1) throw new IllegalArgumentException("readTimeoutMillis must be positive");
            if (backoffMillis < 0L) throw new IllegalArgumentException("backoffMillis must not be negative");
        }
    }

    @FunctionalInterface
    public interface DownloadControl {
        void awaitReady() throws IOException;
    }

    @FunctionalInterface
    public interface ProgressListener {
        void onProgress(long downloaded, long total);
    }

    public static final class DownloadCancelledException extends IOException {
        public DownloadCancelledException(String message) {
            super(message);
        }

        public DownloadCancelledException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    @FunctionalInterface
    private interface CandidateOperation<T> {
        T run(URI candidate, RetryPolicy policy) throws IOException;
    }

    private record ResumeState(ModelDownloadResumeMetadata metadata, long localLength) {
    }

    private record ContentRange(long start, long end, long total) {
    }

    private static final class SourceUnavailableException extends IOException {
        SourceUnavailableException(IOException cause) {
            super(cause.getMessage(), cause);
        }
    }

    private static final class ResumeRejectedException extends IOException {
        private ResumeRejectedException(String message) {
            super(message);
        }
    }
}
