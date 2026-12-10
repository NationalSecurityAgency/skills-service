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
package skills.skillLoading

import callStack.profiler.Profile
import groovy.util.logging.Slf4j
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import skills.auth.UserInfoService
import skills.services.DependencyValidator
import skills.skillLoading.model.SkillDependencySummary
import skills.storage.model.SkillRelDef
import skills.storage.repos.UserPointsRepo
import skills.storage.repos.UserPointsRepo.PrerequisiteAchievement

@Component
@Slf4j
class DependencySummaryLoader {

    @Autowired
    UserPointsRepo userPointsRepo

    @Autowired
    UserInfoService userInfoService

    @Autowired
    DependencyValidator dependencyValidator

    @Transactional(readOnly = true)
    @Profile
    SkillDependencySummary loadDependencySummary(String userId, String projectId, String skillId) {
        List<PrerequisiteAchievement> prerequisites = userPointsRepo.findChildrenAndTheirAchievements(
                userId, projectId, skillId, SkillRelDef.RelationshipType.Dependence, Integer.MAX_VALUE)
        Set<Integer> readableShared = prerequisites.any { it.projectId != projectId } ?
                dependencyValidator.readableSharedPrerequisiteIds(projectId, userId) : Collections.emptySet()
        return summarizePrerequisites(userId, prerequisites, [:], readableShared)
    }

    SkillDependencySummary summarizePrerequisites(String userId, List<? extends PrerequisiteAchievement> prerequisites,
                                                   Map<String, Boolean> readableProgress, Set<Integer> readableShared) {
        if (!prerequisites) return null

        boolean canReadAllProgress = prerequisites.every { PrerequisiteAchievement prerequisite ->
            readableShared.contains(prerequisite.childId) || readableProgress.computeIfAbsent(prerequisite.projectId) { String id ->
                userInfoService.canReadProjectProgress(id, userId)
            }
        }
        return new SkillDependencySummary(numDirectDependents: prerequisites.size(),
                achieved: canReadAllProgress ? prerequisites.every { PrerequisiteAchievement prerequisite -> prerequisite.achievementId != null } : null)
    }
}
