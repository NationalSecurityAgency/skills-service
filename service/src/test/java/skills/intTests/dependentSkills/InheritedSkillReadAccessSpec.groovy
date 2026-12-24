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
package skills.intTests.dependentSkills

import groovy.json.JsonSlurper
import org.springframework.core.io.ClassPathResource
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.QuizDefFactory
import skills.intTests.utils.SkillsFactory
import skills.intTests.utils.SkillsService
import skills.storage.model.SkillDef
import spock.lang.IgnoreIf

class InheritedSkillReadAccessSpec extends DefaultIntSpec {

    def "inherited approval content excludes learner records for a viewing administrator and learner"() {
        Map fixture = createFixture(SkillDef.SelfReportingType.Approval)
        SkillsService owner = fixture.sourceOwner
        SkillsService learner = fixture.learner
        String privateRequest = 'Private source learner request'
        String privateFeedback = 'Private source reviewer feedback'
        owner.addSkill(fixture.sourceSkill, learner.userName, new Date(), privateRequest)
        Integer approvalId = owner.getApprovals(fixture.source.projectId, 10, 1, 'requestedOn', false).data.first().id
        owner.rejectSkillApprovals(fixture.source.projectId, [approvalId], privateFeedback)

        when:
        Map nativeSummary = owner.getSingleSkillSummary(learner.userName, fixture.source.projectId, fixture.sourceSkill.skillId)
        Map preview = skillsService.wsHelper.apiGet(summaryPath(fixture), [userId: learner.getUsername(learner.userName), idType: 'ID'])
        Map own = learner.wsHelper.apiGet(summaryPath(fixture))

        then:
        nativeSummary.selfReporting.message == privateFeedback
        nativeSummary.selfReporting.approvalId == approvalId
        nativeSummary.approvalHistory
        [preview, own].every { Map summary ->
            summary.skill == fixture.sourceSkill.name && summary.readOnly &&
                    !summary.selfReporting.enabled && !summary.selfReporting.message && !summary.selfReporting.approvalId &&
                    !summary.selfReporting.approvedBy && !summary.selfReporting.quizAttemptId && !summary.approvalHistory &&
                    !summary.toString().contains(privateRequest) && !summary.toString().contains(privateFeedback)
        }
    }

    @IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
    def "project-scoped proxy tokens cannot obtain inherited approval records"() {
        Map fixture = createFixture(SkillDef.SelfReportingType.Approval)
        SkillsService owner = fixture.sourceOwner
        SkillsService learner = fixture.learner
        owner.addSkill(fixture.sourceSkill, learner.userName, new Date(), 'Secret source approval request')
        skillsService.setProxyCredentials(fixture.view.projectId, skillsService.getClientSecret(fixture.view.projectId))
        String token = skillsService.wsHelper.getTokenForUser(learner.userName)

        when:
        ResponseEntity<String> response = bearerGet(token, "api${summaryPath(fixture)}")

        then:
        response.statusCode == HttpStatus.OK
        Map summary = new JsonSlurper().parseText(response.body) as Map
        summary.readOnly
        !summary.approvalHistory
        !summary.selfReporting.approvalId
        !summary.selfReporting.message
        !response.body.contains('Secret source approval request')
    }

