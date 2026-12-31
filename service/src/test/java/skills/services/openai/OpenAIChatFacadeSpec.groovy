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
package skills.services.openai

import org.springframework.http.codec.ServerSentEvent
import reactor.core.publisher.BaseSubscriber
import reactor.core.publisher.Flux
import skills.auth.UserInfo
import skills.auth.UserInfoService
import skills.controller.request.model.AiChatRequest
import skills.services.openai.OpenAIContentContextService.ContextPlan
import spock.lang.Specification

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

class OpenAIChatFacadeSpec extends Specification {

    // Exercise subscriber cancellation directly: before SSE starts, an HTTP disconnect
    // is not reliably observable by the servlet container.
    def 'cancellation interrupts PDF preparation and holds admission until worker cleanup completes'() {
        given:
        Thread requestThread = Thread.currentThread()
        CountDownLatch started = new CountDownLatch(1)
        CountDownLatch resume = new CountDownLatch(1)
        CountDownLatch interrupted = new CountDownLatch(1)
        CountDownLatch terminated = new CountDownLatch(1)
        CountDownLatch permitReleased = new CountDownLatch(1)
        CompletableFuture<Process> exited = new CompletableFuture<>()
        Process worker = Stub() {
            waitFor(_ as long, TimeUnit.NANOSECONDS) >> {
                started.countDown()
                try {
                    if (!resume.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException('PDF worker was not released')
                    }
                    return true
                } catch (InterruptedException failure) {
                    interrupted.countDown()
                    throw failure
                }
            }
            isAlive() >> true
            destroyForcibly() >> {
                terminated.countDown()
                null
            }
            onExit() >> exited
        }
        TestExtractor extractor = new TestExtractor(worker: worker)
        OpenAIUsageLimiter.Permit permit = new OpenAIUsageLimiter.Permit({
            assert !Files.exists(extractor.directory)
            permitReleased.countDown()
        })
        OpenAIUsageLimiter limiter = Stub() {
            acquire('learner') >> permit
        }
        UserInfoService userInfoService = Stub() {
            getCurrentUser() >> {
                assert Thread.currentThread().is(requestThread)
                new UserInfo(username: 'learner')
            }
        }
        AiChatRequest request = new AiChatRequest()
        ContextPlan plan = new ContextPlan(null, [])
        OpenAIContentContextService contextService = Stub() {
            authorize(request) >> {
                assert Thread.currentThread().is(requestThread)
                plan
            }
            prepareRequest(request, plan) >> {
                extractor.extract(new byte[0], 2, 200, System.nanoTime() + TimeUnit.SECONDS.toNanos(20))
                request
            }
        }
        OpenAIService provider = Mock()
        OpenAIChatFacade facade = new OpenAIChatFacade(Stub(OpenAIRequestValidator), provider,
                Stub(OpenAIProviderErrors), limiter, userInfoService, contextService)
        Flux<ServerSentEvent<String>> response = facade.streamChat(request)
        BaseSubscriber<ServerSentEvent<String>> subscriber = new BaseSubscriber<ServerSentEvent<String>>() { }
        ExecutorService executor = Executors.newSingleThreadExecutor()
        Future<?> subscription = executor.submit { response.subscribe(subscriber) }

        when:
        assert started.await(10, TimeUnit.SECONDS)
        subscriber.cancel()

        then:
        interrupted.await(5, TimeUnit.SECONDS)
        terminated.await(5, TimeUnit.SECONDS)
        Files.exists(extractor.directory.resolve('input.pdf'))
        permitReleased.count == 1

        when:
        exited.complete(worker)

        then:
        permitReleased.await(5, TimeUnit.SECONDS)
        !Files.exists(extractor.directory)
        0 * provider.streamChat(_)

        cleanup:
        subscriber?.cancel()
        resume.countDown()
        exited.complete(worker)
        subscription?.get(10, TimeUnit.SECONDS)
        executor?.shutdownNow()
        if (started.count == 0) {
            assert permitReleased.await(10, TimeUnit.SECONDS)
        }
    }

    private static class TestExtractor extends PdfTextExtractor {
        Process worker
        Path directory

        @Override
        protected Process startWorker(Path directory, int maxPages, int maxCharacters) {
            this.directory = directory
            return worker
        }
    }
}
