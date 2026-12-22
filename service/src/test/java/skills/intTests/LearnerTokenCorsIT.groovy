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
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.client.HttpClientErrorException
import skills.SpringBootApp
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.QuizDefFactory
import skills.intTests.utils.SkillsFactory
import skills.intTests.utils.SkillsService
import spock.lang.IgnoreIf

@IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
@SpringBootTest(properties = [
        'skills.authorization.corsAllowedOriginPatterns=https://trusted.example',
        'skills.authorization.corsConf.allowCredentials=true'
], webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, classes = SpringBootApp)
class LearnerTokenCorsIT extends DefaultIntSpec {

    def 'an allowed credentialed cross-origin token exchange grants project access but not quiz access'() {
        SkillsService learner = createService(getRandomUsers(1)[0])
        Map project = SkillsFactory.createProject()
        Map skill = SkillsFactory.createSkills(1, 1, 1, 100)[0]
        skillsService.createProjectAndSubjectAndSkills(project, SkillsFactory.createSubject(), [skill])
        skillsService.addSkill(skill, learner.userName)
        Map quiz = QuizDefFactory.createQuiz()
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs(QuizDefFactory.createChoiceQuestions())
        skillsService.createSkill(SkillsFactory.createSkill(1, 1, 2, 0, 1, 0, 100) +
                [selfReportingType: 'Quiz', quizId: quiz.quizId])

        // The JDK transport strips Origin. Use Apache HTTP and the learner's actual session cookie.
        learner.wsHelper.restTemplateWrapper.setRequestFactory(learner.wsHelper.restTemplateWrapper.getHttpRequestFactory())
        learner.getCurrentUser()
        String sessionCookie = learner.getSessionCookie()
        assert sessionCookie
        String origin = 'https://trusted.example'
        HttpHeaders headers = new HttpHeaders()
        headers.setOrigin(origin)
        headers.set(HttpHeaders.COOKIE, sessionCookie)
        String projectUrl = "${learner.wsHelper.skillsService}/api/projects/${project.projectId}"
        String quizUrl = "${learner.wsHelper.skillsService}/api/quizzes/${quiz.quizId}"

        when:
        ResponseEntity<String> exchange = learner.exchange("${projectUrl}/token", HttpMethod.GET, new HttpEntity<>(headers), String)

        then:
        exchange.statusCode == HttpStatus.OK
        exchange.headers.accessControlAllowOrigin == origin
        exchange.headers.getFirst(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS) == 'true'

        when:
        String token = new JsonSlurper().parseText(exchange.body).access_token
        assert token
        HttpHeaders bearerHeaders = new HttpHeaders()
        bearerHeaders.setOrigin(origin)
        bearerHeaders.setBearerAuth(token)
        HttpEntity<?> bearerRequest = new HttpEntity<>(bearerHeaders)
        ResponseEntity<String> summary = learner.exchange("${projectUrl}/summary", HttpMethod.GET, bearerRequest, String)

        then:
        summary.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(summary.body).points == 100

        when:
        learner.exchange(quizUrl, HttpMethod.GET, bearerRequest, String)

        then:
        HttpClientErrorException quizInfoDenied = thrown()
        quizInfoDenied.statusCode == HttpStatus.FORBIDDEN

        when:
        String csrfCookie = summary.headers.getOrEmpty(HttpHeaders.SET_COOKIE)
                .find { String cookie -> cookie.startsWith('XSRF-TOKEN=') }?.split(';')?.first()
        assert csrfCookie
        bearerHeaders.set(HttpHeaders.COOKIE, csrfCookie)
        bearerHeaders.set('X-XSRF-TOKEN', csrfCookie.substring('XSRF-TOKEN='.length()))
        learner.exchange("${quizUrl}/attempt", HttpMethod.POST, new HttpEntity<>(bearerHeaders), String)

        then:
        HttpClientErrorException quizStartDenied = thrown()
        quizStartDenied.statusCode == HttpStatus.FORBIDDEN
        !quizStartDenied.responseBodyAsString.contains('CsrfValidationFailed')
    }
}
