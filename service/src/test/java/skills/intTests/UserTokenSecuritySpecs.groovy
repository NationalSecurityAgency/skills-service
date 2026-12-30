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
package skills.intTests

import com.nimbusds.jose.jwk.source.JWKSource
import com.nimbusds.jose.proc.SecurityContext
import groovy.json.JsonSlurper
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.io.ClassPathResource
import org.springframework.core.io.Resource
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContext as SpringSecurityContext
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder
import skills.auth.UserInfo
import skills.auth.form.oauth2.AuthorizationServerConfig
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.QuizDefFactory
import skills.intTests.utils.SkillsClientException
import skills.intTests.utils.SkillsFactory
import skills.intTests.utils.SkillsService
import skills.services.AttachmentService
import skills.services.attributes.ExpirationAttrs
import skills.storage.model.Attachment
import skills.storage.model.ProjDef
import skills.storage.model.ProjectAccessToken
import skills.storage.model.ProjectParticipation
import skills.storage.model.ProjectParticipation.BackfillStatus
import skills.storage.model.QuizDef
import skills.storage.model.SkillDef
import skills.storage.model.UserAttrs
import skills.storage.model.auth.RoleName
import skills.storage.model.auth.UserRole
import skills.storage.repos.ProjectAccessTokenRepo
import skills.storage.repos.ProjectParticipationRepo
import skills.storage.repos.UserRepo
import skills.storage.repos.UserRoleRepo
import spock.lang.IgnoreIf

import java.time.Instant

@IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
class UserTokenSecuritySpecs extends DefaultIntSpec {

    @Autowired
    JWKSource<SecurityContext> jwtKeySource

    @Autowired
    AttachmentService attachmentService

    @Autowired
    UserRepo userRepo

    @Autowired
    UserRoleRepo userRoleRepo

    @Autowired
    ProjectAccessTokenRepo projectAccessTokenRepo

    @Autowired
    ProjectParticipationRepo projectParticipationRepo

    def "a project owner cannot use proxy identity to access global dashboard data including private projects"() {
        List<String> users = getRandomUsers(3)
        SkillsService attacker = createService(users[0])
        SkillsService victim = createService(users[1])
        SkillsService learner = createService(users[2])
        Map attackerProject = SkillsFactory.createProject(1)
        attacker.createProject(attackerProject)
        [2, 3].each { int projectNumber ->
            victim.createProject(SkillsFactory.createProject(projectNumber))
            victim.createSubject(SkillsFactory.createSubject(projectNumber))
            Map skill = SkillsFactory.createSkill(projectNumber, 1, 1, 0, 1, 480, 100)
            victim.createSkill(skill)
            victim.addSkill(skill, learner.userName)
        }
        victim.configuredProjectAsInviteOnly(SkillsFactory.getDefaultProjId(3))
        Map quiz = QuizDefFactory.createQuiz()
        victim.createQuizDef(quiz)
        victim.createQuizQuestionDefs(QuizDefFactory.createChoiceQuestions())
        learner.startQuizAttempt(quiz.quizId)
        String token = projectToken(attacker, attackerProject.projectId, victim.userName)

        expect:
        attacker.getProjects()*.projectId == [attackerProject.projectId]
        victim.getGlobalUserProgressMetrics().numTotalProjects == 2
        victim.getGlobalUserProgressMetrics().metricItemsPage*.userId == [learner.userName]
        victim.getGlobalQuizRuns().data*.userId == [learner.userName]
        [
                'app/progress-metrics',
                "app/progress-metrics?projectId=${attackerProject.projectId}",
                "app/progress-metrics/${learner.userName}",
                'app/progress-metrics/export/excel',
                'app/quiz-runs?limit=10&page=1&orderBy=started&ascending=true',
                'app/quiz-runs/export/excel?orderBy=started&ascending=true',
                'app/overall-metrics',
                'app/projects',
                'app/quiz-definitions',
                'app/userInfo/settings',
                'app/userGlobalMetricsInfo/settings/globalMetricsExcludedItem',
                "api/unscoped-resource?projectId=${attackerProject.projectId}",
        ].every { String path -> bearerGet(attacker, token, path).statusCode == HttpStatus.FORBIDDEN }
        bearerRequest(attacker, token, HttpMethod.POST, 'app/users/suggestDashboardUsers',
                [suggestQuery: victim.userName]).statusCode == HttpStatus.FORBIDDEN
        bearerRequest(attacker, token, HttpMethod.POST, 'app/projects/proxyCreatedProject',
                [projectId: 'proxyCreatedProject', name: 'Proxy Created Project']).statusCode == HttpStatus.FORBIDDEN
        !victim.getProjects().any { it.projectId == 'proxyCreatedProject' }
    }

    def "project-secret tokens can read display identity but cannot change profile or preferences using #method"() {
        List<String> users = getRandomUsers(2)
        SkillsService attacker = createService(users[0])
        SkillsService victim = createService(users[1])
        Map project = SkillsFactory.createProject()
        attacker.createProject(project)
        victim.updateUserInfo([first: 'Original', last: 'Learner', nickname: 'Original Nickname'])
        String token = projectToken(attacker, project.projectId, victim.userName)

        expect:
        bearerRequest(attacker, token, method, 'app/userInfo',
                [first: 'Changed', last: 'Name', nickname: 'Changed Nickname']).statusCode == HttpStatus.FORBIDDEN
        bearerRequest(attacker, token, method, 'app/userInfo/settings',
                [[settingGroup: 'user.prefs', setting: 'home_page', value: 'progress']]).statusCode == HttpStatus.FORBIDDEN
        victim.getCurrentUser().first == 'Original'
        victim.getCurrentUser().last == 'Learner'
        victim.getCurrentUser().nickname == 'Original Nickname'
        !victim.getUserSettings().find { it.setting == 'home_page' }
        ResponseEntity<String> proxyUserInfo = bearerGet(attacker, token, 'app/userInfo')
        proxyUserInfo.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(proxyUserInfo.body) == [userId: victim.userName, userIdForDisplay: victim.getCurrentUser().userIdForDisplay]

        where:
        method << [HttpMethod.POST, HttpMethod.PUT]
    }

    def "learner-session and project-secret tokens can read a distinct display ID without profile fields"() {
        List<SkillsService> users = getRandomUserServices(2)
        SkillsService owner = users[0]
        SkillsService learner = users[1]
        Map project = SkillsFactory.createProject()
        owner.createProject(project)
        learner.updateUserInfo([first: 'Original', last: 'Learner', nickname: 'Private Nickname'])
        String displayId = 'Transcript Learner'
        runInTransaction {
            UserAttrs attrs = userAttrsRepo.findByUserIdIgnoreCase(learner.userName)
            attrs.userIdForDisplay = displayId
            userAttrsRepo.save(attrs)
        }
        String verifiedToken = learnerToken(learner, project.projectId)
        ResponseEntity<String> previewExchange = owner.wsHelper.rawGet("admin/projects/${project.projectId}/token/${learner.userName}", [:])
        assert previewExchange.statusCode == HttpStatus.OK
        String previewToken = new JsonSlurper().parseText(previewExchange.body).access_token
        String delegatedToken = projectToken(owner, project.projectId, learner.userName)

        expect:
        [verifiedToken, delegatedToken].every { String token ->
            ResponseEntity<String> info = bearerGet(learner, token, 'app/userInfo')
            info.statusCode == HttpStatus.OK &&
                    new JsonSlurper().parseText(info.body) == [userId: learner.userName, userIdForDisplay: displayId]
        }
        ResponseEntity<String> previewInfo = bearerGet(learner, previewToken, 'app/userInfo')
        previewInfo.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(previewInfo.body) == [userId: learner.userName]
    }

    def "project-secret tokens cannot read or mutate attempts for an unlinked quiz"() {
        List<String> users = getRandomUsers(2)
        SkillsService attacker = createService(users[0])
        SkillsService learner = createService(users[1])
        Map project = SkillsFactory.createProject()
        attacker.createProject(project)
        Map quiz = QuizDefFactory.createQuiz()
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs(QuizDefFactory.createChoiceQuestions())
        Map attempt = learner.startQuizAttempt(quiz.quizId).body
        Integer answerId = attempt.questions[0].answerOptions[0].id
        String token = projectToken(attacker, project.projectId, learner.userName)

        expect:
        [
                "api/quizzes/${quiz.quizId}",
                'api/quizAttempts?quizNameQuery=&limit=10&page=1&orderBy=started&ascending=true',
                "api/quizAttempts/${attempt.id}",
                "api/quiz-definitions/${quiz.quizId}/questions/${attempt.questions[0].id}/videoTranscript",
        ].every { String path -> bearerGet(attacker, token, path).statusCode == HttpStatus.FORBIDDEN }
        [HttpMethod.POST, HttpMethod.PUT].every { HttpMethod method ->
            [
                    [path: "api/quizzes/${quiz.quizId}/attempt", body: [:]],
                    [path: "api/quizzes/${quiz.quizId}/attempt/${attempt.id}/answers/${answerId}", body: [isSelected: true]],
                    [path: "api/quizzes/${quiz.quizId}/attempt/${attempt.id}/complete", body: [:]],
                    [path: "api/quizzes/${quiz.quizId}/attempt/${attempt.id}/fail", body: [:]],
            ].every { Map operation ->
                bearerRequest(attacker, token, method, operation.path, operation.body).statusCode == HttpStatus.FORBIDDEN
            }
        }
        skillsService.getQuizRuns(quiz.quizId).totalCount == 1
        skillsService.getQuizRuns(quiz.quizId).data*.status == ['INPROGRESS']

        when:
        learner.reportQuizAnswer(quiz.quizId, attempt.id, answerId)
        Map completion = learner.completeQuizAttempt(quiz.quizId, attempt.id).body

        then:
        completion.passed
        skillsService.getQuizRuns(quiz.quizId).data*.status == ['PASSED']
    }

    def 'project tokens only see the linked legacy quiz'() {
        SkillsService learner = getRandomUserServices(1).first()
        Map project = SkillsFactory.createProject()
        List<String> legacyIds = ['Caf\u00e9Quiz', 'Caf\u00e8Quiz']
        legacyIds.eachWithIndex { String legacyId, int index ->
            Map quiz = QuizDefFactory.createQuiz(index + 1)
            skillsService.createQuizDef(quiz)
            skillsService.createQuizQuestionDefs(QuizDefFactory.createChoiceQuestions(index + 1))
            QuizDef storedQuiz = quizDefRepo.findByQuizIdIgnoreCase(quiz.quizId)
            storedQuiz.quizId = legacyId
            quizDefRepo.save(storedQuiz)
        }
        skillsService.createProjectAndSubjectAndSkills(project, SkillsFactory.createSubject(), [quizSkill(legacyIds[0])])
        String token = projectToken(skillsService, project.projectId, learner.userName)

        expect:
        bearerGet(learner, token, "api/quizzes/${legacyIds[0]}").statusCode == HttpStatus.OK
        bearerGet(learner, token, "api/quizzes/${legacyIds[1]}").statusCode == HttpStatus.FORBIDDEN
    }

    def "pre-upgrade project tokens must renew for linked quizzes but still work for project requests"() {
        SkillsService learner = getRandomUserServices(1).first()
        Map project = SkillsFactory.createProject()
        Map quiz = QuizDefFactory.createQuiz()
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs(QuizDefFactory.createChoiceQuestions())
        skillsService.createProjectAndSubjectAndSkills(project, SkillsFactory.createSubject(), [quizSkill(quiz.quizId)])
        Map unlinkedQuiz = QuizDefFactory.createQuiz(2)
        skillsService.createQuizDef(unlinkedQuiz)
        Map quizAttachment = skillsService.uploadAttachment('quiz.pdf', 'Quiz attachment', null, null, quiz.quizId)

        String legacyToken = legacyProjectToken(learner, project.projectId)
        ResponseEntity<String> previewExchange = skillsService.wsHelper.rawGet("admin/projects/${project.projectId}/token/${learner.userName}", [:])
        assert previewExchange.statusCode == HttpStatus.OK
        String previewToken = new JsonSlurper().parseText(previewExchange.body).access_token
        String quizPath = "api/quizzes/${quiz.quizId}"
        String attachmentPath = "api/download/${quizAttachment.uuid}"

        expect: 'the old token still authenticates the learner within the issuing project'
        bearerGet(learner, legacyToken, "api/projects/${project.projectId}/summary").statusCode == HttpStatus.OK
        bearerGet(learner, legacyToken, 'app/projects').statusCode == HttpStatus.FORBIDDEN
        bearerGet(learner, legacyToken, "api/quizzes/${unlinkedQuiz.quizId}").statusCode == HttpStatus.FORBIDDEN

        when: 'the learner opens a linked quiz using the cached token'
        ResponseEntity<String> staleResponse = bearerGet(learner, legacyToken, quizPath)

        then: 'the response asks the client to authenticate again without permitting a quiz request'
        staleResponse.statusCode == HttpStatus.UNAUTHORIZED
        staleResponse.headers.getFirst('WWW-Authenticate').contains('error="invalid_token"')
        bearerGet(learner, legacyToken, attachmentPath).statusCode == HttpStatus.UNAUTHORIZED
        bearerRequest(learner, legacyToken, HttpMethod.POST, "${quizPath}/attempt", [:]).statusCode == HttpStatus.UNAUTHORIZED
        skillsService.getQuizRuns(quiz.quizId).totalCount == 0

        when: 'the embedding application gets a fresh project-secret token'
        String freshToken = projectToken(createService(skillsService.userName), project.projectId, learner.userName)

        then: 'the refreshed token gains only the normal linked-quiz access'
        bearerGet(learner, freshToken, quizPath).statusCode == HttpStatus.OK
        bearerGet(learner, freshToken, attachmentPath).body == 'Quiz attachment'
        bearerGet(learner, freshToken, "api/quizzes/${unlinkedQuiz.quizId}").statusCode == HttpStatus.FORBIDDEN
        bearerGet(learner, previewToken, quizPath).statusCode == HttpStatus.FORBIDDEN
    }

