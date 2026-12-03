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
package skills.services.events.pointsAndAchievements

import callStack.profiler.Profile
import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.ConcurrencyFailureException
import org.springframework.stereotype.Component
import skills.services.LockingService
import skills.services.ProjectParticipationService
import skills.services.CatalogParticipantBackfillService
import skills.services.admin.UserCommunityService
import skills.storage.repos.ProjectParticipationRepo
import skills.storage.model.ProjectParticipation.BackfillStatus
import skills.services.CatalogImportedCreditService
import skills.services.events.SkillDate
import skills.storage.model.SkillDef
import skills.storage.model.SkillDefMin
import skills.storage.repos.SkillDefRepo

@Component
@Slf4j
@CompileStatic
class ImportedSkillsAchievementsHandler {

    @Autowired
    SkillDefRepo skillDefRepo

    @Autowired CatalogImportedCreditService importedCreditService

    @Autowired
    LockingService lockingService

    @Autowired ProjectParticipationService participationService
    @Autowired CatalogParticipantBackfillService backfillService
    @Autowired ProjectParticipationRepo participationRepo
    @Autowired UserCommunityService userCommunityService

    void handleAchievementsForImportedSkills(String userId, SkillDefMin skill, SkillDate incomingSkillDate, boolean thisRequestCompletedOriginalSkill, boolean isMotivationalSkill) {
        if (log.isDebugEnabled()) {
            log.debug("userId=[${userId}], skill=[${skill.skillId}], incomingSkillDate=[${incomingSkillDate}], thisRequestCompletedOriginalSkill=[${thisRequestCompletedOriginalSkill}]")
        }
        lockTransaction(userId, skill.projectId)
        SkillDefMin current = reloadForProject(skill)
        if (current?.copiedFrom == null) {
            return
        }
        reconcileCredit(userId, current, incomingSkillDate)
        // A rename can overlap reconciliation because it does not take the reporting lock.
        // In particular, a lookup under the old ID can make an eligible learner appear ineligible.
        reloadForProject(current)
    }

    private void reconcileCredit(String userId, SkillDefMin skill, SkillDate incomingSkillDate) {
        boolean enabled = Boolean.valueOf(skill.enabled)
        boolean finalizing = backfillService.hasApplicableFinalization(skill.projectId)
        if (!enabled || finalizing) {
            // Order deferral with activation's durable handoff, without serializing
            // unrelated learners' ordinary reconciliation on a project-wide lock.
            // Resumed delivery validates completion under init; acquire it before activation like qualification.
            lockingService.lockForSkillsCatalogFinalizationInit(skill.projectId)
            lockingService.lockCatalogActivation(skill.projectId)
            skill = reloadForProject(skill)
            if (skill?.copiedFrom == null) {
                return
            }
            enabled = Boolean.valueOf(skill.enabled)
            finalizing = backfillService.hasApplicableFinalization(skill.projectId)
        }
        if (!enabled) {
            log.debug('Skipping imported achievement for disabled skill: projectId=[{}], skillId=[{}], userId=[{}]', skill.projectId, skill.skillId, userId)
            return
        }
        if (userCommunityService.isUserCommunityOnlyProject(skill.projectId) && !userCommunityService.isUserCommunityMember(userId)) {
            log.debug('Skipping imported achievement for non-community member: projectId=[{}], skillId=[{}], userId=[{}]', skill.projectId, skill.skillId, userId)
            return
        }
        if (finalizing) {
            // Activation schedules discrepancies for all enabled imports, not just the new batch.
            log.debug('Deferring imported credit to finalization: projectId=[{}], skillId=[{}], userId=[{}]', skill.projectId, skill.skillId, userId)
            return
        }
        if (skill.copiedFromProjectId != skill.projectId) {
            if (!participationService.isEligible(skill.projectId, userId)) {
                log.debug('Skipping imported achievement for ineligible participant: projectId=[{}], skillId=[{}], userId=[{}]', skill.projectId, skill.skillId, userId)
                return
            }
            if (participationRepo.readStatus(skill.projectId, userId) == BackfillStatus.PENDING) {
                // Any synchronization request can finish initialization. This does not
                // depend on acknowledgment of an older project-wide sweep task.
                backfillService.backfill(skill.projectId, userId)
            }
        }
        // The earlier state check does not fence a finalization starting during reconciliation.
        // Keep the enabled set so a batch activated before our final check is also detected.
        Set<Integer> processedImportIds = skillDefRepo.findAllByProjectIdAndTypeAndEnabledAndCopiedFromIsNotNull(
                skill.projectId, SkillDef.ContainerType.Skill, 'true').collect { SkillDef imported -> imported.id }.toSet()
        importedCreditService.reconcile(userId, skill, incomingSkillDate)
        backfillService.validateCreditCompletion(skill.projectId, processedImportIds)
    }

    private SkillDefMin reloadForProject(SkillDefMin skill) {
        SkillDefMin current = skillDefRepo.findSkillDefMinById(skill.id)
        if (current != null && current.projectId != skill.projectId) {
            // Roll back and let the queued task retry without holding locks for the old ID.
            throw new ConcurrencyFailureException("Project ID changed from [${skill.projectId}] to [${current.projectId}] for skill reference [${skill.id}]")
        }
        return current
    }

    @Profile
    private void lockTransaction(String userId, String project) {
        log.debug("locking user [{}]-[{}]", userId, project)
        // Badge completion during reconciliation can award dependent quiz credit.
        lockingService.lockForLearnerProgress(userId)
        lockingService.lockForSkillReporting(userId, project)
    }
}
