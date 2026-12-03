/**
 * Copyright 2026 SkillTree
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package skills.services.openai;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.stereotype.Component;

@Component
class OpenAIEmptyChoicesLogFilter extends TurboFilter {
    private static final String MODEL_LOGGER_NAME = OpenAiChatModel.class.getName();
    private static final String EMPTY_CHOICES_PROMPT_PREFIX = "No choices returned for prompt: ";

    @PostConstruct
    void install() {
        LoggerContext loggerContext = (LoggerContext) LoggerFactory.getILoggerFactory();
        setContext(loggerContext);
        start();
        loggerContext.getTurboFilterList().addFirst(this);
    }

    @PreDestroy
    void uninstall() {
        ((LoggerContext) getContext()).getTurboFilterList().remove(this);
        stop();
    }

    @Override
    public FilterReply decide(Marker marker, Logger logger, Level level, String message, Object[] arguments, Throwable throwable) {
        // Spring AI 2.0 logs the full prompt here. OpenAIService logs the empty result without its content.
        if (MODEL_LOGGER_NAME.equals(logger.getName()) && message != null && message.startsWith(EMPTY_CHOICES_PROMPT_PREFIX)) {
            return FilterReply.DENY;
        }
        return FilterReply.NEUTRAL;
    }
}
