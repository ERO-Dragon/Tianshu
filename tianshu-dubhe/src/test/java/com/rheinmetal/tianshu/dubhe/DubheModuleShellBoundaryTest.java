package com.rheinmetal.tianshu.dubhe;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 模块外壳的边界：它只说"什么时候存在"，不说"里面有什么"。
 *
 * <p>这条纪律曾经破过——944 行里同时装着生命周期、装配、协议路由和事件粘合，于是每加一个子系统，
 * 这个文件就要改一次。拆开之后用一个断言把它钉住：外壳不认识运行时图里的任何组件类型。
 * 它要发状态只经过 {@code DubheProtocolAdapter}，要接线只经过 {@code DubheRuntimeAssembly}。</p>
 */
class DubheModuleShellBoundaryTest {

    /** 运行时图里的组件：外壳直接提到它们，就说明它又开始当容器了。 */
    private static final List<String> GRAPH_TYPES = List.of(
            "DubheTurnOrchestrator",
            "DubheGameEventService",
            "DubheDelegateService",
            "DubheMemorySystem",
            "DubheRecentDialogueSystem",
            "DubheDialogueGateway",
            "DubheRetryLedger",
            "DubheLlmClient"
    );

    @Test
    void theShellDoesNotReachIntoTheRuntimeGraph() throws Exception {
        String shell = Files.readString(
                Path.of("src/main/java/com/rheinmetal/tianshu/dubhe/DubheModule.java"),
                StandardCharsets.UTF_8);

        for (String type : GRAPH_TYPES) {
            assertFalse(shell.contains(type), "the module shell must not name " + type);
        }
    }

    /** 装配与路由确实是各自独立的文件，而不是又挤回外壳里。 */
    @Test
    void thePartsLiveInTheirOwnFiles() {
        Path base = Path.of("src/main/java/com/rheinmetal/tianshu/dubhe");
        for (String part : List.of("DubheRuntime.java", "DubheRuntimeAssembly.java",
                "DubheInboundRoutes.java", "DubheRuntimeInputs.java")) {
            assertTrue(Files.isRegularFile(base.resolve(part)), "missing part: " + part);
        }
    }

    /** 外壳保持"一屏能看完"的量级；超过它多半是又一次混装。 */
    @Test
    void theShellStaysSmall() throws Exception {
        try (Stream<String> lines = Files.lines(
                Path.of("src/main/java/com/rheinmetal/tianshu/dubhe/DubheModule.java"),
                StandardCharsets.UTF_8)) {
            long count = lines.count();
            assertTrue(count < 300, "the module shell grew to " + count + " lines");
        }
    }
}