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
package skills.tasks.executors

import callStack.profiler.CProf
import com.github.kagkarlsson.scheduler.task.ExecutionContext
import com.github.kagkarlsson.scheduler.task.TaskInstance
import com.github.kagkarlsson.scheduler.task.VoidExecutionHandler
import groovy.util.logging.Slf4j
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import skills.services.admin.BatchOperationsTransactionalAccessor
import skills.services.LockingService
import skills.services.events.SkillDate
import skills.services.events.pointsAndAchievements.ImportedSkillsAchievementsHandler
import skills.storage.model.SkillDefMin
import skills.storage.model.UserQuizAttempt.QuizAttemptStatus
import skills.storage.repos.SkillDefRepo
import skills.storage.repos.UserPerformedSkillRepo
import skills.storage.repos.UserQuizAttemptRepo
import skills.tasks.data.RemoveSkillEventsForUserRequest

@Component
@Slf4j
class RemoveSkillEventsForAUserExecutor implements VoidExecutionHandler<RemoveSkillEventsForUserRequest> {

    @Autowired
    BatchOperationsTransactionalAccessor batchOperationsTransactionalAccessor
    @Autowired SkillDefRepo skillDefRepo
    @Autowired LockingService lockingService
    @Autowired ImportedSkillsAchievementsHandler importedSkillsAchievementsHandler
    @Autowired UserQuizAttemptRepo userQuizAttemptRepo
    @Autowired UserPerformedSkillRepo userPerformedSkillRepo
    @Autowired PlatformTransactionManager transactionManager

    @Override
    void execute(TaskInstance<RemoveSkillEventsForUserRequest> taskInstance, ExecutionContext executionContext) {
        RemoveSkillEventsForUserRequest data = taskInstance.getData()
        log.debug("running async RemoveSkillEventsForAUserExecutor for userId=[{}], projId=[{}], skillRefIds={}", data.userId, data.projectId, data.skillRefIds)

        CProf.clear()
        String profName = "${data.projectId}-${data.userId}-RemoveSkillEventsForAUserExecutor".toString()
        CProf.start(profName)

        TransactionTemplate cleanupTransaction = new TransactionTemplate(transactionManager)
        cleanupTransaction.propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
        List<Integer> importedSkillIds = cleanupTransaction.execute {
            List<SkillDefMin> skills = data.skillRefIds.collect { Integer id -> skillDefRepo.findSkillDefMinById(id) }.findAll { it != null }
            List<SkillDefMin> nativeSkills = skills.findAll { SkillDefMin skill -> !skill.copiedFrom }
            if (nativeSkills) {
                removeNativeCredit(data, nativeSkills.collect { SkillDefMin skill -> skill.id })
            }
            return skills.findAll { SkillDefMin skill -> skill.copiedFrom != null }.collect { SkillDefMin skill -> skill.id }
        }
        // Imported reconciliation may award dependent quiz credit and wait for the learner lock.
        // Release the compaction and reporting locks before entering that path.
        if (importedSkillIds) {
            cleanupTransaction.executeWithoutResult {
                importedSkillIds.each { Integer skillRefId ->
                    SkillDefMin skill = skillDefRepo.findSkillDefMinById(skillRefId)
                    if (skill?.copiedFrom != null) {
                        // An old deletion request must not erase newer source credit.
                        importedSkillsAchievementsHandler.handleAchievementsForImportedSkills(data.userId, skill,
                                new SkillDate(date: new Date(), isProvided: false), false, false)
                    }
                }
            }
        }

        CProf.stop(profName)
        log.info("Profiled RemoveSkillEventsForAUserExecutor for [{}-{}]:\n{}", data.projectId, data.userId, CProf.prettyPrint())
    }

    private void removeNativeCredit(RemoveSkillEventsForUserRequest data, List<Integer> nativeSkillIds) {
        // Serialize activity cleanup with compaction before taking the reporting lock.
        lockingService.lockEventCompaction()
        // Project renames take the same lock. Resolve the current ID from a surviving skill.
        String projectId = nativeSkillIds.findResult { Integer id -> skillDefRepo.findSkillDefMinById(id)?.projectId }
        if (!projectId) {
            return
        }
        lockingService.lockForSkillReporting(data.userId, projectId)
        // Passing quiz reports hold this lock through commit. A retake that reports after
        // cleanup will see the removed credit and can award it again.
        Set<Integer> passedQuizSkillIds = userQuizAttemptRepo.findSkillRefIdsByUserIdAndStatus(
                nativeSkillIds, data.userId, QuizAttemptStatus.PASSED).toSet()
        List<Integer> localIds = nativeSkillIds.findAll { Integer id ->
            Integer quizRefId = data.quizBySkill?.get(id)
            List<Integer> eventIds = data.eventIdsBySkill?.get(id)
            // Also makes retry safe if imported reconciliation fails after native cleanup commits.
            quizRefId != null && eventIds && !passedQuizSkillIds.contains(id) &&
                    userPerformedSkillRepo.hasOnlyCapturedQuizEvents(quizRefId, id, data.userId, eventIds)
        }
        if (localIds) {
            // Revoke credit only for the skills directly affected by the shared quiz deletion.
            // Preserve credit already earned for learning-path dependents, even if they lose a prerequisite.
            batchOperationsTransactionalAccessor.batchRemovePerformedSkillsForUserAndSpecificSkills(
                    data.userId, projectId, localIds, data.preserveOtherActivity)
        }
    }
}
