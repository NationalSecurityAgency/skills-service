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
package skills.tasks

import com.github.kagkarlsson.scheduler.Scheduler
import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask
import groovy.util.logging.Slf4j
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import skills.services.events.SkillDate
import skills.tasks.data.CatalogFinalizeRequest
import skills.tasks.data.CatalogFinalizeReplayRequest
import skills.tasks.data.CatalogParticipantBackfillRequest
import skills.tasks.data.CatalogSkillDefinitionUpdated
import skills.tasks.data.ImportedSkillAchievement
import skills.tasks.data.RemoveSkillEventsForUserRequest
import skills.tasks.data.TextInputAiGradingRequest

import java.time.Instant

@Service
@Slf4j
class TaskSchedulerService {

    @Autowired
    Scheduler scheduler

    @Value('#{"${skills.config.taskSchedulingDelayInSeconds}"}')
    int schedulingDelaySeconds

    @Autowired
    OneTimeTask<CatalogSkillDefinitionUpdated> catalogSkillDefinitionUpdatedOneTimeTask

    @Autowired
    OneTimeTask<ImportedSkillAchievement> importedSkillAchievementOneTimeTask

    @Autowired
    OneTimeTask<CatalogFinalizeRequest> finalizeCatalogImportsOneTimeTask

    @Autowired
    OneTimeTask<CatalogFinalizeReplayRequest> catalogFinalizeReplayOneTimeTask

    @Autowired
    OneTimeTask<CatalogParticipantBackfillRequest> catalogParticipantBackfillOneTimeTask

    void scheduleCatalogParticipantBackfill(String projectId, String userId = null) {
        String key = userId ? "user:${projectId}:${userId}" : "project:${projectId}"

        // Give each project sweep a unique ID so a finishing sweep cannot suppress the next finalization's sweep.
        // Reuse the ID for the same project/user to avoid duplicate user backfill tasks.
        String id = userId ? UUID.nameUUIDFromBytes(key.getBytes('UTF-8')).toString() : "${key}:${UUID.randomUUID()}".toString()
        log.debug('Requesting catalog participant backfill scheduling if absent: taskId=[{}], projectId=[{}], userId=[{}], scope=[{}]', id, projectId, userId, userId ? 'user' : 'project')
        scheduler.scheduleIfNotExists(catalogParticipantBackfillOneTimeTask.instance(id,
                new CatalogParticipantBackfillRequest(projectId: projectId, userId: userId)), Instant.now())
    }

    @Autowired
    OneTimeTask<RemoveSkillEventsForUserRequest> removeSkillEventsForAUser

    @Autowired
    OneTimeTask<TextInputAiGradingRequest> gradeTextInputUsingAi

    void scheduleCatalogSkillUpdate(String projectId, String catalogSkillId, Integer rawId){
        String id = "${catalogSkillId}-${UUID.randomUUID().toString()}}"
        log.debug("scheduling catalog skill update task [{}] using db-scheduler", id)
        scheduler.schedule(catalogSkillDefinitionUpdatedOneTimeTask.instance(id, new CatalogSkillDefinitionUpdated(
                rawId: rawId,
                skillId: catalogSkillId,
                projectId: projectId
        )), Instant.now().plusSeconds(schedulingDelaySeconds))
    }

    void scheduleImportedSkillAchievement(String userId, Integer rawSkillId, SkillDate incomingSkillDate, boolean thisRequestCompletedOriginalSkill, boolean isMotivationalSkill) {
        String uuid = UUID.randomUUID().toString()
        String id = "${rawSkillId}-${uuid}"
        ImportedSkillAchievement importedSkillAchievement = new ImportedSkillAchievement(
                uuid: uuid,
                userId: userId,
                rawSkillId: rawSkillId,
                incomingSkillDate: incomingSkillDate,
                thisRequestCompletedOriginalSkill: thisRequestCompletedOriginalSkill,
                isMotivationalSkill: isMotivationalSkill,
        )
        log.debug("scheduling imported skill achievement task [{}] using db-scheduler", id)
        scheduler.schedule(importedSkillAchievementOneTimeTask.instance(id, importedSkillAchievement), Instant.now().plusSeconds(schedulingDelaySeconds))
    }

    void scheduleCatalogImportFinalization(String projectId){
        String id = "${projectId}-${UUID.randomUUID().toString()}}"
        log.info("scheduling catalog import finalization for [{}] using db-scheduler", id)
        scheduler.schedule(finalizeCatalogImportsOneTimeTask.instance(id, new CatalogFinalizeRequest(
                projectId: projectId
        )), Instant.now().plusSeconds(schedulingDelaySeconds))
    }

    void scheduleCatalogFinalizationReplay(String projectId, List<Integer> skillRefIds, long start, long end) {
        String id = "${projectId}-${UUID.randomUUID()}".toString()
        scheduler.schedule(catalogFinalizeReplayOneTimeTask.instance(id, new CatalogFinalizeReplayRequest(
                projectId: projectId, skillRefIds: skillRefIds, start: start, end: end)),
                Instant.now().plusSeconds(schedulingDelaySeconds))
    }

    void removeSkillEventsForAUser(String userId, String projectId, List<Integer> skillRefIds,
                                    Map<Integer, Integer> quizBySkill, Map<Integer, List<Integer>> eventIdsBySkill,
                                    boolean preserveOtherActivity = false) {
        String id = "${userId}-${projectId}${UUID.randomUUID().toString()}}"
        log.info("removing skill events for specific skills for a single user [{}] using db-scheduler; skillIds={}", id, skillRefIds)
        scheduler.schedule(removeSkillEventsForAUser.instance(id,
                new RemoveSkillEventsForUserRequest(
                        projectId: projectId,
                        userId: userId,
                         skillRefIds: skillRefIds,
                         quizBySkill: quizBySkill,
                          eventIdsBySkill: eventIdsBySkill,
                          preserveOtherActivity: preserveOtherActivity,
                )), Instant.now().plusSeconds(schedulingDelaySeconds))
    }

    void gradeTextInputUsingAi(TextInputAiGradingRequest textInputAiGradingRequest) {
        String id = "${textInputAiGradingRequest.userId}-${textInputAiGradingRequest.quizId}-${textInputAiGradingRequest.answerDefId}${UUID.randomUUID().toString()}}"
        log.debug("scheduling AI grading of TextInput answer task [{}] using db-scheduler", id)
        scheduler.schedule(gradeTextInputUsingAi.instance(id, textInputAiGradingRequest), Instant.now().plusSeconds(schedulingDelaySeconds))
    }

}
