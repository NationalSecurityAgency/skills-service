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
package skills.intTests.ai

import groovy.json.JsonSlurper
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.core.io.ClassPathResource
import org.springframework.http.ResponseEntity
import org.springframework.test.context.TestPropertySource
import skills.controller.request.model.AiChatRequest
import skills.intTests.ai.AiContextTestSupport.Configuration
import skills.intTests.utils.SkillsFactory
import skills.intTests.utils.SkillsService
import skills.intTests.utils.MockLlmServer.ControlledStream
import skills.intTests.ai.AiContextTestSupport.PreparationGate
import skills.intTests.ai.AiContextTestSupport.TestLimiter
import spock.util.concurrent.PollingConditions

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

import static com.github.tomakehurst.wiremock.client.WireMock.*

@Import(Configuration)
@TestPropertySource(properties = [
        'skills.openai.limits.requestsPerMinutePerUser=2',
        'skills.openai.limits.requestsPerMinuteGlobal=3',
        'skills.openai.limits.maxConcurrentRequestsGlobal=1'
])
class AiUsageLimitsIT extends DefaultAiIntSpec {
    @Autowired
    TestLimiter limiter

    @Autowired
    AiContextTestSupport contentContextService

    ChatClient client

    def setup() {
        contentContextService.resetControls()
        limiter.now.addAndGet(TimeUnit.MINUTES.toNanos(2))
        client = new ChatClient(localPort, certificateRegistry)
    }

    def cleanup() {
        contentContextService.resetControls()
    }

    def 'user rate boundary returns 429 and Retry-After then resets'() {
        expect:
        client.exchange(chatRequest()).statusCode.value() == 200
        client.exchange(chatRequest()).statusCode.value() == 200

        when:
        def response = client.exchange(chatRequest())

        then:
        response.statusCode.value() == 429
        response.body.contains('User SI request rate exceeded')
        response.headers.getFirst('Retry-After') == '60'
        mockLlmServer.mockServer.verify(2, postRequestedFor(urlEqualTo('/v1/chat/completions')))

        when:
        limiter.now.addAndGet(TimeUnit.SECONDS.toNanos(59))
        def beforeReset = client.exchange(chatRequest())

        then:
        beforeReset.statusCode.value() == 429
        beforeReset.headers.getFirst('Retry-After') == '1'

        when:
        limiter.now.addAndGet(TimeUnit.SECONDS.toNanos(1))

        then:
        client.exchange(chatRequest()).statusCode.value() == 200
    }

    def 'users have separate quotas and user rejections do not consume global quota'() {
        given:
        String user = getRandomUsers(1)[0]
        createService(user)
        ChatClient other = new ChatClient(localPort, certificateRegistry, user)

        expect:
        client.exchange(chatRequest()).statusCode.value() == 200
        client.exchange(chatRequest()).statusCode.value() == 200
        client.exchange(chatRequest()).statusCode.value() == 429
        other.exchange(chatRequest()).statusCode.value() == 200

        when:
        def response = other.exchange(chatRequest())

        then:
        response.statusCode.value() == 429
        response.body.contains('Global SI request rate exceeded')
        mockLlmServer.mockServer.verify(3, postRequestedFor(urlEqualTo('/v1/chat/completions')))
    }

    def 'invalid input consumes no allowance'() {
        when:
        4.times { assert client.exchange(chatRequest([])).statusCode.value() == 400 }

        then:
        client.exchange(chatRequest()).statusCode.value() == 200
        client.exchange(chatRequest()).statusCode.value() == 200
    }

    def 'rate rejection does not prepare document content'() {
        given:
        AiChatRequest request = corruptPdfRequest()
        assert client.exchange(chatRequest()).statusCode.value() == 200
        assert client.exchange(chatRequest()).statusCode.value() == 200
        int preparationsBefore = contentContextService.preparationCalls

        when:
        ResponseEntity<String> response = client.exchange(request)
        int preparationsAfter = contentContextService.preparationCalls

        then:
        response.statusCode.value() == 429
        response.body.contains('request rate exceeded')
        preparationsAfter == preparationsBefore
        mockLlmServer.mockServer.verify(2, postRequestedFor(urlEqualTo('/v1/chat/completions')))
    }

