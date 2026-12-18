package com.rheinmetal.tianshu.echo;

import com.google.gson.Gson;
import com.rheinmetal.tianshu.echo.contract.TtsPlaybackPlacement;
import com.rheinmetal.tianshu.echo.contract.TtsAudioAckPayload;
import com.rheinmetal.tianshu.echo.contract.TtsAudioPayload;
import com.rheinmetal.tianshu.echo.contract.TtsSpeakPayload;
import com.rheinmetal.tianshu.echo.contract.TtsSynthesisRequestPayload;
import com.rheinmetal.tianshu.echo.contract.TtsTextInputMode;
import com.rheinmetal.tianshu.echo.contract.TtsVoiceOptions;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Map;

class TtsProtocolPayloadTest {
    @Test
    void speakPayloadCarriesExplicitInputModeAndVoiceOverrides() {
        TtsVoiceOptions voice = new TtsVoiceOptions("ax:default", 1.15F, 2);
        TtsSpeakPayload payload = new TtsSpeakPayload(
                "  hello  ",
                7,
                11L,
                TtsPlaybackPlacement.INSERT_AFTER_SENTENCE,
                TtsTextInputMode.SENTENCE_STREAM,
                voice
        );

        assertEquals("  hello  ", payload.text());
        assertEquals(TtsTextInputMode.SENTENCE_STREAM, payload.inputMode());
        assertEquals("ax:default", payload.voice().voiceId());
        assertEquals(1.15F, payload.voice().speed());
        assertEquals(2, payload.voice().speakerId());
    }

    @Test
    void synthesisPayloadUsesStructuredVoiceOverrides() {
        TtsSynthesisRequestPayload payload = new TtsSynthesisRequestPayload(
                "npc-1",
                "line",
                10_000L,
                new TtsVoiceOptions("npc:voice", null, null)
        );

        assertEquals("npc:voice", payload.voice().voiceId());
        assertNull(payload.voice().speed());
        assertNull(payload.voice().speakerId());
    }

    @Test
    void voiceOptionsRejectInvalidOverrides() {
        assertThrows(IllegalArgumentException.class, () -> new TtsVoiceOptions("", 0.05F, null));
        assertThrows(IllegalArgumentException.class, () -> new TtsVoiceOptions("", null, -1));
    }

    @Test
    void voiceOptionsKeepRequestControlsAndExplicitZero() {
        TtsVoiceOptions options = new TtsVoiceOptions("", null, null,
                Map.of(" happy ", 0.0F, "pace", 50.0F));

        assertEquals(Map.of("happy", 0.0F, "pace", 50.0F), options.controls());
    }

    @Test
    void threeArgumentVoiceOptionsRemainCompatible() {
        TtsVoiceOptions options = new TtsVoiceOptions("npc:voice", 1.2F, 3);

        assertEquals("npc:voice", options.voiceId());
        assertEquals(1.2F, options.speed());
        assertEquals(3, options.speakerId());
        assertEquals(Map.of(), options.controls());
    }

    @Test
    void voiceOptionsWithoutControlsRemainWireCompatible() {
        TtsVoiceOptions options = new Gson().fromJson(
                "{\"voiceId\":\"npc:voice\",\"speed\":1.2,\"speakerId\":3}",
                TtsVoiceOptions.class);

        assertEquals("npc:voice", options.voiceId());
        assertEquals(1.2F, options.speed());
        assertEquals(3, options.speakerId());
        assertEquals(Map.of(), options.controls());
    }

    @Test
    void voiceOptionsRejectMalformedControlEntries() {
        assertThrows(IllegalArgumentException.class,
                () -> new TtsVoiceOptions("", null, null, Map.of(" ", 1.0F)));
        assertThrows(IllegalArgumentException.class,
                () -> new TtsVoiceOptions("", null, null, Map.of("happy", Float.NaN)));
        assertThrows(IllegalArgumentException.class,
                () -> new TtsVoiceOptions("", null, null, Map.of("happy", 1.0F, " happy ", 2.0F)));
    }

    @Test
    void synthesisAudioAndAcknowledgementUseRequestAtomicContract() {
        TtsAudioPayload audio = new TtsAudioPayload("  npc-1  ", new byte[] {1, 2}, 24_000, 1);
        TtsAudioAckPayload acknowledgement = new TtsAudioAckPayload("  npc-1  ");

        assertEquals("npc-1", audio.requestId());
        assertArrayEquals(new byte[] {1, 2}, audio.audio());
        assertEquals(24_000, audio.sampleRate());
        assertEquals(1, audio.channels());
        assertEquals("npc-1", acknowledgement.requestId());
    }
}
