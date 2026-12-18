package com.rheinmetal.tianshu.echo.settings;

import com.rheinmetal.tianshu.client.api.text.UiText;
import com.rheinmetal.tianshu.client.host.ClientScheduler;
import com.rheinmetal.tianshu.echo.TtsModuleService;
import com.rheinmetal.tianshu.echo.runtime.TtsFailure;
import com.rheinmetal.tianshu.echo.runtime.TtsVoiceProfile;
import com.rheinmetal.tianshu.echo.synthesis.cloud.TtsCloudProfile;

import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static com.rheinmetal.tianshu.echo.settings.EchoSettingsRegistrySource.tts;

/** One owner of a settings preview. Late callbacks cannot finish a later request. */
final class TtsPreviewController {
    private final TtsModuleService service;
    private final ClientScheduler scheduler;
    private final Runnable refresh;
    private final Consumer<UiText> report;
    private long generation;
    private boolean requested;
    private UiText status = tts("status.idle");

    TtsPreviewController(TtsModuleService service, ClientScheduler scheduler, Runnable refresh, Consumer<UiText> report) {
        this.service = service;
        this.scheduler = scheduler;
        this.refresh = refresh;
        this.report = report;
    }

    boolean canStart() {
        return !requested && service.canBeginPreview();
    }

    boolean running() {
        return requested || service.previewActive();
    }

    UiText status() {
        return status;
    }

    void model(String model, String text, TtsVoiceProfile voice) {
        start((done, failed) -> service.previewModel(model, text, voice, done, failed));
    }

    void cloud(TtsCloudProfile cloud, String text) {
        start((done, failed) -> service.previewCloud(cloud, text, TtsVoiceProfile.defaults(), done, failed));
    }

    private void start(BiConsumer<Runnable, Consumer<TtsFailure>> submit) {
        if (!canStart()) return;
        long id = ++generation;
        requested = true;
        status = tts("status.preview_preparing");
        try {
            submit.accept(() -> scheduler.execute(() -> finish(id, null)), failure -> scheduler.execute(() ->
                    finish(id, failure == null || failure.code() == null ? tts("status.preview_failed")
                            : tts("failure." + failure.code().name().toLowerCase(Locale.ROOT)))));
        } catch (RuntimeException failure) {
            finish(id, tts("status.preview_failed"));
        }
    }

    private void finish(long id, UiText failure) {
        if (id != generation || !requested) return;
        requested = false;
        status = failure == null ? tts("status.preview_complete") : failure;
        if (failure != null) report.accept(failure);
        refresh.run();
    }

    void stop() {
        ++generation;
        if (!running()) return;
        requested = false;
        status = tts("status.stopped");
        service.stopPreview("preview stopped");
        refresh.run();
    }
}