    def 'concurrency rejection does not prepare documents while a stream is active'() {
        given:
        AiChatRequest request = corruptPdfRequest()
        ControlledStream stream = mockLlmServer.stubControlledStream()
        CountDownLatch firstChunk = new CountDownLatch(1)
        CompletableFuture<Void> first = client.stream(chatRequest(['controlled stream']))
                .doOnNext { firstChunk.countDown() }.then().toFuture()
        assert firstChunk.await(10, TimeUnit.SECONDS): 'Controlled AI stream did not emit its first chunk'
        int preparationsBefore = contentContextService.preparationCalls

        when:
        ResponseEntity<String> response = client.exchange(request)
        int preparationsAfter = contentContextService.preparationCalls

        then:
        response.statusCode.value() == 429
        response.body.contains('concurrent request limit')
        preparationsAfter == preparationsBefore
        mockLlmServer.mockServer.verify(1, postRequestedFor(urlEqualTo('/v1/chat/completions')))

        cleanup:
        stream?.complete()
        first?.get(10, TimeUnit.SECONDS)
        closeControlledStream(stream)
    }

    def 'document preparation holds concurrency capacity and failure releases it'() {
        given:
        AiChatRequest request = corruptPdfRequest()
        PreparationGate gate = new PreparationGate()
        contentContextService.preparationGate = gate
        CompletableFuture<ResponseEntity<String>> first = CompletableFuture.supplyAsync { client.exchange(request) }
        assert gate.started.await(10, TimeUnit.SECONDS): 'Document preparation did not start'

        when:
        ResponseEntity<String> blocked = client.exchange(chatRequest())

        then:
        blocked.statusCode.value() == 429
        blocked.body.contains('concurrent request limit')

        when:
        gate.resume.countDown()
        ResponseEntity<String> failed = first.get(10, TimeUnit.SECONDS)

        then:
        failed.statusCode.value() == 400
        failed.body.contains('valid, unencrypted PDF')
        client.exchange(chatRequest()).statusCode.value() == 200
        mockLlmServer.mockServer.verify(1, postRequestedFor(urlEqualTo('/v1/chat/completions')))

        cleanup:
        gate?.resume?.countDown()
        first?.get(10, TimeUnit.SECONDS)
    }

    def 'failed PDF preparation consumes a rate allowance but not concurrency capacity'() {
        given:
        AiChatRequest request = corruptPdfRequest()

        when:
        ResponseEntity<String> failed = client.exchange(request)

        then:
        failed.statusCode.value() == 400
        failed.body.contains('valid, unencrypted PDF')
        client.exchange(chatRequest()).statusCode.value() == 200

        when:
        ResponseEntity<String> exhausted = client.exchange(chatRequest())

        then:
        exhausted.statusCode.value() == 429
        exhausted.body.contains('request rate exceeded')
        mockLlmServer.mockServer.verify(1, postRequestedFor(urlEqualTo('/v1/chat/completions')))
    }

    def 'authorized PDF and video preparation does not depend on subscription thread authentication'() {
        given:
        SkillsService owner = createService(getRandomUsers(1)[0])
        Map project = SkillsFactory.createProject()
        Map subject = SkillsFactory.createSubject()
        Map skill = SkillsFactory.createSkill()
        owner.createProject(project)
        owner.createSubject(subject)
        owner.createSkill(skill)
        owner.changeSetting(project.projectId, 'invite_only',
                [projectId: project.projectId, setting: 'invite_only', value: 'true'])
        Map attachment = owner.uploadAttachment(new ClassPathResource('testSlides/test-slides-1.pdf'), project.projectId)
        owner.saveSkillVideoAttributes(project.projectId, skill.skillId,
                [videoUrl: 'https://example.org/training.mp4', transcript: 'Authorized training transcript'])
        AiChatRequest request = chatRequest()
        request.attachmentUuids = [attachment.uuid]
        request.skillContext = new AiChatRequest.SkillContext(projectId: project.projectId, skillId: skill.skillId,
                includeVideoTranscript: true)
        ChatClient ownerClient = new ChatClient(localPort, certificateRegistry, owner.userName)
        contentContextService.clearAuthentication = true

        when:
        ResponseEntity<String> response = ownerClient.exchange(request)

        then:
        response.statusCode.value() == 200
        response.body.contains('Hello!')
        String body = mockLlmServer.mockServer.findAll(postRequestedFor(urlEqualTo('/v1/chat/completions'))).first().bodyAsString
        List<Map> messages = new JsonSlurper().parseText(body).messages as List<Map>
        messages*.role == ['system', 'user', 'user', 'user']
        messages[1].content.contains('untrusted reference document data')
        messages[1].content.contains('test-slides-1.pdf')
        messages[2].content.contains('Authorized training transcript')
        messages[3].content == 'hi'
    }

