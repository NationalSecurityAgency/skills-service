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
package skills.skillLoading

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import skills.controller.exceptions.SkillsValidator
import skills.services.DependencyValidator
import skills.services.GlobalBadgesService
import skills.services.admin.SkillsDepsService
import skills.services.admin.UserCommunityService
import skills.storage.model.SkillDef
import skills.storage.repos.SkillDefRepo
import skills.storage.repos.SkillRelDefRepo
import skills.storage.repos.SkillRelDefRepo.AccessEdge
import skills.storage.repos.SkillRelDefRepo.AccessNode

@Component
class SharedSkillAccessService {
    @Autowired
    SkillsDepsService skillsDepsService

    @Autowired
    DependencyValidator dependencyValidator

    @Autowired
    GlobalBadgesService globalBadgesService

    @Autowired
    SkillDefRepo skillDefRepo

    @Autowired
    SkillRelDefRepo skillRelDefRepo

    @Autowired
    UserCommunityService userCommunityService

    enum ReadAccess {
        ExplicitShare, AssociatedGlobalBadge, Inherited
    }

    @Transactional(readOnly = true)
    boolean canReadSharedSkillSlides(String projectId, String userId, Integer skillRefId) {
        if (!dependencyValidator.isScopedProxyForLearner(projectId, userId) || !skillsDepsService.canAccessProject(projectId)) {
            return false
        }
        if (dependencyValidator.readableSharedPrerequisiteIds(projectId, userId).contains(skillRefId)) {
            return true
        }

        SkillDef sourceSkill = skillDefRepo.findById(skillRefId).orElse(null)
        return sourceSkill != null && canReadGlobalBadgeSkill(projectId, userId, sourceSkill.projectId, sourceSkill.skillId)
    }

    @Transactional(readOnly = true)
    boolean canReadSharedSkillAttachments(String projectId, String userId, List<Integer> skillRefIds) {
        if (!dependencyValidator.isScopedProxyForLearner(projectId, userId) || !skillsDepsService.canAccessProject(projectId)) {
            return false
        }
        return skillDefRepo.findAllById(skillRefIds).any { SkillDef skill ->
            if (!skillsDepsService.canAccessProject(skill.projectId)) return false
            if (dependencyValidator.isExplicitlyShared(projectId, skill) ||
                    hasAccessibleGlobalBadgeRequirement(projectId, userId, skill.projectId, skill.skillId)) return true

            // Legacy summary visibility alone doesn't establish a relationship to this project.
            boolean direct = skillsDepsService.checkIfSkillInAnotherProjectPartOfLearningPath(projectId, skill.projectId, skill.skillId)
            return !direct && isVisibleInheritedPrerequisite(projectId, skill.projectId, skill.skillId, false)
        }
    }

    boolean canReadGlobalBadgeSkill(String projectId, String userId, String sourceProjectId, String skillId) {
        return skillsDepsService.canAccessProject(sourceProjectId) &&
                hasAccessibleGlobalBadgeRequirement(projectId, userId, sourceProjectId, skillId)
    }

    boolean hasAccessibleGlobalBadgeRequirement(String projectId, String userId, String sourceProjectId, String skillId) {
        return skillRelDefRepo.findEnabledGlobalBadgeIdsForSharedSkill(projectId, sourceProjectId, skillId).any { Integer badgeId ->
            !userCommunityService.isUserCommunityOnlyGlobalBadge(badgeId) || userCommunityService.isUserCommunityMember(userId)
        }
    }

    @Transactional(readOnly = true)
    boolean validateReadAccess(String projectId, String sourceProjectId, String skillId) {
        return resolveReadAccess(projectId, sourceProjectId, skillId) == ReadAccess.Inherited
    }

    @Transactional(readOnly = true)
    ReadAccess resolveReadAccess(String projectId, String sourceProjectId, String skillId) {
        skillsDepsService.validateLearningPathProjectAccess(projectId)
        skillsDepsService.validateLearningPathProjectAccess(sourceProjectId)
        SkillDef skill = skillDefRepo.findByProjectIdAndSkillIdIgnoreCaseAndTypeIn(sourceProjectId, skillId,
                [SkillDef.ContainerType.Skill, SkillDef.ContainerType.SkillsGroup])
        SkillsValidator.isTrue(skill != null,
                'The shared skill must be associated with this project through a Learning Path or Global Badge', projectId, skillId)
        if (dependencyValidator.isExplicitlyShared(projectId, skill)) return ReadAccess.ExplicitShare
        if (globalBadgesService.checkIfSkillBelongsToBadgeThatThisProjectIsPartOf(projectId, sourceProjectId, skill.skillId)) {
            return ReadAccess.AssociatedGlobalBadge
        }

        // A stale direct relationship must not override revocation of explicit sharing.
        boolean direct = skillsDepsService.checkIfSkillInAnotherProjectPartOfLearningPath(projectId, sourceProjectId, skill.skillId)
        // Legacy globally visible badge content remains readable, but does not grant access to learner records.
        boolean inherited = globalBadgesService.isSkillUsedInGlobalBadge(skill.id) ||
                (!direct && isVisibleInheritedPrerequisite(projectId, sourceProjectId, skillId, true))
        SkillsValidator.isTrue(inherited,
                'The shared skill must be associated with this project through a Learning Path or Global Badge', projectId, skillId)
        return ReadAccess.Inherited
    }

    private boolean isVisibleInheritedPrerequisite(String projectId, String sourceProjectId, String skillId,
                                                    boolean allowLearnerSessionMembership) {
        Map<Integer, AccessNode> pending = [:]
        Set<Integer> pendingDependencies = []
        skillRelDefRepo.findCrossProjectPrerequisitesForAccess(projectId).each { AccessNode node -> pending[node.id] = node }
        Set<Integer> expandedBadges = []
        Set<Integer> expandedDependencies = []
        Map<String, Boolean> accessibleProjects = [:]

        while (pending) {
            Map<Integer, AccessNode> frontier = pending
            Set<Integer> followDependencies = pendingDependencies
            pending = [:]
            pendingDependencies = []
            frontier = frontier.findAll { Integer id, AccessNode node ->
                accessibleProjects.computeIfAbsent(node.projectId) { String referencedProjectId ->
                    allowLearnerSessionMembership ? skillsDepsService.canReadLearningPathProject(referencedProjectId) :
                            skillsDepsService.canAccessProject(referencedProjectId)
                }
            }
            if (frontier.values().any { AccessNode node ->
                node.projectId == sourceProjectId && node.skillId.equalsIgnoreCase(skillId)
            }) return true

            List<Integer> badgeNodes = frontier.keySet().findAll { Integer id -> expandedBadges.add(id) }.toList()
            List<Integer> dependencyNodes = frontier.keySet().findAll { Integer id ->
                followDependencies.contains(id) && expandedDependencies.add(id)
            }.toList()
            if (badgeNodes) {
                skillRelDefRepo.findContainingBadgesForAccess(badgeNodes).each { AccessEdge badge ->
                    pending[badge.id] = badge
                    pendingDependencies.add(badge.id)
                }
            }
            if (dependencyNodes) {
                skillRelDefRepo.findPrerequisiteEdgesForAccess(dependencyNodes).each { AccessEdge child ->
                    pending[child.id] = child
                    // As in the content graph: cross-project skills expose inherited badge requirements,
                    // not their source project's own native prerequisite graph.
                    if (child.projectId == frontier[child.fromId].projectId) pendingDependencies.add(child.id)
                }
            }
        }
        return false
    }
}
