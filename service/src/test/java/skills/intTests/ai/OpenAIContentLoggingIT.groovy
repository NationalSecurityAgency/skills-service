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
package skills.intTests.ai

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.test.context.TestPropertySource
import skills.intTests.utils.MockLlmServer
import skills.services.openai.OpenAIService
import spock.lang.Unroll

import static com.github.tomakehurst.wiremock.client.WireMock.*

@TestPropertySource(properties = ['skills.openai.logPromptAndResponseText=false'])
class OpenAIContentLoggingIT extends DefaultAiIntSpec {

    @Autowired
    OpenAIService provider

    @Unroll
    def 'DEBUG streaming content logging respects enabled=#enabled'() {
        given:
        Logger logger = (Logger) LoggerFactory.getLogger(OpenAIService)
        Level originalLevel = logger.level
        Boolean originalContentLogging = provider.logPromptAndResponseText
        ListAppender<ILoggingEvent> appender = new ListAppender<>()
        appender.start()
        logger.addAppender(appender)
        logger.level = Level.DEBUG
        provider.logPromptAndResponseText = enabled

        String user = getRandomUsers(1)[0]
        createService(user)
        ChatClient client = new ChatClient(localPort, certificateRegistry, user)
        String promptMarker = 'PRIVATE_PROMPT_LOGGING_PROBE'
        String responseMarker = 'PRIVATE_RESPONSE_LOGGING_PROBE'
        String body = [
                MockLlmServer.createStreamMsg(responseMarker),
                MockLlmServer.createStreamMsg(null),
                'data: [DONE]'
        ].join('\n\n') + '\n\n'
        mockLlmServer.mockServer.stubFor(post(urlPathEqualTo('/v1/chat/completions')).atPriority(1)
                .willReturn(ok().withHeader('Content-Type', 'text/event-stream').withBody(body)))

        when:
        // exchange consumes the entire SSE response before inspecting the logs.
        ResponseEntity<String> response = client.exchange(chatRequest([promptMarker]))

        then:
        logger.isDebugEnabled()
        response.statusCode == HttpStatus.OK
        response.body.contains("data:${responseMarker}")
        !response.body.contains('event:error')
        appender.list.any { ILoggingEvent event ->
            event.message.startsWith('Response: [') && event.formattedMessage.contains(responseMarker)
        } == enabled
        appender.list.any { ILoggingEvent event ->
            event.message.startsWith('Chat prompt [') && event.formattedMessage.contains(promptMarker)
        } == enabled
        // Only capture production service logs; the mock provider logs test payloads.
        enabled || !appender.list.any { ILoggingEvent event ->
            event.formattedMessage.contains(responseMarker) || event.formattedMessage.contains(promptMarker)
        }

        cleanup:
        provider.logPromptAndResponseText = originalContentLogging
        logger.level = originalLevel
        logger.detachAppender(appender)
        appender.stop()

        where:
        enabled << [false, true]
    }
}
