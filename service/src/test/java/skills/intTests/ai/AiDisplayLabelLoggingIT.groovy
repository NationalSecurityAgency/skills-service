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

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import groovy.json.JsonSlurper
import org.slf4j.LoggerFactory
import org.springframework.http.ResponseEntity
import org.springframework.test.context.TestPropertySource
import skills.intTests.utils.EmailUtils
import skills.intTests.utils.QuizDefFactory
import skills.intTests.utils.SkillsService
import skills.notify.EmailNotifier
import skills.services.openai.OpenAIProviderErrors
import skills.services.openai.OpenAIRequestValidator
import skills.utils.WaitFor
import spock.lang.Unroll

import static com.github.tomakehurst.wiremock.client.WireMock.*

@TestPropertySource(properties = [
        'skills.config.ui.aiLabel=Assistant {}\\r\\nOperations',
        'skills.openai.limits.allowedModels=model1',
        'skills.openai.limits.maxOutputTokens=64'
])
class AiDisplayLabelLoggingIT extends DefaultAiIntSpec {
    private static final String DISPLAY_LABEL = 'Assistant {} Operations'

    ChatClient client
    Logger providerLogger = (Logger) LoggerFactory.getLogger(OpenAIProviderErrors)
    Logger requestLogger = (Logger) LoggerFactory.getLogger(OpenAIRequestValidator)
    ListAppender<ILoggingEvent> appender = new ListAppender<>()

    def setup() {
        client = new ChatClient(localPort, certificateRegistry)
        appender.start()
        providerLogger.addAppender(appender)
        requestLogger.addAppender(appender)
    }

    def cleanup() {
        providerLogger.detachAppender(appender)
        requestLogger.detachAppender(appender)
        appender.stop()
    }

    def 'display label does not change successful request size logs'() {
        when:
        ResponseEntity<String> response = client.exchange(chatRequest(['hi', 'hello']))

        then:
        response.statusCode.value() == 200
        response.body.contains('Hello!')
        appender.list*.formattedMessage == [
                'AI chat input sizes: model=[model1], messageCount=[2], totalCharacters=[7], largestMessageCharacters=[5], maxOutputTokens=[64]'
        ]
    }

    def 'public configuration exposes the configured display label'() {
        expect:
        skillsService.getPublicConfigs().aiLabel == DISPLAY_LABEL
    }

    def 'malformed requests use the configured display label'() {
        when:
        ResponseEntity<String> response = client.exchangeRaw('{', false)

        then:
        response.statusCode.value() == 400
        new JsonSlurper().parseText(response.body).explanation == "Invalid ${DISPLAY_LABEL} chat request"
    }

    def 'grading failure notification subject and log entry use a single-line label'() {
        given:
        Logger notificationLogger = (Logger) LoggerFactory.getLogger(EmailNotifier)
        ListAppender<ILoggingEvent> notificationAppender = new ListAppender<>()
        notificationAppender.start()
        notificationLogger.addAppender(notificationAppender)
        startEmailServer()
        Map quiz = QuizDefFactory.createQuiz(1)
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs([QuizDefFactory.createTextInputQuestion(1, 1)])
        Map question = skillsService.getQuizQuestionDefs(quiz.quizId).questions[0]
        skillsService.saveQuizTextInputAiGraderConfigs(quiz.quizId, question.id, 'This is the correct answer.', 95, true)
        SkillsService learner = createService(getRandomUsers(1, true)[0])
        Map attempt = learner.startQuizAttempt(quiz.quizId).body
        learner.reportQuizAnswer(quiz.quizId, attempt.id, attempt.questions[0].answerOptions[0].id,
                [isSelected: true, answerText: 'This answer should fail no-gradingDecisionReason'])

        when:
        learner.completeQuizAttempt(quiz.quizId, attempt.id)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        assert WaitFor.wait { greenMail.receivedMessages.size() == 1 }
        EmailUtils.EmailRes email = EmailUtils.getEmail(greenMail)
        List<String> notificationLogs = notificationAppender.list.findAll { ILoggingEvent event ->
            event.formattedMessage.startsWith('Sending notification:')
        }.collect { ILoggingEvent event -> event.formattedMessage }

        then:
        email.subj == 'SkillTree Quiz Assistant {} Operations Grading Failed!'
        email.html.contains('The automated Assistant {} Operations grading system')
        email.plainText.contains('The automated Assistant {} Operations grading system')
        notificationLogs.size() == 1
        notificationLogs[0].contains('subject [SkillTree Quiz Assistant {} Operations Grading Failed!]')
        !(notificationLogs[0] =~ /\R/).find()

        cleanup:
        notificationLogger.detachAppender(notificationAppender)
        notificationAppender.stop()
    }

    @Unroll
    def 'display label stays out of operational logs for provider HTTP #providerStatus'() {
        given:
        mockLlmServer.mockServer.stubFor(post(urlPathEqualTo('/v1/chat/completions')).atPriority(1)
                .willReturn(aResponse().withStatus(providerStatus).withHeader('Content-Type', 'application/json')
                        .withBody('{"error":{"message":"private-provider-detail"}}')))

        when:
        ResponseEntity<String> response = client.exchange(chatRequest(['hi', 'hello']))

        then:
        response.statusCode.value() == expectedStatus
        new JsonSlurper().parseText(response.body).explanation == explanation.replace('AI', DISPLAY_LABEL)
        appender.list.size() == 2
        appender.list[0].formattedMessage == 'AI chat input sizes: model=[model1], messageCount=[2], totalCharacters=[7], largestMessageCharacters=[5], maxOutputTokens=[64]'
        String diagnostic = appender.list[1].formattedMessage
        diagnostic.startsWith('AI provider request failed: operation=[chat/completions], providerBaseUrl=[')
        diagnostic.contains('localhost:50001/v1]')
        diagnostic.contains(", model=[model1], exceptionType=[${exceptionType}], providerStatus=[${providerStatus}]. ")
        diagnostic.endsWith(providerStatus == 404 ?
                'Verify skills.openai.host (including the API base path), gateway routing, and the selected model/deployment and its access permissions.' : explanation)
        !diagnostic.contains('Assistant')
        !diagnostic.contains('{}')
        !diagnostic.contains('\n')
        !diagnostic.contains('\r')
        !diagnostic.contains('private-provider-detail')

        where:
        providerStatus | expectedStatus | exceptionType             | explanation
        429            | 429            | 'RateLimitException'      | 'AI usage limit reached. Please try again later or contact your administrator.'
        503            | 503            | 'InternalServerException' | 'The AI provider is temporarily unavailable. Please try again later.'
        504            | 504            | 'InternalServerException' | 'The AI provider timed out. Please try again.'
        401            | 502            | 'UnauthorizedException'   | 'The AI provider could not complete the request. Please contact your administrator.'
        404            | 502            | 'NotFoundException'       | 'The AI provider returned HTTP 404 (Not Found). The requested API endpoint or model may be unavailable. Please contact your administrator.'
    }

    def 'validation errors still use the configured display label'() {
        when:
        ResponseEntity<String> response = client.exchange(chatRequest(['hi'], 'not-allowed'))

        then:
        response.statusCode.value() == 400
        new JsonSlurper().parseText(response.body).explanation == "Requested ${DISPLAY_LABEL} model is not allowed"
        appender.list.isEmpty()
        mockLlmServer.mockServer.verify(0, postRequestedFor(urlEqualTo('/v1/chat/completions')))
    }
}
