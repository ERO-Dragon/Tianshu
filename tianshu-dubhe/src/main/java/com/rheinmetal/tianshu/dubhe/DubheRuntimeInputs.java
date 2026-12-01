package com.rheinmetal.tianshu.dubhe;

import com.rheinmetal.tianshu.api.IGameEnvironment;
import com.rheinmetal.tianshu.dubhe.agent.delegate.DubheDelegateDeliverySink;
import com.rheinmetal.tianshu.dubhe.dialogue.output.DubheChatOutputSink;
import com.rheinmetal.tianshu.dubhe.dialogue.output.DubheOutputSettings;
import com.rheinmetal.tianshu.dubhe.dialogue.speech.DubheSpeechSink;
import com.rheinmetal.tianshu.dubhe.dialogue.system.DubhePromptLanguageProvider;
import com.rheinmetal.tianshu.dubhe.shared.event.DubheEventSpeechSink;
import com.rheinmetal.tianshu.dubhe.shared.producer.DubheGameEventTextProvider;
import com.rheinmetal.tianshu.dubhe.shared.scope.DubheWorldIdentityProvider;
import com.rheinmetal.tianshu.dubhe.shared.storage.DubheStorageConfiguration;

/**
 * 装配一个天枢运行时需要的全部外部输入：宿主环境、语言、档位、三个语音/输出通道。
 *
 * <p>它只是把模块构造参数收成一个值，好让"装配"和"入站路由"两半各自拿到自己那份，
 * 而不必回头去问模块本身（那样又会把模块变成什么都得知道的上帝对象）。</p>
 */
record DubheRuntimeInputs(
        IGameEnvironment env,
        DubheProtocolAdapter adapter,
        DubheStorageConfiguration storageConfiguration,
        DubheWorldIdentityProvider worldIdentityProvider,
        DubhePromptLanguageProvider promptLanguageProvider,
        DubheAssistantSettings assistantSettings,
        DubheRuntimePolicy runtimePolicy,
        DubheOutputSettings outputSettings,
        DubheChatOutputSink chatOutputSink,
        DubheSpeechSink speechSink,
        DubheDelegateDeliverySink delegateSpeech,
        DubheEventSpeechSink eventSpeech,
        DubheGameEventTextProvider eventTexts
) {
}