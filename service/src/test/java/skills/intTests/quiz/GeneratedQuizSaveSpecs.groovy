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
package skills.intTests.quiz

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpStatus
import skills.PublicProps
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.SkillsClientException
import skills.intTests.utils.SkillsService
import skills.storage.repos.QuizAnswerDefRepo
import skills.storage.repos.QuizQuestionDefRepo

import static skills.intTests.utils.SkillsFactory.*

class GeneratedQuizSaveSpecs extends DefaultIntSpec {
    @Autowired
    PublicProps publicProps

    @Autowired
    QuizQuestionDefRepo quizQuestionDefRepo

    @Autowired
    QuizAnswerDefRepo quizAnswerDefRepo

    private Map createTarget(SkillsService admin, boolean inGroup = false) {
        Map skill = createSkill(1, 1, 1)
        admin.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [])
        if (inGroup) {
            Map group = createSkillsGroup(1, 1, 2)
            admin.createSkill(group)
            admin.assignSkillToSkillsGroup(group.skillId, skill)
        } else {
            admin.createSkill(skill)
        }
        return skill
    }

    private Map quizRequest() {
        return [quizId: 'generatedQuiz', name: 'Generated Quiz', type: 'Quiz', questions: [
                [question: 'Which parser treats JSON as data?', questionType: 'SingleChoice', answers: [
                        [answer: 'JSON.parse', isCorrect: true], [answer: 'eval', isCorrect: false]]],
                [question: 'Match each format to its purpose', questionType: 'Matching', answers: [
                        [multiPartAnswer: [term: 'JSON', value: 'Data']],
                        [multiPartAnswer: [term: 'JavaScript', value: 'Code']]]]
        ]]
    }

    def "save and attach a complete generated quiz - group skill #inGroup"() {
        SkillsService admin = createService(getRandomUsers(1)[0])
        Map skill = createTarget(admin, inGroup)
        Map request = quizRequest()

        when:
        Map savedQuiz = admin.saveGeneratedQuiz(skill, request).body
        Map savedSkill = admin.getSkill(skill)
        List<Map> questions = admin.getQuizQuestionDefs(request.quizId).questions

        then:
        savedQuiz.quizId == request.quizId
        savedSkill.quizId == request.quizId
        savedSkill.quizName == 'Generated Quiz'
        savedSkill.selfReportingType == 'Quiz'
        savedSkill.description == skill.description
        savedSkill.numPerformToCompletion == 1
        questions*.question == request.questions*.question
        questions*.questionType == ['SingleChoice', 'Matching']
        questions[0].answers*.answer == ['JSON.parse', 'eval']
        questions[0].answers*.isCorrect == [true, false]
        questions[1].answers*.multiPartAnswer == [[term: 'JSON', value: 'Data'], [term: 'JavaScript', value: 'Code']]
        admin.getSkillsForQuiz(request.quizId)*.skillId == [skill.skillId]

        where:
        inGroup << [false, true]
    }

    def "validate generated questions using the protected quiz community policy"() {
        SkillsService admin = createService(getRandomUsers(1)[0])
        admin.getCurrentUser()
        SkillsService rootAdmin = createRootSkillService()
        rootAdmin.saveUserTag(admin.userName, 'dragons', ['DivineDragon'])
        Map project = createProject(1)
        project.enableProtectedUserCommunity = true
        Map skill = createSkill(1, 1, 1)
        admin.createProjectAndSubjectAndSkills(project, createSubject(1, 1), [skill])
        Map request = quizRequest()
        request.enableProtectedUserCommunity = true
        request.questions[0].question = 'Which parser treats jabberwocky as data?'
        request.questions[0].answerHint = 'Treat jabberwocky as data, not executable code.'

        when:
        admin.saveGeneratedQuiz(skill, request)

        then:
        admin.getSkill(skill).quizId == 'generatedQuiz'
        admin.getSkill(skill).selfReportingType == 'Quiz'
        admin.getQuizDef(request.quizId).userCommunity == 'Divine Dragon'
        List<Map> questions = admin.getQuizQuestionDefs(request.quizId).questions
        questions*.question == ['Which parser treats jabberwocky as data?', 'Match each format to its purpose']
        questions[0].answerHint == 'Treat jabberwocky as data, not executable code.'
        questions[0].answers*.answer == ['JSON.parse', 'eval']
    }

    def "reject the full quiz if Matching answers are #scenario"() {
        SkillsService admin = createService(getRandomUsers(1)[0])
        Map skill = createTarget(admin)
        Map request = quizRequest()
        request.questions[1].answers = answers

        when:
        admin.saveGeneratedQuiz(skill, request)

        then:
        SkillsClientException error = thrown()
        error.httpStatus == HttpStatus.BAD_REQUEST
        error.message.contains('errorCode:BadParam')
        !admin.getSkill(skill).quizId
        admin.getQuizDefs().empty
        quizQuestionDefRepo.findAllByQuizIdIgnoreCase(request.quizId).empty
        quizAnswerDefRepo.findAllByQuizIdIgnoreCase(request.quizId).empty

        where:
        scenario       | answers
        'empty'        | []
        'missing'      | null
        'one pair'     | [[multiPartAnswer: [term: 'A', value: 'B']]]
        'blank value'  | [[multiPartAnswer: [term: 'A', value: ' ']], [multiPartAnswer: [term: 'C', value: 'D']]]
        'duplicates'   | [[multiPartAnswer: [term: 'A', value: 'B']], [multiPartAnswer: [term: ' a ', value: 'D']]]
    }

    def "roll back quiz, answers and attachment when #stage persistence fails, then allow retry"() {
        SkillsService admin = createService(getRandomUsers(1)[0])
        Map skill = createTarget(admin)
        Map request = quizRequest()
        String trigger = 'generated_quiz_failure'
        installTrigger(trigger, table, body)

        when:
        admin.saveGeneratedQuiz(skill, request)

        then:
        thrown(SkillsClientException)
        !admin.getSkill(skill).quizId
        !admin.getSkill(skill).selfReportingType
        admin.getQuizDefs().empty
        quizQuestionDefRepo.findAllByQuizIdIgnoreCase(request.quizId).empty
        quizAnswerDefRepo.findAllByQuizIdIgnoreCase(request.quizId).empty

        when:
        removeTrigger(trigger, table)
        admin.saveGeneratedQuiz(skill, request)

        then:
        admin.getSkill(skill).quizId == request.quizId
        admin.getQuizQuestionDefs(request.quizId).questions*.question == request.questions*.question

        cleanup:
        removeTrigger(trigger, table)

        where:
        stage        | table                      | body
        'question'   | 'quiz_question_definition' | "if NEW.display_order = 1 then raise exception 'generated quiz question failure'; end if; return NEW;"
        'attachment' | 'quiz_to_skill_definition' | "raise exception 'generated quiz attachment failure'; return NEW;"
    }

    def "cannot overwrite an existing quiz through generated quiz creation"() {
        List<String> users = getRandomUsers(2)
        SkillsService admin = createService(users[0])
        SkillsService otherAdmin = createService(users[1])
        Map skill = createTarget(admin)
        Map request = quizRequest()
        otherAdmin.createQuizDef([quizId: request.quizId, name: 'Existing Quiz', type: 'Quiz'])

        when:
        admin.saveGeneratedQuiz(skill, request)

        then:
        SkillsClientException error = thrown()
        error.httpStatus == HttpStatus.BAD_REQUEST
        error.message.contains('Quiz ID already exists')
        !admin.getSkill(skill).quizId
        otherAdmin.getQuizDef(request.quizId).name == 'Existing Quiz'
        otherAdmin.getQuizQuestionDefs(request.quizId).questions.empty
    }

    def "reject an empty or oversized generated quiz before creating anything"() {
        SkillsService admin = createService(getRandomUsers(1)[0])
        Map skill = createTarget(admin)
        Map request = quizRequest()
        int count = oversized ? publicProps.getInt(PublicProps.UiProp.maxQuestionsPerQuiz) + 1 : 0
        request.questions = (0..<count).collect { request.questions[0] }

        when:
        admin.saveGeneratedQuiz(skill, request)

        then:
        SkillsClientException error = thrown()
        error.httpStatus == HttpStatus.BAD_REQUEST
        !admin.getSkill(skill).quizId
        admin.getQuizDefs().empty

        where:
        oversized << [false, true]
    }

    def "a repeated save cannot replace the successfully attached quiz"() {
        SkillsService admin = createService(getRandomUsers(1)[0])
        Map skill = createTarget(admin)
        Map request = quizRequest()
        admin.saveGeneratedQuiz(skill, request)
        Map secondRequest = quizRequest() + [quizId: 'anotherGeneratedQuiz', name: 'Another Generated Quiz']

        when:
        admin.saveGeneratedQuiz(skill, secondRequest)

        then:
        SkillsClientException error = thrown()
        error.httpStatus == HttpStatus.BAD_REQUEST
        error.message.contains('already has a quiz attached')
        admin.getSkill(skill).quizId == request.quizId
        admin.getQuizDefs()*.quizId == [request.quizId]
        admin.getQuizQuestionDefs(request.quizId).questions*.question == request.questions*.question
    }

    def "generated quiz creation requires project administration permission"() {
        List<String> users = getRandomUsers(2)
        SkillsService admin = createService(users[0])
        SkillsService otherUser = createService(users[1])
        Map skill = createTarget(admin)

        when:
        otherUser.saveGeneratedQuiz(skill, quizRequest())

        then:
        SkillsClientException error = thrown()
        error.httpStatus == HttpStatus.FORBIDDEN
        !admin.getSkill(skill).quizId
        otherUser.getQuizDefs().empty
    }
}
