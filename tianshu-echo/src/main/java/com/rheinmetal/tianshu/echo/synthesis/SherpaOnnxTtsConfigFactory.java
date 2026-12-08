package com.rheinmetal.tianshu.echo.synthesis;

import com.k2fsa.sherpa.onnx.OfflineTtsConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsPocketModelConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig;
import com.rheinmetal.tianshu.api.IGameEnvironment;
import com.rheinmetal.tianshu.core.runtime.InferenceResourcePolicy;
import com.rheinmetal.tianshu.echo.model.TtsModelInfo;
import com.rheinmetal.tianshu.utils.PathUtils;

import java.io.File;
import java.util.List;
import java.util.Optional;

public final class SherpaOnnxTtsConfigFactory {
    private final IGameEnvironment env;
    private final InferenceResourcePolicy resourcePolicy;

    public SherpaOnnxTtsConfigFactory(IGameEnvironment env) {
        this(env, InferenceResourcePolicy.systemDefault());
    }

    public SherpaOnnxTtsConfigFactory(IGameEnvironment env, InferenceResourcePolicy resourcePolicy) {
        this.env = env;
        this.resourcePolicy = resourcePolicy == null ? InferenceResourcePolicy.systemDefault() : resourcePolicy;
    }

    public Optional<ResolvedConfig> build(TtsResolvedModel model) {
        if (model == null || (model.backendType() != TtsBackendType.SHERPA && model.backendType() != TtsBackendType.SHERPA_POCKET)) {
            return Optional.empty();
        }
        File dir = model.modelDir().toFile();
        if (!dir.exists() || !dir.isDirectory()) {
            env.error("TTS model directory does not exist: " + model.modelDir(), null);
            return Optional.empty();
        }
        File safeDir = PathUtils.getSafeModelDir(dir);
        if (safeDir == null) {
            env.error("Failed to resolve safe TTS model directory", null);
            return Optional.empty();
        }
        OfflineTtsConfig ttsConfig = model.modelInfo() == null
                ? buildLegacyConfig(safeDir, safeDir.getName())
                : buildMetadataConfig(safeDir, model.modelInfo(), model.engineType());
        if (ttsConfig == null) {
            return Optional.empty();
        }
        return Optional.of(new ResolvedConfig(ttsConfig));
    }

    private OfflineTtsConfig buildMetadataConfig(File modelDir, TtsModelInfo info, String engineType) {
        return switch (engineType) {
            case TtsModelInfo.ENGINE_SHERPA_POCKET -> buildPocketConfig(modelDir, info);
            default -> buildVitsMetadataConfig(modelDir, info);
        };
    }

    private OfflineTtsConfig buildPocketConfig(File modelDir, TtsModelInfo info) {
        var dir = modelDir.toPath().toAbsolutePath();
        if (!TtsModelInfo.isModelDirectoryComplete(info, dir)) {
            env.error("Pocket TTS model files are incomplete", null);
            return null;
        }
        var files = info.pocketFiles;
        var pocket = OfflineTtsPocketModelConfig.builder()
                .setLmFlow(dir.resolve(files.lmFlow()).toString())
                .setLmMain(dir.resolve(files.lmMain()).toString())
                .setEncoder(dir.resolve(files.encoder()).toString())
                .setDecoder(dir.resolve(files.decoder()).toString())
                .setTextConditioner(dir.resolve(files.textConditioner()).toString())
                .setVocabJson(dir.resolve(files.vocab()).toString())
                .setTokenScoresJson(dir.resolve(files.tokenScores()).toString())
                .build();
        var config = OfflineTtsModelConfig.builder().setPocket(pocket)
                .setNumThreads(threadsFor(info.getEngineType())).setDebug(false).build();
        return OfflineTtsConfig.builder().setModel(config).setMaxNumSentences(1).build();
    }

