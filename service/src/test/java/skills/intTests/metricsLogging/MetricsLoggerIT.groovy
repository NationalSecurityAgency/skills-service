/**
 * Copyright 2025 SkillTree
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
package skills.intTests.metricsLogging

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.core.WireMockConfiguration
import groovy.util.logging.Slf4j
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import skills.SpringBootApp
import skills.controller.request.model.PageVisitRequest
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.SkillsFactory
import skills.intTests.utils.SkillsService
import skills.utils.WaitFor
import spock.lang.IgnoreIf

import static com.github.tomakehurst.wiremock.client.WireMock.*
import static com.google.common.net.HttpHeaders.CONTENT_TYPE

@Slf4j
@SpringBootTest(properties = [
        'skills.external.metrics.enabled=true',
        'skills.config.ui.enablePageVisitReporting=true',
        'skills.external.metrics.minNumOfThreads=1',
        'skills.external.metrics.maxNumOfThreads=2',
        'skills.external.metrics.queueCapacity=2',
        'skills.external.metrics.endpoint.url=http://localhost:8082/metrics'
], webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, classes = SpringBootApp)
class MetricsLoggerIT extends DefaultIntSpec {

    WireMockServer mockServer

    def setup() {
        mockServer = new WireMockServer(WireMockConfiguration.wireMockConfig()
                .port(8082)
        )
        mockServer.start();
    }

    def cleanup() {
        mockServer.stop()
    }

    @IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
    def "project proxy telemetry records the authorized project and authenticated learner"() {
        List<String> users = getRandomUsers(2)
        SkillsService learner = createService(users[0])
        SkillsService otherUser = createService(users[1])
        Map project = SkillsFactory.createProject()
        skillsService.createProject(project)
        mockServer.stubFor(put('/metrics').willReturn(okJson('{}')))
        skillsService.setProxyCredentials(project.projectId, skillsService.getClientSecret(project.projectId))
        String token = skillsService.wsHelper.getTokenForUser(learner.userName)
        Map visit = [path: '/subjects/subj1', fullPath: '/subjects/subj1', hostname: 'localhost',
                     skillDisplay: false, userId: otherUser.userName, requestedUserId: otherUser.userName]

        when:
        learner.wsHelper.restTemplateWrapper.authenticationToken = "Bearer ${token}"
        try {
            assert learner.wsHelper.rawRequest(HttpMethod.PUT,
                    "api/projects/${project.projectId}/pageVisit?projectId=anotherProject&userId=${otherUser.userName}", visit).statusCode == HttpStatus.OK
        } finally {
            learner.wsHelper.restTemplateWrapper.authenticationToken = null
        }

        then:
        WaitFor.wait {
            mockServer.findAll(putRequestedFor(urlEqualTo('/metrics'))
                    .withRequestBody(matchingJsonPath('$.attributes.type', equalTo('PageVisit')))
                    .withRequestBody(matchingJsonPath('$.attributes.projectId', equalTo(project.projectId)))
                    .withRequestBody(matchingJsonPath('$.attributes.requestedUserId', equalTo(learner.userName)))
                    .withRequestBody(matchingJsonPath('$.attributes.isFromSkillsDisplay', equalTo('true')))).size() == 1
        }
    }


    @IgnoreIf({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "drop request once the queue is full"() {
        mockServer.stubFor(put("/metrics")
                .withHeader(CONTENT_TYPE, containing("json"))
                .willReturn(ok()
                        .withFixedDelay(1500)
                        .withHeader(CONTENT_TYPE, "application/json")
                        .withBody("{}")))


        PageVisitRequest pageVisitRequest = new PageVisitRequest(
                path: "/some/path",
                fullPath: "MyCoolName",
                hostname: "myhost.com",
                protocol: "http",
                port: 8080,
                skillDisplay: false,
                projectId: "proj1"
        )
        when:
        int numToSend = 10
        for (int i = 0; i < numToSend; i++) {
            log.info("Sending request [{}]", i)
            skillsService.reportPageVisit(pageVisitRequest)
        }

        Thread.sleep(6000)
        // pool accepts 2 threads + queue is 2, the rest of the request are rejected
        mockServer.verify(exactly(4), putRequestedFor(urlEqualTo("/metrics")));
        then:
        true
    }

}
