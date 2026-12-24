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
import skills.auth.ProjectQuizAccess
import skills.controller.result.model.SkillDefGraphRes
import skills.controller.result.model.SkillsGraphRes
import skills.services.BadgeUtils
import skills.services.DependencyValidator
import skills.services.admin.SkillsDepsService
import skills.skillLoading.SharedSkillAccessService.ReadAccess
import skills.skillLoading.model.SelfReportingInfo
import skills.skillLoading.model.SkillDependencyInfo
import skills.skillLoading.model.SkillDependencyInfo.SkillRelationship
import skills.skillLoading.model.SkillSummary
import skills.storage.model.SkillDef
import skills.storage.repos.ProjDefRepo
import skills.storage.repos.SkillDefRepo
import skills.storage.repos.SkillRelDefRepo
import skills.storage.repos.SkillRelDefRepo.AccessEdge
import skills.storage.repos.SkillRelDefRepo.AccessNode
import skills.storage.repos.UserAchievedLevelRepo
import skills.utils.InputSanitizer

@Component
class SkillLearningPathLoader {

    @Autowired
    SkillsLoader skillsLoader

    @Autowired
    SkillsDepsService skillsDepsService

    @Autowired
    SkillDefRepo skillDefRepo

    @Autowired
    SharedSkillAccessService sharedSkillAccessService

    @Autowired
    DependencyValidator dependencyValidator

    @Autowired
    ProjectQuizAccess projectQuizAccess

    @Autowired
    SkillRelDefRepo skillRelDefRepo

    @Autowired
    UserAchievedLevelRepo achievedLevelRepo

    @Autowired
    ProjDefRepo projDefRepo

    @Transactional(readOnly = true)
    SkillSummary loadSharedSkillSummary(String projectId, String userId, String crossProjectId, String skillId, String subjectId) {
        ReadAccess access = sharedSkillAccessService.resolveReadAccess(projectId, crossProjectId, skillId)
        boolean includeProgress = skillsDepsService.canReadProjectProgress(crossProjectId, userId)
        boolean scopedProxy = dependencyValidator.isScopedProxyForLearner(projectId, userId)
        if (!includeProgress && access != ReadAccess.Inherited && scopedProxy) {
            boolean directShare = access == ReadAccess.ExplicitShare &&
                    skillsDepsService.checkIfSkillInAnotherProjectPartOfLearningPath(projectId, crossProjectId, skillId)
            includeProgress = directShare || sharedSkillAccessService.hasAccessibleGlobalBadgeRequirement(projectId, userId, crossProjectId, skillId)
        }
        // The summary loader keeps its normal eligibility check for full-access reads.
        SkillSummary summary = skillsLoader.loadSkillSummary(projectId, userId, crossProjectId, skillId, subjectId, access == ReadAccess.Inherited, includeProgress)
        String quizId = summary.selfReporting?.quizId
        if (scopedProxy && quizId && !projectQuizAccess.canOpenSharedQuiz(userId, quizId, crossProjectId, skillId)) {
            summary.selfReporting = new SelfReportingInfo(enabled: false)
        }
        return summary
    }

    @Transactional(readOnly = true)
    SkillDependencyInfo load(String projectId, String userId, String skillId, Integer version, String crossProjectId, boolean includeBadgeSkills) {
        boolean sharedSkill = StringUtils.isNotBlank(crossProjectId) && projectId != crossProjectId
        if (sharedSkill) {
            // Check access before membership so status codes do not disclose hidden source relationships.
            sharedSkillAccessService.validateReadAccess(projectId, crossProjectId, skillId)
        }

        // Shared pages must not return the source project's prerequisite graph.
        SkillDependencyInfo result = new SkillDependencyInfo(dependencies: sharedSkill ? [] : loadVisibleDependencies(projectId, userId, skillId))
        SkillsGraphRes graph = skillsDepsService.getUserDependentSkillsGraph(projectId, userId, version,
                sharedSkill ? crossProjectId : projectId, skillId, includeBadgeSkills)
        Set<Integer> successorIds = graph.edges.collect { SkillsGraphRes.Edge edge -> edge.fromId }.toSet()
        result.nextItems = graph.nodes.findAll { SkillDefGraphRes node -> successorIds.contains(node.id) && node.type != SkillDef.ContainerType.SkillsGroup }
        Set<Integer> currentIds = graph.edges.collect { SkillsGraphRes.Edge edge -> edge.toId }.toSet()
        if (graph.nodes.any { SkillDefGraphRes node -> currentIds.contains(node.id) && node.achieved }) {
            result.nextAvailableItem = resolveNextAvailableItem(projectId, userId, version,
                    sharedSkill ? crossProjectId : projectId, skillId, result.nextItems)
        }
        return result
    }

    private static record Candidate(Integer skillRefId, boolean includeNativeRequirements) {}

