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

import groovy.json.JsonSlurper
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import skills.intTests.inviteOnly.InviteOnlyBaseSpec
import skills.intTests.utils.EmailUtils
import skills.intTests.utils.QuizDefFactory
import skills.intTests.utils.SkillsFactory
import skills.intTests.utils.SkillsService
import skills.quizLoading.QuizSettings
import skills.services.StartDateUtil
import skills.services.settings.Settings
import skills.storage.model.EventType
import skills.storage.model.SkillDef
import skills.storage.model.auth.RoleName
import skills.utils.WaitFor
import spock.lang.IgnoreIf

import java.time.Instant

import static skills.intTests.utils.SkillsFactory.*
import static skills.storage.model.QuizDefParent.QuizType.Quiz
import static skills.storage.model.QuizDefParent.QuizType.Survey
import static skills.storage.model.UserQuizAttempt.QuizAttemptStatus.FAILED
import static skills.storage.model.UserQuizAttempt.QuizAttemptStatus.PASSED

class QuizApi_CurrentUserQuizzesWithSkillsSpecs extends InviteOnlyBaseSpec {

    private static Integer runQuizOrSurvey(SkillsService service, Integer num, int answerNumToReport = 0, boolean complete = true) {
        String quizId = QuizDefFactory.getDefaultQuizId(num)
        def quizAttempt =  service.startQuizAttempt(quizId).body
        service.reportQuizAnswer(quizId, quizAttempt.id, quizAttempt.questions[0].answerOptions[answerNumToReport].id)
        if (complete) {
            service.completeQuizAttempt(quizId, quizAttempt.id)
        }
        return quizAttempt.id
    }
    private static def createSimpleSurvey(SkillsService service, Integer num) {
        def survey = QuizDefFactory.createQuizSurvey(num)
        service.createQuizDef(survey)
        def questions = [ QuizDefFactory.createSingleChoiceSurveyQuestion(num)]
        service.createQuizQuestionDefs(questions)
        service.saveQuizSettings(survey.quizId, [
                [setting: QuizSettings.MultipleTakes.setting, value: true],
        ])

        return survey
    }
    private static def createSimpleQuiz(SkillsService service, Integer num, String name = null) {
        def quiz = QuizDefFactory.createQuiz(num)
        if (name) {
            quiz.name = name
        }
        service.createQuizDef(quiz)
        def questions = [ QuizDefFactory.createChoiceQuestion(num)]
        service.createQuizQuestionDefs(questions)
        service.saveQuizSettings(quiz.quizId, [
                [setting: QuizSettings.MultipleTakes.setting, value: true],
        ])
        return quiz
    }
    private static def createSimpleProject(SkillsService service, Integer num, Boolean enableProtectedUserCommunity = false) {
        def proj = createProject(num)
        proj.enableProtectedUserCommunity = enableProtectedUserCommunity
        def subj = createSubject(num, 1)
        def skills = SkillsFactory.createSkills(5, num, 1, 100)
        service.createProjectAndSubjectAndSkills(proj, subj, skills)

        def subj2 = createSubject(num, 2)
        def subj2Skills = SkillsFactory.createSkills(5, num, 2, 100)
        service.createProjectAndSubjectAndSkills(null, subj2, subj2Skills)

        return [skills, subj2Skills].flatten()
    }

    private static def associate(SkillsService service, def skill, def quiz) {
        skill.selfReportingType = SkillDef.SelfReportingType.Quiz
        skill.quizId = quiz.quizId
        service.updateSkill(skill)
    }

    def "get quiz attempts - multiple associated skills"() {
        List<SkillsService> allUsers = getRandomUserServices(5)
        List<SkillsService> admins = allUsers[0..1]
        List<SkillsService> users = allUsers[2..4]

        def survey1 = createSimpleSurvey(admins[0], 1)
        def quiz1 = createSimpleQuiz(admins[0], 2)

        def proj1Skills = createSimpleProject(admins[0], 1)
        def proj2Skills = createSimpleProject(admins[0], 2)
        def proj3Skills = createSimpleProject(admins[0], 3)

        associate(admins[0], proj1Skills[0], quiz1)
        associate(admins[0], proj1Skills[6], quiz1)
        associate(admins[0], proj2Skills[3], quiz1)

        associate(admins[0], proj3Skills[2], survey1)
        associate(admins[0], proj3Skills[3], survey1)
        associate(admins[0], proj3Skills[9], survey1)
        associate(admins[0], proj2Skills[0], survey1)

        runQuizOrSurvey(users[0], 1)
        runQuizOrSurvey(users[0], 2)
        runQuizOrSurvey(users[0], 2, 1 )

        runQuizOrSurvey(users[1], 2, 1)

        when:
        def res = users[0].getCurrentUserQuizAttempts()
        def user1Res = users[1].getCurrentUserQuizAttempts()
        then:
        res.count == 3
        res.totalCount == 3
        res.data.quizId == [survey1.quizId, quiz1.quizId, quiz1.quizId]
        res.data.status == [ PASSED.toString(), PASSED.toString(), FAILED.toString()]
        res.data.quizType == [Survey.toString(), Quiz.toString(), Quiz.toString()]
        res.data[0].associatedSkills
        def record1Skills = res.data[0].associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        record1Skills.projectId == [proj2Skills[0].projectId, proj3Skills[0].projectId, proj3Skills[0].projectId, proj3Skills[0].projectId]
        record1Skills.subjectId == [getSubjectId(1), getSubjectId(1), getSubjectId(1), getSubjectId(2)]
        record1Skills.projectName == [getDefaultProjName(2), getDefaultProjName(3), getDefaultProjName(3), getDefaultProjName(3)]
        record1Skills.skillId == [proj2Skills[0].skillId, proj3Skills[2].skillId, proj3Skills[3].skillId, proj3Skills[9].skillId]
        record1Skills.skillName == [proj2Skills[0].name, proj3Skills[2].name, proj3Skills[3].name, proj3Skills[9].name]

        res.data[1].associatedSkills
        def record2Skills = res.data[1].associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        record2Skills.projectId == [proj1Skills[0].projectId, proj1Skills[0].projectId, proj2Skills[0].projectId]
        record2Skills.projectName == [getDefaultProjName(1), getDefaultProjName(1), getDefaultProjName(2)]
        record2Skills.subjectId == [getSubjectId(1), getSubjectId(2), getSubjectId(1)]
        record2Skills.skillId == [proj1Skills[0].skillId, proj1Skills[6].skillId, proj1Skills[3].skillId]
        record2Skills.skillName == [proj1Skills[0].name, proj1Skills[6].name, proj1Skills[3].name]

        def record3Skills = res.data[2].associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        record3Skills.projectId == [proj1Skills[0].projectId, proj1Skills[0].projectId, proj2Skills[0].projectId]
        record3Skills.projectName == [getDefaultProjName(1), getDefaultProjName(1), getDefaultProjName(2)]
        record3Skills.subjectId == [getSubjectId(1), getSubjectId(2), getSubjectId(1)]
        record3Skills.skillId == [proj1Skills[0].skillId, proj1Skills[6].skillId, proj1Skills[3].skillId]
        record3Skills.skillName == [proj1Skills[0].name, proj1Skills[6].name, proj1Skills[3].name]

        // user 1
        user1Res.count == 1
        user1Res.totalCount == 1
        user1Res.data.quizId == [quiz1.quizId]
        user1Res.data.status == [FAILED.toString()]
        user1Res.data.quizType == [Quiz.toString()]
        user1Res.data[0].associatedSkills
        def user1ResRecord1Skills = user1Res.data[0].associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        user1ResRecord1Skills.projectId == [proj1Skills[0].projectId, proj1Skills[0].projectId, proj2Skills[0].projectId]
        user1ResRecord1Skills.subjectId == [getSubjectId(1), getSubjectId(2), getSubjectId(1)]
        user1ResRecord1Skills.projectName == [getDefaultProjName(1), getDefaultProjName(1), getDefaultProjName(2)]
        user1ResRecord1Skills.skillId == [proj1Skills[0].skillId, proj1Skills[6].skillId, proj2Skills[3].skillId]
        user1ResRecord1Skills.skillName == [proj1Skills[0].name, proj1Skills[6].name, proj2Skills[3].name]
    }

