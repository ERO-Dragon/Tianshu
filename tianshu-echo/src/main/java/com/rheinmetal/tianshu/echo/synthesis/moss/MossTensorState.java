package com.rheinmetal.tianshu.echo.synthesis.moss;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OnnxValue;
import ai.onnxruntime.OrtSession;
import com.google.gson.JsonArray;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** Owns the ONNX result and tensor handles that form one autoregressive cache generation. */
final class MossTensorState implements AutoCloseable {
    private Map<String, OnnxTensor> tensors = Map.of();
    private OrtSession.Result result;

    Map<String, OnnxTensor> tensors() {
        return tensors;
    }

    void replaceWith(OrtSession.Result nextResult, Map<String, OnnxTensor> next) {
        Objects.requireNonNull(next, "next");
        if (nextResult == null && !next.isEmpty()) {
            throw new IllegalArgumentException("Non-empty MOSS tensor state requires its ONNX result owner");
        }
        Map<String, OnnxTensor> nextTensors = next.isEmpty() ? Map.of() : new HashMap<>(next);
        OrtSession.Result previousResult = result;
        result = nextResult;
        tensors = nextTensors;
        closeResult(previousResult);
    }

    /**
     * Returns references to output tensors without materializing their values. The result remains their
     * native owner and must be retained until the next inference has consumed these tensors.
     */
    static Map<String, OnnxTensor> takeOutputs(
            OrtSession.Result result,
            JsonArray outputNames,
            String sourcePrefix,
            String targetPrefix
    ) throws Exception {
        Objects.requireNonNull(result, "result");
        Objects.requireNonNull(outputNames, "outputNames");
        Map<String, OnnxTensor> taken = new HashMap<>();
        for (int index = 1; index < outputNames.size(); index++) {
            String outputName = outputNames.get(index).getAsString();
            OnnxValue value = result.get(outputName).orElseThrow();
            if (!(value instanceof OnnxTensor tensor)) {
                throw new IllegalArgumentException(
                        "Unexpected past tensor output type for " + outputName + ": " + value.getClass()
                );
            }
            taken.put(outputName.replace(sourcePrefix, targetPrefix), tensor);
        }
        return taken;
    }

    @Override
    public void close() {
        OrtSession.Result ownedResult = result;
        result = null;
        tensors = Map.of();
        closeResult(ownedResult);
    }

    private static void closeResult(OrtSession.Result result) {
        if (result == null) {
            return;
        }
        try {
            result.close();
        } catch (Exception ignored) {
            // Native resource cleanup is best effort; ownership is still relinquished.
        }
    }
}
