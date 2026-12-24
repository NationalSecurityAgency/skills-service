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
import org.mockito.Mockito
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.test.context.DynamicPropertyRegistrar
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import skills.SpringBootApp
import skills.controller.request.model.PageVisitRequest
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.SkillsFactory
import skills.intTests.utils.SkillsService
import skills.utils.MetricsLogger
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
        'skills.external.metrics.queueCapacity=2'
], webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, classes = SpringBootApp)
@Import(MetricsEndpointConfiguration)
class MetricsLoggerIT extends DefaultIntSpec {

    @Autowired
    WireMockServer mockServer

    @MockitoSpyBean
    MetricsLogger metricsLogger

    def setup() {
        mockServer.resetAll()
    }

    @IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
    def "#method project proxy telemetry records only an authorized page visit"() {
        List<String> users = getRandomUsers(2)
        SkillsService learner = createService(users[0])
        SkillsService otherUser = createService(users[1])
        Map project = SkillsFactory.createProject(1)
        Map otherProject = SkillsFactory.createProject(2)
        skillsService.createProject(project)
        skillsService.createProject(otherProject)
        mockServer.stubFor(put('/metrics').willReturn(okJson('{}')))
        skillsService.setProxyCredentials(project.projectId, skillsService.getClientSecret(project.projectId))
        String token = skillsService.wsHelper.getTokenForUser(learner.userName)
        String path = "api/projects/${project.projectId}/pageVisit"
        Map visit = [path: '/subjects/subj1', fullPath: '/subjects/subj1', hostname: 'localhost',
                     skillDisplay: false, userId: otherUser.userName, requestedUserId: otherUser.userName]
        Mockito.clearInvocations(metricsLogger)

        when:
        learner.wsHelper.restTemplateWrapper.authenticationToken = "Bearer ${token}"
        try {
            assert learner.wsHelper.rawRequest(method, "api/projects/${otherProject.projectId}/pageVisit",
                    visit).statusCode == HttpStatus.FORBIDDEN
            assert learner.wsHelper.rawRequest(method, path,
                    visit + [projectId: otherProject.projectId]).statusCode == HttpStatus.BAD_REQUEST
            assert learner.wsHelper.rawRequest(method, "${path}?projectId=${otherProject.projectId}&userId=${otherUser.userName}",
                    visit).statusCode == HttpStatus.OK
        } finally {
            learner.wsHelper.restTemplateWrapper.authenticationToken = null
        }

        then:
        // The logger is called before the event is queued, so rejected visits can be checked without waiting.
        Mockito.verify(metricsLogger, Mockito.times(1)).logPageVisit(Mockito.any(PageVisitRequest))
        WaitFor.wait { !mockServer.findAll(putRequestedFor(urlEqualTo('/metrics'))).isEmpty() }
        mockServer.verify(exactly(1), putRequestedFor(urlEqualTo('/metrics'))
                .withRequestBody(matchingJsonPath('$.attributes.type', equalTo('PageVisit')))
                .withRequestBody(matchingJsonPath('$.attributes.projectId', equalTo(project.projectId)))
                .withRequestBody(matchingJsonPath('$.attributes.requestedUserId', equalTo(learner.userName)))
                .withRequestBody(matchingJsonPath('$.attributes.isFromSkillsDisplay', equalTo('true'))))

        where:
        method << [HttpMethod.POST, HttpMethod.PUT]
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

    @TestConfiguration(proxyBeanMethods = false)
    static class MetricsEndpointConfiguration {

        @Bean(initMethod = 'start', destroyMethod = 'stop')
        WireMockServer metricsWireMockServer() {
            new WireMockServer(WireMockConfiguration.wireMockConfig().dynamicPort())
        }

        @Bean
        DynamicPropertyRegistrar metricsEndpointProperties(WireMockServer mockServer) {
            return { DynamicPropertyRegistry registry ->
                registry.add('skills.external.metrics.endpoint.url', { "${mockServer.baseUrl()}/metrics".toString() })
            } as DynamicPropertyRegistrar
        }
    }
}