    def "proxied users cannot email project admins or request a new invite"() {
        SkillsService learner = createService(getRandomUsers(1).first())
        Map project = SkillsFactory.createProject()
        skillsService.createProject(project)
        String path = "api/projects/${project.projectId}"
        String delegatedToken = projectToken(skillsService, project.projectId, learner.userName)
        String selfToken = learnerToken(learner, project.projectId)
        ResponseEntity<String> previewTokenResponse = skillsService.wsHelper.rawGet("admin/projects/${project.projectId}/token/${learner.userName}", [:])
        assert previewTokenResponse.statusCode == HttpStatus.OK
        String previewToken = new JsonSlurper().parseText(previewTokenResponse.body).access_token
        assert previewToken

        expect:
        [delegatedToken, selfToken, previewToken].every { String token ->
            bearerRequest(learner, token, HttpMethod.POST, "${path}/contact",
                    [message: 'Question about the project']).statusCode == HttpStatus.FORBIDDEN &&
                    bearerRequest(learner, token, HttpMethod.POST, "${path}/newInviteRequest", null).statusCode == HttpStatus.FORBIDDEN
        }
    }

    def "self-token retains the requester identity with caller parameters [#query]"() {
        List<String> users = getRandomUsers(2)
        SkillsService requester = createService(users[0])
        SkillsService otherUser = createService(users[1])
        Map project = createProgressFixture(requester, otherUser)
        String parameters = query.replace('OTHER_USER', otherUser.userName).replace('REQUESTER', requester.userName)

        expect:
        requester.getSkillsSummaryForCurrentUser(project.projectId).points == 100
        otherUser.getSkillsSummaryForCurrentUser(project.projectId).points == 200

        when:
        ResponseEntity<String> tokenResponse = requester.wsHelper.restTemplateWrapper.getForEntity(
                URI.create("${requester.wsHelper.skillsService}/api/projects/${project.projectId}/token${parameters ? '?' + parameters : ''}"), String)

        then:
        tokenResponse.statusCode == HttpStatus.OK
        String token = new JsonSlurper().parseText(tokenResponse.body).access_token
        token

        when:
        ResponseEntity<String> summary = bearerGet(requester, token, "api/projects/${project.projectId}/summary")

        then:
        summary.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(summary.body).points == 100
        bearerGet(requester, token, 'app/progress-metrics').statusCode == HttpStatus.FORBIDDEN
        bearerGet(requester, token, "api/projects/${project.projectId}/token").statusCode == HttpStatus.FORBIDDEN

        when:
        Map result
        requester.wsHelper.restTemplateWrapper.authenticationToken = "Bearer ${token}"
        try {
            result = requester.addSkill(SkillsFactory.createSkill(1, 1, 3))
        } finally {
            requester.wsHelper.restTemplateWrapper.authenticationToken = null
        }

        then:
        result.body.skillApplied
        requester.getSkillsSummaryForCurrentUser(project.projectId).points == 200
        otherUser.getSkillsSummaryForCurrentUser(project.projectId).points == 200
        requester.getSingleSkillSummaryForCurrentUser(project.projectId, 'skill3').points == 100
        otherUser.getSingleSkillSummaryForCurrentUser(project.projectId, 'skill3').points == 0

        where:
        query << [
                '',
                'proxy_user=OTHER_USER',
                '%70roxy_user=OTHER_USER',
                'proxy_user=OTHER_USER&proxy_user=REQUESTER',
                'proxy_user=REQUESTER&proxy_user=OTHER_USER',
                'grant_type=password',
                'grant_type=password&grant_type=client_credentials',
                'proxy_user=OTHER_USER&grant_type=password&scope=untrusted'
        ]
    }

    def "only the owner of an embedded #kind attempt can complete it and read its result with a #tokenType token"() {
        List<String> users = getRandomUsers(2)
        SkillsService learner = createService(users[0])
        SkillsService otherLearner = createService(users[1])
        Map project = SkillsFactory.createProject()
        skillsService.createProject(project)
        skillsService.createSubject(SkillsFactory.createSubject())
        Map quiz = kind == 'Quiz' ? QuizDefFactory.createQuiz() : QuizDefFactory.createQuizSurvey()
        Map question = kind == 'Quiz' ? QuizDefFactory.createChoiceQuestion() : QuizDefFactory.createSingleChoiceSurveyQuestion()
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs([question])
        Map skill = SkillsFactory.createSkill(1, 1, 1, 0, 1, 480, 100)
        skill.selfReportingType = SkillDef.SelfReportingType.Quiz
        skill.quizId = quiz.quizId
        skillsService.createSkill(skill)
        Integer otherAttemptId = otherLearner.startQuizAttempt(quiz.quizId).body.id
        String path = "api/quizzes/${quiz.quizId}"
        Map context = [projectId: project.projectId, skillId: skill.skillId]

        when:
        String token = tokenType == 'project-secret' ? projectToken(skillsService, project.projectId, learner.userName) : learnerToken(learner, project.projectId)
        String otherToken = tokenType == 'project-secret' ? skillsService.wsHelper.getTokenForUser(otherLearner.userName) : learnerToken(otherLearner, project.projectId)
        ResponseEntity<String> previewToken = skillsService.wsHelper.rawGet("admin/projects/${project.projectId}/token/${learner.userName}", [:])

        then:
        previewToken.statusCode == HttpStatus.OK

        when:
        String preview = new JsonSlurper().parseText(previewToken.body).access_token
        ResponseEntity<String> info = bearerGet(learner, token, "${path}?skillId=${skill.skillId}&projectId=${project.projectId}")
        ResponseEntity<String> validation = bearerRequest(learner, token, HttpMethod.POST, 'api/validation/description',
                [quizId: quiz.quizId, value: 'My written answer'])

        then:
        info.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(info.body).name == quiz.name
        validation.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(validation.body).valid
        bearerRequest(learner, token, HttpMethod.POST, 'api/validation/description',
                [quizId: quiz.quizId, projectId: project.projectId, value: 'My written answer']).statusCode == HttpStatus.FORBIDDEN
        bearerRequest(learner, token, HttpMethod.POST, "${path}/attempt", context + [userId: otherLearner.userName]).statusCode == HttpStatus.FORBIDDEN
        bearerRequest(learner, preview, HttpMethod.POST, "${path}/attempt", context).statusCode == HttpStatus.FORBIDDEN
        bearerGet(learner, token, 'app/progress-metrics').statusCode == HttpStatus.FORBIDDEN
        bearerRequest(learner, token, HttpMethod.POST, 'app/userInfo', [nickname: 'Changed name']).statusCode == HttpStatus.FORBIDDEN

        when:
        ResponseEntity<String> start = bearerRequest(learner, token, HttpMethod.POST, "${path}/attempt", context)

        then:
        start.statusCode == HttpStatus.OK

        when:
        Map attempt = new JsonSlurper().parseText(start.body)
        Integer answerId = attempt.questions[0].answerOptions.find { it.answerOption == 'Answer #1' }.id
        ResponseEntity<String> answer = bearerRequest(learner, token, HttpMethod.POST, "${path}/attempt/${attempt.id}/answers/${answerId}", [isSelected: true])

        then:
        answer.statusCode == HttpStatus.OK

        when:
        String completionPath = "${path}/attempt/${attempt.id}/complete"
        ResponseEntity<String> deniedCompletion = bearerRequest(otherLearner, otherToken, HttpMethod.POST, completionPath)

        then:
        deniedCompletion.statusCode == HttpStatus.BAD_REQUEST
        new JsonSlurper().parseText(deniedCompletion.body).errorCode == 'BadParam'

        when:
        ResponseEntity<String> completion = bearerRequest(learner, token, HttpMethod.POST, completionPath)
        ResponseEntity<String> result = bearerGet(learner, token, "api/quizAttempts/${attempt.id}")

        then:
        completion.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(completion.body).passed
        result.statusCode == HttpStatus.OK
        bearerGet(learner, token, "api/quizAttempts/${otherAttemptId}").statusCode == HttpStatus.BAD_REQUEST
        learner.getSingleSkillSummaryForCurrentUser(project.projectId, skill.skillId).points == 100
        otherLearner.getSingleSkillSummaryForCurrentUser(project.projectId, skill.skillId).points == 0

        where:
        [kind, tokenType] << [['Quiz', 'Survey'], ['learner-session', 'project-secret']].combinations()
    }

    def "proxy attachment downloads respect stored ownership with private project #privateProject"() {
        List<String> users = getRandomUsers(2)
        SkillsService attacker = createService(users[0])
        SkillsService victim = createService(users[1])
        Map project = SkillsFactory.createProject(1)
        Map otherProject = SkillsFactory.createProject(2)
        attacker.createProject(project)
        victim.createProject(otherProject)
        Map ownAttachment = attacker.uploadAttachment('own.pdf', 'Own project attachment', project.projectId)
        Map otherAttachment = victim.uploadAttachment('other.pdf', 'Other project attachment', otherProject.projectId)
        victim.configuredProjectAsInviteOnly(otherProject.projectId, privateProject)
        String token = projectToken(attacker, project.projectId, victim.userName)

        expect:
        victim.downloadAttachmentAsText(otherAttachment.href) == 'Other project attachment'
        bearerGet(attacker, token, "api/download/${ownAttachment.uuid}").body == 'Own project attachment'
        bearerGet(attacker, token, "api/download/${otherAttachment.uuid}").statusCode == HttpStatus.FORBIDDEN
        bearerGet(attacker, token, "api/download/${otherAttachment.uuid}?projectId=${project.projectId}").statusCode == HttpStatus.FORBIDDEN
        bearerGet(attacker, token, 'api/download/does-not-exist').statusCode == HttpStatus.FORBIDDEN

        where:
        privateProject << [false, true]
    }

    def "project proxy tokens can download configured media for a finalized catalog import"() {
        List<String> users = getRandomUsers(3)
        SkillsService sourceAdmin = createService(users[0])
        SkillsService importingAdmin = createService(users[1])
        SkillsService learner = createService(users[2])
        Map sourceProject = SkillsFactory.createProject(1)
        Map importingProject = SkillsFactory.createProject(2)
        Map importingSubject = SkillsFactory.createSubject(2, 1)
        Map sourceSkill = SkillsFactory.createSkill(1, 1, 1, 1, 10)
        sourceAdmin.createProjectAndSubjectAndSkills(sourceProject, SkillsFactory.createSubject(1, 1), [sourceSkill])
        importingAdmin.createProjectAndSubjectAndSkills(importingProject, importingSubject, [])

        Resource video = new ClassPathResource('/testVideos/create-project.webm')
        Resource slides = new ClassPathResource('/testSlides/test-slides-1.pdf')
        String videoUrl = sourceAdmin.saveSkillVideoAttributes(sourceProject.projectId, sourceSkill.skillId, [file: video]).videoUrl
        String slidesUrl = sourceAdmin.saveSlidesAttributes(sourceProject.projectId, sourceSkill.skillId, [file: slides]).url
        Map otherAttachment = sourceAdmin.uploadAttachment('other.pdf', 'Unshared attachment', sourceProject.projectId, sourceSkill.skillId)
        sourceAdmin.exportSkillToCatalog(sourceProject.projectId, sourceSkill.skillId)
        importingAdmin.importSkillFromCatalog(importingProject.projectId, importingSubject.subjectId, sourceProject.projectId, sourceSkill.skillId)
        String token = projectToken(importingAdmin, importingProject.projectId, learner.userName)

        expect: 'media remains unavailable before finalization'
        bearerGet(learner, token, videoUrl.substring(1)).statusCode == HttpStatus.FORBIDDEN
        bearerGet(learner, token, slidesUrl.substring(1)).statusCode == HttpStatus.FORBIDDEN

        when: 'the learner downloads the URLs advertised by the finalized import'
        importingAdmin.finalizeSkillsImportFromCatalog(importingProject.projectId)
        Map summary
        ResponseEntity<byte[]> videoDownload
        ResponseEntity<byte[]> slidesDownload
        learner.wsHelper.restTemplateWrapper.authenticationToken = "Bearer ${token}"
        try {
            summary = learner.getSingleSkillSummaryForCurrentUser(importingProject.projectId, sourceSkill.skillId)
            videoDownload = learner.wsHelper.restTemplateWrapper.getForEntity("${learner.wsHelper.skillsService}${summary.videoSummary.videoUrl}", byte[].class)
            slidesDownload = learner.wsHelper.restTemplateWrapper.getForEntity("${learner.wsHelper.skillsService}${summary.slidesSummary.url}", byte[].class)
        } finally {
            learner.wsHelper.restTemplateWrapper.authenticationToken = null
        }

        then:
        summary.videoSummary.videoUrl == videoUrl
        summary.slidesSummary.url == slidesUrl
        videoDownload.statusCode == HttpStatus.OK
        videoDownload.body == video.getFile().bytes
        slidesDownload.statusCode == HttpStatus.OK
        slidesDownload.body == slides.getFile().bytes
        bearerGet(learner, token, "api/download/${otherAttachment.uuid}").statusCode == HttpStatus.FORBIDDEN

        when: 'the source project becomes invite-only'
        sourceAdmin.configuredProjectAsInviteOnly(sourceProject.projectId)

        then: 'the download still enforces source-project access'
        bearerGet(learner, token, videoUrl.substring(1)).statusCode == HttpStatus.FORBIDDEN
        bearerGet(learner, token, slidesUrl.substring(1)).statusCode == HttpStatus.FORBIDDEN
    }

