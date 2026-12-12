package com.rheinmetal.tianshu.mc.ui.settings;

import com.rheinmetal.tianshu.mc.SharedSources;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

class UiTextsBoundaryTest {
    @Test
    void adapterPreservesCompositeOrderAndNestedTranslationArguments() throws Exception {
        String source = Files.readString(
                SharedSources.layer("src/main/java/com/rheinmetal/tianshu/mc/ui/settings/UiTexts.java"),
                StandardCharsets.UTF_8
        );

        assertTrue(source.contains("for (UiText part : text.parts())"));
        assertTrue(source.contains("result.append(toComponent(part))"));
        assertTrue(source.contains("argument instanceof UiText text ? toComponent(text) : argument"));
        assertTrue(source.contains("Component.translatable(text.value(), arguments)"));
    }
}