    @IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
    def "project-scoped proxy tokens receive learner progress for their own project and directly shared prerequisites"() {
        Map fixture = createFixture()
        SkillsService learner = fixture.learner
        String viewingProjectId = fixture.view.projectId
        skillsService.addSkill(fixture.viewSkill, learner.userName, new Date())
        fixture.sourceOwner.addSkill(fixture.sourceSkill, learner.userName, new Date())
        skillsService.setProxyCredentials(viewingProjectId, skillsService.getClientSecret(viewingProjectId))
        String token = skillsService.wsHelper.getTokenForUser(learner.userName)

        when:
        Map ownSourceSummary = learner.wsHelper.apiGet(summaryPath(fixture))
        ResponseEntity<String> sourceResponse = bearerGet(token, "api${summaryPath(fixture)}")
        ResponseEntity<String> localResponse = bearerGet(token, "api/projects/${viewingProjectId}/skills/${fixture.viewSkill.skillId}/summary")

        then:
        ownSourceSummary.points == 100
        ownSourceSummary.todaysPoints == 100
        ownSourceSummary.achievedOn
        sourceResponse.statusCode == HttpStatus.OK
        Map inherited = new JsonSlurper().parseText(sourceResponse.body) as Map
        inherited.skill == fixture.sourceSkill.name
        inherited.readOnly
        inherited.points == null
        inherited.todaysPoints == null
        inherited.achievedOn == null
        localResponse.statusCode == HttpStatus.OK
        Map local = new JsonSlurper().parseText(localResponse.body) as Map
        local.points == 100
        local.todaysPoints == 100
        local.achievedOn

        when:
        fixture.sourceOwner.shareSkill(fixture.source.projectId, fixture.sourceSkill.skillId, viewingProjectId)
        ResponseEntity<String> sharedResponse = bearerGet(token, "api${summaryPath(fixture)}")

        then:
        sharedResponse.statusCode == HttpStatus.OK
        Map shared = new JsonSlurper().parseText(sharedResponse.body) as Map
        shared.readOnly
        shared.points == null
        shared.todaysPoints == null
        shared.achievedOn == null

        when:
        Map successor = SkillsFactory.createSkill(1, 1, 3)
        skillsService.createSkill(successor)
        skillsService.addLearningPathPrerequisite(viewingProjectId, successor.skillId, fixture.source.projectId, fixture.sourceSkill.skillId)
        ResponseEntity<String> directResponse = bearerGet(token, "api${summaryPath(fixture)}")
        ResponseEntity<String> successorSummary = bearerGet(token, "api/projects/${viewingProjectId}/skills/${successor.skillId}/summary")
        ResponseEntity<String> successorPath = bearerGet(token, "api/projects/${viewingProjectId}/skills/${successor.skillId}/learningPath")
        ResponseEntity<String> directPath = bearerGet(token, "api/projects/${viewingProjectId}/skills/${fixture.sourceSkill.skillId}/learningPath?crossProjectId=${fixture.source.projectId}&includeBadgeSkills=false")

        then:
        directResponse.statusCode == HttpStatus.OK
        Map direct = new JsonSlurper().parseText(directResponse.body) as Map
        !direct.readOnly
        direct.points == 100
        direct.todaysPoints == 100
        direct.achievedOn
        successorSummary.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(successorSummary.body).dependencyInfo.achieved == true
        successorPath.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(successorPath.body).dependencies.first().achieved == true
        directPath.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(directPath.body).nextAvailableItem.skillId == successor.skillId
    }

