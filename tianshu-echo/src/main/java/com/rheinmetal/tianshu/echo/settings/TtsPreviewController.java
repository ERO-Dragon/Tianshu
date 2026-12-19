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
import java.util.function.Supplier;

import static com.rheinmetal.tianshu.echo.settings.EchoSettingsRegistrySource.tts;

/** One owner of a settings preview. Late callbacks cannot finish a later request. */
final class TtsPreviewController {
    private final Supplier<TtsModuleService> serviceSupplier;
    private final ClientScheduler scheduler;
    private final Runnable refresh;
    private final Consumer<UiText> report;
    private long generation;
    private boolean requested;
    private UiText status = tts("status.idle");

    TtsPreviewController(Supplier<TtsModuleService> serviceSupplier, ClientScheduler scheduler, Runnable refresh,
                         Consumer<UiText> report) {
        this.serviceSupplier = serviceSupplier;
        this.scheduler = scheduler;
        this.refresh = refresh;
        this.report = report;
    }

    boolean canStart() {
        TtsModuleService service = serviceSupplier.get();
        return !requested && service != null && service.canBeginPreview();
    }

    boolean running() {
        TtsModuleService service = serviceSupplier.get();
        return requested || (service != null && service.previewActive());
    }

    UiText status() {
        return status;
    }

    void model(String model, String text, TtsVoiceProfile voice) {
        TtsModuleService service = serviceSupplier.get();
        start(service, (done, failed) -> service.previewModel(model, text, voice, done, failed));
    }

    void cloud(TtsCloudProfile cloud, String text) {
        TtsModuleService service = serviceSupplier.get();
        start(service, (done, failed) -> service.previewCloud(cloud, text, TtsVoiceProfile.defaults(), done, failed));
    }

    private void start(TtsModuleService service, BiConsumer<Runnable, Consumer<TtsFailure>> submit) {
        if (service == null || requested || !service.canBeginPreview()) return;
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
        TtsModuleService service = serviceSupplier.get();
        if (!requested && (service == null || !service.previewActive())) return;
        requested = false;
        status = tts("status.stopped");
        if (service != null) {
            service.stopPreview("preview stopped");
        }
        refresh.run();
    }
}