    def "a project token can download only the configured slides of an explicitly shared learning path prerequisite"() {
        List<SkillsService> users = getRandomUserServices(3)
        SkillsService sourceAdmin = users[0]
        SkillsService viewingAdmin = users[1]
        SkillsService learner = users[2]
        Map sourceProject = SkillsFactory.createProject(1)
        Map viewingProject = SkillsFactory.createProject(2)
        Map sourceSkill = SkillsFactory.createSkill(1, 1, 1, 1, 10)
        Map viewingSkill = SkillsFactory.createSkill(2, 1, 1, 1, 10)
        sourceAdmin.createProjectAndSubjectAndSkills(sourceProject, SkillsFactory.createSubject(1, 1), [sourceSkill])
        viewingAdmin.createProjectAndSubjectAndSkills(viewingProject, SkillsFactory.createSubject(2, 1), [viewingSkill])
        Resource slides = new ClassPathResource('/testSlides/test-slides-1.pdf')
        String slidesUrl = sourceAdmin.saveSlidesAttributes(sourceProject.projectId, sourceSkill.skillId, [file: slides]).url
        Map otherAttachment = sourceAdmin.uploadAttachment('other.pdf', 'Unshared attachment', sourceProject.projectId, sourceSkill.skillId)
        String token = projectToken(viewingAdmin, viewingProject.projectId, learner.userName)
        String downloadPath = "${slidesUrl.substring(1)}?alwaysReturnContentDispositionForPdf=true"

        expect: 'an unrelated project cannot download the slides'
        bearerGet(learner, token, downloadPath).statusCode == HttpStatus.FORBIDDEN

        when: 'the source explicitly shares the skill so the learner can open a bookmark'
        sourceAdmin.shareSkill(sourceProject.projectId, sourceSkill.skillId, viewingProject.projectId)

        then:
        bearerGet(learner, token, downloadPath).statusCode == HttpStatus.OK
        bearerGet(learner, token, "api/download/${otherAttachment.uuid}").statusCode == HttpStatus.FORBIDDEN

        when: 'the shared skill is added to the viewing project’s learning path'
        viewingAdmin.addLearningPathPrerequisite(viewingProject.projectId, viewingSkill.skillId, sourceProject.projectId, sourceSkill.skillId)
        Map summary
        ResponseEntity<byte[]> download
        learner.wsHelper.restTemplateWrapper.authenticationToken = "Bearer ${token}"
        try {
            summary = learner.getCrossProjectSkillSummary(null, viewingProject.projectId, sourceProject.projectId, sourceSkill.skillId)
            download = learner.wsHelper.restTemplateWrapper.getForEntity("${learner.wsHelper.skillsService}/${downloadPath}", byte[].class)
        } finally {
            learner.wsHelper.restTemplateWrapper.authenticationToken = null
        }

        then:
        summary.slidesSummary.url == slidesUrl
        download.statusCode == HttpStatus.OK
        download.headers.contentDisposition.filename == 'test-slides-1.pdf'
        download.body == slides.getFile().bytes
        bearerGet(learner, token, "api/download/${otherAttachment.uuid}").statusCode == HttpStatus.FORBIDDEN

        when: 'the source project becomes invite-only'
        sourceAdmin.configuredProjectAsInviteOnly(sourceProject.projectId)

        then:
        bearerGet(learner, token, downloadPath).statusCode == HttpStatus.FORBIDDEN

        when: 'the source project is public again but the learning path link and share are removed'
        sourceAdmin.configuredProjectAsInviteOnly(sourceProject.projectId, false)
        viewingAdmin.deleteLearningPathPrerequisite(viewingProject.projectId, viewingSkill.skillId, sourceProject.projectId, sourceSkill.skillId)
        sourceAdmin.deleteShared(sourceProject.projectId, sourceSkill.skillId, viewingProject.projectId)

        then:
        bearerGet(learner, token, downloadPath).statusCode == HttpStatus.FORBIDDEN
    }

    def 'import and share downloads stay scoped to the linked legacy project'() {
        List<SkillsService> users = getRandomUserServices(3)
        SkillsService linkedOwner = users[0]
        SkillsService unlinkedOwner = users[1]
        SkillsService learner = users[2]
        Resource video = new ClassPathResource('/testVideos/create-project.webm')
        Resource slides = new ClassPathResource('/testSlides/test-slides-1.pdf')
        Map<String, String> linked = createLegacySkillWithAttachments(linkedOwner, 1, 'Caf\u00e9Training', video, slides)
        Map<String, String> unlinked = createLegacySkillWithAttachments(unlinkedOwner, 2, 'Caf\u00e8Training', video, slides)
        Map importingProject = SkillsFactory.createProject(3)
        Map importingSubject = SkillsFactory.createSubject(3, 1)
        Map viewingProject = SkillsFactory.createProject(4)
        skillsService.createProjectAndSubjectAndSkills(importingProject, importingSubject, [])
        skillsService.createProject(viewingProject)

        linkedOwner.exportSkillToCatalog(linked.projectId, linked.skillId)
        skillsService.importSkillFromCatalog(importingProject.projectId, importingSubject.subjectId, linked.projectId, linked.skillId)
        skillsService.finalizeSkillsImportFromCatalog(importingProject.projectId)
        linkedOwner.shareSkill(linked.projectId, linked.skillId, viewingProject.projectId)

        String importToken = projectToken(skillsService, importingProject.projectId, learner.userName)
        String shareToken = projectToken(skillsService, viewingProject.projectId, learner.userName)

        expect:
        bearerGet(learner, importToken, linked.videoUrl.substring(1)).statusCode == HttpStatus.OK
        bearerGet(learner, importToken, linked.slidesUrl.substring(1)).statusCode == HttpStatus.OK
        bearerGet(learner, shareToken, linked.slidesUrl.substring(1)).statusCode == HttpStatus.OK
        bearerGet(learner, shareToken, linked.handoutUrl.substring(1)).body == 'Handout from project 1'
        unlinkedOwner.downloadAttachmentAsText(unlinked.handoutUrl) == 'Handout from project 2'
        [importToken, shareToken].each { String token ->
            [unlinked.videoUrl, unlinked.slidesUrl, unlinked.handoutUrl].each { String url ->
                assert bearerGet(learner, token, url.substring(1)).statusCode == HttpStatus.FORBIDDEN
            }
        }
    }

    def "a #tokenType token can take a #kind through an explicitly shared learning path prerequisite"() {
        List<SkillsService> users = getRandomUserServices(4)
        SkillsService sourceAdmin = users[0]
        SkillsService viewingAdmin = users[1]
        SkillsService learner = users[2]
        SkillsService otherLearner = users[3]
        Map source = SkillsFactory.createProject(1)
        Map viewing = SkillsFactory.createProject(2)
        Map quiz = kind == 'Quiz' ? QuizDefFactory.createQuiz() : QuizDefFactory.createQuizSurvey()
        Map question = kind == 'Quiz' ? QuizDefFactory.createChoiceQuestion() : QuizDefFactory.createSingleChoiceSurveyQuestion()
        sourceAdmin.createQuizDef(quiz)
        sourceAdmin.createQuizQuestionDefs([question])
        Map sourceSkill = quizSkill(quiz.quizId)
        Map secondSourceSkill = SkillsFactory.createSkill(1, 1, 2, 0, 1, 0, 100) +
                [selfReportingType: SkillDef.SelfReportingType.Quiz, quizId: quiz.quizId]
        Map viewingSkill = SkillsFactory.createSkill(2, 1, 1)
        sourceAdmin.createProjectAndSubjectAndSkills(source, SkillsFactory.createSubject(1, 1), [sourceSkill, secondSourceSkill])
        viewingAdmin.createProjectAndSubjectAndSkills(viewing, SkillsFactory.createSubject(2, 1), [viewingSkill])
        Map attachment = sourceAdmin.uploadAttachment('quiz.pdf', 'Shared quiz attachment', null, null, quiz.quizId)
        sourceAdmin.shareSkill(source.projectId, sourceSkill.skillId, viewing.projectId)
        String legacyToken = legacyProjectToken(learner, viewing.projectId)
        String token = tokenType == 'project-secret' ? projectToken(viewingAdmin, viewing.projectId, learner.userName) : learnerToken(learner, viewing.projectId)
        String otherToken = tokenType == 'project-secret' ? projectToken(viewingAdmin, viewing.projectId, otherLearner.userName) : learnerToken(otherLearner, viewing.projectId)
        String path = "api/quizzes/${quiz.quizId}"
        Map context = [projectId: source.projectId, skillId: sourceSkill.skillId]
        String infoPath = "${path}?projectId=${source.projectId}&skillId=${sourceSkill.skillId}"
        String attachmentPath = "api/download/${attachment.uuid}"
        HttpStatus forbidden = HttpStatus.FORBIDDEN
        HttpStatus ok = HttpStatus.OK

        expect: 'sharing alone is insufficient'
        bearerGet(learner, token, infoPath).statusCode == forbidden
        bearerGet(learner, token, attachmentPath).statusCode == forbidden
        bearerGet(learner, legacyToken, infoPath).statusCode == forbidden
        bearerGet(learner, legacyToken, attachmentPath).statusCode == forbidden

        when: 'the shared skill becomes a learning path prerequisite'
        viewingAdmin.addLearningPathPrerequisite(viewing.projectId, viewingSkill.skillId, source.projectId, sourceSkill.skillId)
        ResponseEntity<String> staleResponse = bearerGet(learner, legacyToken, infoPath)
        ResponseEntity<String> info = bearerGet(learner, token, infoPath)

        then: 'the cached token triggers renewal and the current token can open the quiz'
        staleResponse.statusCode == HttpStatus.UNAUTHORIZED
        staleResponse.headers.getFirst('WWW-Authenticate').contains('error="invalid_token"')
        bearerGet(learner, legacyToken, attachmentPath).statusCode == HttpStatus.UNAUTHORIZED
        bearerRequest(learner, legacyToken, HttpMethod.POST, "${path}/attempt", context).statusCode == HttpStatus.UNAUTHORIZED
        sourceAdmin.getQuizRuns(quiz.quizId).totalCount == 0
        info.statusCode == ok
        new JsonSlurper().parseText(info.body).quizType == kind
        bearerGet(learner, token, path).statusCode == forbidden
        bearerGet(learner, token, "${path}?projectId=${source.projectId}&skillId=${secondSourceSkill.skillId}").statusCode == forbidden
        bearerRequest(learner, token, HttpMethod.POST, "${path}/attempt", context + [skillId: secondSourceSkill.skillId]).statusCode == forbidden
        bearerGet(learner, token, attachmentPath).body == 'Shared quiz attachment'
        bearerRequest(learner, token, HttpMethod.POST, 'api/validation/description', [quizId: quiz.quizId, value: 'My answer']).statusCode == ok

        when:
        ResponseEntity<String> start = bearerRequest(learner, token, HttpMethod.POST, "${path}/attempt", context)

        then:
        start.statusCode == ok

        when:
        Map attempt = new JsonSlurper().parseText(start.body)
        Integer answerId = attempt.questions[0].answerOptions.find { it.answerOption == 'Answer #1' }.id
        String answerPath = "${path}/attempt/${attempt.id}/answers/${answerId}"
        String completionPath = "${path}/attempt/${attempt.id}/complete"
        String failPath = "${path}/attempt/${attempt.id}/fail"
        String resultPath = "api/quizAttempts/${attempt.id}"

        then:
        new JsonSlurper().parseText(bearerRequest(learner, token, HttpMethod.POST, "${path}/attempt", context).body).id == attempt.id
        bearerGet(otherLearner, otherToken, resultPath).statusCode == forbidden
        bearerRequest(learner, token, HttpMethod.POST, answerPath, [isSelected: true]).statusCode == ok

        when: 'the original share is revoked while another prerequisite still grants access'
        sourceAdmin.shareSkill(source.projectId, secondSourceSkill.skillId, viewing.projectId)
        viewingAdmin.addLearningPathPrerequisite(viewing.projectId, viewingSkill.skillId, source.projectId, secondSourceSkill.skillId)
        sourceAdmin.deleteShared(source.projectId, sourceSkill.skillId, viewing.projectId)

        then: 'the learner can resume the same attempt through the remaining prerequisite'
        bearerGet(learner, token, infoPath).statusCode == forbidden
        new JsonSlurper().parseText(bearerRequest(learner, token, HttpMethod.POST, "${path}/attempt", context + [skillId: secondSourceSkill.skillId]).body).id == attempt.id
        bearerRequest(learner, token, HttpMethod.POST, answerPath, [isSelected: true]).statusCode == ok

        when: 'the last eligible share is revoked'
        sourceAdmin.deleteShared(source.projectId, secondSourceSkill.skillId, viewing.projectId)

        then:
        bearerRequest(learner, token, HttpMethod.POST, "${path}/attempt", context + [skillId: secondSourceSkill.skillId]).statusCode == forbidden
        bearerRequest(learner, token, HttpMethod.POST, answerPath, [isSelected: true]).statusCode == forbidden
        bearerRequest(learner, token, HttpMethod.POST, completionPath).statusCode == forbidden
        bearerRequest(learner, token, HttpMethod.POST, failPath).statusCode == forbidden
        bearerGet(learner, token, resultPath).statusCode == forbidden

        when:
        sourceAdmin.shareSkill(source.projectId, sourceSkill.skillId, viewing.projectId)
        viewingAdmin.addLearningPathPrerequisite(viewing.projectId, viewingSkill.skillId, source.projectId, sourceSkill.skillId)
        ResponseEntity<String> completion = bearerRequest(learner, token, HttpMethod.POST, completionPath)

        then:
        completion.statusCode == ok
        new JsonSlurper().parseText(completion.body).passed
        bearerGet(learner, token, resultPath).statusCode == ok
        learner.getSingleSkillSummaryForCurrentUser(source.projectId, sourceSkill.skillId).points == 100

        when: 'the share is removed after the attempt is completed'
        sourceAdmin.deleteShared(source.projectId, sourceSkill.skillId, viewing.projectId)

        then:
        bearerGet(learner, token, resultPath).statusCode == forbidden
        learner.getSingleSkillSummaryForCurrentUser(source.projectId, sourceSkill.skillId).points == 100

        where:
        [kind, tokenType] << [['Quiz', 'Survey'], ['project-secret', 'learner-session']].combinations()
    }

