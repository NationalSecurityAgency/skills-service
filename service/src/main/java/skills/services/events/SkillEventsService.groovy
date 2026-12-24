/**
 * Copyright 2020 SkillTree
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
package skills.services.events

import callStack.profiler.Profile
import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import skills.utils.MatomoReporter
import skills.utils.MetricsLogger
import skills.utils.RetryUtil

@Service
@CompileStatic
@Slf4j
class SkillEventsService {

    @Autowired
    SkillEventPublisher skillEventPublisher

    @Autowired
    MetricsLogger metricsLogger;

    @Autowired
    MatomoReporter matomoReporter;

    @Autowired
    SkillEventsTransactionalService skillEventsTransactionalService

    static class AppliedCheckRes {
        boolean skillApplied = true
        String explanation
    }

    static class SkillApprovalParams {
        boolean disableChecks = false
        boolean isFromPassingQuiz = false
        boolean recordUnappliedReport = true
        String approvalRequestedMsg
        boolean forAnotherUser = false
        boolean bulkReportForAnotherUser = false
        boolean doNotRequireApproval = false
        boolean updatePerformedOn = false
        boolean crossProjectReport = false

        SkillApprovalParams(){}

        SkillApprovalParams(String approvalRequestedMsg) {
            this.approvalRequestedMsg = approvalRequestedMsg
        }
        void setForAnotherUser(boolean forAnotherUser) {
            this.forAnotherUser = forAnotherUser
        }
        void setDoNotRequireApproval(boolean doNotRequireApproval) {
            this.doNotRequireApproval = doNotRequireApproval
        }
    }

    @Profile
    SkillEventResult reportSkill(String projectId, String skillId, String userId, Boolean notifyIfNotApplied, Date incomingSkillDate, SkillApprovalParams skillApprovalParams = new SkillApprovalParams()) {
        return reportSkillWithDate(projectId, skillId, userId, notifyIfNotApplied, SkillDate.fromIncomingDate(incomingSkillDate), skillApprovalParams)
    }

    SkillEventResult reportSkillWithDate(String projectId, String skillId, String userId, Boolean notifyIfNotApplied, SkillDate skillDate, SkillApprovalParams skillApprovalParams) {
        boolean joinsTransaction = TransactionSynchronizationManager.isActualTransactionActive()
        // If the award joins another transaction, only its owner can retry after rollback.
        SkillEventResult result
        if (joinsTransaction) {
            result = skillEventsTransactionalService.reportSkillWithDate(projectId, skillId, userId, skillDate, skillApprovalParams)
        } else {
            result = RetryUtil.retryPostgresDeadlockOnce("skill report for project [${projectId}], skill [${skillId}]") {
                skillEventsTransactionalService.reportSkillWithDate(projectId, skillId, userId, skillDate, skillApprovalParams)
            }
        }
        if (!result.skillApplied && !skillApprovalParams.recordUnappliedReport) {
            return result
        }
        boolean publishUpdate = notifyIfNotApplied || result.skillApplied
        if (joinsTransaction) {
            // The outer transaction can still roll back this award.
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                void afterCommit() {
                    try {
                        publishSkillReport(userId, result, publishUpdate)
                    } catch (RuntimeException failure) {
                        // The award has committed; a publication failure must not retry it.
                        log.error('Failed to publish committed skill report for user [{}], project [{}], skill [{}]',
                                userId, result.projectId, result.skillId, failure)
                    }
                }
            })
        } else {
            publishSkillReport(userId, result, publishUpdate)
        }
        return result
    }

    private void publishSkillReport(String userId, SkillEventResult result, boolean publishUpdate) {
        if (publishUpdate) {
            skillEventPublisher.publishSkillUpdate(result, userId)
        }
        metricsLogger.logSkillReported(userId, result)
        matomoReporter.reportSkill(userId, result.projectId, result.skillId)
    }

    @Async
    void identifyPendingNotifications(String userId) {
        skillEventsTransactionalService.notifyUserOfAchievements(userId)
    }

}
