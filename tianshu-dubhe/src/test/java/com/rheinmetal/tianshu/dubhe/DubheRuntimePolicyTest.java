package com.rheinmetal.tianshu.dubhe;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DubheRuntimePolicyTest {
    @Test
    void defaultsPreserveCurrentRuntimeTimeoutsInOnePolicyObject() {
        DubheRuntimePolicy policy = DubheRuntimePolicy.defaults();

        assertEquals(1_000L, policy.retrievalPrimitiveTimeoutMillis());
        assertEquals(30_000L, policy.maintenancePrimitiveTimeoutMillis());
        assertEquals(2_000L, policy.ragTimeoutMillis());
        assertEquals(300L, policy.dynamicFactTimeoutMillis());
    }

    @Test
    void rejectsInvalidTimeoutsAtPolicyBoundary() {
        assertThrows(IllegalArgumentException.class, () -> new DubheRuntimePolicy(0L, 30_000L, 2_000L, 300L));
        assertThrows(IllegalArgumentException.class, () -> new DubheRuntimePolicy(1_000L, -1L, 2_000L, 300L));
        assertThrows(IllegalArgumentException.class, () -> new DubheRuntimePolicy(1_000L, 30_000L, 0L, 300L));
        assertThrows(IllegalArgumentException.class, () -> new DubheRuntimePolicy(1_000L, 30_000L, 2_000L, -1L));
    }

    /**
     * 超时字面量只许出现在 {@link DubheRuntimePolicy} 的默认值里。
     *
     * <p>扫的是整个模块源码树而不是某一个文件：这条纪律说的是"别把超时散落在装配处"，
     * 而装配在哪几个文件里是随重构移动的——钉死文件名的话，代码一搬家测试就会说谎。</p>
     */
    @Test
    void theModuleDoesNotScatterRuntimeTimeoutLiterals() throws Exception {
        Path sources = Path.of("src/main/java/com/rheinmetal/tianshu/dubhe");
        List<String> offending = new ArrayList<>();
        try (Stream<Path> files = Files.walk(sources)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                String code = Files.readString(file, StandardCharsets.UTF_8);
                for (String scattered : SCATTERED) {
                    if (code.contains(scattered)) {
                        offending.add(file.getFileName() + " -> " + scattered);
                    }
                }
            }
        }

        assertTrue(offending.isEmpty(), () -> "timeouts belong to DubheRuntimePolicy: " + offending);
    }

    /** The shapes that used to carry hard-coded timeouts at the assembly site. */
    private static final List<String> SCATTERED = List.of(
            "new DubheLlmPrimitiveClient(adapter, 1_000L)",
            "new DubheLlmPrimitiveClient(adapter, 30_000L)",
            "new DubheLlmRagClient(adapter, 2_000L)",
            "new DubheDynamicFactClient(adapter, new DubheDynamicKnowledgeFormatter(promptRepository, promptLanguageProvider), 300L)"
    );
}