    def "a learner-session token can complete a quiz through an invite-only prerequisite while the learner is a member"() {
        List<SkillsService> users = getRandomUserServices(3)
        SkillsService sourceAdmin = users[0]
        SkillsService viewingAdmin = users[1]
        SkillsService learner = users[2]
        Map source = SkillsFactory.createProject(1)
        Map viewing = SkillsFactory.createProject(2)
        String sourceProjectId = source.projectId
        String viewingProjectId = viewing.projectId
        Map quiz = QuizDefFactory.createQuiz()
        sourceAdmin.createQuizDef(quiz)
        sourceAdmin.createQuizQuestionDefs([QuizDefFactory.createChoiceQuestion()])
        Map sourceSkill = quizSkill(quiz.quizId)
        Map viewingSkill = SkillsFactory.createSkill(2, 1, 1)
        sourceAdmin.createProjectAndSubjectAndSkills(source, SkillsFactory.createSubject(1, 1), [sourceSkill])
        viewingAdmin.createProjectAndSubjectAndSkills(viewing, SkillsFactory.createSubject(2, 1), [viewingSkill])
        sourceAdmin.shareSkill(sourceProjectId, sourceSkill.skillId, viewingProjectId)
        viewingAdmin.addLearningPathPrerequisite(viewingProjectId, viewingSkill.skillId, sourceProjectId, sourceSkill.skillId)
        sourceAdmin.configuredProjectAsInviteOnly(sourceProjectId)

        String token = learnerToken(learner, viewingProjectId)
        String secretToken = projectToken(viewingAdmin, viewingProjectId, learner.userName)
        String summaryPath = "api/projects/${viewingProjectId}/projects/${sourceProjectId}/skills/${sourceSkill.skillId}/summary"
        String dependentSummaryPath = "api/projects/${viewingProjectId}/skills/${viewingSkill.skillId}/summary"
        String learningPath = "api/projects/${viewingProjectId}/skills/${sourceSkill.skillId}/learningPath?crossProjectId=${sourceProjectId}"
        String quizPath = "api/quizzes/${quiz.quizId}"
        String infoPath = "${quizPath}?projectId=${sourceProjectId}&skillId=${sourceSkill.skillId}"
        String startPath = "${quizPath}/attempt"
        Map context = [projectId: sourceProjectId, skillId: sourceSkill.skillId]
        HttpStatus forbidden = HttpStatus.FORBIDDEN
        HttpStatus ok = HttpStatus.OK

        expect: 'a learner without membership cannot open or start the quiz'
        bearerGet(learner, token, summaryPath).statusCode == forbidden
        bearerGet(learner, token, infoPath).statusCode == forbidden
        bearerRequest(learner, token, HttpMethod.POST, startPath, context).statusCode == forbidden

        when: 'an approver can read the prerequisite but cannot take its quiz'
        sourceAdmin.addUserRole(learner.userName, sourceProjectId, RoleName.ROLE_PROJECT_APPROVER.toString())
        ResponseEntity<String> approverSummary = bearerGet(learner, token, summaryPath)

        then:
        approverSummary.statusCode == ok
        new JsonSlurper().parseText(approverSummary.body).selfReporting.enabled == false
        bearerGet(learner, token, infoPath).statusCode == forbidden
        bearerRequest(learner, token, HttpMethod.POST, startPath, context).statusCode == forbidden

        when: 'the learner has the membership granted by accepting an invitation'
        String userId = learner.getUsername(learner.userName).toLowerCase()
        userRoleRepo.save(new UserRole(userId: userId, userRefId: userRepo.findByUserId(userId).id,
                projectId: sourceProjectId, roleName: RoleName.ROLE_PRIVATE_PROJECT_USER))
        ResponseEntity<String> summary = bearerGet(learner, token, summaryPath)
        ResponseEntity<String> lockedSummary = bearerGet(learner, token, dependentSummaryPath)

        then:
        summary.statusCode == ok
        with(new JsonSlurper().parseText(summary.body).selfReporting) {
            enabled
            quizId == quiz.quizId
        }
        lockedSummary.statusCode == ok
        new JsonSlurper().parseText(lockedSummary.body).dependencyInfo.achieved == false
        bearerGet(learner, token, infoPath).statusCode == ok
        bearerGet(learner, secretToken, infoPath).statusCode == forbidden
        bearerRequest(learner, secretToken, HttpMethod.POST, startPath, context).statusCode == forbidden

        when:
        ResponseEntity<String> start = bearerRequest(learner, token, HttpMethod.POST, startPath, context)

        then:
        start.statusCode == ok

        when:
        Map attempt = new JsonSlurper().parseText(start.body)
        Integer answerId = attempt.questions[0].answerOptions.find { it.answerOption == 'Answer #1' }.id
        String attemptPath = "${startPath}/${attempt.id}"
        ResponseEntity<String> answer = bearerRequest(learner, token, HttpMethod.POST, "${attemptPath}/answers/${answerId}", [isSelected: true])
        ResponseEntity<String> completion = bearerRequest(learner, token, HttpMethod.POST, "${attemptPath}/complete")
        String resultPath = "api/quizAttempts/${attempt.id}"

        then:
        answer.statusCode == ok
        completion.statusCode == ok
        new JsonSlurper().parseText(completion.body).passed
        bearerGet(learner, token, resultPath).statusCode == ok
        learner.getSingleSkillSummaryForCurrentUser(sourceProjectId, sourceSkill.skillId).points == 100

        when: 'the embed reloads the dependent skill and the learning path'
        ResponseEntity<String> unlockedSummary = bearerGet(learner, token, dependentSummaryPath)
        ResponseEntity<String> nextStep = bearerGet(learner, token, learningPath)
        ResponseEntity<String> secretTokenSummary = bearerGet(learner, secretToken, dependentSummaryPath)

        then:
        unlockedSummary.statusCode == ok
        new JsonSlurper().parseText(unlockedSummary.body).dependencyInfo.achieved == true
        nextStep.statusCode == ok
        with(new JsonSlurper().parseText(nextStep.body).nextAvailableItem) {
            projectId == viewingProjectId
            skillId == viewingSkill.skillId
        }
        secretTokenSummary.statusCode == ok
        new JsonSlurper().parseText(secretTokenSummary.body).dependencyInfo.achieved == null

        when: 'the source project revokes the learner’s invitation membership'
        sourceAdmin.revokeInviteOnlyProjectAccess(sourceProjectId, learner.userName)
        ResponseEntity<String> revokedSummary = bearerGet(learner, token, dependentSummaryPath)

        then:
        revokedSummary.statusCode == ok
        new JsonSlurper().parseText(revokedSummary.body).dependencyInfo.achieved == null
        bearerGet(learner, token, infoPath).statusCode == forbidden
        bearerRequest(learner, token, HttpMethod.POST, startPath, context).statusCode == forbidden
        bearerGet(learner, token, resultPath).statusCode == forbidden
    }