    private static record Requirements(List<AccessEdge> nativeRequirements, List<AccessNode> badgeRequirements) {}

    private SkillDefGraphRes resolveNextAvailableItem(String projectId, String userId, Integer version,
                                                      String currentProjectId, String currentSkillId,
                                                      List<SkillDefGraphRes> successors) {
        Map<Integer, Requirements> requirementsBySkill = [:]
        Map<Integer, Boolean> achievementBySkill = [:]
        Map<String, Boolean> readableProgressProjects = [:]
        Set<Integer> readableShared = dependencyValidator.readableSharedPrerequisiteIds(projectId, userId)
        Set<Candidate> visited = []
        for (SkillDefGraphRes successor : successors.findAll { SkillDefGraphRes node -> node.achieved == false }) {
            SkillDef root = skillDefRepo.findByProjectIdAndSkillIdIgnoreCaseAndType(successor.projectId, successor.skillId, successor.type)
            if (!root) continue
            Deque<Candidate> pending = new ArrayDeque<>()
            pending.add(new Candidate(root.id, true))
            while (!pending.isEmpty()) {
                Candidate candidate = pending.removeFirst()
                if (!visited.add(candidate)) continue
                SkillDef definition = skillDefRepo.findById(candidate.skillRefId).orElse(null)
                if (!definition || definition.type == SkillDef.ContainerType.SkillsGroup ||
                        (definition.projectId == currentProjectId && definition.skillId.equalsIgnoreCase(currentSkillId)) ||
                        definition.enabled == 'false' ||
                        (definition.type == SkillDef.ContainerType.Badge && !BadgeUtils.withinActiveTimeframe(definition)) ||
                        (version != null && version != -1 && definition.version > version)) continue

                Requirements requirements = requirementsBySkill.computeIfAbsent(definition.id) { Integer skillRefId ->
                    new Requirements(skillRelDefRepo.findPrerequisiteEdgesForAccess([skillRefId]).sort { AccessEdge edge -> edge.skillId },
                            skillRelDefRepo.findContainingBadgePrerequisites(skillRefId).sort { AccessNode edge -> edge.skillId })
                }
                Set<Integer> requiredIds = (requirements.nativeRequirements + requirements.badgeRequirements)*.id.toSet()
                Map<Integer, AccessNode> visible = [:]
                List<AccessNode> visibleInContext = candidate.includeNativeRequirements ?
                        requirements.nativeRequirements + requirements.badgeRequirements : requirements.badgeRequirements
                visibleInContext.each { AccessNode requirement ->
                    if (readableShared.contains(requirement.id) || readableProgressProjects.computeIfAbsent(requirement.projectId) { String id ->
                        skillsDepsService.canReadLearningPathProject(id) && skillsDepsService.canReadProjectProgress(id, userId)
                    }) {
                        visible.putIfAbsent(requirement.id, requirement)
                    }
                }
                List<Integer> unknownAchievements = visible.keySet().findAll { Integer id -> !achievementBySkill.containsKey(id) }.toList()
                unknownAchievements.collate(500).each { List<Integer> ids ->
                    Set<Integer> achieved = achievedLevelRepo.findAchievedSkillRefIds(userId, ids)
                    ids.each { Integer id -> achievementBySkill[id] = achieved.contains(id) }
                }
                List<AccessNode> unfinished = visible.values().findAll { AccessNode requirement -> !achievementBySkill[requirement.id] }.toList()
                // Hidden requirements block a recommendation regardless of their achievement status.
                if (visible.size() == requiredIds.size() && !unfinished) {
                    return definition.id == root.id ? successor : toGraphItem(definition)
                }

                unfinished.reverseEach { AccessNode requirement ->
                    // A cross-project hop can inherit badge requirements, never the target's native graph.
                    pending.addFirst(new Candidate(requirement.id, requirement.projectId == definition.projectId))
                }
            }
        }
        return null
    }

    private SkillDefGraphRes toGraphItem(SkillDef definition) {
        String subjectId = definition.type == SkillDef.ContainerType.Badge ? null : skillRelDefRepo.findSubjectSkillIdByChildId(definition.id)
        return new SkillDefGraphRes(projectId: definition.projectId,
                projectName: InputSanitizer.unsanitizeName(projDefRepo.getProjectName(definition.projectId).projectName),
                skillId: definition.skillId, name: InputSanitizer.unsanitizeName(definition.name),
                subjectId: subjectId, groupId: definition.groupId,
                type: definition.type, achieved: false)
    }

    private List<SkillRelationship> loadVisibleDependencies(String projectId, String userId, String skillId) {
        SkillDependencyInfo info = skillsLoader.loadSkillDependencyInfo(projectId, userId, skillId)
        return skillsDepsService.filterAccessibleDependencies(projectId, skillId, info.dependencies, userId)
    }
}
