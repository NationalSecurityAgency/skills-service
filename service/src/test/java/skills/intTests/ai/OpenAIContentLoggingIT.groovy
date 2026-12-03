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
import ch.qos.logback.classic.PatternLayout
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import groovy.json.JsonOutput
import org.slf4j.LoggerFactory
import org.springframework.ai.openai.OpenAiChatModel
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.test.context.TestPropertySource
import skills.controller.exceptions.RestExceptionHandler
import skills.controller.exceptions.SkillException
import skills.intTests.utils.MockLlmServer
import skills.intTests.utils.QuizDefFactory
import skills.intTests.utils.SkillsClientException
import skills.intTests.utils.SkillsService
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

    @Unroll
    def 'grading failure from provider HTTP #providerStatus (empty choices: #emptyChoices) keeps sensitive text out of rendered logs'() {
        given:
        SkillsService client = createService(getRandomUsers(1)[0])
        Map quiz = QuizDefFactory.createQuiz(1)
        client.createQuizDef(quiz)
        String questionMarker = 'PRIVATE_GRADING_QUESTION_LOGGING_PROBE'
        String correctAnswerMarker = 'PRIVATE_GRADING_CORRECT_ANSWER_LOGGING_PROBE'
        String studentAnswerMarker = 'PRIVATE_GRADING_STUDENT_ANSWER_LOGGING_PROBE'
        Map question = QuizDefFactory.createTextInputQuestion(1, 1)
        question.question = questionMarker
        client.createQuizQuestionDefs([question])
        Integer questionId = client.getQuizQuestionDefs(quiz.quizId).questions[0].id

        String responseMarker = 'PRIVATE_GRADING_RESPONSE_LOGGING_PROBE'
        String body = providerStatus == 200 ? JsonOutput.toJson([
                id: 'grading-logging-probe', object: 'chat.completion', model: 'mock-grading-model',
                choices: emptyChoices ? [] : [[index: 0, finish_reason: 'stop', message: [role: 'assistant', content: responseMarker]]]
        ]) : JsonOutput.toJson([error: [message: responseMarker, type: 'invalid_request_error']])
        mockLlmServer.mockServer.stubFor(post(urlPathEqualTo('/v1/chat/completions')).atPriority(1)
                .willReturn(aResponse().withStatus(providerStatus).withHeader('Content-Type', 'application/json').withBody(body)))

        Logger serviceLogger = (Logger) LoggerFactory.getLogger(OpenAIService)
        Logger handlerLogger = (Logger) LoggerFactory.getLogger(RestExceptionHandler)
        Logger modelLogger = (Logger) LoggerFactory.getLogger(OpenAiChatModel)
        Level originalModelLevel = modelLogger.level
        modelLogger.level = Level.DEBUG
        ListAppender<ILoggingEvent> appender = new ListAppender<>()
        appender.start()
        serviceLogger.addAppender(appender)
        handlerLogger.addAppender(appender)
        modelLogger.addAppender(appender)
        PatternLayout layout = new PatternLayout(context: serviceLogger.loggerContext, pattern: '%msg%n%ex')
        layout.start()

        when:
        client.wsHelper.adminPost("/quiz-definitions/${quiz.quizId}/testTextInputAiGrading/${questionId}", [
                correctAnswer: correctAnswerMarker, minimumConfidenceLevel: 90, studentAnswer: studentAnswerMarker
        ])

        then:
        SkillsClientException exception = thrown()
        modelLogger.isDebugEnabled()
        modelLogger.isWarnEnabled()
        exception.httpStatus == HttpStatus.BAD_REQUEST
        exception.res.body.explanation == safeMessage
        mockLlmServer.mockServer.verify(1, postRequestedFor(urlEqualTo('/v1/chat/completions'))
                .withRequestBody(containing(questionMarker))
                .withRequestBody(containing(correctAnswerMarker))
                .withRequestBody(containing(studentAnswerMarker)))
        List<String> renderedLogs = appender.list.collect { ILoggingEvent event -> layout.doLayout(event) }
        renderedLogs.any { it.startsWith(logMessage) && (emptyChoices || it.contains('ExceptionType=[')) }
        renderedLogs.any { it.contains("${SkillException.name}: ${safeMessage}") }
        [questionMarker, correctAnswerMarker, studentAnswerMarker, responseMarker].every { String marker ->
            renderedLogs.every { String log -> !log.contains(marker) }
        }

        cleanup:
        serviceLogger?.detachAppender(appender)
        handlerLogger?.detachAppender(appender)
        modelLogger?.detachAppender(appender)
        if (modelLogger) {
            modelLogger.level = originalModelLevel
        }
        appender?.stop()
        layout?.stop()

        where:
        providerStatus | emptyChoices | safeMessage                                     | logMessage
        400            | false        | 'Failed to grade text input answer from OpenAI' | 'Failed to call OpenAI for text input grading.'
        200            | false        | 'Failed to parse LLM response'                  | 'Failed to parse JSON response from LLM.'
        200            | true         | 'Failed to get response from OpenAI'            | 'No choices returned for text input grading.'
    }
}