    def "revisiting a project backfills a newly eligible quiz pass and unlocks the shared Learning Path"() {
        List<SkillsService> users = getRandomUserServices(2)
        SkillsService owner = users[0]
        SkillsService learner = users[1]
        Map source = SkillsFactory.createProject(1)
        Map viewing = SkillsFactory.createProject(2)
        String sourceProjectId = source.projectId
        String viewingProjectId = viewing.projectId
        Map quiz = QuizDefFactory.createQuiz()
        owner.createQuizDef(quiz)
        owner.createQuizQuestionDefs([QuizDefFactory.createChoiceQuestion()])
        Map sourceSkill = quizSkill(quiz.quizId)
        Map dependentSkill = SkillsFactory.createSkill(2, 1, 1)
        Map localSkill = SkillsFactory.createSkill(2, 1, 2, 0, 1, 0, 100) +
                [selfReportingType: SkillDef.SelfReportingType.Quiz, quizId: quiz.quizId]
        owner.createProjectAndSubjectAndSkills(source, SkillsFactory.createSubject(1, 1), [sourceSkill])
        owner.createProjectAndSubjectAndSkills(viewing, SkillsFactory.createSubject(2, 1), [dependentSkill, localSkill])
        owner.shareSkill(sourceProjectId, sourceSkill.skillId, viewingProjectId)
        owner.addLearningPathPrerequisite(viewingProjectId, dependentSkill.skillId, sourceProjectId, sourceSkill.skillId)
        String userId = learner.getUsername(learner.userName).toLowerCase()
        projectParticipationRepo.save(new ProjectParticipation(projectId: sourceProjectId, userId: userId,
                backfillStatus: BackfillStatus.COMPLETED))
        assert learner.initializeProjectProgress(sourceProjectId).ready
        owner.configuredProjectAsInviteOnly(sourceProjectId)
        owner.addUserRole(learner.userName, sourceProjectId, RoleName.ROLE_PROJECT_APPROVER.toString())

        String token = learnerToken(learner, viewingProjectId)
        String sharedSummaryPath = "api/projects/${viewingProjectId}/projects/${sourceProjectId}/skills/${sourceSkill.skillId}/summary"
        String localSummaryPath = "api/projects/${viewingProjectId}/skills/${localSkill.skillId}/summary"
        String dependentSummaryPath = "api/projects/${viewingProjectId}/skills/${dependentSkill.skillId}/summary"
        String startPath = "api/quizzes/${quiz.quizId}/attempt"
        Map localContext = [projectId: viewingProjectId, skillId: localSkill.skillId]

        when: 'the approver opens the shared and local skill summaries'
        ResponseEntity<String> sharedSummary = bearerGet(learner, token, sharedSummaryPath)
        ResponseEntity<String> localSummary = bearerGet(learner, token, localSummaryPath)

        then:
        sharedSummary.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(sharedSummary.body).selfReporting.enabled == false
        localSummary.statusCode == HttpStatus.OK
        with(new JsonSlurper().parseText(localSummary.body).selfReporting) {
            enabled
            quizId == quiz.quizId
        }

        when: 'the learner passes the quiz from the local skill'
        ResponseEntity<String> start = bearerRequest(learner, token, HttpMethod.POST, startPath, localContext)
        assert start.statusCode == HttpStatus.OK
        Map attempt = new JsonSlurper().parseText(start.body)
        Integer answerId = attempt.questions[0].answerOptions.find { it.answerOption == 'Answer #1' }.id
        String attemptPath = "${startPath}/${attempt.id}"
        ResponseEntity<String> answer = bearerRequest(learner, token, HttpMethod.POST, "${attemptPath}/answers/${answerId}", [isSelected: true])
        ResponseEntity<String> completion = bearerRequest(learner, token, HttpMethod.POST, "${attemptPath}/complete")

        then: 'only the local skill receives credit'
        answer.statusCode == HttpStatus.OK
        completion.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(completion.body).passed
        new JsonSlurper().parseText(bearerGet(learner, token, localSummaryPath).body).points == 100
        new JsonSlurper().parseText(bearerGet(learner, token, sharedSummaryPath).body).points == 0

        when: 'the approver tries to initialize source project progress before becoming a member'
        learner.initializeProjectProgress(sourceProjectId)

        then: 'invite-only access blocks initialization and no quiz credit is awarded'
        SkillsClientException denied = thrown()
        denied.httpStatus == HttpStatus.FORBIDDEN
        denied.res.body.errorCode == 'private_project'
        userPerformedSkillRepo.countByUserIdAndProjectIdAndSkillId(userId, sourceProjectId, sourceSkill.skillId) == 0

        when: 'the learner joins the source project'
        ProjectAccessToken invite = projectAccessTokenRepo.save(new ProjectAccessToken(token: UUID.randomUUID().toString(),
                project: projDefRepo.findByProjectId(sourceProjectId), created: new Date(), expires: new Date() + 1))
        learner.joinProject(sourceProjectId, invite.token)
        ResponseEntity<String> memberSummary = bearerGet(learner, token, sharedSummaryPath)
        ResponseEntity<String> lockedSummary = bearerGet(learner, token, dependentSummaryPath)

        then:
        memberSummary.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(memberSummary.body).points == 0
        with(new JsonSlurper().parseText(memberSummary.body).selfReporting) {
            enabled
            quizId == quiz.quizId
        }
        lockedSummary.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(lockedSummary.body).dependencyInfo.achieved == false

        when: 'the learner returns to progress for the source project'
        String sourceToken = learnerToken(learner, sourceProjectId)
        ResponseEntity<String> initialization = bearerRequest(learner, sourceToken, HttpMethod.POST,
                "api/projects/${sourceProjectId}/progress/initialize", [:])

        then: 'the saved pass earns credit before progress is ready and unlocks the embed prerequisite'
        initialization.statusCode == HttpStatus.OK
        with(new JsonSlurper().parseText(initialization.body)) {
            ready
            backfillStatus == BackfillStatus.COMPLETED.name()
        }
        learner.getSingleSkillSummaryForCurrentUser(sourceProjectId, sourceSkill.skillId).points == 100
        new JsonSlurper().parseText(bearerGet(learner, token, dependentSummaryPath).body).dependencyInfo.achieved == true
        with(learner.getQuizInfo(quiz.quizId)) {
            userNumPreviousQuizAttempts == 1
            multipleTakes == false
        }

        when: 'the learner revisits progress'
        learner.initializeProjectProgress(sourceProjectId)

        then: 'the follow-up visit does not duplicate credit'
        learner.getSingleSkillSummaryForCurrentUser(sourceProjectId, sourceSkill.skillId).points == 100
        userPerformedSkillRepo.countByUserIdAndProjectIdAndSkillId(userId, sourceProjectId, sourceSkill.skillId) == 1
    }

    def "linked quiz results omit the global user tag for a #tokenType token"() {
        List<SkillsService> users = getRandomUserServices(3)
        SkillsService sourceAdmin = users[0]
        SkillsService viewingAdmin = users[1]
        SkillsService learner = users[2]
        Map source = SkillsFactory.createProject(1)
        Map viewing = SkillsFactory.createProject(2)
        Map quiz = QuizDefFactory.createQuiz()
        sourceAdmin.createQuizDef(quiz)
        sourceAdmin.createQuizQuestionDefs(QuizDefFactory.createChoiceQuestions())
        Map sourceSkill = quizSkill(quiz.quizId)
        Map viewingSkill = SkillsFactory.createSkill(2, 1, 1)
        sourceAdmin.createProjectAndSubjectAndSkills(source, SkillsFactory.createSubject(1, 1), [sourceSkill])
        viewingAdmin.createProjectAndSubjectAndSkills(viewing, SkillsFactory.createSubject(2, 1), [viewingSkill])
        sourceAdmin.shareSkill(source.projectId, sourceSkill.skillId, viewing.projectId)
        viewingAdmin.addLearningPathPrerequisite(viewing.projectId, viewingSkill.skillId, source.projectId, sourceSkill.skillId)

        String tagValue = 'Global Quiz Test Organization'
        createRootSkillService().saveUserTag(learner.userName, 'dutyOrganization', [tagValue])
        Map attempt = learner.startQuizAttempt(quiz.quizId).body
        Integer attemptId = attempt.id
        Integer answerId = attempt.questions[0].answerOptions.find { it.answerOption == 'Answer #1' }.id
        learner.reportQuizAnswer(quiz.quizId, attemptId, answerId)
        learner.completeQuizAttempt(quiz.quizId, attemptId)
        String token = tokenType == 'project-secret' ? projectToken(viewingAdmin, viewing.projectId, learner.userName) : learnerToken(learner, viewing.projectId)

        when:
        ResponseEntity<String> response = bearerGet(learner, token, "api/quizAttempts/${attemptId}")

        then: 'the linked quiz result still includes the grade and questions, with no user tag field'
        response.statusCode == HttpStatus.OK
        Map result = new JsonSlurper().parseText(response.body)
        result.status == 'PASSED'
        result.questions.size() == 1
        !result.containsKey('userTag')

        and: 'direct learner and admin requests still return the tag'
        learner.getCurrentUserSingleQuizAttempt(attemptId).userTag == tagValue
        sourceAdmin.getQuizAttemptResult(quiz.quizId, attemptId).userTag == tagValue

        where:
        tokenType << ['project-secret', 'learner-session']
    }

    def "a project-secret token can retake a quiz for an expiring shared skill after the quiz is linked locally"() {
        List<SkillsService> users = getRandomUserServices(2)
        SkillsService owner = users[0]
        SkillsService learner = users[1]
        Map sourceProject = SkillsFactory.createProject(1)
        Map viewingProject = SkillsFactory.createProject(2)
        Map quiz = QuizDefFactory.createQuiz()
        owner.createQuizDef(quiz)
        owner.createQuizQuestionDefs(QuizDefFactory.createChoiceQuestions())
        Map sourceSkill = quizSkill(quiz.quizId)
        Map viewingSkill = SkillsFactory.createSkill(2, 1, 1)
        owner.createProjectAndSubjectAndSkills(sourceProject, SkillsFactory.createSubject(1, 1), [sourceSkill])
        owner.createProjectAndSubjectAndSkills(viewingProject, SkillsFactory.createSubject(2, 1), [viewingSkill])
        owner.saveSkillExpirationAttributes(sourceProject.projectId, sourceSkill.skillId, [expirationType: ExpirationAttrs.DAILY, every: 7])
        owner.shareSkill(sourceProject.projectId, sourceSkill.skillId, viewingProject.projectId)
        owner.addLearningPathPrerequisite(viewingProject.projectId, viewingSkill.skillId, sourceProject.projectId, sourceSkill.skillId)

        Map context = [projectId: sourceProject.projectId, skillId: sourceSkill.skillId]
        Map firstAttempt = learner.startQuizAttempt(quiz.quizId, null, context).body
        Integer answerId = firstAttempt.questions[0].answerOptions.find { it.answerOption == 'Answer #1' }.id
        learner.reportQuizAnswer(quiz.quizId, firstAttempt.id, answerId)
        assert learner.completeQuizAttempt(quiz.quizId, firstAttempt.id).body.passed

        String token = projectToken(createService(owner.userName), viewingProject.projectId, learner.userName)
        String quizPath = "api/quizzes/${quiz.quizId}"
        String sharedInfoPath = "${quizPath}?projectId=${sourceProject.projectId}&skillId=${sourceSkill.skillId}"
        Map localSkill = SkillsFactory.createSkill(2, 1, 2, 0, 1, 0, 100) +
                [selfReportingType: SkillDef.SelfReportingType.Quiz, quizId: quiz.quizId]

        when: 'the same quiz is also linked to a non-expiring skill in the issuing project'
        owner.createSkill(localSkill)
        ResponseEntity<String> sharedInfo = bearerGet(learner, token, sharedInfoPath)
        ResponseEntity<String> localInfo = bearerGet(learner, token, "${quizPath}?projectId=${viewingProject.projectId}&skillId=${localSkill.skillId}")

        then: 'retake eligibility depends on the requested skill'
        sharedInfo.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(sharedInfo.body).multipleTakes == true
        localInfo.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(localInfo.body).multipleTakes == false

        when: 'the token starts a retake for the shared skill'
        ResponseEntity<String> retake = bearerRequest(learner, token, HttpMethod.POST, "${quizPath}/attempt", context)

        then:
        retake.statusCode == HttpStatus.OK
        Map retakeAttempt = new JsonSlurper().parseText(retake.body)
        retakeAttempt.id
        retakeAttempt.id != firstAttempt.id
    }

    def "revoking a cross-project quiz share blocks the project token but not the signed-in learner"() {
        List<SkillsService> users = getRandomUserServices(3)
        SkillsService sourceAdmin = users[0]
        SkillsService viewingAdmin = users[1]
        SkillsService learner = users[2]
        Map source = SkillsFactory.createProject(1)
        Map viewing = SkillsFactory.createProject(2)
        Map quiz = QuizDefFactory.createQuiz()
        sourceAdmin.createQuizDef(quiz)
        sourceAdmin.createQuizQuestionDefs(QuizDefFactory.createChoiceQuestions())
        Map sourceSkill = quizSkill(quiz.quizId)
        Map viewingSkill = SkillsFactory.createSkill(2, 1, 1)
        sourceAdmin.createProjectAndSubjectAndSkills(source, SkillsFactory.createSubject(1, 1), [sourceSkill])
        viewingAdmin.createProjectAndSubjectAndSkills(viewing, SkillsFactory.createSubject(2, 1), [viewingSkill])
        sourceAdmin.shareSkill(source.projectId, sourceSkill.skillId, viewing.projectId)
        viewingAdmin.addLearningPathPrerequisite(viewing.projectId, viewingSkill.skillId, source.projectId, sourceSkill.skillId)

        String token = projectToken(viewingAdmin, viewing.projectId, learner.userName)
        Map context = [projectId: source.projectId, skillId: sourceSkill.skillId]
        String quizPath = "api/quizzes/${quiz.quizId}"
        HttpStatus ok = HttpStatus.OK
        HttpStatus forbidden = HttpStatus.FORBIDDEN

        when: 'the learner starts the quiz through the project token'
        ResponseEntity<String> start = bearerRequest(learner, token, HttpMethod.POST, "${quizPath}/attempt", context)

        then:
        start.statusCode == ok

        when: 'the source admin revokes the share'
        Map attempt = new JsonSlurper().parseText(start.body)
        Integer attemptId = attempt.id
        Integer answerId = attempt.questions[0].answerOptions.find { it.answerOption == 'Answer #1' }.id
        sourceAdmin.deleteShared(source.projectId, sourceSkill.skillId, viewing.projectId)

        then: 'the token loses access but the same learner can still read and resume the quiz directly'
        bearerGet(learner, token, "${quizPath}?projectId=${source.projectId}&skillId=${sourceSkill.skillId}").statusCode == forbidden
        bearerRequest(learner, token, HttpMethod.POST, "${quizPath}/attempt/${attemptId}/complete").statusCode == forbidden
        bearerGet(learner, token, "api/quizAttempts/${attemptId}").statusCode == forbidden
        learner.getQuizInfo(quiz.quizId, null, context).quizLength == 1
        learner.startQuizAttempt(quiz.quizId, null, context).body.id == attemptId

        when: 'the learner answers and completes the attempt in their signed-in session'
        learner.reportQuizAnswer(quiz.quizId, attemptId, answerId)
        Map completion = learner.completeQuizAttempt(quiz.quizId, attemptId).body

        then:
        completion.passed
        learner.getCurrentUserSingleQuizAttempt(attemptId).status == 'PASSED'
        learner.getSingleSkillSummaryForCurrentUser(source.projectId, sourceSkill.skillId).points == 100
    }

