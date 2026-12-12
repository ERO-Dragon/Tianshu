package com.rheinmetal.tianshu.testkit;

import com.rheinmetal.tianshu.dubhe.shared.storage.DubheStorageConfiguration;
import com.rheinmetal.tianshu.echo.settings.EchoConfiguration;
import com.rheinmetal.tianshu.echo.settings.EchoStorage;
import com.rheinmetal.tianshu.intake.settings.IntakeConfiguration;
import com.rheinmetal.tianshu.intake.settings.IntakeStorage;
import com.rheinmetal.tianshu.weaving.settings.WeavingConfiguration;

import java.nio.file.Path;

/** Shared test fixture for module configuration ports. */
public final class TestLlmSupport {
    private TestLlmSupport() {
    }

    public static final class FakeConfig implements IntakeConfiguration, WeavingConfiguration, EchoConfiguration,
            DubheStorageConfiguration {
        private final Path root;
        private boolean aiEnabled = true;
        private String customLlmName = "test-llm";
        private String embeddingModelName = "";
        private int embeddingGpuLayers = WeavingConfiguration.EMBEDDING_GPU_LAYERS_CPU;
        private long llmAutoLoadDelayMillis = 3_000L;
        private long ttsAutoLoadDelayMillis = 1_000L;
        private String remoteApiKey = "";

        public FakeConfig(Path root) {
            this.root = root;
        }

        public FakeConfig llmEnabled(boolean enabled) {
            this.aiEnabled = enabled;
            return this;
        }

        public FakeConfig customLlmName(String name) {
            this.customLlmName = name;
            return this;
        }

        public FakeConfig embeddingGpuLayers(int layers) {
            this.embeddingGpuLayers = layers;
            return this;
        }

        public FakeConfig embeddingModelName(String name) {
            this.embeddingModelName = name == null ? "" : name;
            return this;
        }

        public FakeConfig llmAutoLoadDelayMillis(long value) {
            this.llmAutoLoadDelayMillis = value;
            return this;
        }

        public FakeConfig ttsAutoLoadDelayMillis(long value) {
            this.ttsAutoLoadDelayMillis = value;
            return this;
        }

        /** Cloud credential; blank means the cloud lane is unconfigured and cannot start. */
        public FakeConfig remoteApiKey(String apiKey) {
            this.remoteApiKey = apiKey == null ? "" : apiKey;
            return this;
        }

        @Override
        public boolean isAsrEnabled() {
            return aiEnabled;
        }

        @Override
        public boolean isLlmEnabled() {
            return aiEnabled;
        }

        @Override
        public boolean isTtsEnabled() {
            return aiEnabled;
        }

        @Override
        public String getSelectedMicName() {
            return "";
        }

        @Override
        public boolean isAsrHighPassFilterEnabled() {
            return true;
        }

        @Override
        public String getCustomAsrName() {
            return "";
        }

        @Override
        public String getCustomLlmName() {
            return customLlmName;
        }

        @Override
        public String getCustomTtsName() {
            return "";
        }

        @Override
        public String getLlmRemoteApiKey() {
            return remoteApiKey;
        }

        @Override
        public Path getAsrBasePath() {
            return IntakeStorage.dataDirectory(root);
        }

        @Override
        public Path getLlmBasePath() {
            return root.resolve("weaving");
        }

        @Override
        public Path getTtsBasePath() {
            return EchoStorage.dataDirectory(root);
        }

        @Override
        public Path getVoiceLibraryPath() {
            return getTtsBasePath().resolve("voices");
        }

        @Override
        public Path storageRoot() {
            return root.resolve("dubhe").resolve("cache");
        }

        @Override
        public int getLlmEmbeddingGpuLayers() {
            return embeddingGpuLayers;
        }

        @Override
        public String getLlmEmbeddingModelName() {
            return embeddingModelName;
        }

        @Override
        public long getLlmAutoLoadDelayMillis() {
            return llmAutoLoadDelayMillis;
        }

        @Override
        public long getTtsAutoLoadDelayMillis() {
            return ttsAutoLoadDelayMillis;
        }
    }
}
