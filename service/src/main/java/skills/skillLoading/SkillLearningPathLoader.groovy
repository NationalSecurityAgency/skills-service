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

import org.apache.commons.lang3.StringUtils
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import skills.controller.exceptions.SkillsValidator
import skills.controller.result.model.SkillDefGraphRes
import skills.controller.result.model.SkillsGraphRes
import skills.services.GlobalBadgesService
import skills.services.admin.SkillsDepsService
import skills.skillLoading.model.SkillDependencyInfo
import skills.skillLoading.model.SkillDependencyInfo.SkillRelationship
import skills.skillLoading.model.SkillDependencyInfo.SkillRelationshipItem
import skills.skillLoading.model.SkillSummary
import skills.storage.model.SkillDef
import skills.storage.repos.SkillDefRepo
import skills.storage.repos.SkillRelDefRepo

@Component
class SkillLearningPathLoader {

    @Autowired
    SkillsLoader skillsLoader

    @Autowired
    SkillsDepsService skillsDepsService

    @Autowired
    GlobalBadgesService globalBadgesService

    @Autowired
    SkillRelDefRepo skillRelDefRepo

    @Autowired
    SkillDefRepo skillDefRepo

    @Transactional(readOnly = true)
    SkillSummary loadSharedSkillSummary(String projectId, String userId, String crossProjectId, String skillId, String subjectId) {
        skillsDepsService.validateProjectAccess(projectId)
        skillsDepsService.validateProjectAccess(crossProjectId)
        boolean canReportInViewingProject = skillsDepsService.checkIfSkillInAnotherProjectPartOfLearningPath(projectId, crossProjectId, skillId) ||
                globalBadgesService.checkIfSkillBelongsToBadgeThatThisProjectIsPartOf(projectId, crossProjectId, skillId)
        boolean inheritedPrerequisite = !canReportInViewingProject && isVisibleIndirectPrerequisite(projectId, userId, crossProjectId, skillId)
        // Preserve normal explicit-sharing checks; only a verified inherited prerequisite uses the read-only exception.
        return skillsLoader.loadSkillSummary(projectId, userId, crossProjectId, skillId, subjectId, inheritedPrerequisite)
    }

    @Transactional(readOnly = true)
    SkillDependencyInfo load(String projectId, String userId, String skillId, Integer version, String crossProjectId) {
        boolean sharedSkill = StringUtils.isNotBlank(crossProjectId) && projectId != crossProjectId
        if (sharedSkill) {
            // Check access before membership so status codes do not disclose hidden source relationships.
            skillsDepsService.validateProjectAccess(crossProjectId)
            boolean associated = skillsDepsService.checkIfSkillInAnotherProjectPartOfLearningPath(projectId, crossProjectId, skillId) ||
                    globalBadgesService.checkIfSkillBelongsToBadgeThatThisProjectIsPartOf(projectId, crossProjectId, skillId) ||
                    isVisibleIndirectPrerequisite(projectId, userId, crossProjectId, skillId)
            SkillsValidator.isTrue(associated,
                    'The shared skill must be associated with this project through a Learning Path or Global Badge', projectId, skillId)
        }

        // Shared pages must not return the source project's prerequisite graph.
        SkillDependencyInfo result = new SkillDependencyInfo(dependencies: sharedSkill ? [] : loadVisibleDependencies(projectId, userId, skillId))
        SkillsGraphRes graph = skillsDepsService.getUserDependentSkillsGraph(projectId, userId, version,
                sharedSkill ? crossProjectId : projectId, skillId)
        Set<Integer> successorIds = graph.edges.collect { SkillsGraphRes.Edge edge -> edge.fromId }.toSet()
        result.nextItems = graph.nodes.findAll { SkillDefGraphRes node -> successorIds.contains(node.id) }
        result.nextAvailableItem = resolveNextAvailableItem(projectId, userId, version,
                sharedSkill ? crossProjectId : projectId, skillId, result.nextItems)
        return result
    }