    def "a #tokenType token can take a #kind for a cross-project skill required by a published global badge"() {
        List<SkillsService> users = getRandomUserServices(2)
        SkillsService owner = users[0]
        SkillsService learner = users[1]
        Map sourceProject = SkillsFactory.createProject(1)
        Map viewingProject = SkillsFactory.createProject(2)
        Map unrelatedProject = SkillsFactory.createProject(3)
        Map quiz = kind == 'Quiz' ? QuizDefFactory.createQuiz() : QuizDefFactory.createQuizSurvey()
        Map question = kind == 'Quiz' ? QuizDefFactory.createChoiceQuestion() : QuizDefFactory.createSingleChoiceSurveyQuestion()
        owner.createQuizDef(quiz)
        owner.createQuizQuestionDefs([question])
        Map sourceSkill = quizSkill(quiz.quizId)
        Map otherSourceSkill = SkillsFactory.createSkill(1, 1, 2, 0, 1, 0, 100) +
                [selfReportingType: SkillDef.SelfReportingType.Quiz, quizId: quiz.quizId]
        Map viewingSkill = SkillsFactory.createSkill(2, 1, 1)
        owner.createProjectAndSubjectAndSkills(sourceProject, SkillsFactory.createSubject(1, 1), [sourceSkill, otherSourceSkill])
        owner.createProjectAndSubjectAndSkills(viewingProject, SkillsFactory.createSubject(2, 1), [viewingSkill])
        owner.createProject(unrelatedProject)
        Map badge = [badgeId: 'globalQuiz', name: 'Global Badge Quiz']
        owner.createGlobalBadge(badge)
        owner.assignSkillToGlobalBadge(viewingProject.projectId, badge.badgeId, viewingSkill.skillId)
        owner.assignSkillToGlobalBadge(sourceProject.projectId, badge.badgeId, sourceSkill.skillId)

        String legacyToken = legacyProjectToken(learner, viewingProject.projectId)
        String token = tokenType == 'project-secret' ? projectToken(createService(owner.userName), viewingProject.projectId, learner.userName) : learnerToken(learner, viewingProject.projectId)
        String unrelatedToken = learnerToken(learner, unrelatedProject.projectId)
        String path = "api/quizzes/${quiz.quizId}"
        String infoPath = "${path}?projectId=${sourceProject.projectId}&skillId=${sourceSkill.skillId}"
        String skillSummaryPath = "api/projects/${viewingProject.projectId}/projects/${sourceProject.projectId}/skills/${sourceSkill.skillId}/summary"
        Map context = [projectId: sourceProject.projectId, skillId: sourceSkill.skillId]

        expect: 'the badge must be published'
        bearerGet(learner, token, infoPath).statusCode == HttpStatus.FORBIDDEN
        bearerGet(learner, legacyToken, infoPath).statusCode == HttpStatus.FORBIDDEN

        when:
        owner.updateGlobalBadge(badge + [enabled: true])
        ResponseEntity<String> info = bearerGet(learner, token, infoPath)

        then:
        bearerGet(learner, legacyToken, infoPath).statusCode == HttpStatus.UNAUTHORIZED
        info.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(info.body).quizType == kind
        bearerGet(learner, unrelatedToken, infoPath).statusCode == HttpStatus.FORBIDDEN
        bearerRequest(learner, token, HttpMethod.POST, "${path}/attempt", context + [skillId: otherSourceSkill.skillId]).statusCode == HttpStatus.FORBIDDEN

        when:
        ResponseEntity<String> start = bearerRequest(learner, token, HttpMethod.POST, "${path}/attempt", context)

        then:
        start.statusCode == HttpStatus.OK

        when:
        Map attempt = new JsonSlurper().parseText(start.body)
        Integer answerId = attempt.questions[0].answerOptions.find { it.answerOption == 'Answer #1' }.id
        ResponseEntity<String> answer = bearerRequest(learner, token, HttpMethod.POST, "${path}/attempt/${attempt.id}/answers/${answerId}", [isSelected: true])
        ResponseEntity<String> completion = bearerRequest(learner, token, HttpMethod.POST, "${path}/attempt/${attempt.id}/complete")
        String resultPath = "api/quizAttempts/${attempt.id}"
        ResponseEntity<String> skillSummary = bearerGet(learner, token, skillSummaryPath)

        then:
        answer.statusCode == HttpStatus.OK
        completion.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(completion.body).passed
        bearerGet(learner, token, resultPath).statusCode == HttpStatus.OK
        skillSummary.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(skillSummary.body).points == 100

        when: 'the published badge no longer requires the source skill'
        owner.removeSkillFromGlobalBadge(sourceProject.projectId, badge.badgeId, sourceSkill.skillId)

        then:
        bearerGet(learner, token, infoPath).statusCode == HttpStatus.FORBIDDEN
        bearerGet(learner, token, resultPath).statusCode == HttpStatus.FORBIDDEN

        where:
        [kind, tokenType] << [['Quiz', 'Survey'], ['learner-session', 'project-secret']].combinations()
    }

    def "a project token can download only the configured slides of a skill required by a published global badge"() {
        List<SkillsService> users = getRandomUserServices(2)
        SkillsService owner = users[0]
        SkillsService learner = users[1]
        Map sourceProject = SkillsFactory.createProject(1)
        Map viewingProject = SkillsFactory.createProject(2)
        Map unrelatedProject = SkillsFactory.createProject(3)
        Map sourceSkill = SkillsFactory.createSkill(1, 1, 1, 1, 10)
        Map viewingSkill = SkillsFactory.createSkill(2, 1, 1, 1, 10)
        owner.createProjectAndSubjectAndSkills(sourceProject, SkillsFactory.createSubject(1, 1), [sourceSkill])
        owner.createProjectAndSubjectAndSkills(viewingProject, SkillsFactory.createSubject(2, 1), [viewingSkill])
        owner.createProject(unrelatedProject)
        Resource slides = new ClassPathResource('/testSlides/test-slides-1.pdf')
        String slidesUrl = owner.saveSlidesAttributes(sourceProject.projectId, sourceSkill.skillId, [file: slides]).url
        Map otherAttachment = owner.uploadAttachment('other.pdf', 'Unshared attachment', sourceProject.projectId, sourceSkill.skillId)
        Map badge = [badgeId: 'globalSlides', name: 'Global Badge Slides']
        owner.createGlobalBadge(badge)
        owner.assignSkillToGlobalBadge(viewingProject.projectId, badge.badgeId, viewingSkill.skillId)
        owner.assignSkillToGlobalBadge(sourceProject.projectId, badge.badgeId, sourceSkill.skillId)

        String token = projectToken(createService(owner.userName), viewingProject.projectId, learner.userName)
        String unrelatedToken = projectToken(createService(owner.userName), unrelatedProject.projectId, learner.userName)
        String downloadPath = "${slidesUrl.substring(1)}?alwaysReturnContentDispositionForPdf=true"

        expect: 'a draft badge does not grant access to the slides'
        bearerGet(learner, token, downloadPath).statusCode == HttpStatus.FORBIDDEN

        when: 'the badge is published'
        owner.updateGlobalBadge(badge + [enabled: true])
        ResponseEntity<byte[]> download
        learner.wsHelper.restTemplateWrapper.authenticationToken = "Bearer ${token}"
        try {
            download = learner.wsHelper.restTemplateWrapper.getForEntity("${learner.wsHelper.skillsService}/${downloadPath}", byte[].class)
        } finally {
            learner.wsHelper.restTemplateWrapper.authenticationToken = null
        }

        then:
        download.statusCode == HttpStatus.OK
        download.headers.contentDisposition.filename == 'test-slides-1.pdf'
        download.body == slides.getFile().bytes
        bearerGet(learner, token, "api/download/${otherAttachment.uuid}").statusCode == HttpStatus.FORBIDDEN
        bearerGet(learner, unrelatedToken, downloadPath).statusCode == HttpStatus.FORBIDDEN

        when: 'the published badge no longer requires the source skill'
        owner.removeSkillFromGlobalBadge(sourceProject.projectId, badge.badgeId, sourceSkill.skillId)

        then:
        bearerGet(learner, token, downloadPath).statusCode == HttpStatus.FORBIDDEN
    }

    def "project proxy tokens can only load icon CSS for published global badges their project participates in"() {
        List<String> users = getRandomUsers(2)
        SkillsService owner = createService(users[0])
        SkillsService learner = createService(users[1])
        Map participatingProject = SkillsFactory.createProject(1)
        Map unrelatedProject = SkillsFactory.createProject(2)
        Map skill = SkillsFactory.createSkill(1, 1, 1)
        owner.createProjectAndSubjectAndSkills(participatingProject, SkillsFactory.createSubject(1), [skill])
        skillsService.createProject(unrelatedProject)

        Map badge = [badgeId: 'globalIcons', name: 'Global Badge Icons']
        owner.createGlobalBadge(badge)
        owner.assignSkillToGlobalBadge(participatingProject.projectId, badge.badgeId, skill.skillId)
        File iconFile = new ClassPathResource('/dot2.png').getFile()
        Map uploadedIcon = owner.uploadGlobalIcon(badge, iconFile, true)
        badge.iconClass = uploadedIcon.cssClassName
        owner.updateGlobalBadge(badge)

        // Keep the project credentials off the owner's badge administration client.
        String participatingToken = projectToken(createService(owner.userName), participatingProject.projectId, learner.userName)
        String unrelatedToken = projectToken(skillsService, unrelatedProject.projectId, learner.userName)
        String stylesheet = "badges/${badge.badgeId}/customIconCss"
        String participatingPath = "api/projects/${participatingProject.projectId}/${stylesheet}"
        String unrelatedPath = "api/projects/${unrelatedProject.projectId}/${stylesheet}"

        expect:
        bearerGet(learner, participatingToken, participatingPath).statusCode == HttpStatus.BAD_REQUEST

        when:
        badge.enabled = true
        owner.updateGlobalBadge(badge)
        ResponseEntity<String> css = bearerGet(learner, participatingToken, participatingPath)

        then:
        css.statusCode == HttpStatus.OK
        css.headers.contentType.toString().startsWith('text/css')
        css.body.startsWith(".${badge.badgeId}-dot2png {\tbackground-image: url(\"data:image/png;base64,")
        bearerGet(learner, participatingToken, "api/${stylesheet}").statusCode == HttpStatus.FORBIDDEN
        bearerGet(learner, unrelatedToken, participatingPath).statusCode == HttpStatus.FORBIDDEN
        bearerGet(learner, unrelatedToken, unrelatedPath).statusCode == HttpStatus.BAD_REQUEST
    }

    def "project tokens can read generic client display configuration and configuration for their own project"() {
        SkillsService learner = createService(getRandomUsers(1)[0])
        Map project = SkillsFactory.createProject(1)
        Map otherProject = SkillsFactory.createProject(2)
        skillsService.createProject(project)
        skillsService.createProject(otherProject)
        skillsService.addOrUpdateProjectSetting(project.projectId, 'project.displayName', 'Work Role')
        skillsService.addOrUpdateProjectSetting(otherProject.projectId, 'project.displayName', 'Other Role')
        skillsService.addOrUpdateProjectSetting(project.projectId, 'skills-display-compact-view-default', 'true')
        String token = projectToken(skillsService, project.projectId, learner.userName)
        String path = 'public/clientDisplay/config'

        when:
        ResponseEntity<String> genericConfig = bearerGet(learner, token, path)
        ResponseEntity<String> projectConfig = bearerGet(learner, token, "${path}?projectId=${project.projectId}")
        ResponseEntity<String> otherProjectConfig = bearerGet(learner, token, "${path}?projectId=${otherProject.projectId}")

        then:
        genericConfig.statusCode == HttpStatus.OK
        Map generic = new JsonSlurper().parseText(genericConfig.body)
        generic.projectDisplayName == 'Project'
        generic.compactViewDefault == false
        !generic.containsKey('projectName')
        projectConfig.statusCode == HttpStatus.OK
        Map scoped = new JsonSlurper().parseText(projectConfig.body)
        scoped.projectDisplayName == 'Work Role'
        scoped.compactViewDefault == true
        otherProjectConfig.statusCode == HttpStatus.FORBIDDEN
        learner.getPublicClientDisplayConfigs(otherProject.projectId).projectDisplayName == 'Other Role'
    }

