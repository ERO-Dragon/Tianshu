package com.rheinmetal.tianshu.intake.settings;


public interface IntakeSettingsAccess extends IntakeConfiguration {
    void setAsrEnabled(boolean enabled);
    void setSelectedMicName(String name);
    void setCustomAsrName(String name);
    void setAsrHighPassFilterEnabled(boolean enabled);
    void save();
}
