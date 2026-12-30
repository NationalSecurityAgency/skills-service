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
package skills.intTests.userActions

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.context.TestPropertySource
import org.springframework.util.LinkedMultiValueMap
import org.springframework.util.MultiValueMap
import skills.auth.UserAuthService
import skills.auth.UserInfo
import skills.auth.adminAttribution.AdminAttributionProperties
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.QuizDefFactory
import skills.intTests.utils.RestTemplateWrapper
import skills.intTests.utils.SkillsService
import skills.storage.model.UserAttrs
import skills.storage.model.auth.RoleName
import spock.lang.IgnoreIf

import static skills.intTests.utils.SkillsFactory.createProject

@IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
@TestPropertySource(properties = [
        'skills.authorization.adminAttribution.enabled=true',
        'skills.authorization.verifyEmailAddresses=true'
])
class AdminAttributionAccountEligibilityIT extends DefaultIntSpec {
    @Autowired
    AdminAttributionProperties attributionProperties

    @Autowired
    UserAuthService userAuthService

    @Autowired
    PasswordEncoder passwordEncoder

    def doSetup() {
        // Each case seeds its own accounts under the email verification policy.
        dataResetHelper.resetData()
    }

    def cleanup() {
        attributionProperties.allowedRequesters = [] as Set
    }

    def 'an unverified administrator cannot be attributed when email verification is required'() {
        given:
        List<String> addresses = getRandomUsers(2, false)*.concat('@skills.test')
        String requesterId = addresses[0]
        String actorId = addresses[1]
        String password = 'attribution-test-password'
        userAuthService.createUser(new UserInfo(username: requesterId, email: requesterId, emailVerified: true,
                firstName: 'Verified', lastName: 'Requester', password: passwordEncoder.encode(password)))
        // An unverified account can predate the requirement to confirm email before account creation.
        userAuthService.createUser(new UserInfo(username: actorId, email: actorId, emailVerified: false,
                firstName: 'Unverified', lastName: 'Administrator', password: passwordEncoder.encode(password)))
        SkillsService requester = createService(requesterId, password)
        attributionProperties.allowedRequesters = [requester.userName.toLowerCase(Locale.ROOT)] as Set
        Map resource = quizResource ? QuizDefFactory.createQuiz() : createProject()
        String id = quizResource ? resource.quizId : resource.projectId
        String path = "/admin/${quizResource ? 'quiz-definitions' : 'projects'}/${id}"
        if (quizResource) {
            requester.createQuizDef(resource)
            requester.addQuizUserRole(id, actorId, RoleName.ROLE_QUIZ_ADMIN.name())
        } else {
            requester.createProject(resource)
            requester.addProjectAdmin(id, actorId)
        }
        long historyCount = (quizResource ? requester.getUserActionsForQuiz(id) : requester.getUserActionsForProject(id)).count
        HttpHeaders headers = new HttpHeaders()
        headers.set('X-SkillTree-Acting-User', actorId)
        MultiValueMap<String, String> loginForm = new LinkedMultiValueMap<>()
        loginForm.add('username', actorId)
        loginForm.add('password', password)
        RestTemplateWrapper anonymous = new RestTemplateWrapper()

        expect:
        anonymous.postForEntity("http://localhost:${localPort}/performLogin", loginForm, String).statusCode == HttpStatus.UNAUTHORIZED

        when:
        ResponseEntity<Map> rejected = requester.requestWithHeaders(path, HttpMethod.POST,
                resource + [name: 'Must not change'], headers)

        then:
        rejected.statusCode == HttpStatus.FORBIDDEN
        (quizResource ? requester.getQuizDef(id) : requester.getProject(id)).name == resource.name
        (quizResource ? requester.getUserActionsForQuiz(id) : requester.getUserActionsForProject(id)).count == historyCount

        when:
        UserAttrs actorAttrs = userAttrsRepo.findByUserIdIgnoreCase(actorId)
        actorAttrs.emailVerified = 'true'
        userAttrsRepo.save(actorAttrs)
        ResponseEntity<Map> accepted = requester.requestWithHeaders(path, HttpMethod.POST,
                resource + [name: 'Eligible attributed edit'], headers)
        Map edit = (quizResource ? requester.getUserActionsForQuiz(id) : requester.getUserActionsForProject(id))
                .data.find { Map row -> row.action == 'Edit' }

        then:
        accepted.statusCode == HttpStatus.OK
        (quizResource ? requester.getQuizDef(id) : requester.getProject(id)).name == 'Eligible attributed edit'
        edit.userId == actorId.toLowerCase(Locale.ROOT)
        (quizResource ? requester.getQuizUserActionAttributes(id, edit.id as Long) :
                requester.getProjectUserActionAttributes(id, edit.id as Long)).requestingSystemUserId == requester.userName.toLowerCase(Locale.ROOT)

        where:
        quizResource << [false, true]
    }
}
