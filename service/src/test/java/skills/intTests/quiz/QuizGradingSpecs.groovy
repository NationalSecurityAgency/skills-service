/**
 * Copyright 2024 SkillTree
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
package skills.intTests.quiz

import groovy.json.JsonOutput
import org.springframework.http.HttpStatus
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.QuizDefFactory
import skills.intTests.utils.SkillsClientException
import skills.intTests.utils.SkillsService
import skills.quizLoading.QuizSettings
import skills.services.attributes.ExpirationAttrs
import skills.services.quiz.QuizQuestionType
import skills.services.userActions.DashboardAction
import skills.services.userActions.DashboardItem
import skills.storage.model.SkillDef
import skills.storage.model.UserQuizAnswerAttempt
import skills.storage.model.UserQuizAttempt
import skills.storage.model.UserQuizQuestionAttempt
import skills.storage.model.auth.RoleName
import spock.lang.IgnoreIf

import static skills.intTests.utils.SkillsFactory.createProject
import static skills.intTests.utils.SkillsFactory.createSkill
import static skills.intTests.utils.SkillsFactory.createSkills
import static skills.intTests.utils.SkillsFactory.createSubject

class QuizGradingSpecs extends DefaultIntSpec {

    @IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
    def 'a quiz admin can grade and override answers for a learner whose ID contains a slash'() {
        String userId = getRandomUsers(1, false).first().concat('/learner@skills.org')
        SkillsService learner = createService(userId)
        Map quiz = QuizDefFactory.createQuiz(1, 'Manual grading')
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs([QuizDefFactory.createTextInputQuestion(1, 1)])
        Map attempt = learner.startQuizAttempt(quiz.quizId).body
        Integer answerId = attempt.questions[0].answerOptions[0].id
        learner.reportQuizAnswer(quiz.quizId, attempt.id, answerId, [isSelected: true, answerText: 'Learner answer'])
        assert learner.completeQuizAttempt(quiz.quizId, attempt.id).body.needsGrading
        String gradeUrl = "/quiz-definitions/${quiz.quizId}/attempts/${attempt.id}/gradeAnswer/${answerId}?userId=${userId}"

        when:
        skillsService.wsHelper.adminPost(gradeUrl, [isCorrect: false, feedback: 'Initial grade', notifyUser: false])

        then:
        skillsService.getQuizAttemptResult(quiz.quizId, attempt.id).status == 'FAILED'

        when:
        skillsService.wsHelper.adminPost(gradeUrl, [isCorrect: true, feedback: 'Corrected grade', changeGrade: true, notifyUser: false])
        Map result = skillsService.getQuizAttemptResult(quiz.quizId, attempt.id)

        then:
        result.status == 'PASSED'
        result.questions[0].answers[0].gradingResult.feedback == 'Corrected grade'
    }

    def "grading information is returned from complete quiz endpoint"() {
        def quiz = QuizDefFactory.createQuiz(1, "Fancy Description")
        skillsService.createQuizDef(quiz)
        def questions = QuizDefFactory.createTextInputQuestion(1, 1)
        skillsService.createQuizQuestionDefs([questions])

        def quizAttempt = skillsService.startQuizAttempt(quiz.quizId).body
        skillsService.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])

        // quiz without text input
        def quiz1 = QuizDefFactory.createQuiz(2, "Fancy Description")
        skillsService.createQuizDef(quiz1)
        skillsService.createQuizQuestionDefs([QuizDefFactory.createChoiceQuestion(2, 1)])

        def quizAttempt1 = skillsService.startQuizAttempt(quiz1.quizId).body
        skillsService.reportQuizAnswer(quiz1.quizId, quizAttempt1.id, quizAttempt1.questions[0].answerOptions[1].id)

        // quiz with multiple questions to grade
        def quiz2 = QuizDefFactory.createQuiz(3, "Fancy Description")
        skillsService.createQuizDef(quiz2)
        skillsService.createQuizQuestionDefs([
                QuizDefFactory.createTextInputQuestion(3, 1),
                QuizDefFactory.createChoiceQuestion(3, 1),
                QuizDefFactory.createTextInputQuestion(3, 1),
        ])
        skillsService.saveQuizSettings(quiz2.quizId, [
                [setting: QuizSettings.AlwaysShowCorrectAnswers.setting, value: '1'],
        ])

        def quizAttempt2 = skillsService.startQuizAttempt(quiz2.quizId).body
        skillsService.reportQuizAnswer(quiz2.quizId, quizAttempt2.id, quizAttempt2.questions[0].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        skillsService.reportQuizAnswer(quiz2.quizId, quizAttempt2.id, quizAttempt2.questions[1].answerOptions[0].id)
        skillsService.reportQuizAnswer(quiz2.quizId, quizAttempt2.id, quizAttempt2.questions[2].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])

        when:
        def gradedQuizAttempt = skillsService.completeQuizAttempt(quiz.quizId, quizAttempt.id).body
        def gradedQuizAttempt1 = skillsService.completeQuizAttempt(quiz1.quizId, quizAttempt1.id).body
        def gradedQuizAttempt2 = skillsService.completeQuizAttempt(quiz2.quizId, quizAttempt2.id).body

        then:
        gradedQuizAttempt.needsGrading == true
        gradedQuizAttempt.numQuestionsNeedGrading == 1
        !gradedQuizAttempt.gradedQuestions

        gradedQuizAttempt1.needsGrading == false
        gradedQuizAttempt1.numQuestionsNeedGrading == 0
        !gradedQuizAttempt1.gradedQuestions

        gradedQuizAttempt2.needsGrading == true
        gradedQuizAttempt2.numQuestionsNeedGrading == 2
        gradedQuizAttempt2.gradedQuestions.status == [
                UserQuizQuestionAttempt.QuizQuestionStatus.NEEDS_GRADING.toString(),
                UserQuizQuestionAttempt.QuizQuestionStatus.CORRECT.toString(),
                UserQuizQuestionAttempt.QuizQuestionStatus.NEEDS_GRADING.toString(),
        ]
    }

    def "grading information from get quiz endpoint"() {
        def quiz = QuizDefFactory.createQuiz(1, "Fancy Description")
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs([
                QuizDefFactory.createTextInputQuestion(1, 1),
                QuizDefFactory.createTextInputQuestion(1, 2),
        ])

        when:
        def quizInfo = skillsService.getQuizInfo(quiz.quizId)
        def quizAttempt = skillsService.startQuizAttempt(quiz.quizId).body
        def quizInfo_t1 = skillsService.getQuizInfo(quiz.quizId)
        skillsService.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        skillsService.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[1].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        def quizInfo_t2 = skillsService.getQuizInfo(quiz.quizId)
        def gradedQuizAttempt = skillsService.completeQuizAttempt(quiz.quizId, quizAttempt.id).body
        def quizInfo_t3 = skillsService.getQuizInfo(quiz.quizId)
        skillsService.gradeAnswer(skillsService.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, true, "Good answer")
        def quizInfo_t4 = skillsService.getQuizInfo(quiz.quizId)
        skillsService.gradeAnswer(skillsService.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[1].answerOptions[0].id, true, "Good answer")
        def quizInfo_t5 = skillsService.getQuizInfo(quiz.quizId)

        then:
        quizInfo.needsGrading == false
        quizInfo.needsGradingAttemptDate == null

        quizInfo_t1.needsGrading == false
        quizInfo_t1.needsGradingAttemptDate == null

        quizInfo_t2.needsGrading == false
        quizInfo_t2.needsGradingAttemptDate == null

        quizInfo_t3.needsGrading == true
        quizInfo_t3.needsGradingAttemptDate != null

        quizInfo_t4.needsGrading == true
        quizInfo_t4.needsGradingAttemptDate != null

        quizInfo_t5.needsGrading == false
        quizInfo_t5.needsGradingAttemptDate == null
    }

    def "cannot start a quiz which is currently waiting grading"() {
        def quiz = QuizDefFactory.createQuiz(1, "Fancy Description")
        skillsService.createQuizDef(quiz)
        def questions = QuizDefFactory.createTextInputQuestion(1, 1)
        skillsService.createQuizQuestionDefs([questions])

        skillsService.saveQuizSettings(quiz.quizId, [
                [setting: QuizSettings.MultipleTakes.setting, value: true],
        ])

        def quizAttempt = skillsService.startQuizAttempt(quiz.quizId).body
        skillsService.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        def gradedQuizAttempt = skillsService.completeQuizAttempt(quiz.quizId, quizAttempt.id).body
        assert gradedQuizAttempt.needsGrading == true

        when:
        skillsService.startQuizAttempt(quiz.quizId).body
        then:
        SkillsClientException e = thrown(SkillsClientException)
        e.httpStatus == HttpStatus.BAD_REQUEST
        e.message.contains("There is currently a pending attempt")
        e.message.contains("that awaiting grading")
    }

    def "grade and fail a single question quiz"() {
        def quiz = QuizDefFactory.createQuiz(1, "Fancy Description")
        skillsService.createQuizDef(quiz)
        def questions = QuizDefFactory.createTextInputQuestion(1, 1)
        skillsService.createQuizQuestionDefs([questions])

        def quizAttempt = skillsService.startQuizAttempt(quiz.quizId).body
        skillsService.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        def gradedQuizAttempt = skillsService.completeQuizAttempt(quiz.quizId, quizAttempt.id).body
        assert gradedQuizAttempt.needsGrading == true

        when:
        def quizAttemptResBefore = skillsService.getQuizAttemptResult(quiz.quizId, quizAttempt.id)
        skillsService.gradeAnswer(skillsService.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, false, "Good answer")
        def quizAttemptRes = skillsService.getQuizAttemptResult(quiz.quizId, quizAttempt.id)
        then:
        quizAttemptResBefore.status == UserQuizAttempt.QuizAttemptStatus.NEEDS_GRADING.toString()
        quizAttemptResBefore.questions.isCorrect == [false]
        quizAttemptResBefore.questions.needsGrading == [true]
        quizAttemptResBefore.questions[0].answers.needsGrading == [true]
        quizAttemptResBefore.questions[0].answers.gradingResult == [null]
        quizAttemptRes.status == UserQuizAttempt.QuizAttemptStatus.FAILED.toString()
        quizAttemptRes.questions.isCorrect == [false]
        quizAttemptRes.questions.needsGrading == [false]
        quizAttemptRes.questions[0].answers.needsGrading == [false]
        quizAttemptRes.questions[0].answers.gradingResult.feedback == ["Good answer"]
        quizAttemptRes.questions[0].answers.gradingResult.graderUserId == [skillsService.userName]
        quizAttemptRes.questions[0].answers.gradingResult.gradedOn
    }

    def "grade and pass a single question quiz"() {
        def quiz = QuizDefFactory.createQuiz(1, "Fancy Description")
        skillsService.createQuizDef(quiz)
        def questions = QuizDefFactory.createTextInputQuestion(1, 1)
        skillsService.createQuizQuestionDefs([questions])

        def quizAttempt = skillsService.startQuizAttempt(quiz.quizId).body
        skillsService.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        def gradedQuizAttempt = skillsService.completeQuizAttempt(quiz.quizId, quizAttempt.id).body
        assert gradedQuizAttempt.needsGrading == true

        when:
        def quizAttemptResBefore = skillsService.getQuizAttemptResult(quiz.quizId, quizAttempt.id)
        skillsService.gradeAnswer(skillsService.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, true, "Good answer")
        def quizAttemptRes = skillsService.getQuizAttemptResult(quiz.quizId, quizAttempt.id)
        then:
        quizAttemptResBefore.status == UserQuizAttempt.QuizAttemptStatus.NEEDS_GRADING.toString()
        quizAttemptResBefore.questions.isCorrect == [false]
        quizAttemptResBefore.questions.needsGrading == [true]
        quizAttemptResBefore.questions[0].answers.needsGrading == [true]
        quizAttemptResBefore.questions[0].answers.gradingResult == [null]
        quizAttemptRes.status == UserQuizAttempt.QuizAttemptStatus.PASSED.toString()
        quizAttemptRes.questions.isCorrect == [true]
        quizAttemptRes.questions.needsGrading == [false]
        quizAttemptRes.questions[0].answers.needsGrading == [false]
        quizAttemptRes.questions[0].answers.gradingResult.feedback == ["Good answer"]
        quizAttemptRes.questions[0].answers.gradingResult.graderUserId == [skillsService.userName]
        quizAttemptRes.questions[0].answers.gradingResult.gradedOn
    }

    def "grade and pass with partial requirement"() {
        def quiz = QuizDefFactory.createQuiz(1, "Fancy Description")
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs([
                QuizDefFactory.createTextInputQuestion(1, 1),
                QuizDefFactory.createChoiceQuestion(1, 2),
                QuizDefFactory.createTextInputQuestion(1, 3)
        ])
        skillsService.saveQuizSettings(quiz.quizId, [
                [setting: QuizSettings.MinNumQuestionsToPass.setting, value: '2'],
        ])

        def quizAttempt = skillsService.startQuizAttempt(quiz.quizId).body
        skillsService.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        skillsService.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[1].answerOptions[0].id)
        skillsService.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[2].answerOptions[0].id, [isSelected: true, answerText: '3rd question ansewr'])
        def gradedQuizAttempt = skillsService.completeQuizAttempt(quiz.quizId, quizAttempt.id).body
        assert gradedQuizAttempt.needsGrading == true

        when:
        def quizAttemptResBefore = skillsService.getQuizAttemptResult(quiz.quizId, quizAttempt.id)
        skillsService.gradeAnswer(skillsService.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, true, "Good answer")
        skillsService.gradeAnswer(skillsService.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[2].answerOptions[0].id, false, "Good answer 3")
        def quizAttemptRes = skillsService.getQuizAttemptResult(quiz.quizId, quizAttempt.id)
        then:
        quizAttemptResBefore.status == UserQuizAttempt.QuizAttemptStatus.NEEDS_GRADING.toString()
        quizAttemptResBefore.questions.isCorrect == [false, true, false]
        quizAttemptResBefore.questions.needsGrading == [true, false, true]
        quizAttemptResBefore.questions[0].answers.needsGrading == [true]
        quizAttemptResBefore.questions[0].answers.gradingResult == [null]
        quizAttemptResBefore.questions[1].answers.needsGrading == [false, false]
        quizAttemptResBefore.questions[1].answers.gradingResult == [null,  null]
        quizAttemptResBefore.questions[2].answers.needsGrading == [true]
        quizAttemptResBefore.questions[2].answers.gradingResult == [null]
        quizAttemptRes.status == UserQuizAttempt.QuizAttemptStatus.PASSED.toString()
        quizAttemptRes.questions.isCorrect == [true, true, false]
        quizAttemptRes.questions.needsGrading == [false, false, false]
        quizAttemptRes.questions[0].answers.needsGrading == [false]
        quizAttemptRes.questions[0].answers.gradingResult.feedback == ["Good answer"]
        quizAttemptRes.questions[0].answers.gradingResult.graderUserId == [skillsService.userName]
        quizAttemptRes.questions[0].answers.gradingResult.gradedOn

        quizAttemptRes.questions[1].answers.needsGrading == [false, false]
        quizAttemptRes.questions[1].answers.gradingResult == [null, null]

        quizAttemptRes.questions[2].answers.needsGrading == [false]
        quizAttemptRes.questions[2].answers.gradingResult.feedback == ["Good answer 3"]
        quizAttemptRes.questions[2].answers.gradingResult.graderUserId == [skillsService.userName]
        quizAttemptRes.questions[2].answers.gradingResult.gradedOn
    }

    def "cannot grade quiz that was already graded"() {
        def quiz = QuizDefFactory.createQuiz(1, "Fancy Description")
        skillsService.createQuizDef(quiz)
        def questions = QuizDefFactory.createTextInputQuestion(1, 1)
        skillsService.createQuizQuestionDefs([questions])

        skillsService.saveQuizSettings(quiz.quizId, [
                [setting: QuizSettings.AlwaysShowCorrectAnswers.setting, value: '1'],
        ])

        def quizAttempt = skillsService.startQuizAttempt(quiz.quizId).body
        skillsService.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        def gradedQuizAttempt = skillsService.completeQuizAttempt(quiz.quizId, quizAttempt.id).body
        assert gradedQuizAttempt.needsGrading == true

        skillsService.gradeAnswer(skillsService.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, false, "Good answer")
        def quizAttemptRes = skillsService.getQuizAttemptResult(quiz.quizId, quizAttempt.id)
        assert quizAttemptRes.status == UserQuizAttempt.QuizAttemptStatus.FAILED.toString()

        when:
        skillsService.gradeAnswer(skillsService.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, false, "Good answer")
        then:
        SkillsClientException e = thrown(SkillsClientException)
        e.httpStatus == HttpStatus.BAD_REQUEST
        e.message.contains("Provided quiz attempt id [${quizAttempt.id}] was already completed")
    }

    def "grading attempt where user does not match"() {
        def quiz = QuizDefFactory.createQuiz(1, "Fancy Description")
        skillsService.createQuizDef(quiz)
        def questions = QuizDefFactory.createTextInputQuestion(1, 1)
        skillsService.createQuizQuestionDefs([questions])

        skillsService.saveQuizSettings(quiz.quizId, [
                [setting: QuizSettings.AlwaysShowCorrectAnswers.setting, value: '1'],
        ])

        def quizAttempt = skillsService.startQuizAttempt(quiz.quizId).body
        skillsService.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        def gradedQuizAttempt = skillsService.completeQuizAttempt(quiz.quizId, quizAttempt.id).body
        assert gradedQuizAttempt.needsGrading == true

        SkillsService anotherUser = createService("anotherUser")
        def quizAttempt1 = anotherUser.startQuizAttempt(quiz.quizId).body
        anotherUser.reportQuizAnswer(quiz.quizId, quizAttempt1.id, quizAttempt.questions[0].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        def gradedQuizAttempt1 = anotherUser.completeQuizAttempt(quiz.quizId, quizAttempt1.id).body
        assert gradedQuizAttempt1.needsGrading == true

        when:
        skillsService.gradeAnswer(anotherUser.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, false, "Good answer")
        then:
        SkillsClientException e = thrown(SkillsClientException)
        e.httpStatus == HttpStatus.BAD_REQUEST
        e.message.contains("Provided quiz attempt id [${quizAttempt.id}] is not for [${anotherUser.userName}] user")
    }

    def "grading attempt where attempt id is for another quiz"() {
        def quiz = QuizDefFactory.createQuiz(1, "Fancy Description")
        skillsService.createQuizDef(quiz)
        def questions = QuizDefFactory.createTextInputQuestion(1, 1)
        skillsService.createQuizQuestionDefs([questions])

        skillsService.saveQuizSettings(quiz.quizId, [
                [setting: QuizSettings.AlwaysShowCorrectAnswers.setting, value: '1'],
        ])

        def quizAttempt = skillsService.startQuizAttempt(quiz.quizId).body
        skillsService.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        def gradedQuizAttempt = skillsService.completeQuizAttempt(quiz.quizId, quizAttempt.id).body
        assert gradedQuizAttempt.needsGrading == true

        def quiz2 = QuizDefFactory.createQuiz(2, "Fancy Description")
        skillsService.createQuizDef(quiz2)
        skillsService.createQuizQuestionDefs([ QuizDefFactory.createTextInputQuestion(2, 1)])
        def quizAttempt2 = skillsService.startQuizAttempt(quiz2.quizId).body

        when:
        skillsService.gradeAnswer(skillsService.userName, quiz.quizId, quizAttempt2.id, quizAttempt.questions[0].answerOptions[0].id, false, "Good answer")
        then:
        SkillsClientException e = thrown(SkillsClientException)
        e.httpStatus == HttpStatus.BAD_REQUEST
        e.message.contains("Provided quiz attempt id [${quizAttempt2.id}] is not for [${quiz.quizId}] quiz")
    }

    def "grading attempt where question definition id is not for this quiz"() {
        def quiz = QuizDefFactory.createQuiz(1, "Fancy Description")
        skillsService.createQuizDef(quiz)
        def questions = QuizDefFactory.createTextInputQuestion(1, 1)
        skillsService.createQuizQuestionDefs([questions])

        skillsService.saveQuizSettings(quiz.quizId, [
                [setting: QuizSettings.AlwaysShowCorrectAnswers.setting, value: '1'],
        ])

        def quizAttempt = skillsService.startQuizAttempt(quiz.quizId).body
        skillsService.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        def gradedQuizAttempt = skillsService.completeQuizAttempt(quiz.quizId, quizAttempt.id).body
        assert gradedQuizAttempt.needsGrading == true

        def quiz2 = QuizDefFactory.createQuiz(2, "Fancy Description")
        skillsService.createQuizDef(quiz2)
        skillsService.createQuizQuestionDefs([ QuizDefFactory.createTextInputQuestion(2, 1)])
        def quizAttempt2 = skillsService.startQuizAttempt(quiz2.quizId).body
        skillsService.reportQuizAnswer(quiz2.quizId, quizAttempt2.id, quizAttempt2.questions[0].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        def gradedQuizAttempt2 = skillsService.completeQuizAttempt(quiz2.quizId, quizAttempt2.id).body
        assert gradedQuizAttempt2.needsGrading == true

        when:
        skillsService.gradeAnswer(skillsService.userName, quiz.quizId, quizAttempt.id, quizAttempt2.questions[0].answerOptions[0].id, false, "Good answer")
        then:
        SkillsClientException e = thrown(SkillsClientException)
        e.httpStatus == HttpStatus.BAD_REQUEST
        e.message.contains("Could not find answer attempt for quizAttemptId=[${quizAttempt.id}] and answerDefId=[${quizAttempt2.questions[0].answerOptions[0].id}]")
    }

    def "cannot grade the same question twice"() {
        def quiz = QuizDefFactory.createQuiz(1, "Fancy Description")
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs([
                QuizDefFactory.createTextInputQuestion(1, 1),
                QuizDefFactory.createTextInputQuestion(1, 2),
        ])

        def quizAttempt = skillsService.startQuizAttempt(quiz.quizId).body
        skillsService.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        skillsService.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[1].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        def gradedQuizAttempt = skillsService.completeQuizAttempt(quiz.quizId, quizAttempt.id).body
        assert gradedQuizAttempt.needsGrading == true

        skillsService.gradeAnswer(skillsService.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, false, "hi")
        when:
        skillsService.gradeAnswer(skillsService.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, false, "hi")
        then:
        SkillsClientException e = thrown(SkillsClientException)
        e.httpStatus == HttpStatus.BAD_REQUEST
        e.message.contains("already been graded")
    }

    def "feedback must not exceed max length"() {
        def quiz = QuizDefFactory.createQuiz(1, "Fancy Description")
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs([
                QuizDefFactory.createTextInputQuestion(1, 1),
                QuizDefFactory.createTextInputQuestion(1, 2)
        ])

        def quizAttempt = skillsService.startQuizAttempt(quiz.quizId).body
        skillsService.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        skillsService.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[1].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        def gradedQuizAttempt = skillsService.completeQuizAttempt(quiz.quizId, quizAttempt.id).body
        assert gradedQuizAttempt.needsGrading == true

        def feedback500 = 'a' * 500
        def feedback501 = feedback500 + 'a'

        def quizAttemptResBefore = skillsService.getQuizAttemptResult(quiz.quizId, quizAttempt.id)
        skillsService.gradeAnswer(skillsService.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, false, feedback500)
        when:
        skillsService.gradeAnswer(skillsService.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[1].answerOptions[0].id, false, feedback501)
        then:
        SkillsClientException e = thrown(SkillsClientException)
        e.httpStatus == HttpStatus.BAD_REQUEST
        e.message.contains("[Feedback] must not exceed [500] chars")
    }

    def "custom validation for feedback"() {
        def quiz = QuizDefFactory.createQuiz(1, "Fancy Description")
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs([
                QuizDefFactory.createTextInputQuestion(1, 1),
                QuizDefFactory.createTextInputQuestion(1, 2)
        ])

        def quizAttempt = skillsService.startQuizAttempt(quiz.quizId).body
        skillsService.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        skillsService.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[1].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        def gradedQuizAttempt = skillsService.completeQuizAttempt(quiz.quizId, quizAttempt.id).body
        assert gradedQuizAttempt.needsGrading == true

        when:
        skillsService.gradeAnswer(skillsService.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[1].answerOptions[0].id, false,  "ab jabberwocky kd")
        then:
        SkillsClientException e = thrown(SkillsClientException)
        e.httpStatus == HttpStatus.BAD_REQUEST
        e.message.contains("paragraphs may not contain jabberwocky")
    }

    def "cannot grade question from a survey"() {
        def survey = QuizDefFactory.createQuizSurvey(1, "Fancy Description")
        skillsService.createQuizDef(survey)
        skillsService.createQuizQuestionDefs([
                QuizDefFactory.createTextInputQuestion(1, 1),
                QuizDefFactory.createTextInputQuestion(1, 2),
        ])

        def quizAttempt = skillsService.startQuizAttempt(survey.quizId).body
        skillsService.reportQuizAnswer(survey.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        skillsService.reportQuizAnswer(survey.quizId, quizAttempt.id, quizAttempt.questions[1].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        def gradedQuizAttempt = skillsService.completeQuizAttempt(survey.quizId, quizAttempt.id).body
        assert gradedQuizAttempt.needsGrading == false

        when:
        skillsService.gradeAnswer(skillsService.userName, survey.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, false, "hi")
        then:
        SkillsClientException e = thrown(SkillsClientException)
        e.httpStatus == HttpStatus.BAD_REQUEST
        e.message.contains("Provided quizId [${survey.quizId}] is not a quiz")
    }

    def "marking quiz answer as correct updates an associated skill"() {
        def quiz = QuizDefFactory.createQuiz(1, "Fancy Description")
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs([
                QuizDefFactory.createTextInputQuestion(1, 1),
                QuizDefFactory.createTextInputQuestion(1, 2)
        ])

        def proj = createProject(1)
        def subj = createSubject(1, 1)
        def skillWithQuiz = createSkill(1, 1, 1, 1, 1, 480, 200)
        skillWithQuiz.selfReportingType = SkillDef.SelfReportingType.Quiz
        skillWithQuiz.quizId = quiz.quizId
        skillsService.createProjectAndSubjectAndSkills(proj, subj, [skillWithQuiz])

        def quizAttempt = skillsService.startQuizAttempt(quiz.quizId).body
        skillsService.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        skillsService.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[1].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        def gradedQuizAttempt = skillsService.completeQuizAttempt(quiz.quizId, quizAttempt.id).body
        assert gradedQuizAttempt.needsGrading == true

        when:
        def quizAttemptResBefore = skillsService.getQuizAttemptResult(quiz.quizId, quizAttempt.id)
        def skillResBefore = skillsService.getSingleSkillSummary(skillsService.userName, proj.projectId, skillWithQuiz.skillId)
        skillsService.gradeAnswer(skillsService.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, true, "Good answer")
        def skillResBefore1 = skillsService.getSingleSkillSummary(skillsService.userName, proj.projectId, skillWithQuiz.skillId)
        skillsService.gradeAnswer(skillsService.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[1].answerOptions[0].id, true, "Good answer")
        def quizAttemptRes = skillsService.getQuizAttemptResult(quiz.quizId, quizAttempt.id)
        def skillRes = skillsService.getSingleSkillSummary(skillsService.userName, proj.projectId, skillWithQuiz.skillId)
        then:
        quizAttemptResBefore.status == UserQuizAttempt.QuizAttemptStatus.NEEDS_GRADING.toString()
        quizAttemptRes.status == UserQuizAttempt.QuizAttemptStatus.PASSED.toString()
        skillResBefore.points == 0
        skillResBefore1.points == 0
        skillRes.points ==  skillRes.totalPoints
    }

    def "marking quiz answer as correct updates multiple associated skill across 2 projects"() {
        def quiz = QuizDefFactory.createQuiz(1, "Fancy Description")
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs([
                QuizDefFactory.createTextInputQuestion(1, 1),
                QuizDefFactory.createTextInputQuestion(1, 2)
        ])

        def createProject = { int projNum ->
            def proj = createProject(projNum)
            def subj = createSubject(projNum, 1)
            def skills = createSkills(2, projNum, 1, 100, 1)
            skills[0].selfReportingType = SkillDef.SelfReportingType.Quiz
            skills[0].quizId = quiz.quizId
            skills[1].selfReportingType = SkillDef.SelfReportingType.Quiz
            skills[1].quizId = quiz.quizId
            skillsService.createProjectAndSubjectAndSkills(proj, subj, skills)
            return skills
        }

        def skills = createProject(1)
        def proj2Skills = createProject(2)

        def quizAttempt = skillsService.startQuizAttempt(quiz.quizId).body
        skillsService.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        skillsService.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[1].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        def gradedQuizAttempt = skillsService.completeQuizAttempt(quiz.quizId, quizAttempt.id).body
        assert gradedQuizAttempt.needsGrading == true

        when:
        skillsService.gradeAnswer(skillsService.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, true, "Good answer")
        skillsService.gradeAnswer(skillsService.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[1].answerOptions[0].id, true, "Good answer")
        def skill1Res = skillsService.getSingleSkillSummary(skillsService.userName, skills[0].projectId, skills[0].skillId)
        def skill2Res = skillsService.getSingleSkillSummary(skillsService.userName, skills[1].projectId, skills[1].skillId)
        def proj2Skill1Res = skillsService.getSingleSkillSummary(skillsService.userName, proj2Skills[0].projectId, proj2Skills[0].skillId)
        def proj2Skill2Res = skillsService.getSingleSkillSummary(skillsService.userName, proj2Skills[1].projectId, proj2Skills[1].skillId)
        then:
        skill1Res.points ==  skill1Res.totalPoints
        skill2Res.points ==  skill2Res.totalPoints
        proj2Skill1Res.points ==  proj2Skill1Res.totalPoints
        proj2Skill2Res.points ==  proj2Skill2Res.totalPoints
    }

    def "marking quiz answer as wrong does NOT update associated skills"() {
        def quiz = QuizDefFactory.createQuiz(1, "Fancy Description")
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs([
                QuizDefFactory.createTextInputQuestion(1, 1),
                QuizDefFactory.createTextInputQuestion(1, 2)
        ])

        def proj = createProject(1)
        def subj = createSubject(1, 1)
        def skillWithQuiz = createSkill(1, 1, 1, 1, 1, 480, 200)
        skillWithQuiz.selfReportingType = SkillDef.SelfReportingType.Quiz
        skillWithQuiz.quizId = quiz.quizId
        skillsService.createProjectAndSubjectAndSkills(proj, subj, [skillWithQuiz])

        def quizAttempt = skillsService.startQuizAttempt(quiz.quizId).body
        skillsService.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        skillsService.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[1].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        def gradedQuizAttempt = skillsService.completeQuizAttempt(quiz.quizId, quizAttempt.id).body
        assert gradedQuizAttempt.needsGrading == true

        when:
        def quizAttemptResBefore = skillsService.getQuizAttemptResult(quiz.quizId, quizAttempt.id)
        def skillResBefore = skillsService.getSingleSkillSummary(skillsService.userName, proj.projectId, skillWithQuiz.skillId)
        skillsService.gradeAnswer(skillsService.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, true, "Good answer")
        def skillResBefore1 = skillsService.getSingleSkillSummary(skillsService.userName, proj.projectId, skillWithQuiz.skillId)
        skillsService.gradeAnswer(skillsService.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[1].answerOptions[0].id, false, "Good answer")
        def quizAttemptRes = skillsService.getQuizAttemptResult(quiz.quizId, quizAttempt.id)
        def skillRes = skillsService.getSingleSkillSummary(skillsService.userName, proj.projectId, skillWithQuiz.skillId)
        then:
        quizAttemptResBefore.status == UserQuizAttempt.QuizAttemptStatus.NEEDS_GRADING.toString()
        quizAttemptRes.status == UserQuizAttempt.QuizAttemptStatus.FAILED.toString()
        skillResBefore.points == 0
        skillResBefore1.points == 0
        skillRes.points ==  0
    }

    def "when quizLength is set and non InputText questions are chosen there is no need to grade"() {
        def quiz = QuizDefFactory.createQuiz(1, "Fancy Description")
        skillsService.createQuizDef(quiz)
        List questions = (1..20).collect {
            return it == 1 ? QuizDefFactory.createTextInputQuestion(1, it)
                    : QuizDefFactory.createChoiceQuestion(1, it)
        }
        skillsService.createQuizQuestionDefs(questions)

        skillsService.saveQuizSettings(quiz.quizId, [
                [setting: QuizSettings.QuizLength.setting, value: 1],
        ])
        skillsService.saveQuizSettings(quiz.quizId, [
                [setting: QuizSettings.MultipleTakes.setting, value: true],
        ])

        def quizAttempt = skillsService.startQuizAttempt(quiz.quizId).body
        int breakoutCounter = 0
        while(quizAttempt.questions[0].questionType == QuizQuestionType.TextInput.toString()) {
            skillsService.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
            def gradedQuizAttempt = skillsService.completeQuizAttempt(quiz.quizId, quizAttempt.id).body
            assert gradedQuizAttempt.needsGrading == true
            skillsService.gradeAnswer(skillsService.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, false, "Good answer")
            quizAttempt = skillsService.startQuizAttempt(quiz.quizId).body

            breakoutCounter++
            if (breakoutCounter > 100) {
                throw new IllegalStateException("looped too many times")
            }
        }
        skillsService.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id)

        when:
        def gradedQuizAttempt = skillsService.completeQuizAttempt(quiz.quizId, quizAttempt.id).body
        then:
        gradedQuizAttempt.needsGrading == false
    }

    def "override failed graded InputText question which causes quiz to pass"() {
        List<String> userIds = getRandomUsers(2)
        SkillsService testTaker = createService(userIds[0])
        SkillsService otherAdmin = createService(userIds[1])

        def quiz = QuizDefFactory.createQuiz(1, "Fancy Description")
        skillsService.createQuizDef(quiz)
        def questions = QuizDefFactory.createTextInputQuestion(1, 1)
        skillsService.createQuizQuestionDefs([questions])
        skillsService.addQuizUserRole(quiz.quizId, otherAdmin.userName, RoleName.ROLE_QUIZ_ADMIN.toString())

        def proj = createProject(1)
        def subj = createSubject(1, 1)
        def skillWithQuiz = createSkill(1, 1, 1, 1, 1, 480, 200)
        skillWithQuiz.selfReportingType = SkillDef.SelfReportingType.Quiz
        skillWithQuiz.quizId = quiz.quizId
        skillsService.createProjectAndSubjectAndSkills(proj, subj, [skillWithQuiz])

        def quizAttempt = testTaker.startQuizAttempt(quiz.quizId).body
        testTaker.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        def gradedQuizAttempt = testTaker.completeQuizAttempt(quiz.quizId, quizAttempt.id).body
        assert gradedQuizAttempt.needsGrading == true

        skillsService.gradeAnswer(testTaker.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, false, "Good answer")

        when:
        def originalActions = skillsService.getUserActionsForQuiz(quiz.quizId)
        def beforeOverride = skillsService.getQuizAttemptResult(quiz.quizId, quizAttempt.id)
        otherAdmin.gradeAnswer(testTaker.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, true, "Good answer", true)
        def afterOverride = skillsService.getQuizAttemptResult(quiz.quizId, quizAttempt.id)
        def skillRes = skillsService.getSingleSkillSummary(testTaker.userName, proj.projectId, skillWithQuiz.skillId)

        def afterOverrideActions = skillsService.getUserActionsForQuiz(quiz.quizId)
        def newActions = afterOverrideActions.data.findAll { !originalActions.data.id.contains(it.id)}
        then:
        beforeOverride.status == UserQuizAttempt.QuizAttemptStatus.FAILED.toString()
        beforeOverride.questions.isCorrect == [false]
        beforeOverride.questions.needsGrading == [false]
        beforeOverride.questions[0].answers.needsGrading == [false]
        beforeOverride.questions[0].answers.gradingResult.feedback == ["Good answer"]
        beforeOverride.questions[0].answers.gradingResult.graderUserId == [skillsService.userName]
        beforeOverride.questions[0].answers.gradingResult.gradedOn

        afterOverride.status == UserQuizAttempt.QuizAttemptStatus.PASSED.toString()
        afterOverride.questions.isCorrect == [true]
        afterOverride.questions.needsGrading == [false]
        afterOverride.questions[0].answers.needsGrading == [false]
        afterOverride.questions[0].answers.gradingResult.feedback == ["Good answer"]
        afterOverride.questions[0].answers.gradingResult.graderUserId == [otherAdmin.userName]
        afterOverride.questions[0].answers.gradingResult.gradedOn

        skillRes.points ==  skillRes.totalPoints

        newActions.item == [DashboardItem.QuizAttempt.toString()]
        newActions.projectId == [null]
        newActions.quizId == [quiz.quizId]
        newActions.itemId == [quizAttempt.id.toString()]
        newActions.action == [DashboardAction.Edit.toString()]
        def userActionAttributes = skillsService.getQuizUserActionAttributes(quiz.quizId, newActions[0].id)
        userActionAttributes.action == 'Override Text Input Question Grade'
        userActionAttributes.questionNum == 1
        userActionAttributes.newGrade == UserQuizAnswerAttempt.QuizAnswerStatus.CORRECT.toString()
    }

    def "override failed question when quiz already passed - skill points are not increased"() {
        List<String> userIds = getRandomUsers(2)
        SkillsService testTaker = createService(userIds[0])
        SkillsService otherAdmin = createService(userIds[1])

        def quiz = QuizDefFactory.createQuiz(1, "Fancy Description")
        skillsService.createQuizDef(quiz)
        def q1 = QuizDefFactory.createTextInputQuestion(1, 1)
        def q2 = QuizDefFactory.createChoiceQuestion(1, 2)
        skillsService.createQuizQuestionDefs([q1, q2])
        skillsService.saveQuizSettings(quiz.quizId, [
                [setting: QuizSettings.MinNumQuestionsToPass.setting, value: 1],
        ])
        skillsService.addQuizUserRole(quiz.quizId, otherAdmin.userName, RoleName.ROLE_QUIZ_ADMIN.toString())

        def proj = createProject(1)
        def subj = createSubject(1, 1)
        def skillWithQuiz = createSkill(1, 1, 1, 1, 1, 480, 200)
        skillWithQuiz.selfReportingType = SkillDef.SelfReportingType.Quiz
        skillWithQuiz.quizId = quiz.quizId
        skillsService.createProjectAndSubjectAndSkills(proj, subj, [skillWithQuiz])
        skillsService.saveSkillExpirationAttributes(proj.projectId, skillWithQuiz.skillId, [
                expirationType: ExpirationAttrs.DAILY,
                every: 2,
        ])

        def quizAttempt = testTaker.startQuizAttempt(quiz.quizId).body
        testTaker.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        testTaker.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[1].answerOptions[0].id)
        def gradedQuizAttempt = testTaker.completeQuizAttempt(quiz.quizId, quizAttempt.id).body
        assert gradedQuizAttempt.needsGrading == true

        skillsService.gradeAnswer(testTaker.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, false, "Good answer")

        assert userEventsRepo.findAll().collect { it.count } == [1]

        when:
        def originalActions = skillsService.getUserActionsForQuiz(quiz.quizId)
        def beforeOverride = skillsService.getQuizAttemptResult(quiz.quizId, quizAttempt.id)
        def skillResBeforeOverride = skillsService.getSingleSkillSummary(testTaker.userName, proj.projectId, skillWithQuiz.skillId)
        otherAdmin.gradeAnswer(testTaker.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, true, "Good answer", true)
        def afterOverride = skillsService.getQuizAttemptResult(quiz.quizId, quizAttempt.id)
        def skillRes = skillsService.getSingleSkillSummary(testTaker.userName, proj.projectId, skillWithQuiz.skillId)

        def afterOverrideActions = skillsService.getUserActionsForQuiz(quiz.quizId)
        def newActions = afterOverrideActions.data.findAll { !originalActions.data.id.contains(it.id)}
        then:
        beforeOverride.status == UserQuizAttempt.QuizAttemptStatus.PASSED.toString()
        beforeOverride.questions.isCorrect == [false, true]
        beforeOverride.questions.needsGrading == [false, false]
        beforeOverride.questions[0].answers.needsGrading == [false]
        beforeOverride.questions[0].answers.gradingResult.feedback == ["Good answer"]
        beforeOverride.questions[0].answers.gradingResult.graderUserId == [skillsService.userName]
        beforeOverride.questions[0].answers.gradingResult.gradedOn

        afterOverride.status == UserQuizAttempt.QuizAttemptStatus.PASSED.toString()
        afterOverride.questions.isCorrect == [true, true]
        afterOverride.questions.needsGrading == [false, false]
        afterOverride.questions[0].answers.needsGrading == [false]
        afterOverride.questions[0].answers.gradingResult.feedback == ["Good answer"]
        afterOverride.questions[0].answers.gradingResult.graderUserId == [otherAdmin.userName]
        afterOverride.questions[0].answers.gradingResult.gradedOn

        skillRes.points == skillRes.totalPoints
        // skill should only be reported once
        userEventsRepo.findAll().collect { it.count } == [1]

        newActions.item == [DashboardItem.QuizAttempt.toString()]
        newActions.projectId == [null]
        newActions.quizId == [quiz.quizId]
        newActions.itemId == [quizAttempt.id.toString()]
        newActions.action == [DashboardAction.Edit.toString()]
        def userActionAttributes = skillsService.getQuizUserActionAttributes(quiz.quizId, newActions[0].id)
        userActionAttributes.action == 'Override Text Input Question Grade'
        userActionAttributes.questionNum == 1
        userActionAttributes.newGrade == UserQuizAnswerAttempt.QuizAnswerStatus.CORRECT.toString()
    }

    def "override failed question when quiz already passed causes quiz to fail"() {
        List<String> userIds = getRandomUsers(2)
        SkillsService testTaker = createService(userIds[0])
        SkillsService otherAdmin = createService(userIds[1])

        def quiz = QuizDefFactory.createQuiz(1, "Fancy Description")
        skillsService.createQuizDef(quiz)
        def q1 = QuizDefFactory.createTextInputQuestion(1, 1)
        def q2 = QuizDefFactory.createChoiceQuestion(1, 2)
        skillsService.createQuizQuestionDefs([q1, q2])
        skillsService.addQuizUserRole(quiz.quizId, otherAdmin.userName, RoleName.ROLE_QUIZ_ADMIN.toString())

        def proj = createProject(1)
        def subj = createSubject(1, 1)
        def skillWithQuiz = createSkill(1, 1, 1, 1, 1, 480, 200)
        skillWithQuiz.selfReportingType = SkillDef.SelfReportingType.Quiz
        skillWithQuiz.quizId = quiz.quizId
        skillsService.createProjectAndSubjectAndSkills(proj, subj, [skillWithQuiz])
        skillsService.saveSkillExpirationAttributes(proj.projectId, skillWithQuiz.skillId, [
                expirationType: ExpirationAttrs.DAILY,
                every: 2,
        ])

        def quizAttempt = testTaker.startQuizAttempt(quiz.quizId).body
        testTaker.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        testTaker.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[1].answerOptions[0].id)
        def gradedQuizAttempt = testTaker.completeQuizAttempt(quiz.quizId, quizAttempt.id).body
        assert gradedQuizAttempt.needsGrading == true

        skillsService.gradeAnswer(testTaker.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, true, "Good answer")

        assert userEventsRepo.findAll().collect { it.count } == [1]

        when:
        def originalActions = skillsService.getUserActionsForQuiz(quiz.quizId)
        def beforeOverride = skillsService.getQuizAttemptResult(quiz.quizId, quizAttempt.id)
        def skillResBeforeOverride = skillsService.getSingleSkillSummary(testTaker.userName, proj.projectId, skillWithQuiz.skillId)
        otherAdmin.gradeAnswer(testTaker.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, false, "Good answer", true)
        def afterOverride = skillsService.getQuizAttemptResult(quiz.quizId, quizAttempt.id)
        def skillRes = skillsService.getSingleSkillSummary(testTaker.userName, proj.projectId, skillWithQuiz.skillId)

        def afterOverrideActions = skillsService.getUserActionsForQuiz(quiz.quizId)
        def newActions = afterOverrideActions.data.findAll { !originalActions.data.id.contains(it.id)}
        then:
        beforeOverride.status == UserQuizAttempt.QuizAttemptStatus.PASSED.toString()
        beforeOverride.questions.isCorrect == [true, true]
        beforeOverride.questions.needsGrading == [false, false]
        beforeOverride.questions[0].answers.needsGrading == [false]
        beforeOverride.questions[0].answers.gradingResult.feedback == ["Good answer"]
        beforeOverride.questions[0].answers.gradingResult.graderUserId == [skillsService.userName]
        beforeOverride.questions[0].answers.gradingResult.gradedOn

        afterOverride.status == UserQuizAttempt.QuizAttemptStatus.FAILED.toString()
        afterOverride.questions.isCorrect == [false, true]
        afterOverride.questions.needsGrading == [false, false]
        afterOverride.questions[0].answers.needsGrading == [false]
        afterOverride.questions[0].answers.gradingResult.feedback == ["Good answer"]
        afterOverride.questions[0].answers.gradingResult.graderUserId == [otherAdmin.userName]
        afterOverride.questions[0].answers.gradingResult.gradedOn

        // points remain
        skillRes.points == skillRes.totalPoints
        // skill should only be reported once
        userEventsRepo.findAll().collect { it.count } == [1]

        newActions.item == [DashboardItem.QuizAttempt.toString()]
        newActions.projectId == [null]
        newActions.quizId == [quiz.quizId]
        newActions.itemId == [quizAttempt.id.toString()]
        newActions.action == [DashboardAction.Edit.toString()]
        def userActionAttributes = skillsService.getQuizUserActionAttributes(quiz.quizId, newActions[0].id)
        userActionAttributes.action == 'Override Text Input Question Grade'
        userActionAttributes.questionNum == 1
        userActionAttributes.newGrade == UserQuizAnswerAttempt.QuizAnswerStatus.WRONG.toString()
    }

    def "override grade report user action event"() {
        List<String> userIds = getRandomUsers(2)
        SkillsService testTaker = createService(userIds[0])
        SkillsService otherAdmin = createService(userIds[1])

        def quiz = QuizDefFactory.createQuiz(1, "Fancy Description")
        skillsService.createQuizDef(quiz)
        def q1 = QuizDefFactory.createTextInputQuestion(1, 1)
        def q2 = QuizDefFactory.createChoiceQuestion(1, 2)
        def q3 = QuizDefFactory.createTextInputQuestion(1, 3)
        def q4 = QuizDefFactory.createTextInputQuestion(1, 4)
        skillsService.createQuizQuestionDefs([q1, q2, q3, q4])
        skillsService.addQuizUserRole(quiz.quizId, otherAdmin.userName, RoleName.ROLE_QUIZ_ADMIN.toString())

        def quizAttempt = testTaker.startQuizAttempt(quiz.quizId).body
        testTaker.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        testTaker.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[1].answerOptions[0].id)
        testTaker.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[2].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        testTaker.reportQuizAnswer(quiz.quizId, quizAttempt.id, quizAttempt.questions[3].answerOptions[0].id, [isSelected: true, answerText: 'This is user provided answer'])
        def gradedQuizAttempt = testTaker.completeQuizAttempt(quiz.quizId, quizAttempt.id).body
        assert gradedQuizAttempt.needsGrading == true

        skillsService.gradeAnswer(testTaker.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[0].id, false, "Good answer")
        skillsService.gradeAnswer(testTaker.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[2].answerOptions[0].id, false, "Good answer")
        skillsService.gradeAnswer(testTaker.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[3].answerOptions[0].id, false, "Good answer")

        when:
        def originalActions = skillsService.getUserActionsForQuiz(quiz.quizId)
        otherAdmin.gradeAnswer(testTaker.userName, quiz.quizId, quizAttempt.id, quizAttempt.questions[2].answerOptions[0].id, true, "Good answer", true)
        def afterOverrideActions = skillsService.getUserActionsForQuiz(quiz.quizId)
        def newActions = afterOverrideActions.data.findAll { !originalActions.data.id.contains(it.id)}
        then:
        newActions.item == [DashboardItem.QuizAttempt.toString()]
        newActions.projectId == [null]
        newActions.quizId == [quiz.quizId]
        newActions.itemId == [quizAttempt.id.toString()]
        newActions.action == [DashboardAction.Edit.toString()]
        def userActionAttributes = skillsService.getQuizUserActionAttributes(quiz.quizId, newActions[0].id)
        userActionAttributes.action == 'Override Text Input Question Grade'
        userActionAttributes.questionNum == 3
        userActionAttributes.newGrade == UserQuizAnswerAttempt.QuizAnswerStatus.CORRECT.toString()
    }

}
