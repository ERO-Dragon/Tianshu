package com.rheinmetal.tianshu.echo.synthesis;

import com.rheinmetal.tianshu.echo.model.TtsModelInfo;

import java.nio.file.Path;

public record TtsResolvedModel(Path modelDir, TtsModelInfo modelInfo, TtsBackendType backendType) {
    public TtsResolvedModel {
        if (modelDir == null) {
            throw new IllegalArgumentException("modelDir cannot be null");
        }
        backendType = backendType == null ? resolveBackendType(modelInfo) : backendType;
    }

    public String engineType() {
        return modelInfo == null ? "legacy" : modelInfo.getEngineType();
    }

    public boolean autoregressive() {
        return backendType.autoregressive();
    }

    public static TtsBackendType resolveBackendType(TtsModelInfo info) {
        if (info != null && "moss".equals(info.getEngineType())) {
            return TtsBackendType.MOSS;
        }
        if (info != null && TtsModelInfo.ENGINE_ZONOS3.equals(info.getEngineType())) {
            return TtsBackendType.ZONOS3;
        }
        if (info != null && TtsModelInfo.ENGINE_SHERPA_POCKET.equals(info.getEngineType())) {
            return TtsBackendType.SHERPA_POCKET;
        }
        if (info != null && "pocket".equals(info.getEngineType())) {
            return TtsBackendType.POCKET;
        }
        return TtsBackendType.SHERPA;
    }
}
