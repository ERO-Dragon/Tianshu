package com.rheinmetal.tianshu.echo.runtime;

import com.rheinmetal.tianshu.api.IAudioBridge;

import java.util.List;

public final class LoopbackAudioBridge implements IAudioBridge {
    private Runnable callback;

    @Override public void ensureHardwareRunning() {}
    @Override public void releaseCaptureHardware() {}
    @Override public void startRecording() {}
    @Override public byte[] stopRecording() { return new byte[0]; }
    @Override public void startStreamRecording(java.util.function.Consumer<byte[]> onAudioChunk) {}
    @Override public void stopStreamRecording() {}
    @Override public void startTtsPlayback(int sampleRate) {}
    @Override public void feedTtsAudio(byte[] audio) {}
    @Override public void finishTtsPlayback() { Runnable current = callback; callback = null; if (current != null) { current.run(); } }
    @Override public void setOnPlaybackFinished(Runnable callback) { this.callback = callback; }
    @Override public void stopTtsPlayback() { callback = null; }
    @Override public void playAudio(byte[] audioData, int sampleRate) {}
    @Override public void stopPlayback() {}
    @Override public boolean isRecording() { return false; }
    @Override public boolean isPlaying() { return false; }
    @Override public boolean isStreaming() { return false; }
    @Override public List<String> getAvailableMicNames() { return List.of(); }
    @Override public String getCurrentMicName() { return ""; }
    @Override public void selectMic(String micName) {}
    @Override public void switchToNextMic() {}
    @Override public void shutdown() {}
}
