package com.rheinmetal.tianshu.echo;

import com.rheinmetal.tianshu.echo.model.TtsModelInfo;

import java.io.IOException;
import java.nio.file.Path;

/** Resolves a library selection or the model's declared default for every synthesis entry point. */
public final class TtsVoiceSampleResolver {
    private TtsVoiceSampleResolver() {
    }

    public static Path resolve(TtsModelInfo info, Path modelDir, Path libraryDir, String selected) throws IOException {
        if (info == null || !info.supportsVoiceClone()) return null;
        if (selected != null && !selected.isBlank()) {
            Path file = TtsModelInfo.modelFile(libraryDir, selected);
            if (file == null) file = TtsModelInfo.modelFile(modelDir, selected);
            if (file != null) return file;
        }
        if (info.bundledVoiceSample == null) return TtsModelInfo.modelFile(modelDir, info.defaultVoiceSample);
        return BundledVoiceSamples.install(libraryDir, info.bundledVoiceSample);
    }
}