    def "get quiz attempts - community protected skills are not returned for non-community users"() {
        SkillsService rootSkillsService = createRootSkillService()

        List<SkillsService> allUsers = getRandomUserServices(3)
        SkillsService admin = allUsers[0]
        rootSkillsService.saveUserTag(admin.userName, 'dragons', ['DivineDragon'])
        SkillsService dragonUser = allUsers[1]
        SkillsService otherUser = allUsers[2]
        rootSkillsService.saveUserTag(dragonUser.userName, 'dragons', ['DivineDragon'])

        def survey1 = createSimpleSurvey(admin, 1)
        def quiz1 = createSimpleQuiz(admin, 2)

        def proj1Skills = createSimpleProject(admin, 1, true)
        def proj2Skills = createSimpleProject(admin, 2)
        def proj3Skills = createSimpleProject(admin, 3, true)
        def proj4Skills = createSimpleProject(admin, 4)

        associate(admin, proj1Skills[0], quiz1)
        associate(admin, proj1Skills[1], quiz1)
        associate(admin, proj2Skills[0], quiz1)
        associate(admin, proj2Skills[1], quiz1)
        associate(admin, proj3Skills[0], quiz1)
        associate(admin, proj3Skills[1], quiz1)
        associate(admin, proj4Skills[0], quiz1)
        associate(admin, proj4Skills[1], quiz1)

        associate(admin, proj1Skills[3], survey1)
        associate(admin, proj2Skills[3], survey1)
        associate(admin, proj3Skills[3], survey1)
        associate(admin, proj4Skills[3], survey1)

        runQuizOrSurvey(dragonUser, 1)
        runQuizOrSurvey(dragonUser, 2)

        runQuizOrSurvey(otherUser, 1)
        runQuizOrSurvey(otherUser, 2)

        when:
        def dragonRes = dragonUser.getCurrentUserQuizAttempts()
        def otherUserRes = otherUser.getCurrentUserQuizAttempts()
        then:
        dragonRes.count == 2
        dragonRes.totalCount == 2
        dragonRes.data.quizId == [survey1.quizId, quiz1.quizId]
        dragonRes.data[0].associatedSkills
        def record1Skills = dragonRes.data[0].associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        record1Skills.projectId == [
                proj1Skills[0].projectId,
                proj2Skills[0].projectId,
                proj3Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        record1Skills.skillId == [
                proj1Skills[3].skillId,
                proj2Skills[3].skillId,
                proj3Skills[3].skillId,
                proj4Skills[3].skillId,
        ]

        dragonRes.data[1].associatedSkills
        def record2Skills = dragonRes.data[1].associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        record2Skills.projectId == [
                proj1Skills[0].projectId,
                proj1Skills[0].projectId,
                proj2Skills[0].projectId,
                proj2Skills[0].projectId,
                proj3Skills[0].projectId,
                proj3Skills[0].projectId,
                proj4Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        record2Skills.skillId == [
                proj1Skills[0].skillId,
                proj1Skills[1].skillId,
                proj2Skills[0].skillId,
                proj2Skills[1].skillId,
                proj3Skills[0].skillId,
                proj3Skills[1].skillId,
                proj4Skills[0].skillId,
                proj4Skills[1].skillId,
        ]

        // other user
        otherUserRes.count == 2
        otherUserRes.totalCount == 2
        otherUserRes.data.quizId == [survey1.quizId, quiz1.quizId]
        otherUserRes.data[0].associatedSkills
        def otherUserRecord1Skills = otherUserRes.data[0].associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        otherUserRecord1Skills.projectId == [
                proj2Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        otherUserRecord1Skills.skillId == [
                proj2Skills[3].skillId,
                proj4Skills[3].skillId,
        ]

        otherUserRes.data[1].associatedSkills
        def otherUserRecord2Skills = otherUserRes.data[1].associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        otherUserRecord2Skills.projectId == [
                proj2Skills[0].projectId,
                proj2Skills[0].projectId,
                proj4Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        otherUserRecord2Skills.skillId == [
                proj2Skills[0].skillId,
                proj2Skills[1].skillId,
                proj4Skills[0].skillId,
                proj4Skills[1].skillId,
        ]

    }

    def "quiz completion only awards invite-only project skills to authorized learners"() {
        SkillsService rootSkillsService = createRootSkillService()

        List<SkillsService> allUsers = getRandomUserServices(4)
        SkillsService admin = allUsers[0]
        SkillsService invitedToAllProjects = allUsers[1]
        SkillsService invitedToOneProject = allUsers[2]
        SkillsService otherUser = allUsers[3]

        def survey1 = createSimpleSurvey(admin, 1)
        def quiz1 = createSimpleQuiz(admin, 2)

        def proj1Skills = createSimpleProject(admin, 1)
        admin.changeSetting(proj1Skills[0].projectId, Settings.INVITE_ONLY_PROJECT.settingName,
                [projectId: proj1Skills[0].projectId, setting: Settings.INVITE_ONLY_PROJECT.settingName, value: "true"])
        def proj2Skills = createSimpleProject(admin, 2)
        def proj3Skills = createSimpleProject(admin, 3)
        admin.changeSetting(proj3Skills[0].projectId, Settings.INVITE_ONLY_PROJECT.settingName,
                [projectId: proj3Skills[0].projectId, setting: Settings.INVITE_ONLY_PROJECT.settingName, value: "true"])
        def proj4Skills = createSimpleProject(admin, 4)

        String invite1Email = 'invite1@email.foo'
        String invite2Email = 'invite2@email.foo'
        String invite3Email = 'invite3@email.foo'
        admin.inviteUsersToProject(proj1Skills[0].projectId, [validityDuration: "PT5M", recipients: [invite1Email]])
        admin.inviteUsersToProject(proj3Skills[0].projectId, [validityDuration: "PT5M", recipients: [invite2Email]])
        admin.inviteUsersToProject(proj1Skills[0].projectId, [validityDuration: "PT5M", recipients: [invite3Email]])

        WaitFor.wait { greenMail.getReceivedMessages().length > 2
                && EmailUtils.getEmails(greenMail).find { it.recipients.contains(invite1Email) }
                && EmailUtils.getEmails(greenMail).find { it.recipients.contains(invite2Email) }
                && EmailUtils.getEmails(greenMail).find { it.recipients.contains(invite3Email) }
        }
        List<EmailUtils.EmailRes> emails = EmailUtils.getEmails(greenMail)
        EmailUtils.EmailRes invite1EmailRes = emails.find { it.recipients.contains(invite1Email) }
        EmailUtils.EmailRes invite2EmailRes = emails.find { it.recipients.contains(invite2Email) }
        EmailUtils.EmailRes invite3EmailRes = emails.find { it.recipients.contains(invite3Email) }
        def invite1 = extractInviteFromEmail(invite1EmailRes.html)
        def invite2 = extractInviteFromEmail(invite2EmailRes.html)
        def invite3 = extractInviteFromEmail(invite3EmailRes.html)
        invitedToAllProjects.joinProject(proj1Skills[0].projectId, invite1)
        invitedToAllProjects.joinProject(proj3Skills[0].projectId, invite2)
        invitedToOneProject.joinProject(proj1Skills[0].projectId, invite3)

        associate(admin, proj1Skills[0], quiz1)
        associate(admin, proj1Skills[1], quiz1)
        associate(admin, proj2Skills[0], quiz1)
        associate(admin, proj2Skills[1], quiz1)
        associate(admin, proj3Skills[0], quiz1)
        associate(admin, proj3Skills[1], quiz1)
        associate(admin, proj4Skills[0], quiz1)
        associate(admin, proj4Skills[1], quiz1)

        associate(admin, proj1Skills[3], survey1)
        associate(admin, proj2Skills[3], survey1)
        associate(admin, proj3Skills[3], survey1)
        associate(admin, proj4Skills[3], survey1)

        runQuizOrSurvey(invitedToAllProjects, 1)
        runQuizOrSurvey(invitedToAllProjects, 2)

        runQuizOrSurvey(invitedToOneProject, 1)
        Integer invitedAttemptId = runQuizOrSurvey(invitedToOneProject, 2, 0, false)

        runQuizOrSurvey(otherUser, 1)
        Integer uninvitedAttemptId = runQuizOrSurvey(otherUser, 2, 0, false)

        when:
        Map invitedCompletion = invitedToOneProject.completeQuizAttempt(quiz1.quizId, invitedAttemptId).body
        Map uninvitedCompletion = otherUser.completeQuizAttempt(quiz1.quizId, uninvitedAttemptId).body

        then:
        invitedCompletion.passed
        invitedCompletion.associatedSkillResults*.projectId.toSet() == [proj1Skills[0].projectId, proj2Skills[0].projectId, proj4Skills[0].projectId].toSet()
        uninvitedCompletion.passed
        uninvitedCompletion.associatedSkillResults*.projectId.toSet() == [proj2Skills[0].projectId, proj4Skills[0].projectId].toSet()
        invitedToOneProject.getSkillsSummaryForCurrentUser(proj1Skills[0].projectId).points == 300
        admin.getSkillSummary(invitedToOneProject.userName, proj3Skills[0].projectId).points == 0
        admin.getSkillSummary(otherUser.userName, proj1Skills[0].projectId).points == 0
        otherUser.getSkillsSummaryForCurrentUser(proj2Skills[0].projectId).points == 300

        when:
        def invitedToAllRes = invitedToAllProjects.getCurrentUserQuizAttempts()
        def invitedToOneProjectRes = invitedToOneProject.getCurrentUserQuizAttempts()
        def otherUserRes = otherUser.getCurrentUserQuizAttempts()
        then:
        invitedToAllRes.count == 2
        invitedToAllRes.totalCount == 2
        invitedToAllRes.data.quizId == [survey1.quizId, quiz1.quizId]
        invitedToAllRes.data[0].associatedSkills
        def record1Skills = invitedToAllRes.data[0].associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        record1Skills.projectId == [
                proj1Skills[0].projectId,
                proj2Skills[0].projectId,
                proj3Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        record1Skills.skillId == [
                proj1Skills[3].skillId,
                proj2Skills[3].skillId,
                proj3Skills[3].skillId,
                proj4Skills[3].skillId,
        ]

        invitedToAllRes.data[1].associatedSkills
        def record2Skills = invitedToAllRes.data[1].associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        record2Skills.projectId == [
                proj1Skills[0].projectId,
                proj1Skills[0].projectId,
                proj2Skills[0].projectId,
                proj2Skills[0].projectId,
                proj3Skills[0].projectId,
                proj3Skills[0].projectId,
                proj4Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        record2Skills.skillId == [
                proj1Skills[0].skillId,
                proj1Skills[1].skillId,
                proj2Skills[0].skillId,
                proj2Skills[1].skillId,
                proj3Skills[0].skillId,
                proj3Skills[1].skillId,
                proj4Skills[0].skillId,
                proj4Skills[1].skillId,
        ]

        // invitedToOneProject user
        invitedToOneProjectRes.count == 2
        invitedToOneProjectRes.totalCount == 2
        invitedToOneProjectRes.data.quizId == [survey1.quizId, quiz1.quizId]
        invitedToOneProjectRes.data[0].associatedSkills
        def invitedToOneProjRecord1Skills = invitedToOneProjectRes.data[0].associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        invitedToOneProjRecord1Skills.projectId == [
                proj1Skills[0].projectId,
                proj2Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        invitedToOneProjRecord1Skills.skillId == [
                proj1Skills[3].skillId,
                proj2Skills[3].skillId,
                proj4Skills[3].skillId,
        ]

        invitedToAllRes.data[1].associatedSkills
        def invitedToOneProjRecord2Skills = invitedToOneProjectRes.data[1].associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        invitedToOneProjRecord2Skills.projectId == [
                proj1Skills[0].projectId,
                proj1Skills[0].projectId,
                proj2Skills[0].projectId,
                proj2Skills[0].projectId,
                proj4Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        invitedToOneProjRecord2Skills.skillId == [
                proj1Skills[0].skillId,
                proj1Skills[1].skillId,
                proj2Skills[0].skillId,
                proj2Skills[1].skillId,
                proj4Skills[0].skillId,
                proj4Skills[1].skillId,
        ]


        // other user
        otherUserRes.count == 2
        otherUserRes.totalCount == 2
        otherUserRes.data.quizId == [survey1.quizId, quiz1.quizId]
        otherUserRes.data[0].associatedSkills
        def otherUserRecord1Skills = otherUserRes.data[0].associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        otherUserRecord1Skills.projectId == [
                proj2Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        otherUserRecord1Skills.skillId == [
                proj2Skills[3].skillId,
                proj4Skills[3].skillId,
        ]

        otherUserRes.data[1].associatedSkills
        def otherUserRecord2Skills = otherUserRes.data[1].associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        otherUserRecord2Skills.projectId == [
                proj2Skills[0].projectId,
                proj2Skills[0].projectId,
                proj4Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        otherUserRecord2Skills.skillId == [
                proj2Skills[0].skillId,
                proj2Skills[1].skillId,
                proj4Skills[0].skillId,
                proj4Skills[1].skillId,
        ]

    }

    @IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
    def "a project-secret token can complete a linked quiz and view the result without a SkillTree session"() {
        List<SkillsService> users = getRandomUserServices(2)
        SkillsService admin = users[0]
        SkillsService learner = users[1]
        Map quiz = createSimpleQuiz(admin, 1)
        Map publicSkill = createSimpleProject(admin, 1)[0]
        Map privateSkill = createSimpleProject(admin, 2)[0]
        admin.configuredProjectAsInviteOnly(privateSkill.projectId)
        associate(admin, publicSkill, quiz)
        associate(admin, privateSkill, quiz)
        assert learner.wsHelper.rawRequest(HttpMethod.POST, 'logout').statusCode == HttpStatus.OK
        assert learner.wsHelper.rawGet('app/userInfo', [:]).body == 'null'

        when:
        admin.setProxyCredentials(publicSkill.projectId, admin.getClientSecret(publicSkill.projectId))
        String token = admin.wsHelper.getTokenForUser(learner.userName)
        Integer attemptId
        Map completion
        Map attemptDetails
        learner.wsHelper.restTemplateWrapper.authenticationToken = "Bearer ${token}"
        try {
            attemptId = runQuizOrSurvey(learner, 1, 0, false)
            completion = learner.completeQuizAttempt(quiz.quizId, attemptId).body
            attemptDetails = learner.getCurrentUserSingleQuizAttempt(attemptId)
            assert learner.wsHelper.rawGet('api/quizAttempts',
                    [quizNameQuery: '', limit: 10, page: 1, orderBy: 'started', ascending: true]).statusCode == HttpStatus.FORBIDDEN
        } finally {
            learner.wsHelper.restTemplateWrapper.authenticationToken = null
        }
        SkillsService signedInLearner = createService(learner.userName)
        Map history = signedInLearner.getCurrentUserQuizAttempts()

        then:
        completion.passed
        completion.associatedSkillResults*.projectId == [publicSkill.projectId]
        signedInLearner.getSingleSkillSummaryForCurrentUser(publicSkill.projectId, publicSkill.skillId).points == 100
        admin.getSingleSkillSummary(learner.userName, privateSkill.projectId, privateSkill.skillId).points == 0
        history.data*.attemptId == [attemptId]
        history.data[0].associatedSkills*.projectId == [publicSkill.projectId]
        attemptDetails.associatedSkills*.projectId == [publicSkill.projectId]
    }

    @IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
    def "a project-secret quiz submission earns finalized import credit (manual grading: #manualGrading, source access: #sourceAccess)"() {
        List<SkillsService> users = getRandomUserServices(2)
        SkillsService admin = users[0]
        SkillsService learner = users[1]
        Map quiz = QuizDefFactory.createQuiz(1)
        admin.createQuizDef(quiz)
        admin.createQuizQuestionDef(manualGrading ? QuizDefFactory.createTextInputQuestion(1, 1) : QuizDefFactory.createChoiceQuestion(1))

        List<Map> sourceSkills = createSimpleProject(admin, 1)
        Map exportedSkill = sourceSkills[0]
        Map unsharedSkill = sourceSkills[1]
        String sourceProjectId = exportedSkill.projectId
        Map importingProject = createProject(2)
        Map importingSubject = createSubject(2, 1)
        admin.createProjectAndSubjectAndSkills(importingProject, importingSubject, [])
        associate(admin, exportedSkill, quiz)
        associate(admin, unsharedSkill, quiz)
        admin.exportSkillToCatalog(sourceProjectId, exportedSkill.skillId)
        admin.importSkillFromCatalogAndFinalize(importingProject.projectId, importingSubject.subjectId, sourceProjectId, exportedSkill.skillId)
        admin.configuredProjectAsInviteOnly(sourceProjectId)
        if (sourceAccess != 'no') {
            admin.addProjectAdmin(sourceProjectId, learner.userName)
        }
        learner.initializeProjectProgress(importingProject.projectId)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        assert learner.wsHelper.rawRequest(HttpMethod.POST, 'logout').statusCode == HttpStatus.OK
        admin.setProxyCredentials(importingProject.projectId, admin.getClientSecret(importingProject.projectId))
        String token = admin.wsHelper.getTokenForUser(learner.userName)

        when:
        Map attempt
        Integer answerId
        Map completion
        learner.wsHelper.restTemplateWrapper.authenticationToken = "Bearer ${token}"
        try {
            attempt = learner.startQuizAttempt(quiz.quizId, null, [projectId: importingProject.projectId, skillId: exportedSkill.skillId]).body
            answerId = attempt.questions[0].answerOptions[0].id
            learner.reportQuizAnswer(quiz.quizId, attempt.id, answerId, manualGrading ? [answerText: 'Submitted answer'] : [isSelected: true])
            completion = learner.completeQuizAttempt(quiz.quizId, attempt.id).body
        } finally {
            learner.wsHelper.restTemplateWrapper.authenticationToken = null
        }
        if (manualGrading) {
            assert completion.needsGrading
            if (sourceAccess == 'revoked') {
                String userId = admin.getUsername(learner.userName).toLowerCase(Locale.ROOT)
                admin.deleteUserRole(userId, sourceProjectId, RoleName.ROLE_PROJECT_ADMIN.toString())
            }
            admin.gradeAnswer(learner.userName, quiz.quizId, attempt.id, answerId, true, 'Accepted', false, false)
        }
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        SkillsService signedInLearner = createService(learner.userName)

        then:
        manualGrading || completion.passed
        !completion.associatedSkillResults
        signedInLearner.getCurrentUserSingleQuizAttempt(attempt.id).status == PASSED.toString()
        signedInLearner.getSingleSkillSummaryForCurrentUser(importingProject.projectId, exportedSkill.skillId).points == 100
        admin.getSingleSkillSummary(learner.userName, sourceProjectId, unsharedSkill.skillId).points == unsharedSkillPoints
        admin.canAccessProject(sourceProjectId, learner.userName) == (sourceAccess == 'retained')

        where:
        manualGrading | sourceAccess || unsharedSkillPoints
        false         | 'no'         || 0
        false         | 'retained'   || 0
        true          | 'retained'   || 100
        true          | 'revoked'    || 0
    }

    def "grading a quiz checks the learner's current access to invite-only projects"() {
        List<SkillsService> users = getRandomUserServices(3)
        SkillsService admin = users[0]
        SkillsService learnerWithAccess = users[1]
        SkillsService learnerWithRevokedAccess = users[2]
        Map quiz = QuizDefFactory.createQuiz(1)
        admin.createQuizDef(quiz)
        admin.createQuizQuestionDef(QuizDefFactory.createTextInputQuestion(1, 1))
        Map publicSkill = createSimpleProject(admin, 1)[0]
        Map privateSkill = createSimpleProject(admin, 2)[0]
        admin.configuredProjectAsInviteOnly(privateSkill.projectId)
        admin.addProjectAdmin(privateSkill.projectId, learnerWithAccess.userName)
        admin.addProjectAdmin(privateSkill.projectId, learnerWithRevokedAccess.userName)
        associate(admin, publicSkill, quiz)
        associate(admin, privateSkill, quiz)

        List<Map> attempts = [learnerWithAccess, learnerWithRevokedAccess].collect { SkillsService learner ->
            Map attempt = learner.startQuizAttempt(quiz.quizId).body
            Integer answerId = attempt.questions[0].answerOptions[0].id
            learner.reportQuizAnswer(quiz.quizId, attempt.id, answerId, [answerText: 'Submitted answer'])
            assert learner.completeQuizAttempt(quiz.quizId, attempt.id).body.needsGrading
            [userId: learner.userName, attemptId: attempt.id, answerId: answerId]
        }
        String revokedUserId = admin.getUsername(learnerWithRevokedAccess.userName).toLowerCase(Locale.ROOT)
        admin.deleteUserRole(revokedUserId, privateSkill.projectId, RoleName.ROLE_PROJECT_ADMIN.toString())

        when:
        attempts.each { Map attempt ->
            admin.gradeAnswer(attempt.userId, quiz.quizId, attempt.attemptId, attempt.answerId, true, 'Accepted', false, false)
        }

        then:
        learnerWithAccess.getSkillsSummaryForCurrentUser(privateSkill.projectId).points == 100
        admin.getSkillSummary(learnerWithRevokedAccess.userName, privateSkill.projectId).points == 0
        learnerWithRevokedAccess.getSkillsSummaryForCurrentUser(publicSkill.projectId).points == 100
        learnerWithRevokedAccess.getCurrentUserSingleQuizAttempt(attempts[1].attemptId).status == PASSED.toString()
    }

    def "linking a completed quiz only backfills invite-only credit for learners with project access"() {
        List<SkillsService> users = getRandomUserServices(3)
        SkillsService admin = users[0]
        SkillsService learnerWithAccess = users[1]
        SkillsService approver = users[2]
        Map quiz = createSimpleQuiz(admin, 1)
        Map publicSkill = createSimpleProject(admin, 1)[0]
        Map privateSkill = createSimpleProject(admin, 2)[0]
        admin.configuredProjectAsInviteOnly(privateSkill.projectId)
        admin.addProjectAdmin(privateSkill.projectId, learnerWithAccess.userName)
        admin.addUserRole(approver.userName, privateSkill.projectId, RoleName.ROLE_PROJECT_APPROVER.toString())
        Integer authorizedAttemptId = runQuizOrSurvey(learnerWithAccess, 1, 0, false)
        Integer approverAttemptId = runQuizOrSurvey(approver, 1, 0, false)
        Map authorizedCompletion = learnerWithAccess.completeQuizAttempt(quiz.quizId, authorizedAttemptId).body
        Map approverCompletion = approver.completeQuizAttempt(quiz.quizId, approverAttemptId).body
        assert authorizedCompletion.passed && approverCompletion.passed

        when:
        associate(admin, publicSkill, quiz)
        associate(admin, privateSkill, quiz)

        then:
        learnerWithAccess.getSkillsSummaryForCurrentUser(privateSkill.projectId).points == 100
        admin.getSkillSummary(approver.userName, privateSkill.projectId).points == 0
        approver.getSkillsSummaryForCurrentUser(publicSkill.projectId).points == 100

        and:
        Integer skillRefId = skillDefRepo.findByProjectIdAndSkillIdAndType(privateSkill.projectId, privateSkill.skillId, SkillDef.ContainerType.Skill).id
        String approverId = admin.getUsername(approver.userName).toLowerCase(Locale.ROOT)
        Date completionDay = StartDateUtil.computeStartDate(Date.from(Instant.parse(approverCompletion.completed)), EventType.DAILY)
        userPerformedSkillRepo.findSkillEventIds(approverId, [skillRefId]).isEmpty()
        userEventsRepo.findByUserIdAndSkillRefIdAndEventTimeAndEventType(approverId, skillRefId, completionDay, EventType.DAILY) == null
        userAchievedRepo.findAllByUserIdAndProjectIdAndSkillId(approverId, privateSkill.projectId, privateSkill.skillId).isEmpty()
    }

    @IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
    def "a learner-session token awards shared quiz credit only in projects the learner can access"() {
        List<SkillsService> users = getRandomUserServices(3)
        SkillsService admin = users[0]
        SkillsService member = users[1]
        SkillsService nonMember = users[2]
        Map quiz = createSimpleQuiz(admin, 1)
        Map publicSkill = createSimpleProject(admin, 1)[0]
        Map privateSkill = createSimpleProject(admin, 2)[0]
        admin.configuredProjectAsInviteOnly(privateSkill.projectId)
        String inviteEmail = 'shared-quiz-invite@email.foo'
        admin.inviteUsersToProject(privateSkill.projectId, [validityDuration: 'PT5M', recipients: [inviteEmail]])
        WaitFor.wait { EmailUtils.getEmails(greenMail).any { it.recipients.contains(inviteEmail) } }
        EmailUtils.EmailRes invite = EmailUtils.getEmails(greenMail).find { it.recipients.contains(inviteEmail) }
        member.joinProject(privateSkill.projectId, extractInviteFromEmail(invite.html))
        associate(admin, publicSkill, quiz)
        associate(admin, privateSkill, quiz)

        when:
        List<Map> runs = [member, nonMember].collect { SkillsService learner ->
            ResponseEntity<String> tokenResponse = learner.wsHelper.rawGet("api/projects/${publicSkill.projectId}/token", [:])
            assert tokenResponse.statusCode == HttpStatus.OK
            String token = new JsonSlurper().parseText(tokenResponse.body).access_token
            learner.wsHelper.restTemplateWrapper.authenticationToken = "Bearer ${token}"
            try {
                Integer attemptId = runQuizOrSurvey(learner, 1, 0, false)
                Map completion = learner.completeQuizAttempt(quiz.quizId, attemptId).body
                Map attemptDetails = learner.getCurrentUserSingleQuizAttempt(attemptId)
                return [completion: completion, attemptDetails: attemptDetails]
            } finally {
                learner.wsHelper.restTemplateWrapper.authenticationToken = null
            }
        }

        then:
        Map memberRun = runs[0]
        Map nonMemberRun = runs[1]
        List<String> memberProjects = [publicSkill.projectId, privateSkill.projectId].sort()
        List<String> nonMemberProjects = [publicSkill.projectId]
        memberRun.completion.passed
        nonMemberRun.completion.passed
        memberRun.completion.associatedSkillResults*.projectId.sort() == memberProjects
        nonMemberRun.completion.associatedSkillResults*.projectId == nonMemberProjects
        memberRun.attemptDetails.associatedSkills*.projectId.sort() == memberProjects
        nonMemberRun.attemptDetails.associatedSkills*.projectId == nonMemberProjects
        member.getSingleSkillSummaryForCurrentUser(publicSkill.projectId, publicSkill.skillId).points == 100
        member.getSingleSkillSummaryForCurrentUser(privateSkill.projectId, privateSkill.skillId).points == 100
        nonMember.getSingleSkillSummaryForCurrentUser(publicSkill.projectId, publicSkill.skillId).points == 100
        admin.getSingleSkillSummary(nonMember.userName, privateSkill.projectId, privateSkill.skillId).points == 0
    }

    def "get quiz attempts - invite-only project skills and community protected skills are not returned for unauthorized users"() {
        SkillsService rootSkillsService = createRootSkillService()

        List<SkillsService> allUsers = getRandomUserServices(6)
        SkillsService admin = allUsers[0]
        rootSkillsService.saveUserTag(admin.userName, 'dragons', ['DivineDragon'])
        SkillsService invitedToAllProjectsAndDragon = allUsers[1]
        rootSkillsService.saveUserTag(invitedToAllProjectsAndDragon.userName, 'dragons', ['DivineDragon'])

        SkillsService invitedToOneProjectAndDragon = allUsers[2]
        rootSkillsService.saveUserTag(invitedToOneProjectAndDragon.userName, 'dragons', ['DivineDragon'])

        SkillsService dragonUser = allUsers[3]
        rootSkillsService.saveUserTag(dragonUser.userName, 'dragons', ['DivineDragon'])

        SkillsService invitedToOne = allUsers[4]

        SkillsService otherUser = allUsers[5]

        def survey1 = createSimpleSurvey(admin, 1)
        def quiz1 = createSimpleQuiz(admin, 2)

        def proj1Skills = createSimpleProject(admin, 1, true)
        admin.changeSetting(proj1Skills[0].projectId, Settings.INVITE_ONLY_PROJECT.settingName,
                [projectId: proj1Skills[0].projectId, setting: Settings.INVITE_ONLY_PROJECT.settingName, value: "true"])
        def proj2Skills = createSimpleProject(admin, 2, true)
        def proj3Skills = createSimpleProject(admin, 3)
        admin.changeSetting(proj3Skills[0].projectId, Settings.INVITE_ONLY_PROJECT.settingName,
                [projectId: proj3Skills[0].projectId, setting: Settings.INVITE_ONLY_PROJECT.settingName, value: "true"])
        def proj4Skills = createSimpleProject(admin, 4)

        List<String> inviteEmails = (1..5).collect { "invite${it}@email.foo".toString() }
        admin.inviteUsersToProject(proj1Skills[0].projectId, [validityDuration: "PT5M", recipients: [inviteEmails[0]]])
        admin.inviteUsersToProject(proj1Skills[0].projectId, [validityDuration: "PT5M", recipients: [inviteEmails[1]]])
        admin.inviteUsersToProject(proj1Skills[0].projectId, [validityDuration: "PT5M", recipients: [inviteEmails[2]]])
        admin.inviteUsersToProject(proj3Skills[0].projectId, [validityDuration: "PT5M", recipients: [inviteEmails[3]]])
        admin.inviteUsersToProject(proj3Skills[0].projectId, [validityDuration: "PT5M", recipients: [inviteEmails[4]]])

        WaitFor.wait { greenMail.getReceivedMessages().length >= inviteEmails.size()
                && EmailUtils.getEmails(greenMail).collect { it.recipients }.flatten().containsAll(inviteEmails)
        }
        List<EmailUtils.EmailRes> emails = EmailUtils.getEmails(greenMail)
        List invites = inviteEmails.collect {String inviteEmail ->
            EmailUtils.EmailRes invite1EmailRes = emails.find { it.recipients.contains(inviteEmail) }
                             return extractInviteFromEmail(invite1EmailRes.html)
        }
        invitedToAllProjectsAndDragon.joinProject(proj1Skills[0].projectId, invites[0])
        invitedToAllProjectsAndDragon.joinProject(proj3Skills[0].projectId, invites[3])
        invitedToOneProjectAndDragon.joinProject(proj1Skills[0].projectId, invites[1])
        invitedToOne.joinProject(proj3Skills[0].projectId, invites[4])

        associate(admin, proj1Skills[0], quiz1)
        associate(admin, proj1Skills[1], quiz1)
        associate(admin, proj2Skills[0], quiz1)
        associate(admin, proj2Skills[1], quiz1)
        associate(admin, proj3Skills[0], quiz1)
        associate(admin, proj3Skills[1], quiz1)
        associate(admin, proj4Skills[0], quiz1)
        associate(admin, proj4Skills[1], quiz1)

        associate(admin, proj1Skills[3], survey1)
        associate(admin, proj2Skills[3], survey1)
        associate(admin, proj3Skills[3], survey1)
        associate(admin, proj4Skills[3], survey1)

        runQuizOrSurvey(invitedToAllProjectsAndDragon, 1)
        runQuizOrSurvey(invitedToAllProjectsAndDragon, 2)

        runQuizOrSurvey(invitedToOneProjectAndDragon, 1)
        runQuizOrSurvey(invitedToOneProjectAndDragon, 2)

        runQuizOrSurvey(dragonUser, 1)
        runQuizOrSurvey(dragonUser, 2)

        runQuizOrSurvey(invitedToOne, 1)
        runQuizOrSurvey(invitedToOne, 2)

        runQuizOrSurvey(otherUser, 1)
        runQuizOrSurvey(otherUser, 2)

        when:
        def invitedToAllAndDragonRes = invitedToAllProjectsAndDragon.getCurrentUserQuizAttempts()
        def invitedToOneProjectAndDragonRes = invitedToOneProjectAndDragon.getCurrentUserQuizAttempts()
        def dragonUserRes = dragonUser.getCurrentUserQuizAttempts()
        def invitedToOneRes = invitedToOne.getCurrentUserQuizAttempts()
        def otherUserRes = otherUser.getCurrentUserQuizAttempts()
        then:
        invitedToAllAndDragonRes.count == 2
        invitedToAllAndDragonRes.totalCount == 2
        invitedToAllAndDragonRes.data.quizId == [survey1.quizId, quiz1.quizId]
        invitedToAllAndDragonRes.data[0].associatedSkills
        def record1Skills = invitedToAllAndDragonRes.data[0].associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        record1Skills.projectId == [
                proj1Skills[0].projectId,
                proj2Skills[0].projectId,
                proj3Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        record1Skills.skillId == [
                proj1Skills[3].skillId,
                proj2Skills[3].skillId,
                proj3Skills[3].skillId,
                proj4Skills[3].skillId,
        ]

        invitedToAllAndDragonRes.data[1].associatedSkills
        def record2Skills = invitedToAllAndDragonRes.data[1].associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        record2Skills.projectId == [
                proj1Skills[0].projectId,
                proj1Skills[0].projectId,
                proj2Skills[0].projectId,
                proj2Skills[0].projectId,
                proj3Skills[0].projectId,
                proj3Skills[0].projectId,
                proj4Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        record2Skills.skillId == [
                proj1Skills[0].skillId,
                proj1Skills[1].skillId,
                proj2Skills[0].skillId,
                proj2Skills[1].skillId,
                proj3Skills[0].skillId,
                proj3Skills[1].skillId,
                proj4Skills[0].skillId,
                proj4Skills[1].skillId,
        ]

        // invitedToOneProjectAndDragonRes user
        invitedToOneProjectAndDragonRes.count == 2
        invitedToOneProjectAndDragonRes.totalCount == 2
        invitedToOneProjectAndDragonRes.data.quizId == [survey1.quizId, quiz1.quizId]
        invitedToOneProjectAndDragonRes.data[0].associatedSkills
        def invitedToOneProjRecord1Skills = invitedToOneProjectAndDragonRes.data[0].associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        invitedToOneProjRecord1Skills.projectId == [
                proj1Skills[0].projectId,
                proj2Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        invitedToOneProjRecord1Skills.skillId == [
                proj1Skills[3].skillId,
                proj2Skills[3].skillId,
                proj4Skills[3].skillId,
        ]

        invitedToAllAndDragonRes.data[1].associatedSkills
        def invitedToOneProjRecord2Skills = invitedToOneProjectAndDragonRes.data[1].associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        invitedToOneProjRecord2Skills.projectId == [
                proj1Skills[0].projectId,
                proj1Skills[0].projectId,
                proj2Skills[0].projectId,
                proj2Skills[0].projectId,
                proj4Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        invitedToOneProjRecord2Skills.skillId == [
                proj1Skills[0].skillId,
                proj1Skills[1].skillId,
                proj2Skills[0].skillId,
                proj2Skills[1].skillId,
                proj4Skills[0].skillId,
                proj4Skills[1].skillId,
        ]

        // dragon user
        dragonUserRes.count == 2
        dragonUserRes.totalCount == 2
        dragonUserRes.data.quizId == [survey1.quizId, quiz1.quizId]
        dragonUserRes.data[0].associatedSkills
        def dragonUserResRecord1Skills = dragonUserRes.data[0].associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        dragonUserResRecord1Skills.projectId == [
                proj2Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        dragonUserResRecord1Skills.skillId == [
                proj2Skills[3].skillId,
                proj4Skills[3].skillId,
        ]

        dragonUserRes.data[1].associatedSkills
        def dragonUserResRecord2Skills = dragonUserRes.data[1].associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        dragonUserResRecord2Skills.projectId == [
                proj2Skills[0].projectId,
                proj2Skills[0].projectId,
                proj4Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        dragonUserResRecord2Skills.skillId == [
                proj2Skills[0].skillId,
                proj2Skills[1].skillId,
                proj4Skills[0].skillId,
                proj4Skills[1].skillId,
        ]

        // invitedToOneRes user
        invitedToOneRes.count == 2
        invitedToOneRes.totalCount == 2
        invitedToOneRes.data.quizId == [survey1.quizId, quiz1.quizId]
        invitedToOneRes.data[0].associatedSkills
        def invitedToOneResRecord1Skills = invitedToOneRes.data[0].associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        invitedToOneResRecord1Skills.projectId == [
                proj3Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        invitedToOneResRecord1Skills.skillId == [
                proj3Skills[3].skillId,
                proj4Skills[3].skillId,
        ]

        invitedToOneRes.data[1].associatedSkills
        def invitedToOneResRecord2Skills = invitedToOneRes.data[1].associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        invitedToOneResRecord2Skills.projectId == [
                proj3Skills[0].projectId,
                proj3Skills[0].projectId,
                proj4Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        invitedToOneResRecord2Skills.skillId == [
                proj3Skills[0].skillId,
                proj3Skills[1].skillId,
                proj4Skills[0].skillId,
                proj4Skills[1].skillId,
        ]

        // other user
        otherUserRes.count == 2
        otherUserRes.totalCount == 2
        otherUserRes.data.quizId == [survey1.quizId, quiz1.quizId]
        otherUserRes.data[0].associatedSkills
        def otherUserRecord1Skills = otherUserRes.data[0].associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        otherUserRecord1Skills.projectId == [
                proj4Skills[0].projectId,
        ]
        otherUserRecord1Skills.skillId == [
                proj4Skills[3].skillId,
        ]

        otherUserRes.data[1].associatedSkills
        def otherUserRecord2Skills = otherUserRes.data[1].associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        otherUserRecord2Skills.projectId == [
                proj4Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        otherUserRecord2Skills.skillId == [
                proj4Skills[0].skillId,
                proj4Skills[1].skillId,
        ]

    }

    def "get current user single attempt - multiple associated skills"() {
        List<SkillsService> allUsers = getRandomUserServices(5)
        List<SkillsService> admins = allUsers[0..1]
        List<SkillsService> users = allUsers[2..4]

        def survey1 = createSimpleSurvey(admins[0], 1)
        def quiz1 = createSimpleQuiz(admins[0], 2)

        def proj1Skills = createSimpleProject(admins[0], 1)
        def proj2Skills = createSimpleProject(admins[0], 2)
        def proj3Skills = createSimpleProject(admins[0], 3)

        associate(admins[0], proj1Skills[0], quiz1)
        associate(admins[0], proj1Skills[6], quiz1)
        associate(admins[0], proj2Skills[3], quiz1)

        associate(admins[0], proj3Skills[2], survey1)
        associate(admins[0], proj3Skills[3], survey1)
        associate(admins[0], proj3Skills[9], survey1)
        associate(admins[0], proj2Skills[0], survey1)

        def user1Attempt1Id = runQuizOrSurvey(users[0], 1)
        def user1Attempt2Id = runQuizOrSurvey(users[0], 2)
        def user1Attempt3Id = runQuizOrSurvey(users[0], 2, 1 )

        def user2Attempt1Id = runQuizOrSurvey(users[1], 2, 1)

        when:
        def user1Attempt1Res = users[0].getCurrentUserSingleQuizAttempt(user1Attempt1Id)
        def user1Attempt2Res = users[0].getCurrentUserSingleQuizAttempt(user1Attempt2Id)
        def user1Attempt3Res = users[0].getCurrentUserSingleQuizAttempt(user1Attempt3Id)
        def user2Attempt1Res = users[1].getCurrentUserSingleQuizAttempt(user2Attempt1Id)
        then:
        user1Attempt1Res.associatedSkills
        def user1Atttemp1Skills = user1Attempt1Res.associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        user1Atttemp1Skills.projectId == [proj2Skills[0].projectId, proj3Skills[0].projectId, proj3Skills[0].projectId, proj3Skills[0].projectId]
        user1Atttemp1Skills.subjectId == [getSubjectId(1), getSubjectId(1), getSubjectId(1), getSubjectId(2)]
        user1Atttemp1Skills.projectName == [getDefaultProjName(2), getDefaultProjName(3), getDefaultProjName(3), getDefaultProjName(3)]
        user1Atttemp1Skills.skillId == [proj2Skills[0].skillId, proj3Skills[2].skillId, proj3Skills[3].skillId, proj3Skills[9].skillId]
        user1Atttemp1Skills.skillName == [proj2Skills[0].name, proj3Skills[2].name, proj3Skills[3].name, proj3Skills[9].name]

        user1Attempt2Res.associatedSkills
        def user1Attempt2Skills = user1Attempt2Res.associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        user1Attempt2Skills.projectId == [proj1Skills[0].projectId, proj1Skills[0].projectId, proj2Skills[0].projectId]
        user1Attempt2Skills.projectName == [getDefaultProjName(1), getDefaultProjName(1), getDefaultProjName(2)]
        user1Attempt2Skills.subjectId == [getSubjectId(1), getSubjectId(2), getSubjectId(1)]
        user1Attempt2Skills.skillId == [proj1Skills[0].skillId, proj1Skills[6].skillId, proj1Skills[3].skillId]
        user1Attempt2Skills.skillName == [proj1Skills[0].name, proj1Skills[6].name, proj1Skills[3].name]

        def user1Attempt3Skills = user1Attempt3Res.associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        user1Attempt3Skills.projectId == [proj1Skills[0].projectId, proj1Skills[0].projectId, proj2Skills[0].projectId]
        user1Attempt3Skills.projectName == [getDefaultProjName(1), getDefaultProjName(1), getDefaultProjName(2)]
        user1Attempt3Skills.subjectId == [getSubjectId(1), getSubjectId(2), getSubjectId(1)]
        user1Attempt3Skills.skillId == [proj1Skills[0].skillId, proj1Skills[6].skillId, proj1Skills[3].skillId]
        user1Attempt3Skills.skillName == [proj1Skills[0].name, proj1Skills[6].name, proj1Skills[3].name]

        // user 1
        user2Attempt1Res.associatedSkills
        def user2Attemp1Skills = user2Attempt1Res.associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        user2Attemp1Skills.projectId == [proj1Skills[0].projectId, proj1Skills[0].projectId, proj2Skills[0].projectId]
        user2Attemp1Skills.subjectId == [getSubjectId(1), getSubjectId(2), getSubjectId(1)]
        user2Attemp1Skills.projectName == [getDefaultProjName(1), getDefaultProjName(1), getDefaultProjName(2)]
        user2Attemp1Skills.skillId == [proj1Skills[0].skillId, proj1Skills[6].skillId, proj2Skills[3].skillId]
        user2Attemp1Skills.skillName == [proj1Skills[0].name, proj1Skills[6].name, proj2Skills[3].name]
    }

    def "get current user single attempt - community protected skills are not returned for non-community users"() {
        SkillsService rootSkillsService = createRootSkillService()

        List<SkillsService> allUsers = getRandomUserServices(3)
        SkillsService admin = allUsers[0]
        rootSkillsService.saveUserTag(admin.userName, 'dragons', ['DivineDragon'])
        SkillsService dragonUser = allUsers[1]
        SkillsService otherUser = allUsers[2]
        rootSkillsService.saveUserTag(dragonUser.userName, 'dragons', ['DivineDragon'])

        def survey1 = createSimpleSurvey(admin, 1)
        def quiz1 = createSimpleQuiz(admin, 2)

        def proj1Skills = createSimpleProject(admin, 1, true)
        def proj2Skills = createSimpleProject(admin, 2)
        def proj3Skills = createSimpleProject(admin, 3, true)
        def proj4Skills = createSimpleProject(admin, 4)

        associate(admin, proj1Skills[0], quiz1)
        associate(admin, proj1Skills[1], quiz1)
        associate(admin, proj2Skills[0], quiz1)
        associate(admin, proj2Skills[1], quiz1)
        associate(admin, proj3Skills[0], quiz1)
        associate(admin, proj3Skills[1], quiz1)
        associate(admin, proj4Skills[0], quiz1)
        associate(admin, proj4Skills[1], quiz1)

        associate(admin, proj1Skills[3], survey1)
        associate(admin, proj2Skills[3], survey1)
        associate(admin, proj3Skills[3], survey1)
        associate(admin, proj4Skills[3], survey1)

        def dragonUserAttempt1Id = runQuizOrSurvey(dragonUser, 1)
        def dragonUserAttempt2Id = runQuizOrSurvey(dragonUser, 2)

        def otherUserAttempt1Id = runQuizOrSurvey(otherUser, 1)
        def otherUserAttempt2Id = runQuizOrSurvey(otherUser, 2)

        when:
        def dragonUserAttempt1Res = dragonUser.getCurrentUserSingleQuizAttempt(dragonUserAttempt1Id)
        def dragonUserAttempt2Res = dragonUser.getCurrentUserSingleQuizAttempt(dragonUserAttempt2Id)
        def otherUserAttempt1Res = otherUser.getCurrentUserSingleQuizAttempt(otherUserAttempt1Id)
        def otherUserAttempt2Res = otherUser.getCurrentUserSingleQuizAttempt(otherUserAttempt2Id)

        then:
        def record1Skills = dragonUserAttempt1Res.associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        record1Skills.projectId == [
                proj1Skills[0].projectId,
                proj2Skills[0].projectId,
                proj3Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        record1Skills.skillId == [
                proj1Skills[3].skillId,
                proj2Skills[3].skillId,
                proj3Skills[3].skillId,
                proj4Skills[3].skillId,
        ]

        dragonUserAttempt2Res.associatedSkills
        def record2Skills = dragonUserAttempt2Res.associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        record2Skills.projectId == [
                proj1Skills[0].projectId,
                proj1Skills[0].projectId,
                proj2Skills[0].projectId,
                proj2Skills[0].projectId,
                proj3Skills[0].projectId,
                proj3Skills[0].projectId,
                proj4Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        record2Skills.skillId == [
                proj1Skills[0].skillId,
                proj1Skills[1].skillId,
                proj2Skills[0].skillId,
                proj2Skills[1].skillId,
                proj3Skills[0].skillId,
                proj3Skills[1].skillId,
                proj4Skills[0].skillId,
                proj4Skills[1].skillId,
        ]

        // other user
        def otherUserRecord1Skills = otherUserAttempt1Res.associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        otherUserRecord1Skills.projectId == [
                proj2Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        otherUserRecord1Skills.skillId == [
                proj2Skills[3].skillId,
                proj4Skills[3].skillId,
        ]

        def otherUserRecord2Skills = otherUserAttempt2Res.associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        otherUserRecord2Skills.projectId == [
                proj2Skills[0].projectId,
                proj2Skills[0].projectId,
                proj4Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        otherUserRecord2Skills.skillId == [
                proj2Skills[0].skillId,
                proj2Skills[1].skillId,
                proj4Skills[0].skillId,
                proj4Skills[1].skillId,
        ]

    }

    def "get current user single attempt - invite-only project skills are not returned for unauthorized users"() {
        SkillsService rootSkillsService = createRootSkillService()

        List<SkillsService> allUsers = getRandomUserServices(4)
        SkillsService admin = allUsers[0]
        SkillsService invitedToAllProjects = allUsers[1]
        SkillsService invitedToOneProject = allUsers[2]
        SkillsService otherUser = allUsers[3]

        def survey1 = createSimpleSurvey(admin, 1)
        def quiz1 = createSimpleQuiz(admin, 2)

        def proj1Skills = createSimpleProject(admin, 1)
        admin.changeSetting(proj1Skills[0].projectId, Settings.INVITE_ONLY_PROJECT.settingName,
                [projectId: proj1Skills[0].projectId, setting: Settings.INVITE_ONLY_PROJECT.settingName, value: "true"])
        def proj2Skills = createSimpleProject(admin, 2)
        def proj3Skills = createSimpleProject(admin, 3)
        admin.changeSetting(proj3Skills[0].projectId, Settings.INVITE_ONLY_PROJECT.settingName,
                [projectId: proj3Skills[0].projectId, setting: Settings.INVITE_ONLY_PROJECT.settingName, value: "true"])
        def proj4Skills = createSimpleProject(admin, 4)

        String invite1Email = 'invite1@email.foo'
        String invite2Email = 'invite2@email.foo'
        String invite3Email = 'invite3@email.foo'
        admin.inviteUsersToProject(proj1Skills[0].projectId, [validityDuration: "PT5M", recipients: [invite1Email]])
        admin.inviteUsersToProject(proj3Skills[0].projectId, [validityDuration: "PT5M", recipients: [invite2Email]])
        admin.inviteUsersToProject(proj1Skills[0].projectId, [validityDuration: "PT5M", recipients: [invite3Email]])

        WaitFor.wait { greenMail.getReceivedMessages().length > 2
                && EmailUtils.getEmails(greenMail).find { it.recipients.contains(invite1Email) }
                && EmailUtils.getEmails(greenMail).find { it.recipients.contains(invite2Email) }
                && EmailUtils.getEmails(greenMail).find { it.recipients.contains(invite3Email) }
        }
        List<EmailUtils.EmailRes> emails = EmailUtils.getEmails(greenMail)
        EmailUtils.EmailRes invite1EmailRes = emails.find { it.recipients.contains(invite1Email) }
        EmailUtils.EmailRes invite2EmailRes = emails.find { it.recipients.contains(invite2Email) }
        EmailUtils.EmailRes invite3EmailRes = emails.find { it.recipients.contains(invite3Email) }
        def invite1 = extractInviteFromEmail(invite1EmailRes.html)
        def invite2 = extractInviteFromEmail(invite2EmailRes.html)
        def invite3 = extractInviteFromEmail(invite3EmailRes.html)
        invitedToAllProjects.joinProject(proj1Skills[0].projectId, invite1)
        invitedToAllProjects.joinProject(proj3Skills[0].projectId, invite2)
        invitedToOneProject.joinProject(proj1Skills[0].projectId, invite3)

        associate(admin, proj1Skills[0], quiz1)
        associate(admin, proj1Skills[1], quiz1)
        associate(admin, proj2Skills[0], quiz1)
        associate(admin, proj2Skills[1], quiz1)
        associate(admin, proj3Skills[0], quiz1)
        associate(admin, proj3Skills[1], quiz1)
        associate(admin, proj4Skills[0], quiz1)
        associate(admin, proj4Skills[1], quiz1)

        associate(admin, proj1Skills[3], survey1)
        associate(admin, proj2Skills[3], survey1)
        associate(admin, proj3Skills[3], survey1)
        associate(admin, proj4Skills[3], survey1)

        def invitedToAllProjectsAttempt1Id = runQuizOrSurvey(invitedToAllProjects, 1)
        def invitedToAllProjectsAttempt2Id = runQuizOrSurvey(invitedToAllProjects, 2)

        def invitedToOneProjectAttempt1Id = runQuizOrSurvey(invitedToOneProject, 1)
        def invitedToOneProjectAttempt2Id = runQuizOrSurvey(invitedToOneProject, 2)

        def otherUserAttempt1Id = runQuizOrSurvey(otherUser, 1)
        def otherUserAttempt2Id = runQuizOrSurvey(otherUser, 2)

        when:
        def invitedToAllProjectsAttempt1Res = invitedToAllProjects.getCurrentUserSingleQuizAttempt(invitedToAllProjectsAttempt1Id)
        def invitedToAllProjectsAttempt2Res = invitedToAllProjects.getCurrentUserSingleQuizAttempt(invitedToAllProjectsAttempt2Id)
        def invitedToOneProjectAttempt1Res = invitedToOneProject.getCurrentUserSingleQuizAttempt(invitedToOneProjectAttempt1Id)
        def invitedToOneProjectAttempt2Res = invitedToOneProject.getCurrentUserSingleQuizAttempt(invitedToOneProjectAttempt2Id)
        def otherUserAttempt1Res = otherUser.getCurrentUserSingleQuizAttempt(otherUserAttempt1Id)
        def otherUserAttempt2Res = otherUser.getCurrentUserSingleQuizAttempt(otherUserAttempt2Id)

        def invitedToAllRes = invitedToAllProjects.getCurrentUserQuizAttempts()
        def invitedToOneProjectRes = invitedToOneProject.getCurrentUserQuizAttempts()
        def otherUserRes = otherUser.getCurrentUserQuizAttempts()
        then:
        def record1Skills = invitedToAllProjectsAttempt1Res.associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        record1Skills.projectId == [
                proj1Skills[0].projectId,
                proj2Skills[0].projectId,
                proj3Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        record1Skills.skillId == [
                proj1Skills[3].skillId,
                proj2Skills[3].skillId,
                proj3Skills[3].skillId,
                proj4Skills[3].skillId,
        ]

        def record2Skills = invitedToAllProjectsAttempt2Res.associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        record2Skills.projectId == [
                proj1Skills[0].projectId,
                proj1Skills[0].projectId,
                proj2Skills[0].projectId,
                proj2Skills[0].projectId,
                proj3Skills[0].projectId,
                proj3Skills[0].projectId,
                proj4Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        record2Skills.skillId == [
                proj1Skills[0].skillId,
                proj1Skills[1].skillId,
                proj2Skills[0].skillId,
                proj2Skills[1].skillId,
                proj3Skills[0].skillId,
                proj3Skills[1].skillId,
                proj4Skills[0].skillId,
                proj4Skills[1].skillId,
        ]

        // invitedToOneProject user
        def invitedToOneProjRecord1Skills = invitedToOneProjectAttempt1Res.associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        invitedToOneProjRecord1Skills.projectId == [
                proj1Skills[0].projectId,
                proj2Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        invitedToOneProjRecord1Skills.skillId == [
                proj1Skills[3].skillId,
                proj2Skills[3].skillId,
                proj4Skills[3].skillId,
        ]

        def invitedToOneProjRecord2Skills = invitedToOneProjectAttempt2Res.associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        invitedToOneProjRecord2Skills.projectId == [
                proj1Skills[0].projectId,
                proj1Skills[0].projectId,
                proj2Skills[0].projectId,
                proj2Skills[0].projectId,
                proj4Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        invitedToOneProjRecord2Skills.skillId == [
                proj1Skills[0].skillId,
                proj1Skills[1].skillId,
                proj2Skills[0].skillId,
                proj2Skills[1].skillId,
                proj4Skills[0].skillId,
                proj4Skills[1].skillId,
        ]


        // other user
        def otherUserRecord1Skills = otherUserAttempt1Res.associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        otherUserRecord1Skills.projectId == [
                proj2Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        otherUserRecord1Skills.skillId == [
                proj2Skills[3].skillId,
                proj4Skills[3].skillId,
        ]

        def otherUserRecord2Skills = otherUserAttempt2Res.associatedSkills.sort { "${it.projectId}-${it.skillId}" }
        otherUserRecord2Skills.projectId == [
                proj2Skills[0].projectId,
                proj2Skills[0].projectId,
                proj4Skills[0].projectId,
                proj4Skills[0].projectId,
        ]
        otherUserRecord2Skills.skillId == [
                proj2Skills[0].skillId,
                proj2Skills[1].skillId,
                proj4Skills[0].skillId,
                proj4Skills[1].skillId,
        ]

    }
}