    private SkillDefGraphRes resolveNextAvailableItem(String projectId, String userId, Integer version,
                                                      String currentProjectId, String currentSkillId,
                                                      List<SkillDefGraphRes> successors) {
        Map<List<String>, List<SkillRelationship>> dependencyCache = [:]
        for (SkillDefGraphRes successor : successors.findAll { SkillDefGraphRes node -> !node.achieved }) {
            List<String> successorKey = itemKey(successor.projectId, successor.skillId)
            List<SkillRelationship> rawDependencies = loadDependencies(successor, userId, dependencyCache)
            List<SkillRelationship> visibleDependencies = skillsDepsService.filterAccessibleDependencies(
                    projectId, successor.skillId, rawDependencies)
            Set<List<String>> allowedItems = [successorKey] as Set
            visibleDependencies.each { SkillRelationship relationship ->
                allowedItems.add(itemKey(relationship.skill.projectId, relationship.skill.skillId))
                allowedItems.add(itemKey(relationship.dependsOn.projectId, relationship.dependsOn.skillId))
            }

            // Search unfinished prerequisites in order, without revisiting the current item or looping.
            Set<List<String>> visited = [itemKey(currentProjectId, currentSkillId)] as Set
            Deque<SkillDefGraphRes> pending = new ArrayDeque<>()
            pending.add(successor)
            while (!pending.isEmpty()) {
                SkillDefGraphRes node = pending.removeFirst()
                List<String> key = itemKey(node.projectId, node.skillId)
                if (node.achieved || !allowedItems.contains(key) || !visited.add(key)) continue

                SkillDef definition = skillDefRepo.findByProjectIdAndSkillIdIgnoreCaseAndType(node.projectId, node.skillId, node.type)
                if (!definition || definition.enabled == 'false' ||
                        (version != null && version != -1 && definition.version > version)) continue

                // Use the unfiltered requirements to determine locks. Hidden requirements must not look satisfied.
                List<SkillRelationship> unfinished = loadDependencies(node, userId, dependencyCache).findAll { SkillRelationship relationship ->
                    itemKey(relationship.skill.projectId, relationship.skill.skillId) == key && !relationship.achieved
                }
                if (!unfinished) return node

                unfinished.reverseEach { SkillRelationship relationship ->
                    // Only caller-visible prerequisites of this successor may become a navigation destination.
                    pending.addFirst(toGraphItem(relationship.dependsOn))
                }
            }
        }
        return null
    }

    private List<SkillRelationship> loadDependencies(SkillDefGraphRes node, String userId,
                                                     Map<List<String>, List<SkillRelationship>> cache) {
        return cache.computeIfAbsent(itemKey(node.projectId, node.skillId)) {
            skillsLoader.loadSkillDependencyInfo(node.projectId, userId, node.skillId).dependencies
        }
    }

    private static List<String> itemKey(String projectId, String skillId) {
        return [projectId, skillId.toLowerCase()]
    }

    private static SkillDefGraphRes toGraphItem(SkillRelationshipItem item) {
        return new SkillDefGraphRes(projectId: item.projectId, projectName: item.projectName,
                skillId: item.skillId, name: item.skillName, subjectId: item.subjectId, groupId: item.groupId,
                type: SkillDef.ContainerType.valueOf(item.type), achieved: false)
    }

    private boolean isVisibleIndirectPrerequisite(String projectId, String userId, String sourceProjectId, String skillId) {
        // Reuse badge expansion from the prerequisite loader instead of authorizing arbitrary source skills.
        return skillRelDefRepo.findCrossProjectDependencyParentSkillIds(projectId).any { String rootSkillId ->
            loadVisibleDependencies(projectId, userId, rootSkillId).any { SkillRelationship relationship ->
                relationship.dependsOn.projectId == sourceProjectId && relationship.dependsOn.skillId.equalsIgnoreCase(skillId)
            }
        }
    }

    private List<SkillRelationship> loadVisibleDependencies(String projectId, String userId, String skillId) {
        SkillDependencyInfo info = skillsLoader.loadSkillDependencyInfo(projectId, userId, skillId)
        return skillsDepsService.filterAccessibleDependencies(projectId, skillId, info.dependencies)
    }
}
