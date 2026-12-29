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
package skills.intTests.ai;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import skills.controller.request.model.AiChatRequest;
import skills.services.VideoCaptionsService;
import skills.services.admin.SkillsDepsService;
import skills.services.openai.OpenAIContentContextService;
import skills.services.openai.OpenAIDocumentContextService;
import skills.services.openai.OpenAIUsageLimiter;
import skills.services.openai.OpenAIUsageLimitsProperties;
import skills.skillLoading.SharedSkillAccessService;
import skills.storage.repos.SkillDefRepo;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Imported only by AiUsageLimitsIT; keeps test hooks out of Groovy/Spock compilation. */
public class AiContextTestSupport extends OpenAIContentContextService {
    private final AtomicInteger preparationCalls = new AtomicInteger();
    private volatile PreparationGate preparationGate;
    private volatile boolean clearAuthentication;

    public AiContextTestSupport(OpenAIDocumentContextService documentContextService,
                                VideoCaptionsService videoCaptionsService, SkillsDepsService skillsDepsService,
                                SharedSkillAccessService sharedSkillAccessService, SkillDefRepo skillDefRepo) {
        super(documentContextService, videoCaptionsService, skillsDepsService, sharedSkillAccessService, skillDefRepo);
    }

    @Override
    public AiChatRequest prepareRequest(AiChatRequest request, ContextPlan plan) {
        preparationCalls.incrementAndGet();
        PreparationGate gate = preparationGate;
        if (gate != null && !plan.getAttachments().isEmpty()) {
            gate.started.countDown();
            try {
                if (!gate.resume.await(20, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Document preparation was not released");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Document preparation was interrupted", interrupted);
            }
        }
        if (!clearAuthentication) {
            return super.prepareRequest(request, plan);
        }
        SecurityContext previous = SecurityContextHolder.getContext();
        SecurityContextHolder.clearContext();
        try {
            return super.prepareRequest(request, plan);
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    public int getPreparationCalls() {
        return preparationCalls.get();
    }

    public void setPreparationGate(PreparationGate preparationGate) {
        this.preparationGate = preparationGate;
    }

    public void setClearAuthentication(boolean clearAuthentication) {
        this.clearAuthentication = clearAuthentication;
    }

    public void resetControls() {
        PreparationGate gate = preparationGate;
        preparationGate = null;
        if (gate != null) {
            gate.resume.countDown();
        }
        clearAuthentication = false;
        preparationCalls.set(0);
    }

    public static final class PreparationGate {
        public final CountDownLatch started = new CountDownLatch(1);
        public final CountDownLatch resume = new CountDownLatch(1);
    }

    public static class TestLimiter extends OpenAIUsageLimiter {
        private final AtomicLong now = new AtomicLong(TimeUnit.DAYS.toNanos(1));

        public TestLimiter(OpenAIUsageLimitsProperties limits) {
            super(limits);
        }

        public AtomicLong getNow() {
            return now;
        }

        @Override
        protected long nanoTime() {
            return now.get();
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    public static class Configuration {
        @Bean
        @Primary
        public TestLimiter testLimiter(OpenAIUsageLimitsProperties limits) {
            return new TestLimiter(limits);
        }

        @Bean
        @Primary
        public AiContextTestSupport aiContextTestSupport(OpenAIDocumentContextService documentContextService,
                                                        VideoCaptionsService videoCaptionsService,
                                                        SkillsDepsService skillsDepsService,
                                                        SharedSkillAccessService sharedSkillAccessService,
                                                        SkillDefRepo skillDefRepo) {
            return new AiContextTestSupport(documentContextService, videoCaptionsService, skillsDepsService,
                    sharedSkillAccessService, skillDefRepo);
        }
    }
}
