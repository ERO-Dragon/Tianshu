package com.rheinmetal.tianshu.dubhe.settings;

import com.rheinmetal.tianshu.api.tool.ToolAutonomy;

public interface DubheSettingsAccess {
    boolean assistantEnabled();
    void setAxEnabled(boolean enabled);
    String wakeWord();
    void setAxWakeWord(String wakeWord);
    boolean isAxReplySpeechEnabled();
    void setAxReplySpeechEnabled(boolean enabled);
    boolean chatThinkingEnabled();
    void setAxChatThinkingEnabled(boolean enabled);
    boolean allowInterruption();
    void setAxAllowInterruption(boolean enabled);
    boolean textInputEnabled();
    void setAxTextInputEnabled(boolean enabled);

    /** 当前档位；设置页要读它，才能把选择器初始化为玩家上次选的那一档。 */
    ToolAutonomy autonomy();

    /** 写入档位。由玩家在设置页选择触发，因此这个写入本身就是该档的授权（G53）。 */
    void setAxAutonomy(ToolAutonomy autonomy);
    boolean playerBubbleEnabled();
    void setPlayerBubbleEnabled(boolean enabled);
    boolean partnerBubbleEnabled();
    void setPartnerBubbleEnabled(boolean enabled);
    boolean replyChatEnabled();
    void setReplyChatEnabled(boolean enabled);
    void save();
}
