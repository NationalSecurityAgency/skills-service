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

import org.mockito.invocation.InvocationOnMock
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import skills.controller.result.model.TextInputAIGradingResult
import skills.intTests.utils.QuizDefFactory
import skills.services.openai.OpenAIService
import skills.storage.model.UserQuizAttempt

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

import static org.mockito.ArgumentMatchers.anyInt
import static org.mockito.ArgumentMatchers.anyString
import static org.mockito.Mockito.doAnswer

class TextInputAiGradingConcurrencyIT extends DefaultAiIntSpec {

    @MockitoSpyBean
    OpenAIService openAIService

    def setup() {
        startEmailServer()
    }

    def "Attempt to AI grade text input but was already graded manually"() {
        setup:
        CountDownLatch aiPaused = new CountDownLatch(1)
        CountDownLatch resumeAi = new CountDownLatch(1)
        doAnswer({ InvocationOnMock invocation ->
            TextInputAIGradingResult result = invocation.callRealMethod() as TextInputAIGradingResult
            // Keep the real LLM integration, but prevent the executor from saving its grade yet.
            aiPaused.countDown()
            assert resumeAi.await(30, TimeUnit.SECONDS): 'AI grading was not released by the test'
            return result
        }).when(openAIService).gradeTextInputQuizAnswer(anyString(), anyString(), anyInt(), anyString())

        Map quiz = QuizDefFactory.createQuiz(1, "Fancy Description")
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs([QuizDefFactory.createTextInputQuestion(1, 1)])
        Map question = skillsService.getQuizQuestionDefs(quiz.quizId).questions[0]
        skillsService.saveQuizTextInputAiGraderConfigs(quiz.quizId, question.id, "This is the correct answer.", 90, true)

        Map quizAttempt = skillsService.startQuizAttempt(quiz.quizId).body
        Integer answerDefId = quizAttempt.questions[0].answerOptions[0].id
        skillsService.reportQuizAnswer(quiz.quizId, quizAttempt.id, answerDefId,
                [isSelected: true, answerText: 'This is user provided answer. this answer should pass'])

        when:
        Map gradedQuizAttempt = skillsService.completeQuizAttempt(quiz.quizId, quizAttempt.id).body
        assert aiPaused.await(10, TimeUnit.SECONDS): 'AI grading did not reach the pause point'
        Map quizAttemptResBefore = skillsService.getQuizAttemptResult(quiz.quizId, quizAttempt.id)

        then:
        gradedQuizAttempt.needsGrading == true
        quizAttemptResBefore.status == UserQuizAttempt.QuizAttemptStatus.NEEDS_GRADING.toString()
        quizAttemptResBefore.questions.isCorrect == [false]
        quizAttemptResBefore.questions.needsGrading == [true]
        quizAttemptResBefore.questions[0].answers.needsGrading == [true]
        quizAttemptResBefore.questions[0].answers.gradingResult == [null]

        when:
        skillsService.gradeAnswer(skillsService.userName, quiz.quizId, quizAttempt.id, answerDefId, true, "Good answer")
        resumeAi.countDown()
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map quizAttemptRes = skillsService.getQuizAttemptResult(quiz.quizId, quizAttempt.id)

        then:
        quizAttemptRes.status == UserQuizAttempt.QuizAttemptStatus.PASSED.toString()
        quizAttemptRes.questions.isCorrect == [true]
        quizAttemptRes.questions.needsGrading == [false]
        quizAttemptRes.questions[0].answers.needsGrading == [false]
        quizAttemptRes.questions[0].answers.gradingResult.feedback == ["Good answer"]
        quizAttemptRes.questions[0].answers.gradingResult.aiConfidenceLevel == [null]
        quizAttemptRes.questions[0].answers.gradingResult.graderUserId == [skillsService.userName]
        quizAttemptRes.questions[0].answers.gradingResult.gradedOn
        quizAttemptRes.questions[0].answers.aiGradingStatus.attemptCount == [4]
        quizAttemptRes.questions[0].answers.aiGradingStatus.attemptsLeft == [0]
        quizAttemptRes.questions[0].answers.aiGradingStatus.hasFailedAttempts == [true]
        quizAttemptRes.questions[0].answers.aiGradingStatus.failed == [true]

        cleanup:
        resumeAi?.countDown()
        // Finish retries before DefaultAiIntSpec stops the mock LLM server.
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
    }
}
