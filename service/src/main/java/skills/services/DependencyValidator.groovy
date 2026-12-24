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
package skills.services

import groovy.transform.CompileStatic
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component
import skills.auth.UserInfo
import skills.auth.UserInfoService
import skills.controller.exceptions.SkillException
import skills.services.admin.InviteOnlyProjectService
import skills.services.admin.UserCommunityService
import skills.storage.model.SkillDef
import skills.storage.model.SkillDefParent
import skills.storage.model.SkillShareDef
import skills.storage.repos.SkillRelDefRepo
import skills.storage.repos.SkillRelDefRepo.AccessNode
import skills.storage.repos.SkillShareDefRepo

@Component
@CompileStatic
class DependencyValidator {

    @Autowired
    SkillShareDefRepo skillShareDefRepo

    @Autowired
    SkillRelDefRepo skillRelDefRepo

    @Autowired
    GlobalBadgesService globalBadgesService

    @Autowired
    UserInfoService userInfoService

    @Autowired
    InviteOnlyProjectService inviteOnlyProjectService

    @Autowired
    UserCommunityService userCommunityService

    boolean isScopedProxyForLearner(String projectId, String userId) {
        return projectId && userInfoService.currentUser?.proxied && userInfoService.canReadProjectProgress(projectId, userId)
    }

    Set<Integer> readableSharedPrerequisiteIds(String projectId, String userId, boolean allowLearnerSessionMembership = true) {
        if (!isScopedProxyForLearner(projectId, userId)) return Collections.emptySet()

        UserInfo learner = userInfoService.currentUser
        String learnerId = learner.username.toLowerCase()
        boolean communityMember = userCommunityService.isUserCommunityMember(learnerId)
        Map<String, Boolean> visibleProjects = [:]
        return skillRelDefRepo.findExplicitlySharedPrerequisites(projectId).findAll { AccessNode skill ->
            visibleProjects.computeIfAbsent(skill.projectId) { String sourceProjectId ->
                (communityMember || !userCommunityService.isUserCommunityOnlyProject(sourceProjectId)) &&
                        (!inviteOnlyProjectService.isInviteOnlyProject(sourceProjectId) ||
                                (allowLearnerSessionMembership && learner.learnerSessionToken &&
                                        inviteOnlyProjectService.canUserAccess(sourceProjectId, learnerId, false)))
            }
        }.collect { AccessNode skill -> skill.id }.toSet()
    }

    void validateDependencyEligibility(String projectId, SkillDefParent skill) {
        if (!isDependencyEligible(projectId, skill)) {
            throw new SkillException("Skill [${skill.projectId}:${skill.skillId}] is not shared (or does not exist) to [$projectId] project", projectId)
        }
    }

    boolean isDependencyEligible(String projectId, SkillDefParent skill) {
        return isExplicitlyShared(projectId, skill) || (skill != null && globalBadgesService.isSkillUsedInGlobalBadge(skill.id))
    }

    boolean isExplicitlyShared(String projectId, SkillDefParent skill) {
        if (!skill) return false
        if ( projectId?.equalsIgnoreCase(skill.projectId)){
            // can dependent on skills from your project without any restrictions
            return true
        }

        SkillShareDef skillShareDef = skillShareDefRepo.findBySharedToProjectIdAndSkillId(projectId, skill.id)
        if (!skillShareDef) {
            // check if the dependency is shared with ALL projects (null shared_to_project_id)
            skillShareDef = skillShareDefRepo.findBySkillIdAndSharedToProjectIsNull(skill.id)
        }

        return skillShareDef != null
    }
}