    def "self-proxy tokens cannot access privileged or other-project endpoints for a [#role] requester"() {
        List<String> users = getRandomUsers(2)
        SkillsService requester = role == 'root' ? createRootSkillService(users[0]) : createService(users[0])
        SkillsService otherUser = createService(users[1])
        Map project = createProgressFixture(requester, otherUser)
        Map otherProject = SkillsFactory.createProject(2)
        skillsService.createProject(otherProject)
        if (role == 'admin') {
            skillsService.addProjectAdmin(project.projectId, requester.userName)
        }

        when:
        ResponseEntity<String> tokenResponse = requester.wsHelper.rawGet(
                "api/projects/${project.projectId}/token?proxy_user=${otherUser.userName}", [:])

        then:
        tokenResponse.statusCode == HttpStatus.OK
        String token = new JsonSlurper().parseText(tokenResponse.body).access_token
        bearerGet(requester, token, "api/projects/${project.projectId}/summary").statusCode == HttpStatus.OK
        bearerGet(requester, token, "admin/projects/${project.projectId}").statusCode == HttpStatus.FORBIDDEN
        bearerGet(requester, token, 'root/users').statusCode == HttpStatus.FORBIDDEN
        bearerGet(requester, token, "api/projects/${otherProject.projectId}/summary").statusCode == HttpStatus.FORBIDDEN

        where:
        role << ['learner', 'admin', 'root']
    }

    def "admin-issued token retains the path-selected identity with caller parameters [#query]"() {
        List<String> users = getRandomUsers(2)
        SkillsService selectedUser = createService(users[0])
        SkillsService otherUser = createService(users[1])
        Map project = createProgressFixture(selectedUser, otherUser)
        String parameters = query.replace('OTHER', otherUser.userName)

        when:
        ResponseEntity<String> tokenResponse = skillsService.wsHelper.rawGet(
                "admin/projects/${project.projectId}/token/${selectedUser.userName}${parameters ? '?' + parameters : ''}", [:])

        then:
        tokenResponse.statusCode == HttpStatus.OK
        String token = new JsonSlurper().parseText(tokenResponse.body).access_token
        ResponseEntity<String> summary = bearerGet(selectedUser, token, "api/projects/${project.projectId}/summary")
        summary.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(summary.body).points == 100

        where:
        query << ['', 'proxy_user=OTHER', 'proxy_user=OTHER&proxy_user=OTHER&grant_type=password&grant_type=password']
    }

    def "proxy description validation and prefix handling use only the authorized project"() {
        List<String> users = getRandomUsers(2)
        SkillsService owner = createService(users[0])
        SkillsService learner = createService(users[1])
        Map project = SkillsFactory.createProject(1)
        Map otherProject = SkillsFactory.createProject(2)
        owner.createProject(project)
        owner.createProject(otherProject)
        String token = projectToken(owner, project.projectId, learner.userName)
        String base = "api/projects/${project.projectId}/validation"
        String otherBase = "api/projects/${otherProject.projectId}/validation"

        when:
        ResponseEntity<String> valid = bearerRequest(owner, token, HttpMethod.POST, "${base}/description",
                [value: 'Please approve this', projectId: project.projectId])
        ResponseEntity<String> invalid = bearerRequest(owner, token, HttpMethod.POST, "${base}/description", [value: 'jabberwocky'])
        ResponseEntity<String> prefixed = bearerRequest(owner, token, HttpMethod.POST, "${base}/addPrefixToInvalidParagraphs",
                [value: 'jabberwocky', prefix: '(A) ', projectId: project.projectId])

        then:
        valid.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(valid.body).valid
        invalid.statusCode == HttpStatus.OK
        !new JsonSlurper().parseText(invalid.body).valid
        prefixed.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(prefixed.body).newDescription.contains('(A) jabberwocky')
        ['description', 'addPrefixToInvalidParagraphs'].every { String operation ->
            List<Map> conflicts = [[projectId: 'anotherProject'], [quizId: 'quiz1'],
                                   [globalBadgeId: 'badge1'], [useProtectedCommunityValidator: 'true']]
            conflicts.every { Map context ->
                ResponseEntity<String> response = bearerRequest(owner, token, HttpMethod.POST, "${base}/${operation}",
                        [value: 'Please approve this', prefix: '(A) '] + context)
                response.statusCode == HttpStatus.BAD_REQUEST && new JsonSlurper().parseText(response.body).errorCode == 'BadParam'
            }
        }
        bearerRequest(owner, token, HttpMethod.POST, "${base}/description?projectId=anotherProject&quizId=quiz1",
                [value: 'Please approve this']).statusCode == HttpStatus.OK
        bearerRequest(owner, token, HttpMethod.POST, "${otherBase}/description",
                [value: 'Please approve this', projectId: project.projectId]).statusCode == HttpStatus.FORBIDDEN
        bearerRequest(learner, token, HttpMethod.POST, "${otherBase}/addPrefixToInvalidParagraphs",
                [value: 'jabberwocky', prefix: '(A) ', projectId: otherProject.projectId]).statusCode == HttpStatus.FORBIDDEN
        bearerRequest(owner, token, HttpMethod.POST, 'api/validation/description',
                [value: 'Please approve this', projectId: project.projectId]).statusCode == HttpStatus.FORBIDDEN
        bearerRequest(owner, token, HttpMethod.POST, 'api/validation/addPrefixToInvalidParagraphs',
                [value: 'jabberwocky', prefix: '(A) ', projectId: project.projectId]).statusCode == HttpStatus.FORBIDDEN
        learner.wsHelper.rawRequest(HttpMethod.POST, 'api/validation/description', [value: 'Please approve this']).statusCode == HttpStatus.OK
    }

    def "the URL project selects #community rules for description validation and prefix handling"() {
        SkillsService learner = createService(getRandomUsers(1).first())
        SkillsService root = createRootSkillService()
        root.saveUserTag(skillsService.userName, 'dragons', ['DivineDragon'])
        root.saveUserTag(learner.userName, 'dragons', ['DivineDragon'])
        Map project = SkillsFactory.createProject() + [enableProtectedUserCommunity: protectedCommunity]
        skillsService.createProject(project)
        String token = learnerToken(learner, project.projectId)
        String base = "api/projects/${project.projectId}/validation"
        String prefix = '(A) '
        Map body = [value: 'A jabberwocky paragraph\n\nA divinedragon paragraph']

        when:
        ResponseEntity<String> description = bearerRequest(learner, token, HttpMethod.POST, "${base}/description", body)
        ResponseEntity<String> prefixed = bearerRequest(learner, token, HttpMethod.POST, "${base}/addPrefixToInvalidParagraphs",
                body + [prefix: prefix])

        then:
        description.statusCode == HttpStatus.OK
        Map validation = new JsonSlurper().parseText(description.body)
        validation.valid == false
        validation.msg == expectedMessage
        prefixed.statusCode == HttpStatus.OK
        String newDescription = new JsonSlurper().parseText(prefixed.body).newDescription
        newDescription.contains(prefix + invalidParagraph)
        newDescription.contains(validParagraph)
        !newDescription.contains(prefix + validParagraph)

        where:
        community   | protectedCommunity | invalidParagraph           | validParagraph             | expectedMessage
        'default'   | false              | 'A jabberwocky paragraph'  | 'A divinedragon paragraph' | 'paragraphs may not contain jabberwocky'
        'protected' | true               | 'A divinedragon paragraph' | 'A jabberwocky paragraph'  | 'May not contain divinedragon word'
    }

    def "project-scoped validation denies both routes after the learner loses community membership"() {
        SkillsService learner = createService(getRandomUsers(1).first())
        SkillsService root = createRootSkillService()
        root.saveUserTag(skillsService.userName, 'dragons', ['DivineDragon'])
        root.saveUserTag(learner.userName, 'dragons', ['DivineDragon'])
        Map project = SkillsFactory.createProject() + [enableProtectedUserCommunity: true]
        skillsService.createProject(project)
        String token = learnerToken(learner, project.projectId)
        String base = "api/projects/${project.projectId}/validation"
        Map body = [value: 'A divinedragon paragraph']
        Map prefixBody = body + [prefix: '(A) ']

        expect:
        bearerRequest(learner, token, HttpMethod.POST, "${base}/description", body).statusCode == HttpStatus.OK
        bearerRequest(learner, token, HttpMethod.POST, "${base}/addPrefixToInvalidParagraphs", prefixBody).statusCode == HttpStatus.OK

        when:
        runInTransaction { userTagRepo.deleteByUserId(learner.userName) }

        then:
        bearerRequest(learner, token, HttpMethod.POST, "${base}/description", body).statusCode == HttpStatus.FORBIDDEN
        bearerRequest(learner, token, HttpMethod.POST, "${base}/addPrefixToInvalidParagraphs", prefixBody).statusCode == HttpStatus.FORBIDDEN
    }

    def "project-scoped description validation rejects protected attachments in an ordinary project"() {
        SkillsService learner = createService(getRandomUsers(1).first())
        SkillsService root = createRootSkillService()
        root.saveUserTag(skillsService.userName, 'dragons', ['DivineDragon'])
        root.saveUserTag(learner.userName, 'dragons', ['DivineDragon'])
        Map ordinaryProject = SkillsFactory.createProject(1)
        Map protectedProject = SkillsFactory.createProject(2) + [enableProtectedUserCommunity: true]
        skillsService.createProject(ordinaryProject)
        skillsService.createProject(protectedProject)
        Map ordinaryAttachment = skillsService.uploadAttachment('ordinary.pdf', 'Ordinary attachment', ordinaryProject.projectId)
        Map protectedAttachment = skillsService.uploadAttachment('protected.pdf', 'Protected attachment', protectedProject.projectId)
        String token = learnerToken(learner, ordinaryProject.projectId)
        String path = "api/projects/${ordinaryProject.projectId}/validation/description"
        String ordinaryDescription = "See [ordinary file](/api/download/${ordinaryAttachment.uuid})"
        String protectedDescription = "See [protected file](/api/download/${protectedAttachment.uuid})"

        when:
        ResponseEntity<String> allowed = bearerRequest(learner, token, HttpMethod.POST, path,
                [value: ordinaryDescription])
        ResponseEntity<String> rejected = bearerRequest(learner, token, HttpMethod.POST, path,
                [value: protectedDescription])

        then:
        allowed.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(allowed.body).valid == true
        rejected.statusCode == HttpStatus.OK
        Map validation = new JsonSlurper().parseText(rejected.body)
        validation.valid == false
        validation.msg == 'Attachment [protected file] is not allowed to be copied'
    }

    def "project-scoped prefix handling rejects a #prefixState prefix with BadParam"() {
        SkillsService learner = createService(getRandomUsers(1).first())
        Map project = SkillsFactory.createProject()
        skillsService.createProject(project)
        String token = learnerToken(learner, project.projectId)
        String path = "api/projects/${project.projectId}/validation/addPrefixToInvalidParagraphs"

        when:
        ResponseEntity<String> response = bearerRequest(learner, token, HttpMethod.POST, path,
                [projectId: project.projectId, value: 'A jabberwocky paragraph'] + prefixField)

        then:
        response.statusCode == HttpStatus.BAD_REQUEST
        Map error = new JsonSlurper().parseText(response.body)
        error.errorCode == 'BadParam'
        error.explanation == 'prefix was not provided.'

        where:
        prefixState       | prefixField
        'missing'         | [:]
        'empty'           | [prefix: '']
        'whitespace-only' | [prefix: '   ']
    }

    def "proxy page visits are restricted to the authorized project using #method"() {
        List<String> users = getRandomUsers(2)
        SkillsService owner = createService(users[0])
        SkillsService learner = createService(users[1])
        Map project = SkillsFactory.createProject()
        owner.createProject(project)
        String token = projectToken(owner, project.projectId, learner.userName)
        Map visit = [path: '/subjects/subj1', fullPath: '/subjects/subj1', hostname: 'localhost', skillDisplay: false]
        String path = "api/projects/${project.projectId}/pageVisit"

        expect:
        bearerRequest(owner, token, method, path, visit).statusCode == HttpStatus.OK
        bearerRequest(owner, token, method, "${path}?projectId=anotherProject&userId=${owner.userName}", visit).statusCode == HttpStatus.OK
        bearerRequest(owner, token, method, path, visit + [projectId: project.projectId]).statusCode == HttpStatus.OK
        bearerRequest(owner, token, method, path, visit + [projectId: 'anotherProject']).statusCode == HttpStatus.BAD_REQUEST
        bearerRequest(owner, token, method, 'api/projects/anotherProject/pageVisit', visit).statusCode == HttpStatus.FORBIDDEN
        bearerRequest(owner, token, method, 'api/pageVisit', visit + [projectId: project.projectId]).statusCode == HttpStatus.FORBIDDEN

        where:
        method << [HttpMethod.POST, HttpMethod.PUT]
    }

