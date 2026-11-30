package com.rheinmetal.tianshu.dubhe.dialogue.system;

public enum DubhePromptLanguage {
    ZH_CN("zh_cn"),
    EN_US("en_us");

    /**
     * The language the prompt resources are authored in.
     *
     * <p>Prompts are written once in this language and every player gets them as-is: the model is asked to
     * answer in the player's language, so the input context does not have to be translated. This is the
     * single place that decision lives — resource lookups fall back here, not to English.</p>
     */
    public static final DubhePromptLanguage BASE = ZH_CN;

    private final String code;

    DubhePromptLanguage(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }

    public static DubhePromptLanguage fromCode(String code) {
        if (code == null || code.isBlank()) {
            return EN_US;
        }
        String normalized = code.trim().toLowerCase(java.util.Locale.ROOT).replace('-', '_');
        if (normalized.startsWith("zh")) {
            return ZH_CN;
        }
        return EN_US;
    }
}