    private OfflineTtsConfig buildVitsMetadataConfig(File modelDir, TtsModelInfo info) {
        String modelPath = resolveModelFile(modelDir, info.modelFiles);
        String tokensPath = findRequiredFile(modelDir, "tokens", ".txt");
        if (modelPath == null || tokensPath == null) {
            env.error("VITS model files are incomplete", null);
            return null;
        }
        OfflineTtsVitsModelConfig.Builder vitsBuilder = OfflineTtsVitsModelConfig.builder()
                .setModel(modelPath)
                .setTokens(tokensPath);
        if (info.dataDir != null && !info.dataDir.isBlank()) {
            vitsBuilder.setDataDir(new File(modelDir, info.dataDir).getAbsolutePath());
        }
        if (info.lexiconFiles != null && !info.lexiconFiles.isEmpty()) {
            vitsBuilder.setLexicon(joinPaths(modelDir, info.lexiconFiles));
        } else {
            File lexicon = findFile(modelDir, "lexicon", ".txt");
            if (lexicon != null) {
                vitsBuilder.setLexicon(lexicon.getAbsolutePath());
            }
        }
        File dictDir = new File(modelDir, "dict");
        if (dictDir.exists() && dictDir.isDirectory()) {
            vitsBuilder.setDictDir(dictDir.getAbsolutePath());
        }
        OfflineTtsModelConfig modelConfig = OfflineTtsModelConfig.builder()
                .setVits(vitsBuilder.build())
                .setNumThreads(threadsFor(info.getEngineType()))
                .setDebug(false)
                .build();
        List<String> effectiveRuleFsts = info.ruleFsts;
        String autoRuleFstsPath = null;
        if (effectiveRuleFsts == null || effectiveRuleFsts.isEmpty()) {
            autoRuleFstsPath = autoDetectRuleFsts(modelDir);
        }
        return buildConfigWithRuleFsts(modelConfig, modelDir, effectiveRuleFsts, autoRuleFstsPath);
    }

    private OfflineTtsConfig buildLegacyConfig(File modelDir, String modelName) {
        OfflineTtsVitsModelConfig.Builder vitsBuilder = OfflineTtsVitsModelConfig.builder();
        if ("MeloTTS".equals(modelName)) {
            return buildMeloTtsConfig(modelDir, vitsBuilder);
        }
        return buildPiperConfig(modelDir, vitsBuilder);
    }

    private OfflineTtsConfig buildPiperConfig(File modelDir, OfflineTtsVitsModelConfig.Builder vitsBuilder) {
        File modelFile = findFile(modelDir, ".onnx", "zh_CN-huayan-medium");
        File tokensFile = findFile(modelDir, "tokens", ".txt");
        if (modelFile == null || tokensFile == null) {
            env.error("PiperTTS model files are incomplete, dir: " + modelDir.getAbsolutePath(), null);
            return null;
        }
        vitsBuilder.setModel(modelFile.getAbsolutePath());
        vitsBuilder.setTokens(tokensFile.getAbsolutePath());
        File dataDir = new File(modelDir, "espeak-ng-data");
        if (dataDir.exists() && dataDir.isDirectory()) {
            vitsBuilder.setDataDir(dataDir.getAbsolutePath());
        }
        OfflineTtsModelConfig modelConfig = OfflineTtsModelConfig.builder()
                .setVits(vitsBuilder.build())
                .setNumThreads(threadsFor("piper"))
                .setDebug(false)
                .build();
        return OfflineTtsConfig.builder()
                .setModel(modelConfig)
                .setMaxNumSentences(1)
                .build();
    }

    private OfflineTtsConfig buildMeloTtsConfig(File modelDir, OfflineTtsVitsModelConfig.Builder vitsBuilder) {
        File modelFile = findFile(modelDir, "model", ".onnx");
        File tokensFile = findFile(modelDir, "tokens", ".txt");
        File lexiconFile = findFile(modelDir, "lexicon", ".txt");
        if (modelFile == null || tokensFile == null) {
            env.error("MeloTTS model files are incomplete, dir: " + modelDir.getAbsolutePath(), null);
            return null;
        }
        vitsBuilder.setModel(modelFile.getAbsolutePath());
        vitsBuilder.setTokens(tokensFile.getAbsolutePath());
        if (lexiconFile != null) {
            vitsBuilder.setLexicon(lexiconFile.getAbsolutePath());
        }
        File dictDir = new File(modelDir, "dict");
        if (dictDir.exists() && dictDir.isDirectory()) {
            vitsBuilder.setDictDir(dictDir.getAbsolutePath());
        }
        OfflineTtsModelConfig modelConfig = OfflineTtsModelConfig.builder()
                .setVits(vitsBuilder.build())
                .setNumThreads(threadsFor("melo"))
                .setDebug(false)
                .build();
        StringBuilder ruleFsts = new StringBuilder();
        File dateFst = findFile(modelDir, "date", ".fst");
        File numberFst = findFile(modelDir, "number", ".fst");
        if (dateFst != null) {
            ruleFsts.append(dateFst.getAbsolutePath());
        }
        if (numberFst != null) {
            if (ruleFsts.length() > 0) {
                ruleFsts.append(",");
            }
            ruleFsts.append(numberFst.getAbsolutePath());
        }
        OfflineTtsConfig.Builder configBuilder = OfflineTtsConfig.builder()
                .setModel(modelConfig)
                .setMaxNumSentences(1);
        if (!ruleFsts.isEmpty()) {
            configBuilder.setRuleFsts(ruleFsts.toString());
        }
        return configBuilder.build();
    }

