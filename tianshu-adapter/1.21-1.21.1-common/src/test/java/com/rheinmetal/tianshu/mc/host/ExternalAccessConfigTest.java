package com.rheinmetal.tianshu.mc.host;

import com.rheinmetal.tianshu.api.network.ExternalAccessPolicy;
import com.rheinmetal.tianshu.api.network.ExternalRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExternalAccessConfigTest {

    @TempDir
    Path game;

    @Test
    void missingConfigUsesBundledHttpsSites() {
        var policy = ExternalAccessConfig.load(game);
        for (String host : List.of("huggingface.co", "hf-mirror.com", "cas-bridge.xethub.hf.co",
                "www.mcmod.cn", "api.curseforge.com", "mediafilez.forgecdn.net", "zh.minecraft.wiki",
                "api.modrinth.com", "cdn.modrinth.com")) {
            assertTrue(allows(policy, "https://" + host), host);
        }
        assertFalse(allows(policy, "http://huggingface.co"));
        assertFalse(allows(policy, "https://example.org"));
    }

    @Test
    void localFileReplacesBundledSites() throws IOException {
        var policy = withConfig("allow=example.org\n");
        assertTrue(allows(policy, "https://example.org"));
        assertFalse(allows(policy, "https://hf-mirror.com"));
    }

    @Test
    void emptyAndMalformedOverridesKeepBundledSitesDisabled() throws IOException {
        for (String contents : List.of("allow=\n", "allow=hf-mirror.com\nbroken=\\uZZZZ\n")) {
            assertFalse(allows(withConfig(contents), "https://hf-mirror.com"));
        }
    }

    private ExternalAccessPolicy withConfig(String contents) throws IOException {
        Path directory = Files.createDirectories(game.resolve("config/Tianshu"));
        Files.writeString(directory.resolve("external.properties"), contents);
        return ExternalAccessConfig.load(game);
    }

    private static boolean allows(ExternalAccessPolicy policy, String url) {
        return policy.check(new ExternalRequest(ExternalRequest.Kind.FETCH, URI.create(url))).allowed();
    }
}