    @IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
    def "proxy learner records are available only through an enabled global badge associated with the viewing project"() {
        Map fixture = createFixture()
        String viewingProjectId = fixture.view.projectId
        SkillsService sourceOwner = fixture.sourceOwner
        sourceOwner.addSkill(fixture.sourceSkill, fixture.learner.userName, new Date())
        Map unrelatedBadge = [badgeId: 'globalBadge1', name: 'Unrelated Global Badge']
        sourceOwner.createGlobalBadge(unrelatedBadge)
        sourceOwner.assignSkillToGlobalBadge(fixture.source.projectId, unrelatedBadge.badgeId, fixture.sourceSkill.skillId)
        unrelatedBadge.enabled = true
        sourceOwner.updateGlobalBadge(unrelatedBadge)
        skillsService.setProxyCredentials(viewingProjectId, skillsService.getClientSecret(viewingProjectId))
        String token = skillsService.wsHelper.getTokenForUser(fixture.learner.userName)

        when:
        ResponseEntity<String> unrelated = bearerGet(token, "api${summaryPath(fixture)}")

        then:
        unrelated.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(unrelated.body).points == null

        when:
        Map badge = [badgeId: 'globalBadge2', name: 'Shared Global Badge']
        sourceOwner.createGlobalBadge(badge)
        sourceOwner.assignSkillToGlobalBadge(fixture.source.projectId, badge.badgeId, fixture.sourceSkill.skillId)
        sourceOwner.grantGlobalBadgeAdminRole(badge.badgeId, skillsService.userName)
        skillsService.assignSkillToGlobalBadge(projectId: viewingProjectId, badgeId: badge.badgeId, skillId: fixture.viewSkill.skillId)
        ResponseEntity<String> disabled = bearerGet(token, "api${summaryPath(fixture)}")

        then:
        disabled.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(disabled.body).points == null

        when:
        badge.enabled = true
        skillsService.updateGlobalBadge(badge)
        ResponseEntity<String> associated = bearerGet(token, "api${summaryPath(fixture)}")

        then:
        associated.statusCode == HttpStatus.OK
        Map summary = new JsonSlurper().parseText(associated.body) as Map
        !summary.readOnly
        summary.points == 100
        summary.achievedOn
    }

    def "inherited quiz content does not expose attempt identifiers or quiz learner state"() {
        Map fixture = createFixture(SkillDef.SelfReportingType.Quiz)
        SkillsService learner = fixture.learner
        SkillsService owner = fixture.sourceOwner
        Map attempt = learner.startQuizAttempt(fixture.quiz.quizId).body
        Integer answerId = attempt.questions[0].answerOptions.find { Map answer -> answer.answerOption == 'Answer #1' }.id
        learner.reportQuizAnswer(fixture.quiz.quizId, attempt.id, answerId)
        learner.completeQuizAttempt(fixture.quiz.quizId, attempt.id)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        when:
        Map nativeSummary = owner.getSingleSkillSummary(learner.userName, fixture.source.projectId, fixture.sourceSkill.skillId)
        Map inherited = skillsService.wsHelper.apiGet(summaryPath(fixture), [userId: learner.getUsername(learner.userName), idType: 'ID'])

        then:
        nativeSummary.selfReporting.quizAttemptId == attempt.id
        inherited.readOnly
        !inherited.selfReporting.enabled
        !inherited.selfReporting.quizId
        !inherited.selfReporting.quizAttemptId
        !inherited.selfReporting.quizOrSurveyPassed
        !inherited.selfReporting.quizNeedsGradingAttemptDate
        !inherited.approvalHistory
    }

    def "explicitly shared bookmarks without learning path or global badge associations have an empty path"() {
        List<String> users = getRandomUsers(2)
        SkillsService owner = createService(users[0])
        SkillsService learner = createService(users[1])
        Map view = SkillsFactory.createProject(1)
        Map source = SkillsFactory.createProject(2)
        List<Map> skills = SkillsFactory.createSkills(2, 2, 1, 100)
        skillsService.createProject(view)
        owner.createProjectAndSubjectAndSkills(source, SkillsFactory.createSubject(2, 1), skills)
        owner.shareSkill(source.projectId, skills[0].skillId, view.projectId)

        when:
        Map summary = learner.wsHelper.apiGet("/projects/${view.projectId}/projects/${source.projectId}/skills/${skills[0].skillId}/summary")
        Map path = learner.wsHelper.apiGet("/projects/${view.projectId}/skills/${skills[0].skillId}/learningPath", [crossProjectId: source.projectId])
        ResponseEntity<String> unrelated = learner.wsHelper.rawGet("api/projects/${view.projectId}/skills/${skills[1].skillId}/learningPath", [crossProjectId: source.projectId])

        then:
        summary.skillId == skills[0].skillId
        !path.dependencies
        !path.nextItems
        !path.nextAvailableItem
        unrelated.statusCode == HttpStatus.BAD_REQUEST
    }

