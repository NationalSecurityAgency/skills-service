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

import groovy.json.JsonSlurper
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.QuizDefFactory
import skills.intTests.utils.SkillsFactory
import skills.intTests.utils.SkillsService
import skills.storage.model.SkillDef
import spock.lang.IgnoreIf

@IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
class UserTokenSecuritySpecs extends DefaultIntSpec {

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

    def "proxy tokens can read only the user ID and cannot change profile or preferences using #method"() {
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
        new JsonSlurper().parseText(proxyUserInfo.body) == [userId: victim.userName]

        where:
        method << [HttpMethod.POST, HttpMethod.PUT]
    }

    def "project proxy tokens cannot read or mutate global quiz attempts"() {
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
        Map project = SkillsFactory.createProject()
        owner.createProject(project)
        String token = projectToken(owner, project.projectId, learner.userName)
        String base = "api/projects/${project.projectId}/validation"

        when:
        ResponseEntity<String> valid = bearerRequest(owner, token, HttpMethod.POST, "${base}/description", [value: 'Please approve this'])
        ResponseEntity<String> invalid = bearerRequest(owner, token, HttpMethod.POST, "${base}/description", [value: 'jabberwocky'])
        ResponseEntity<String> prefixed = bearerRequest(owner, token, HttpMethod.POST, "${base}/addPrefixToInvalidParagraphs",
                [value: 'jabberwocky', prefix: '(A) '])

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
        bearerRequest(owner, token, HttpMethod.POST, 'api/projects/anotherProject/validation/description',
                [value: 'Please approve this', projectId: project.projectId]).statusCode == HttpStatus.FORBIDDEN
        bearerRequest(owner, token, HttpMethod.POST, 'api/validation/description',
                [value: 'Please approve this', projectId: project.projectId]).statusCode == HttpStatus.FORBIDDEN
        bearerRequest(owner, token, HttpMethod.POST, 'api/validation/addPrefixToInvalidParagraphs',
                [value: 'jabberwocky', prefix: '(A) ', projectId: project.projectId]).statusCode == HttpStatus.FORBIDDEN
        learner.wsHelper.rawRequest(HttpMethod.POST, 'api/validation/description', [value: 'Please approve this']).statusCode == HttpStatus.OK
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

    private String projectToken(SkillsService owner, String projectId, String userId) {
        owner.setProxyCredentials(projectId, owner.getClientSecret(projectId))
        return owner.wsHelper.getTokenForUser(userId)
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