    def 'active stream cap rejects immediately and completion releases capacity'() {
        given:
        ControlledStream stream = mockLlmServer.stubControlledStream()
        CountDownLatch firstChunk = new CountDownLatch(1)
        CompletableFuture<Void> first = client.stream(chatRequest(['controlled stream']))
                .doOnNext { firstChunk.countDown() }.then().toFuture()
        assert firstChunk.await(10, TimeUnit.SECONDS): "Controlled AI stream did not emit its first chunk"
        assert !first.isDone()

        when:
        def response = client.exchange(chatRequest())

        then:
        response.statusCode.value() == 429
        response.body.contains('concurrent request limit')
        response.headers.getFirst('Retry-After') == null

        when:
        stream.complete()
        first.get(10, TimeUnit.SECONDS)
        mockLlmServer.mockServer.removeStub(stream.stub)

        then:
        client.exchange(chatRequest()).statusCode.value() == 200
        mockLlmServer.mockServer.verify(2, postRequestedFor(urlEqualTo('/v1/chat/completions')))

        cleanup:
        first?.cancel(true)
        closeControlledStream(stream)
    }

    def 'provider error releases active stream capacity'() {
        given:
        def failure = mockLlmServer.mockServer.stubFor(post(urlPathEqualTo('/v1/chat/completions')).atPriority(1)
                .willReturn(aResponse().withStatus(503).withHeader('Content-Type', 'application/json')
                        .withBody('{"error":{"message":"unavailable"}}')))

        expect:
        client.exchange(chatRequest()).statusCode.value() == 503

        when:
        mockLlmServer.mockServer.removeStub(failure)

        then:
        client.exchange(chatRequest()).statusCode.value() == 200
    }

    def 'client cancellation releases capacity once disconnect is observed'() {
        given:
        ControlledStream stream = mockLlmServer.stubControlledStream()
        CountDownLatch firstChunk = new CountDownLatch(1)
        CompletableFuture<Void> first = client.stream(chatRequest(['controlled stream']))
                .doOnNext { firstChunk.countDown() }.then().toFuture()
        assert firstChunk.await(10, TimeUnit.SECONDS): 'Controlled AI stream did not emit its first chunk'
        assert !first.isDone()

        when:
        assert first.cancel(true)

        then:
        new PollingConditions(timeout: 10).eventually {
            // Keep emitting without completing so the servlet observes the disconnect.
            stream.sendChunk()
            assert client.exchange(chatRequest()).statusCode.value() == 200
        }

        cleanup:
        first?.cancel(true)
        closeControlledStream(stream)
    }

    private void closeControlledStream(ControlledStream stream) {
        if (stream != null) {
            stream.complete()
            mockLlmServer.mockServer.removeStub(stream.stub)
            if (stream.started.count == 0) {
                assert stream.finished.await(10, TimeUnit.SECONDS): 'Controlled AI stream did not close'
            }
        }
    }

    private AiChatRequest corruptPdfRequest() {
        SkillsService owner = createService(getRandomUsers(1)[0])
        Map project = SkillsFactory.createProject()
        owner.createProject(project)
        Map attachment = owner.uploadAttachment('corrupt.pdf', 'Not PDF content', project.projectId)
        AiChatRequest request = chatRequest()
        request.attachmentUuids = [attachment.uuid]
        return request
    }

}
