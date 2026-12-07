package com.rheinmetal.tianshu.echo.voice;

import com.rheinmetal.tianshu.api.IGameEnvironment;
import com.rheinmetal.tianshu.echo.settings.EchoConfiguration;
import com.rheinmetal.tianshu.echo.runtime.TtsControlAction;
import com.rheinmetal.tianshu.echo.runtime.TtsControlResult;
import com.rheinmetal.tianshu.echo.runtime.TtsFailure;
import com.rheinmetal.tianshu.echo.runtime.TtsFailureCode;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public final class TtsVoiceCloneRegistry {
    private static final int MAX_IMPORTED_AUDIO_BYTES = 20 * 1024 * 1024;

    private final IGameEnvironment env;
    private final EchoConfiguration config;
    private final TtsReferenceAudioLoader referenceAudioLoader = new TtsReferenceAudioLoader();
    private final Map<String, TtsVoiceCloneProfile> profiles = new LinkedHashMap<>();
    private final Set<Path> importedSamples = new HashSet<>();

    public TtsVoiceCloneRegistry(IGameEnvironment env, EchoConfiguration config) {
        this.env = env;
        this.config = config;
    }

    public synchronized TtsControlResult load(String voiceId, String ownerModuleId, String sampleNameOrPath, String referenceText) {
        String normalizedVoiceId = normalizeVoiceId(voiceId);
        if (normalizedVoiceId.isBlank()) {
            return reject(TtsControlAction.LOAD_VOICE, "TTS voice id is empty");
        }
        String owner = normalizeOwner(ownerModuleId);
        if (owner.isBlank()) {
            return reject(TtsControlAction.LOAD_VOICE, "TTS voice owner is empty");
        }
        TtsVoiceCloneProfile existing = profiles.get(normalizedVoiceId);
        if (existing != null && !owner.equals(existing.ownerModuleId())) {
            return reject(TtsControlAction.LOAD_VOICE, "TTS voice belongs to another module: " + normalizedVoiceId);
        }
        try {
            Path samplePath = resolveSamplePath(sampleNameOrPath);
            if (samplePath == null) {
                return reject(TtsControlAction.LOAD_VOICE, "TTS voice sample is not available: " + normalize(sampleNameOrPath));
            }
            register(new TtsVoiceCloneProfile(normalizedVoiceId, owner, samplePath, readSample(samplePath), referenceText));
            return TtsControlResult.accepted(TtsControlAction.LOAD_VOICE, 1);
        } catch (Exception exception) {
            if (env != null) {
                env.error("TTS voice clone load failed: " + normalizedVoiceId, exception);
            }
            return TtsControlResult.rejected(
                    TtsControlAction.LOAD_VOICE,
                    TtsFailure.fromThrowable(TtsFailureCode.VOICE_CLONE_UNAVAILABLE, exception)
            );
        }
    }

    public synchronized TtsControlResult unload(String voiceId, String ownerModuleId) {
        String normalizedVoiceId = normalizeVoiceId(voiceId);
        if (normalizedVoiceId.isBlank()) {
            return reject(TtsControlAction.UNLOAD_VOICE, "TTS voice id is empty");
        }
        TtsVoiceCloneProfile existing = profiles.get(normalizedVoiceId);
        if (existing == null) {
            return TtsControlResult.rejected(TtsControlAction.UNLOAD_VOICE, TtsFailure.of(
                    TtsFailureCode.REQUEST_NOT_FOUND,
                    "TTS voice is not registered: " + normalizedVoiceId
            ));
        }
        String owner = normalizeOwner(ownerModuleId);
        if (!owner.isBlank() && !existing.ownerModuleId().isBlank() && !owner.equals(existing.ownerModuleId())) {
            return reject(TtsControlAction.UNLOAD_VOICE, "TTS voice belongs to another module: " + normalizedVoiceId);
        }
        profiles.remove(normalizedVoiceId);
        releaseSample(existing);
        return TtsControlResult.accepted(TtsControlAction.UNLOAD_VOICE, 1);
    }

    public synchronized TtsControlResult clear(String ownerModuleId) {
        String owner = normalizeOwner(ownerModuleId);
        List<TtsVoiceCloneProfile> removed = profiles.values().stream()
                .filter(profile -> owner.isBlank() || owner.equals(profile.ownerModuleId()))
                .toList();
        for (TtsVoiceCloneProfile profile : removed) {
            profiles.remove(profile.voiceId());
            releaseSample(profile);
        }
        return TtsControlResult.accepted(TtsControlAction.CLEAR_VOICE_CACHE, removed.size());
    }

    private TtsReferenceAudio readSample(Path sample) throws Exception {
        TtsReferenceAudio audio = referenceAudioLoader.loadMono(sample);
        if (audio.isEmpty()) {
            throw new IOException("TTS voice sample is empty: " + sample.getFileName());
        }
        return audio;
    }

    private void register(TtsVoiceCloneProfile profile) {
        TtsVoiceCloneProfile previous = profiles.put(profile.voiceId(), profile);
        if (previous != null && !previous.samplePath().equals(profile.samplePath())) {
            releaseSample(previous);
        }
    }

    private void releaseSample(TtsVoiceCloneProfile profile) {
        Path sample = profile.samplePath();
        if (!importedSamples.contains(sample) || profiles.values().stream().anyMatch(other -> sample.equals(other.samplePath()))) {
            return;
        }
        try {
            Files.deleteIfExists(sample);
            importedSamples.remove(sample);
        } catch (Exception exception) {
            if (env != null) {
                env.warn("TTS voice sample could not be deleted: " + sample);
            }
        }
    }

    public synchronized TtsControlResult importVoice(
            String voiceId,
            String ownerModuleId,
            byte[] audio,
            String referenceText
    ) {
        String normalizedVoiceId = normalizeVoiceId(voiceId);
        if (normalizedVoiceId.isBlank()) {
            return reject(TtsControlAction.IMPORT_VOICE, "TTS voice id is empty");
        }
        String owner = normalizeOwner(ownerModuleId);
        if (owner.isBlank()) {
            return reject(TtsControlAction.IMPORT_VOICE, "TTS voice owner is empty");
        }
        TtsVoiceCloneProfile existing = profiles.get(normalizedVoiceId);
        if (existing != null && !owner.equals(existing.ownerModuleId())) {
            return reject(TtsControlAction.IMPORT_VOICE, "TTS voice belongs to another module: " + normalizedVoiceId);
        }
        if (audio == null || audio.length == 0) {
            return reject(TtsControlAction.IMPORT_VOICE, "TTS voice audio is empty");
        }
        if (audio.length > MAX_IMPORTED_AUDIO_BYTES) {
            return reject(TtsControlAction.IMPORT_VOICE, "TTS voice audio is too large: " + audio.length);
        }
        String safeFileName = importedAudioFileName(normalizedVoiceId, audio);
        try {
            Path ownerDir = ownerVoiceDirectory(owner);
            Files.createDirectories(ownerDir);
            Path staged = Files.createTempFile(ownerDir, null, ".tmp");
            try {
                Files.write(staged, audio);
                TtsReferenceAudio decoded = readSample(staged);
                Path target = installSample(staged, ownerDir, safeFileName, existing);
                importedSamples.add(target);
                register(new TtsVoiceCloneProfile(normalizedVoiceId, owner, target, decoded, referenceText));
            } finally {
                Files.deleteIfExists(staged);
            }
            return TtsControlResult.accepted(TtsControlAction.IMPORT_VOICE, 1);
        } catch (Exception exception) {
            if (env != null) {
                env.error("TTS voice import failed: " + normalizedVoiceId, exception);
            }
            return TtsControlResult.rejected(
                    TtsControlAction.IMPORT_VOICE,
                    TtsFailure.fromThrowable(TtsFailureCode.VOICE_CLONE_UNAVAILABLE, exception)
            );
        }
    }

    private Path installSample(Path staged, Path ownerDir, String fileName, TtsVoiceCloneProfile previous)
            throws IOException {
        if (previous != null && previous.samplePath().startsWith(ownerDir) && importedSamples.contains(previous.samplePath())
                && profiles.values().stream().noneMatch(other -> other != previous && other.samplePath().equals(previous.samplePath()))) {
            try {
                return Files.move(staged, previous.samplePath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                // Install alongside the previous file; register releases it once the new profile is live.
            }
        }
        return Files.move(staged, uniqueTarget(ownerDir, fileName));
    }

    public synchronized Optional<TtsVoiceCloneProfile> resolve(String voiceId) {
        String normalizedVoiceId = normalizeVoiceId(voiceId);
        if (normalizedVoiceId.isBlank()) {
            return Optional.empty();
        }
        TtsVoiceCloneProfile profile = profiles.get(normalizedVoiceId);
        if (profile == null || !Files.isRegularFile(profile.samplePath())) {
            if (profile != null) {
                profiles.remove(normalizedVoiceId);
                importedSamples.remove(profile.samplePath());
            }
            return Optional.empty();
        }
        return Optional.of(profile);
    }

    public static int maxImportedAudioBytes() {
        return MAX_IMPORTED_AUDIO_BYTES;
    }

    private Path resolveSamplePath(String value) {
        String normalized = normalize(value);
        if (normalized.isBlank() || config == null) {
            return null;
        }
        Path voiceRoot = config.getVoiceLibraryPath().toAbsolutePath().normalize();
        Path fileName = Path.of(normalized).getFileName();
        Path fromLibrary = fileName == null ? null : voiceRoot.resolve(fileName.toString()).normalize();
        if (fromLibrary != null && fromLibrary.startsWith(voiceRoot) && Files.isRegularFile(fromLibrary)) {
            return fromLibrary;
        }
        Path explicit = Path.of(normalized).toAbsolutePath().normalize();
        if (explicit.startsWith(voiceRoot) && Files.isRegularFile(explicit)) {
            return explicit;
        }
        return null;
    }

    private static String importedAudioFileName(String voiceId, byte[] audio) {
        String base = safePathSegment(voiceId);
        if (base.isBlank()) {
            base = "voice";
        }
        return base + audioExtension(audio);
    }

    private Path ownerVoiceDirectory(String ownerModuleId) {
        Path voiceRoot = config.getVoiceLibraryPath().toAbsolutePath().normalize();
        String owner = safePathSegment(normalizeOwner(ownerModuleId));
        if (owner.isBlank()) {
            owner = "unknown";
        }
        return voiceRoot.resolve(owner).normalize();
    }

    private Path uniqueTarget(Path dir, String fileName) {
        Path target = dir.resolve(fileName).normalize();
        if (!target.startsWith(dir.normalize())) {
            target = dir.resolve(System.currentTimeMillis() + ".wav").normalize();
        }
        if (!Files.exists(target)) {
            return target;
        }
        String base = fileName;
        String ext = "";
        int dot = fileName.lastIndexOf('.');
        if (dot > 0) {
            base = fileName.substring(0, dot);
            ext = fileName.substring(dot);
        }
        for (int index = 1; index < 1000; index++) {
            Path candidate = dir.resolve(base + "-" + index + ext).normalize();
            if (!Files.exists(candidate)) {
                return candidate;
            }
        }
        return dir.resolve(System.currentTimeMillis() + "-" + fileName).normalize();
    }

    private static String audioExtension(byte[] audio) {
        if (audio.length >= 12
                && audio[0] == 'R' && audio[1] == 'I' && audio[2] == 'F' && audio[3] == 'F'
                && audio[8] == 'W' && audio[9] == 'A' && audio[10] == 'V' && audio[11] == 'E') {
            return ".wav";
        }
        if (audio.length >= 4
                && audio[0] == 'f' && audio[1] == 'L' && audio[2] == 'a' && audio[3] == 'C') {
            return ".flac";
        }
        if (audio.length >= 3
                && audio[0] == 'I' && audio[1] == 'D' && audio[2] == '3') {
            return ".mp3";
        }
        if (audio.length >= 2 && (audio[0] & 0xFF) == 0xFF && (audio[1] & 0xE0) == 0xE0) {
            return ".mp3";
        }
        return ".wav";
    }

    private static String safePathSegment(String value) {
        String normalized = normalize(value);
        if (normalized.isBlank()) {
            return "";
        }
        String safe = normalized.replaceAll("[^A-Za-z0-9._-]", "_");
        while (safe.contains("..")) {
            safe = safe.replace("..", "_");
        }
        if (safe.length() > 128) {
            int dot = safe.lastIndexOf('.');
            if (dot > 0 && dot < safe.length() - 1) {
                String ext = safe.substring(dot);
                int baseLength = Math.max(1, 128 - ext.length());
                safe = safe.substring(0, Math.min(baseLength, dot)) + ext;
            } else {
                safe = safe.substring(0, 128);
            }
        }
        return safe;
    }

    private TtsControlResult reject(TtsControlAction action, String message) {
        return TtsControlResult.rejected(action, TtsFailure.of(TtsFailureCode.INVALID_REQUEST, message));
    }

    private static String normalizeVoiceId(String value) {
        String normalized = normalize(value);
        if (normalized.length() > 128) {
            return normalized.substring(0, 128);
        }
        return normalized;
    }

    private static String normalizeOwner(String value) {
        String normalized = normalize(value);
        if (normalized.length() > 128) {
            return normalized.substring(0, 128);
        }
        return normalized;
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim();
    }
}