    private OfflineTtsConfig buildConfigWithRuleFsts(OfflineTtsModelConfig modelConfig, File modelDir, List<String> ruleFsts) {
        return buildConfigWithRuleFsts(modelConfig, modelDir, ruleFsts, null);
    }

    private OfflineTtsConfig buildConfigWithRuleFsts(OfflineTtsModelConfig modelConfig, File modelDir, List<String> ruleFsts, String autoRuleFstsPath) {
        OfflineTtsConfig.Builder configBuilder = OfflineTtsConfig.builder()
                .setModel(modelConfig)
                .setMaxNumSentences(1);
        if (ruleFsts != null && !ruleFsts.isEmpty()) {
            configBuilder.setRuleFsts(joinPaths(modelDir, ruleFsts));
        } else if (autoRuleFstsPath != null && !autoRuleFstsPath.isBlank()) {
            configBuilder.setRuleFsts(autoRuleFstsPath);
        }
        return configBuilder.build();
    }

    private String autoDetectRuleFsts(File modelDir) {
        StringBuilder result = new StringBuilder();
        String[] fstNames = {"date", "number", "phone", "new_heteronym"};
        for (String name : fstNames) {
            File fst = findFile(modelDir, name, ".fst");
            if (fst != null) {
                if (result.length() > 0) {
                    result.append(",");
                }
                result.append(fst.getAbsolutePath());
            }
        }
        return result.length() > 0 ? result.toString() : null;
    }

    private String resolveModelFile(File modelDir, List<String> modelFiles) {
        if (modelFiles == null || modelFiles.isEmpty()) {
            return null;
        }
        for (String candidate : modelFiles) {
            if (candidate.endsWith(".pack.onnx")) {
                File file = new File(modelDir, candidate);
                if (file.exists()) {
                    return file.getAbsolutePath();
                }
            }
        }
        for (String candidate : modelFiles) {
            if (candidate.equals("model.onnx")) {
                File file = new File(modelDir, candidate);
                if (file.exists()) {
                    return file.getAbsolutePath();
                }
            }
        }
        for (String candidate : modelFiles) {
            File file = new File(modelDir, candidate);
            if (file.exists()) {
                return file.getAbsolutePath();
            }
        }
        return null;
    }

    private String joinPaths(File baseDir, List<String> relativePaths) {
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < relativePaths.size(); i++) {
            if (i > 0) {
                result.append(",");
            }
            result.append(new File(baseDir, relativePaths.get(i)).getAbsolutePath());
        }
        return result.toString();
    }

    private int threadsFor(String engineType) {
        return resourcePolicy.sherpaTtsThreads(engineType);
    }

    private File findFile(File dir, String keyword, String extension) {
        if (dir == null || !dir.exists() || !dir.isDirectory()) {
            return null;
        }
        File[] files = dir.listFiles();
        if (files == null) {
            return null;
        }
        for (File file : files) {
            String fileName = file.getName().toLowerCase();
            if (file.isFile() && fileName.contains(keyword.toLowerCase()) && fileName.endsWith(extension)) {
                return file;
            }
        }
        return null;
    }

    private String findRequiredFile(File dir, String keyword, String extension) {
        File found = findFile(dir, keyword, extension);
        return found != null ? found.getAbsolutePath() : null;
    }

    public record ResolvedConfig(OfflineTtsConfig config) {
    }
}
