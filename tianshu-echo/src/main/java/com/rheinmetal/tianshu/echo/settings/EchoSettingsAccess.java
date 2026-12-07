package com.rheinmetal.tianshu.echo.settings;


public interface EchoSettingsAccess extends EchoConfiguration {
    void setTtsEnabled(boolean enabled);
    String getTtsPreviewText();
    void setTtsPreviewText(String text);
    void setCustomTtsName(String name);
    void setTtsBackendMode(String mode);
    void setCloudProviderId(String providerId);
    void setCloudVoice(String voice);
    void save();
}