    def "inherited media resolves the source rather than an overlapping viewing-project skill"() {
        Map fixture = createFixture()
        SkillsService learner = fixture.learner
        fixture.sourceOwner.saveSkillVideoAttributes(fixture.source.projectId, fixture.sourceSkill.skillId,
                [videoUrl: 'https://example.org/source.mp4', transcript: 'Source transcript only', captions: 'WEBVTT\n\n00:00.000 --> 00:01.000\nSource captions only'])
        Map collision = SkillsFactory.createSkill(1, 1, 21)
        skillsService.createSkill(collision)
        skillsService.saveSkillVideoAttributes(fixture.view.projectId, collision.skillId,
                [videoUrl: 'https://example.org/local.mp4', transcript: 'Unrelated local transcript'])
        String path = "/projects/${fixture.view.projectId}/projects/${fixture.source.projectId}/skills/${fixture.sourceSkill.skillId}"

        expect:
        learner.wsHelper.rawGet("api${path}/videoTranscript", [:]).body == 'Source transcript only'
        learner.wsHelper.rawGet("api${path}/videoCaptions", [:]).body.contains('Source captions only')

        when:
        fixture.sourceOwner.changeSetting(fixture.intermediate.projectId, 'invite_only',
                [projectId: fixture.intermediate.projectId, setting: 'invite_only', value: 'true'])

        then:
        learner.wsHelper.rawGet("api${path}/videoTranscript", [:]).statusCode == HttpStatus.BAD_REQUEST
        learner.wsHelper.rawGet("api${path}/videoCaptions", [:]).statusCode == HttpStatus.BAD_REQUEST
    }

    @IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
    def "project proxy tokens can download the attachments displayed on an inherited skill"() {
        Map fixture = createFixture()
        SkillsService owner = fixture.sourceOwner
        SkillsService learner = fixture.learner
        String sourceProjectId = fixture.source.projectId
        String sourceSkillId = fixture.sourceSkill.skillId
        String viewingProjectId = fixture.view.projectId
        ClassPathResource slides = new ClassPathResource('/testSlides/test-slides-1.pdf')
        ClassPathResource video = new ClassPathResource('/testVideos/create-project.webm')
        String slidesUrl = owner.saveSlidesAttributes(sourceProjectId, sourceSkillId, [file: slides]).url
        String videoUrl = owner.saveSkillVideoAttributes(sourceProjectId, sourceSkillId, [file: video]).videoUrl
        String documentUrl = owner.uploadAttachment('handout.pdf', 'Course handout', sourceProjectId, sourceSkillId).href
        String unusedUrl = owner.uploadAttachment('unused.pdf', 'Unused attachment', sourceProjectId, sourceSkillId).href
        String handoutLink = "[Course handout](${documentUrl})"
        owner.updateSkill(fixture.sourceSkill + [description: handoutLink])
        skillsService.setProxyCredentials(viewingProjectId, skillsService.getClientSecret(viewingProjectId))
        String token = skillsService.wsHelper.getTokenForUser(learner.userName)

        when:
        ResponseEntity<String> response = bearerGet(token, "api${summaryPath(fixture)}")
        Map summary = new JsonSlurper().parseText(response.body) as Map
        learner.wsHelper.restTemplateWrapper.authenticationToken = "Bearer ${token}"
        ResponseEntity<byte[]> pdfResponse
        ResponseEntity<byte[]> videoResponse
        try {
            pdfResponse = learner.wsHelper.restTemplateWrapper.getForEntity("${learner.wsHelper.skillsService}${summary.slidesSummary.url}", byte[].class)
            videoResponse = learner.wsHelper.restTemplateWrapper.getForEntity("${learner.wsHelper.skillsService}${summary.videoSummary.videoUrl}", byte[].class)
        } finally {
            learner.wsHelper.restTemplateWrapper.authenticationToken = null
        }

        then:
        response.statusCode == HttpStatus.OK
        summary.readOnly
        summary.description.description.contains(handoutLink)
        pdfResponse.statusCode == HttpStatus.OK
        pdfResponse.body == slides.getContentAsByteArray()
        videoResponse.statusCode == HttpStatus.OK
        videoResponse.body == video.getContentAsByteArray()
        bearerGet(token, documentUrl.substring(1)).body == 'Course handout'
        bearerGet(token, unusedUrl.substring(1)).statusCode == HttpStatus.FORBIDDEN

        when: 'the intermediate project becomes inaccessible'
        owner.configuredProjectAsInviteOnly(fixture.intermediate.projectId)

        then:
        [slidesUrl, videoUrl, documentUrl].every { String url ->
            bearerGet(token, url.substring(1)).statusCode == HttpStatus.FORBIDDEN
        }
    }

