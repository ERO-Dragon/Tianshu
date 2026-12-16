package com.rheinmetal.tianshu.mc.ui.settings;

import com.rheinmetal.tianshu.mc.testing.SharedLayerSources;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class UiTextsBoundaryTest {
    @Test
    void adapterPreservesCompositeOrderAndNestedTranslationArguments() throws Exception {
        String source = SharedLayerSources.read("com/rheinmetal/tianshu/mc/ui/settings/UiTexts.java");

        assertTrue(source.contains("for (UiText part : text.parts())"));
        assertTrue(source.contains("result.append(toComponent(part))"));
        assertTrue(source.contains("argument instanceof UiText text ? toComponent(text) : argument"));
        assertTrue(source.contains("Component.translatable(text.value(), arguments)"));
    }
}