    def "a #tokenType token can access a catalog quiz only after the import is finalized"() {
        SkillsService learner = createService(getRandomUsers(1).first())
        Map source = SkillsFactory.createProject(1)
        Map importing = SkillsFactory.createProject(2)
        Map importingSubject = SkillsFactory.createSubject(2, 1)
        Map quiz = QuizDefFactory.createQuiz()
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs(QuizDefFactory.createChoiceQuestions())
        Map sourceSkill = quizSkill(quiz.quizId)
        skillsService.createProjectAndSubjectAndSkills(source, SkillsFactory.createSubject(1, 1), [sourceSkill])
        skillsService.createProjectAndSubjectAndSkills(importing, importingSubject, [])
        skillsService.exportSkillToCatalog(source.projectId, sourceSkill.skillId)
        skillsService.importSkillFromCatalog(importing.projectId, importingSubject.subjectId, source.projectId, sourceSkill.skillId)
        Map attachment = skillsService.uploadAttachment('quiz.pdf', 'Quiz attachment', null, null, quiz.quizId)
        Map attempt = learner.startQuizAttempt(quiz.quizId).body
        learner.reportQuizAnswer(quiz.quizId, attempt.id, attempt.questions[0].answerOptions[0].id)
        String token = tokenType == 'project-secret' ? projectToken(skillsService, importing.projectId, learner.userName) : learnerToken(learner, importing.projectId)
        String quizPath = "api/quizzes/${quiz.quizId}"
        String attemptPath = "api/quizAttempts/${attempt.id}"
        String completionPath = "${quizPath}/attempt/${attempt.id}/complete"
        String downloadPath = "api/download/${attachment.uuid}"
        Map context = [projectId: importing.projectId, skillId: sourceSkill.skillId]
        Map validation = [quizId: quiz.quizId, value: 'My answer']

        expect: 'a quiz linked only to the source project is outside the token scope'
        bearerGet(learner, token, quizPath).statusCode == HttpStatus.FORBIDDEN
        bearerRequest(learner, token, HttpMethod.POST, "${quizPath}/attempt", context).statusCode == HttpStatus.FORBIDDEN
        bearerRequest(learner, token, HttpMethod.POST, completionPath).statusCode == HttpStatus.FORBIDDEN
        bearerGet(learner, token, attemptPath).statusCode == HttpStatus.FORBIDDEN
        bearerGet(learner, token, downloadPath).statusCode == HttpStatus.FORBIDDEN
        bearerRequest(learner, token, HttpMethod.POST, 'api/validation/description', validation).statusCode == HttpStatus.FORBIDDEN
        bearerRequest(learner, token, HttpMethod.POST, 'api/validation/addPrefixToInvalidParagraphs',
                validation + [prefix: '(A) ']).statusCode == HttpStatus.FORBIDDEN

        when: 'the import is finalized'
        skillsService.finalizeSkillsImportFromCatalog(importing.projectId)
        ResponseEntity<String> completion = bearerRequest(learner, token, HttpMethod.POST, completionPath)

        then:
        bearerGet(learner, token, quizPath).statusCode == HttpStatus.OK
        completion.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(completion.body).passed
        bearerGet(learner, token, attemptPath).statusCode == HttpStatus.OK
        bearerGet(learner, token, downloadPath).body == 'Quiz attachment'
        bearerRequest(learner, token, HttpMethod.POST, 'api/validation/description', validation).statusCode == HttpStatus.OK

        where:
        tokenType << ['learner-session', 'project-secret']
    }

    def "quiz answer validation and prefix handling require a token with access to the protected quiz"() {
        SkillsService member = createService(getRandomUsers(1).first())
        SkillsService root = createRootSkillService()
        root.saveUserTag(skillsService.userName, 'dragons', ['DivineDragon'])
        root.saveUserTag(member.userName, 'dragons', ['DivineDragon'])
        Map project = SkillsFactory.createProject() + [enableProtectedUserCommunity: true]
        Map quiz = QuizDefFactory.createQuiz() + [enableProtectedUserCommunity: true]
        skillsService.createQuizDef(quiz)
        skillsService.createProjectAndSubjectAndSkills(project, SkillsFactory.createSubject(), [quizSkill(quiz.quizId)])
        String memberToken = learnerToken(member, project.projectId)
        String delegatedToken = projectToken(skillsService, project.projectId, member.userName)
        String descriptionPath = 'api/validation/description'
        String prefixPath = 'api/validation/addPrefixToInvalidParagraphs'
        Map body = [quizId: quiz.quizId, value: 'A divinedragon answer']
        Map prefixBody = body + [prefix: '(A) ']

        when:
        ResponseEntity<String> validation = bearerRequest(member, memberToken, HttpMethod.POST, descriptionPath, body)
        ResponseEntity<String> prefixed = bearerRequest(member, memberToken, HttpMethod.POST, prefixPath, prefixBody)

        then:
        validation.statusCode == HttpStatus.OK
        Map validationResult = new JsonSlurper().parseText(validation.body)
        !validationResult.valid
        validationResult.msg == 'May not contain divinedragon word'
        prefixed.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(prefixed.body).newDescription.contains('(A) A divinedragon answer')

        bearerRequest(member, delegatedToken, HttpMethod.POST, prefixPath, prefixBody).statusCode == HttpStatus.OK
        bearerRequest(member, memberToken, HttpMethod.POST, prefixPath,
                prefixBody + [useProtectedCommunityValidator: 'true']).statusCode == HttpStatus.FORBIDDEN

        when: 'the learner loses community access after token issuance'
        runInTransaction { userTagRepo.deleteByUserId(member.userName) }

        then:
        bearerRequest(member, memberToken, HttpMethod.POST, descriptionPath, body).statusCode == HttpStatus.FORBIDDEN
        bearerRequest(member, memberToken, HttpMethod.POST, prefixPath, prefixBody).statusCode == HttpStatus.FORBIDDEN
        bearerRequest(member, delegatedToken, HttpMethod.POST, prefixPath, prefixBody).statusCode == HttpStatus.FORBIDDEN
    }

    def "quiz attachment downloads require a token with access to the protected quiz"() {
        SkillsService member = createService(getRandomUsers(1).first())
        SkillsService root = createRootSkillService()
        root.saveUserTag(skillsService.userName, 'dragons', ['DivineDragon'])
        root.saveUserTag(member.userName, 'dragons', ['DivineDragon'])
        Map project = SkillsFactory.createProject() + [enableProtectedUserCommunity: true]
        Map quiz = QuizDefFactory.createQuiz() + [enableProtectedUserCommunity: true]
        skillsService.createQuizDef(quiz)
        skillsService.createProjectAndSubjectAndSkills(project, SkillsFactory.createSubject(), [quizSkill(quiz.quizId)])
        String content = 'Protected quiz attachment'
        Map attachment = skillsService.uploadAttachment('quiz.pdf', content, null, null, quiz.quizId)
        String path = "api/download/${attachment.uuid}"
        String memberToken = learnerToken(member, project.projectId)
        String delegatedToken = projectToken(skillsService, project.projectId, member.userName)

        when:
        ResponseEntity<String> download = bearerGet(member, memberToken, path)

        then:
        download.statusCode == HttpStatus.OK
        download.body == content
        bearerGet(member, delegatedToken, path).body == content

        when: 'the learner loses community access after token issuance'
        runInTransaction { userTagRepo.deleteByUserId(member.userName) }

        then:
        bearerGet(member, memberToken, path).statusCode == HttpStatus.FORBIDDEN
        bearerGet(member, delegatedToken, path).statusCode == HttpStatus.FORBIDDEN
    }

    def "copying an attachment into a linked quiz requires proxy access to the original"() {
        SkillsService owner = createService(getRandomUsers(1).first())
        Map project = SkillsFactory.createProject(1)
        Map otherProject = SkillsFactory.createProject(2)
        Map quiz = QuizDefFactory.createQuiz()
        owner.createQuizDef(quiz)
        owner.createProjectAndSubjectAndSkills(project, SkillsFactory.createSubject(), [quizSkill(quiz.quizId)])
        owner.createProject(otherProject)
        Map uploaded = owner.uploadAttachment('original.pdf', 'Original attachment', otherProject.projectId)
        Attachment original = attachmentService.getAttachment(uploaded.uuid)
        assert original.userId == owner.userName

        UserInfo caller = new UserInfo(username: owner.userName, proxied: true,
                proxyingSystemId: project.projectId, learnerSessionToken: true)
        SpringSecurityContext previousContext = SecurityContextHolder.getContext()
        SpringSecurityContext proxyContext = SecurityContextHolder.createEmptyContext()
        proxyContext.authentication = UsernamePasswordAuthenticationToken.authenticated(caller, null, [])

        when:
        SecurityContextHolder.setContext(proxyContext)
        try {
            attachmentService.copyAttachmentWithNewUuid(original, null, quiz.quizId)
        } finally {
            SecurityContextHolder.setContext(previousContext)
        }

        then:
        thrown(AccessDeniedException)
    }

    private Map<String, String> createLegacySkillWithAttachments(SkillsService owner, int number, String legacyId, Resource video, Resource slides) {
        Map project = SkillsFactory.createProject(number)
        Map skill = SkillsFactory.createSkill(number) + [pointIncrement: 100]
        owner.createProjectAndSubjectAndSkills(project, SkillsFactory.createSubject(number, 1), [skill])
        ProjDef storedProject = projDefRepo.findByProjectId(project.projectId)
        storedProject.projectId = legacyId
        projDefRepo.save(storedProject)

        String skillId = skill.skillId
        String videoUrl = owner.saveSkillVideoAttributes(legacyId, skillId, [file: video]).videoUrl
        String slidesUrl = owner.saveSlidesAttributes(legacyId, skillId, [file: slides]).url
        String handoutUrl = owner.uploadAttachment('handout.pdf', "Handout from project ${number}", legacyId, skillId).href
        String description = "[Handout](${handoutUrl})"
        owner.updateSkill(skill + [projectId: legacyId, description: description])
        return [projectId: legacyId, skillId: skillId, videoUrl: videoUrl, slidesUrl: slidesUrl, handoutUrl: handoutUrl]
    }

    private static Map quizSkill(String quizId) {
        return SkillsFactory.createSkill(1, 1, 1, 0, 1, 0, 100) + [selfReportingType: SkillDef.SelfReportingType.Quiz, quizId: quizId]
    }

    private Map createProgressFixture(SkillsService requester, SkillsService otherUser) {
        Map project = SkillsFactory.createProject()
        skillsService.createProject(project)
        skillsService.createSubject(SkillsFactory.createSubject())
        Map requesterSkill = SkillsFactory.createSkill(1, 1, 1, 0, 1, 480, 100)
        Map otherUserSkill = SkillsFactory.createSkill(1, 1, 2, 0, 1, 480, 200)
        skillsService.createSkill(requesterSkill)
        skillsService.createSkill(otherUserSkill)
        Map learnerSkill = SkillsFactory.createSkill(1, 1, 3, 0, 1, 480, 100)
        learnerSkill.selfReportingType = SkillDef.SelfReportingType.HonorSystem
        skillsService.createSkill(learnerSkill)
        skillsService.addSkill(requesterSkill, requester.userName)
        skillsService.addSkill(otherUserSkill, otherUser.userName)
        return project
    }

    private ResponseEntity<String> bearerGet(SkillsService client, String token, String path) {
        return bearerRequest(client, token, HttpMethod.GET, path)
    }

    private String legacyProjectToken(SkillsService learner, String projectId) {
        // Model an unexpired token from the same deployment before the new claims were issued.
        Instant now = Instant.now()
        JwtClaimsSet legacyClaims = JwtClaimsSet.builder()
                .issuer(learner.wsHelper.skillsService)
                .subject(projectId)
                .audience([projectId])
                .issuedAt(now)
                .expiresAt(now.plusSeconds(600))
                .claim(AuthorizationServerConfig.SKILLS_PROXY_USER, learner.userName)
                .build()
        return new NimbusJwtEncoder(jwtKeySource).encode(JwtEncoderParameters.from(legacyClaims)).tokenValue
    }

    private String projectToken(SkillsService owner, String projectId, String userId) {
        owner.setProxyCredentials(projectId, owner.getClientSecret(projectId))
        return owner.wsHelper.getTokenForUser(userId)
    }

    private String learnerToken(SkillsService learner, String projectId) {
        ResponseEntity<String> response = learner.wsHelper.rawGet("api/projects/${projectId}/token", [:])
        assert response.statusCode == HttpStatus.OK
        String token = new JsonSlurper().parseText(response.body).access_token
        assert token
        return token
    }

    private ResponseEntity<String> bearerRequest(SkillsService client, String token, HttpMethod method, String path, Object body = null) {
        client.wsHelper.restTemplateWrapper.authenticationToken = "Bearer ${token}"
        try {
            return client.wsHelper.rawRequest(method, path, body)
        } finally {
            client.wsHelper.restTemplateWrapper.authenticationToken = null
        }
    }
}