    private Map createFixture(SkillDef.SelfReportingType type = null) {
        List<String> users = getRandomUsers(2)
        SkillsService sourceOwner = createService(users[0])
        SkillsService learner = createService(users[1])
        Map view = SkillsFactory.createProject(1)
        Map intermediate = SkillsFactory.createProject(2)
        Map source = SkillsFactory.createProject(3)
        List<Map> viewSkills = SkillsFactory.createSkills(2, 1, 1, 100)
        List<Map> intermediateSkills = SkillsFactory.createSkillsStartingAt(2, 11, 2, 1, 100)
        List<Map> sourceSkills = SkillsFactory.createSkillsStartingAt(2, 21, 3, 1, 100)
        Map quiz = null
        if (type == SkillDef.SelfReportingType.Quiz) {
            quiz = QuizDefFactory.createQuiz()
            sourceOwner.createQuizDef(quiz)
            sourceOwner.createQuizQuestionDefs(QuizDefFactory.createChoiceQuestions())
            sourceSkills[0].quizId = quiz.quizId
        }
        sourceSkills[0].selfReportingType = type
        skillsService.createProjectAndSubjectAndSkills(view, SkillsFactory.createSubject(1, 1), viewSkills)
        sourceOwner.createProjectAndSubjectAndSkills(intermediate, SkillsFactory.createSubject(2, 1), intermediateSkills)
        sourceOwner.createProjectAndSubjectAndSkills(source, SkillsFactory.createSubject(3, 1), sourceSkills)
        Map badge = SkillsFactory.createBadge(2, 1)
        sourceOwner.createBadge(badge)
        sourceOwner.assignSkillToBadge([projectId: intermediate.projectId, badgeId: badge.badgeId, skillId: intermediateSkills[0].skillId])
        badge.enabled = true
        sourceOwner.createBadge(badge)
        sourceOwner.shareSkill(source.projectId, sourceSkills[0].skillId, intermediate.projectId)
        sourceOwner.addLearningPathPrerequisite(intermediate.projectId, badge.badgeId, source.projectId, sourceSkills[0].skillId)
        sourceOwner.shareSkill(intermediate.projectId, intermediateSkills[0].skillId, view.projectId)
        skillsService.addLearningPathPrerequisite(view.projectId, viewSkills[1].skillId, intermediate.projectId, intermediateSkills[0].skillId)
        return [view: view, viewSkill: viewSkills[0], intermediate: intermediate, source: source, sourceSkill: sourceSkills[0],
                sourceOwner: sourceOwner, learner: learner, quiz: quiz]
    }

    private static String summaryPath(Map fixture) {
        return "/projects/${fixture.view.projectId}/projects/${fixture.source.projectId}/skills/${fixture.sourceSkill.skillId}/summary"
    }

    private ResponseEntity<String> bearerGet(String token, String path) {
        skillsService.wsHelper.restTemplateWrapper.authenticationToken = "Bearer ${token}"
        try {
            return skillsService.wsHelper.rawGet(path, [:])
        } finally {
            skillsService.wsHelper.restTemplateWrapper.authenticationToken = null
        }
    }
}
