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
package skills.services.admin

import callStack.profiler.Profile
import groovy.util.logging.Slf4j
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import skills.auth.UserInfo
import skills.auth.UserInfoService
import skills.auth.UserSkillsGrantedAuthority
import skills.controller.exceptions.ErrorCode
import skills.controller.exceptions.SkillException
import skills.controller.result.model.*
import skills.services.DependencyValidator
import skills.services.RuleSetDefGraphService
import skills.skillLoading.model.SkillDependencyInfo.SkillRelationship
import skills.skillLoading.model.SkillDependencyInfo.SkillRelationshipItem
import skills.services.userActions.DashboardAction
import skills.services.userActions.DashboardItem
import skills.services.userActions.UserActionInfo
import skills.services.userActions.UserActionsHistoryService
import skills.storage.accessors.ProjDefAccessor
import skills.storage.accessors.SkillDefAccessor
import skills.storage.model.SkillDef
import skills.storage.model.SkillRelDef
import skills.storage.model.auth.RoleName
import skills.storage.repos.SkillDefRepo
import skills.storage.repos.SkillEventsSupportRepo
import skills.storage.repos.SkillRelDefRepo
import skills.storage.repos.SkillShareDefRepo
import skills.storage.repos.UserAchievedLevelRepo
import skills.utils.InputSanitizer
import skills.utils.Props

import java.util.concurrent.atomic.AtomicInteger

@Service
@Slf4j
class SkillsDepsService {

    @Value('#{"${skills.circularLearningPathChecker.maxIterations:1000}"}')
    int circularLearningPathCheckerMaxIterations

    @Autowired
    SkillRelDefRepo skillRelDefRepo

    @Autowired
    SkillDefAccessor skillDefAccessor

    @Autowired
    DependencyValidator dependencyValidator

    @Autowired
    RuleSetDefGraphService ruleSetDefGraphService

    @Autowired
    SkillDefRepo skillDefRepo

    @Autowired
    ProjDefAccessor projDefAccessor

    @Autowired
    SkillShareDefRepo skillShareDefRepo

    @Autowired
    ShareSkillsService shareSkillsService

    @Autowired
    SkillCatalogService skillCatalogService

    @Autowired
    UserActionsHistoryService userActionsHistoryService

    @Autowired
    SkillsAdminService skillsAdminService

    @Autowired
    SkillEventsSupportRepo skillEventsSupportRepo

    @Autowired
    UserAchievedLevelRepo userAchievedLevelRepo

    @Autowired
    InviteOnlyProjectService inviteOnlyProjectService

    @Autowired
    UserCommunityService userCommunityService

    @Autowired
    UserInfoService userInfoService

    @Transactional(readOnly = true)
    boolean checkIfSkillInAnotherProjectPartOfLearningPath(String projId, String otherProj, String otherProjSkillId) {
        return skillRelDefRepo.checkIfSkillInAnotherProjectPartOfLearningPath(projId, otherProj, otherProjSkillId)
    }

    @Transactional(readOnly = true)
    List<SkillDepResult> checkIfSkillsHaveDeps(String projectId, List<String> skillIds) {
        List<SkillRelDefRepo.SkillIdAndCount> skillIdsAndCounts = skillRelDefRepo.countChildrenForMultipleSkillIds(projectId, skillIds, [SkillRelDef.RelationshipType.Dependence])
        return skillIds.collect { String skillId ->
            SkillRelDefRepo.SkillIdAndCount found = skillIdsAndCounts.find { it.skillId == skillId }
            new SkillDepResult(skillId: skillId, hasDependency: found != null)
        }?.sort { it.skillId }
    }

    @Profile
    private SkillDef loadSkillDefForLearningPath(String projectId, String id) {
        return skillDefAccessor.getSkillDef(projectId, id, [SkillDef.ContainerType.Skill, SkillDef.ContainerType.SkillsGroup, SkillDef.ContainerType.Badge])
    }

    @Transactional()
    void addLearningPathItem(String projectId, String id, String prereqFromId, String prereqFromProjectId = null, boolean isProjCopy = false) {
        SkillDef skillDef = loadSkillDefForLearningPath(projectId, id)
        SkillDef prereqSkillDef = loadSkillDefForLearningPath(prereqFromProjectId ?: projectId, prereqFromId)

        if (isProjCopy) {
            // handle a special case where copied project has a badge with no skills and that badge is part of a learning path
            // if all the skills are removed from one of those live badges then it will be copied as disabled and cannot be
            // added to the learning path
            boolean isToBadgeDisabled = skillDef.type == SkillDef.ContainerType.Badge && (!skillDef.enabled || !Boolean.parseBoolean(skillDef.enabled))
            boolean isFromBadgeDisabled = prereqSkillDef.type == SkillDef.ContainerType.Badge && (!prereqSkillDef.enabled || !Boolean.parseBoolean(prereqSkillDef.enabled))
            if (isToBadgeDisabled || isFromBadgeDisabled) {
                return
            }
        }

        validateLearningPathItemAndThrowException(skillDef, prereqSkillDef)
        skillRelDefRepo.save(new SkillRelDef(parent: skillDef, child: prereqSkillDef, type: SkillRelDef.RelationshipType.Dependence))

        userActionsHistoryService.saveUserAction(new UserActionInfo(
                action: DashboardAction.Create,
                item: DashboardItem.LearningPathItem,
                actionAttributes: [
                        fromProjectId: prereqSkillDef.projectId,
                        fromSkillId: prereqSkillDef.skillId,
                        toProjectId: skillDef.projectId,
                        toSkillId: skillDef.skillId,
                ],
                itemId: skillDef.projectId,
                projectId: skillDef.projectId,
        ))
    }

    @Transactional()
    void removeLearningPathItem(String projectId, String dependentSkillId, String dependencyProjectId, String dependencySkillId) {
        ruleSetDefGraphService.removeGraphRelationship(projectId, dependentSkillId, null,
                dependencyProjectId, dependencySkillId, SkillRelDef.RelationshipType.Dependence)

        userActionsHistoryService.saveUserAction(new UserActionInfo(
                action: DashboardAction.Delete,
                item: DashboardItem.LearningPathItem,
                actionAttributes: [
                        fromProjectId: dependencyProjectId,
                        fromSkillId: dependencySkillId,
                        toProjectId: projectId,
                        toSkillId: dependentSkillId,
                ],
                itemId: projectId,
                projectId: projectId,
        ))
    }

    @Transactional()
    void removeAllLearningPathItemsBySkillId(String projectId, String skillId) {
        def relationships = skillRelDefRepo.findAllDependenciesForSkillIdAndProjectId(projectId, skillId)
        skillRelDefRepo.deleteAllById(relationships.collect{it.id})
    }

    @Transactional()
    void removeAllLearningPathItemsBySkillIdAndProjectId(String projectId, String skillId, String originalProjectId) {
        def relationships = skillRelDefRepo.findAllDependenciesForSkillIdAndProjectIdForProject(projectId, skillId, originalProjectId)
        skillRelDefRepo.deleteAllById(relationships.collect{it.id})
    }

    static class GraphSkillDefEdge {
        SkillDefGraphRes from
        SkillDefGraphRes to
    }

    @Profile
    @Transactional(readOnly = true)
    SkillsGraphRes getDependentSkillsGraph(String projectId, String userId=null, Integer version=null) {
        List<GraphSkillDefEdge> edges = loadGraphEdges(projectId, SkillRelDef.RelationshipType.Dependence, userId, version)
        return convertToSkillsGraphRes(edges)
    }

    @Transactional(readOnly = true)
    SkillsGraphRes getUserDependentSkillsGraph(String projectId, String userId, Integer version = null,
                                               String prerequisiteProjectId = null, String prerequisiteSkillId = null,
                                               boolean includeBadgeSkills = true) {
        List<Object[]> rows = skillRelDefRepo.getGraph(projectId, SkillRelDef.RelationshipType.Dependence, version, prerequisiteProjectId, prerequisiteSkillId)
        Set<String> referencedProjectIds = rows.collectMany { [it[5] as String, it[15] as String] }.toSet()
        Set<String> accessibleProjectIds = getAccessibleLearningPathProjectIds(projectId, referencedProjectIds)
        List<Object[]> visibleRows = rows.findAll { row ->
            accessibleProjectIds.contains(row[5]) && accessibleProjectIds.contains(row[15])
        }
        Set<String> progressProjects = accessibleProjectIds.findAll { String id -> canReadProjectProgress(id, userId) }
        Set<Integer> readableShared = visibleRows.any { it[15] != projectId } ?
                dependencyValidator.readableSharedPrerequisiteIds(projectId, userId) : Collections.emptySet()
        return convertToSkillsGraphRes(mapGraphEdges(visibleRows, userId, version, progressProjects, readableShared, includeBadgeSkills))
    }

    @Transactional(readOnly = true)
    List<SkillRelationship> filterAccessibleDependencies(String projectId, String skillId, List<SkillRelationship> dependencies, String userId) {
        Set<String> referencedProjectIds = dependencies.collectMany { SkillRelationship relationship ->
            [relationship.skill.projectId, relationship.dependsOn.projectId]
        }.toSet()
        Set<String> accessibleProjectIds = getAccessibleLearningPathProjectIds(projectId, referencedProjectIds)
        List<SkillRelationship> visibleRelationships = dependencies.findAll { SkillRelationship relationship ->
            accessibleProjectIds.contains(relationship.skill.projectId) && accessibleProjectIds.contains(relationship.dependsOn.projectId)
        }
        Map<List<String>, List<SkillRelationship>> byParent = visibleRelationships.groupBy { SkillRelationship relationship ->
            dependencyKey(relationship.skill)
        }
        Set<DependencyVisit> visited = []
        Set<SkillRelationship> reachableRelationships = []
        Deque<DependencyVisit> pending = new ArrayDeque<>()
        pending.add(new DependencyVisit([projectId, skillId.toLowerCase()], true))
        while (!pending.isEmpty()) {
            DependencyVisit visit = pending.removeFirst()
            if (!visited.add(visit)) continue
            byParent.getOrDefault(visit.key, []).each { SkillRelationship relationship ->
                if (visit.followNative || !relationship.requiresNative) {
                    reachableRelationships.add(relationship)
                    pending.add(new DependencyVisit(dependencyKey(relationship.dependsOn),
                            relationship.skill.projectId == relationship.dependsOn.projectId))
                }
            }
        }
        // Only a visible path can enable native traversal; a cross-project hop allows badge requirements only.
        Map<String, Boolean> readableProgress = [:]
        Set<Integer> readableShared = reachableRelationships.any { it.dependsOn.projectId != projectId } ?
                dependencyValidator.readableSharedPrerequisiteIds(projectId, userId) : Collections.emptySet()
        return visibleRelationships.findAll { SkillRelationship relationship ->
            reachableRelationships.contains(relationship)
        }.collect { SkillRelationship relationship ->
            // Badge expansion can load relationships in other projects; flags must use the viewing project.
            String sourceProjectId = relationship.dependsOn.projectId
            boolean includeProgress = readableShared.contains(relationship.dependsOn.skillRefId) ||
                    readableProgress.computeIfAbsent(sourceProjectId) { String id -> canReadProjectProgress(id, userId) }
            new SkillRelationship(skill: relationship.skill, dependsOn: relationship.dependsOn,
                    achieved: includeProgress ? relationship.achieved : null, crossProject: sourceProjectId != projectId)
        }
    }

    private static record DependencyVisit(List<String> key, boolean followNative) {}

    private static List<String> dependencyKey(SkillRelationshipItem item) {
        return [item.projectId, item.skillId.toLowerCase()]
    }

    @Transactional(readOnly = true)
    boolean canAccessProject(String projectId) {
        return filterAccessibleProjectIds([projectId] as Set<String>).contains(projectId)
    }

    @Transactional(readOnly = true)
    boolean canReadLearningPathProject(String projectId) {
        return filterAccessibleProjectIds([projectId] as Set<String>, true).contains(projectId)
    }

    @Transactional(readOnly = true)
    boolean canTakeSharedPrerequisiteQuiz(String projectId) {
        return filterAccessibleProjectIds([projectId] as Set<String>, true, false).contains(projectId)
    }

    @Transactional(readOnly = true)
    boolean canReadProjectProgress(String projectId, String userId) {
        return userInfoService.canReadProjectProgress(projectId, userId)
    }

    @Transactional(readOnly = true)
    void validateLearningPathProjectAccess(String projectId) {
        if (!canReadLearningPathProject(projectId)) {
            throw new AccessDeniedException('Access is denied')
        }
    }

    private Set<String> getAccessibleLearningPathProjectIds(String projectId, Set<String> referencedProjectIds) {
        Set<String> otherProjectIds = referencedProjectIds.findAll { String id -> id != projectId }.toSet()
        Set<String> accessibleProjectIds = filterAccessibleProjectIds(otherProjectIds, true)
        accessibleProjectIds.add(projectId)
        return accessibleProjectIds
    }

    private Set<String> filterAccessibleProjectIds(Set<String> projectIds, boolean allowLearnerSessionMembership = false,
                                                   boolean allowProjectApprover = true) {
        UserInfo currentUser = userInfoService.getCurrentUser()
        String currentUserId = currentUser.username?.toLowerCase()
        boolean isRoot = !currentUser.proxied && hasRootRole(SecurityContextHolder.context.authentication?.authorities)
        boolean canUseMembership = !currentUser.proxied || (allowLearnerSessionMembership && currentUser.learnerSessionToken)
        boolean isCommunityMember = userCommunityService.isUserCommunityMember(currentUserId)
        return projectIds.findAll { String referencedProjectId ->
            (!userCommunityService.isUserCommunityOnlyProject(referencedProjectId) || isCommunityMember) &&
                    (!inviteOnlyProjectService.isInviteOnlyProject(referencedProjectId) ||
                            isRoot || (canUseMembership &&
                                     inviteOnlyProjectService.canUserAccess(referencedProjectId, currentUserId, allowProjectApprover)))
        }.toSet()
    }

    private static boolean hasRootRole(Collection<?> authorities) {
        return authorities?.any { authority ->
            authority instanceof UserSkillsGrantedAuthority && authority.role?.roleName == RoleName.ROLE_SUPER_DUPER_USER
        } ?: false
    }

    private static Comparator<SkillDefGraphRes> skillDefComparator = new Comparator<SkillDefGraphRes>() {
        @Override
        int compare(SkillDefGraphRes o1, SkillDefGraphRes o2) {
            return o1.id.compareTo(o2.id)
        }
    }

    private SkillsGraphRes convertToSkillsGraphRes(List<GraphSkillDefEdge> edges) {
        AtomicInteger idCounter = new AtomicInteger(0)
        Map<SkillDefGraphRes, Integer> distinctNodesWithIdLookup = new TreeMap(skillDefComparator)
        List<SkillsGraphRes.Edge> edgesRes = []
        edges.each {
            int fromId = getIdInsertIfNeeded(distinctNodesWithIdLookup, it.from, idCounter)
            int toId = getIdInsertIfNeeded(distinctNodesWithIdLookup, it.to, idCounter)
            edgesRes.add(new SkillsGraphRes.Edge(fromId: fromId, toId: toId))
        }

        List<SkillDefGraphRes> nodes = distinctNodesWithIdLookup.collect {
            SkillDefRes skillDefRes = convertToSkillDefRes(it.key)
            SkillDefGraphRes graphRes = new SkillDefGraphRes()
            Props.copy(skillDefRes, graphRes)
            graphRes.id = it.value
            graphRes.projectName = it.key.projectName
            graphRes.containedSkills = it.key.containedSkills
            graphRes.achieved = it.key.achieved
            return graphRes
        }
        SkillsGraphRes res = new SkillsGraphRes(nodes: nodes, edges: edgesRes)
        return res
    }

    @Profile
    private void collectDescendants(List<GraphSkillDefEdge> allEdges, List<GraphSkillDefEdge> currentLevel, List<GraphSkillDefEdge> collectedRes){
        if(currentLevel){
            collectedRes.addAll(currentLevel)
            for(GraphSkillDefEdge edge: currentLevel) {
                List<GraphSkillDefEdge> nextLevel = allEdges.findAll({ edge.to.id == it.from.id })
                collectDescendants(allEdges, nextLevel, collectedRes)
            }
        }
    }

    private Integer getIdInsertIfNeeded(Map<SkillDefGraphRes, Integer> distinctNodesWithIdLookup, SkillDefGraphRes item, AtomicInteger idCounter) {
        Integer resultId = distinctNodesWithIdLookup.get(item)
        if (resultId == null) {
            resultId = idCounter.incrementAndGet()
            distinctNodesWithIdLookup.put(item, resultId)
        }
        return resultId
    }

    @Profile
    SkillDefRes convertToSkillDefRes(SkillDefGraphRes skillDef) {
        SkillDefRes res = new SkillDefRes()
        Props.copy(skillDef, res)
        res.name = InputSanitizer.unsanitizeName(res.name)
        if (skillDef.type == SkillDef.ContainerType.Skill) {
            res.numPerformToCompletion = skillDef.totalPoints / res.pointIncrement
        }
        return res
    }

    @Profile
    SkillDefRes convertToSkillDefRes(SkillDef skillDef) {
        SkillDefRes res = new SkillDefRes()
        Props.copy(skillDef, res)
        res.name = InputSanitizer.unsanitizeName(res.name)
        res.numPerformToCompletion = skillDef.totalPoints / res.pointIncrement
        return res
    }

    @Profile
    List<GraphSkillDefEdge> loadGraphEdges(String projectId, SkillRelDef.RelationshipType type, String userId=null, Integer version=null) {
        List<Object[]> edges = skillRelDefRepo.getGraph(projectId, type, version, null, null)
        return mapGraphEdges(edges, userId, version)
    }

    private List<GraphSkillDefEdge> mapGraphEdges(List<Object[]> edges, String userId, Integer version,
                                                 Set<String> progressProjects = null, Set<Integer> readableShared = [],
                                                 boolean includeBadgeSkills = true) {
        if (!edges) {
            return []
        }

        Set<String> projectIds = progressProjects == null ? edges.collectMany { [it[5], it[15]] }.toSet() : progressProjects
        Set<Integer> sharedNodes = readableShared ? edges.collectMany { row -> [row[0], row[10]] }.toSet().intersect(readableShared) : Collections.emptySet()
        Set<Integer> achievedSkillRefIds = []
        if (userId) {
            Set<Integer> achievementRefs = new HashSet<>(sharedNodes)
            if (!includeBadgeSkills) {
                // A detail page needs only these nodes' achievements, not progress for every skill in their projects.
                Set<SkillDef.ContainerType> achievementTypes = [SkillDef.ContainerType.Skill, SkillDef.ContainerType.Badge]
                edges.each { Object[] row ->
                    if (projectIds.contains(row[5]) && achievementTypes.contains(row[9])) achievementRefs.add(row[0] as Integer)
                    if (projectIds.contains(row[15]) && achievementTypes.contains(row[19])) achievementRefs.add(row[10] as Integer)
                }
            } else if (projectIds) {
                achievedSkillRefIds.addAll(skillEventsSupportRepo.findTinyUserAchievementsForSkillsAndBadgesByUserIdAndProjectIds(userId, projectIds)*.skillRefId)
            }
            achievementRefs.toList().collate(500).each { List<Integer> ids ->
                achievedSkillRefIds.addAll(userAchievedLevelRepo.findAchievedSkillRefIds(userId, ids))
            }
        }
        Map<Integer, List<SkillDefGraphRes>> badgeSkillsById = [:]

        return edges.collect({ row ->
            //   mapping directly to entity is slow, we can save over a second in latency by mapping attributes explicitly

            SkillDefGraphRes from = new SkillDefGraphRes(
                    id: row[0],
                    name: row[1],
                    skillId: row[2],
                    groupId: row[3],
                    subjectId: row[4],
                    projectId: row[5],
                    projectName: row[6],
                    pointIncrement: row[7],
                    totalPoints: row[8],
                    type: row[9],
                    containedSkills: null,
                    achieved: (projectIds.contains(row[5]) || sharedNodes.contains(row[0])) ? achievedSkillRefIds.contains(row[0]) : null
            )

            if (includeBadgeSkills && row[9] == SkillDef.ContainerType.Badge) {
                from.containedSkills = badgeSkillsById.computeIfAbsent(row[0] as Integer) {
                    getSkillsForLearningPathItem(row[5] as String, row[6] as String, row[2] as String,
                            projectIds.contains(row[5]) ? achievedSkillRefIds : null, version)
                }
            }

            SkillDefGraphRes to = new SkillDefGraphRes(
                    id: row[10],
                    name: row[11],
                    skillId: row[12],
                    groupId: row[13],
                    subjectId: row[14],
                    projectId: row[15],
                    projectName: row[16],
                    pointIncrement: row[17],
                    totalPoints: row[18],
                    type: row[19],
                    containedSkills: null,
                    achieved: (projectIds.contains(row[15]) || sharedNodes.contains(row[10])) ? achievedSkillRefIds.contains(row[10]) : null
            )

            if (includeBadgeSkills && row[19] == SkillDef.ContainerType.Badge) {
                to.containedSkills = badgeSkillsById.computeIfAbsent(row[10] as Integer) {
                    getSkillsForLearningPathItem(row[15] as String, row[16] as String, row[12] as String,
                            projectIds.contains(row[15]) ? achievedSkillRefIds : null, version)
                }
            }

            new GraphSkillDefEdge(from: from, to: to)

        })
    }

    private List<SkillDefGraphRes> getSkillsForLearningPathItem(String projectId, String projectName, String skillId, Set<Integer> achievedSkillRefIds, Integer version) {
        List<SkillDefPartialRes> badgeSkills = skillsAdminService.getSkillsByProjectSkillAndType(projectId, skillId, SkillDef.ContainerType.Badge, SkillRelDef.RelationshipType.BadgeRequirement)
        if (version != null && version >= 0) {
            badgeSkills = badgeSkills.findAll { it.version <= version }
        }
        List<SkillDefGraphRes> skills = badgeSkills.collect{res -> new SkillDefGraphRes(
                id: null,
                name: res.name,
                skillId: res.skillId,
                groupId: res.groupId,
                subjectId: res.subjectId,
                projectId: res.projectId,
                projectName: projectName,
                pointIncrement: res.pointIncrement,
                totalPoints: res.totalPoints,
                type: res.type,
                achieved: achievedSkillRefIds == null ? null :
                        achievedSkillRefIds.contains(skillDefRepo.findByProjectIdAndSkillIdIgnoreCaseAndType(projectId, res.skillId, SkillDef.ContainerType.Skill)?.id)
        ) }
        return skills
    }

    private void validateLearningPathItemAndThrowException(SkillDef skillDef, SkillDef prereqSkillDef) {
        DependencyCheckResult dependencyCheckResult = validateLearningPathItem(skillDef, prereqSkillDef)
        if (!dependencyCheckResult.possible) {
            throw new SkillException(dependencyCheckResult.reason, skillDef.projectId, skillDef.skillId, ErrorCode.FailedToAssignDependency)
        }
    }

    @Transactional(readOnly = true)
    DependencyCheckResult validatePossibleLearningPathItem(String projectId, String id, String prereqFromId, String prereqFromProjectId = null) {
        SkillDef skillDef = loadSkillDefForLearningPath(projectId, id)
        SkillDef prereqSkillDef = loadSkillDefForLearningPath(prereqFromProjectId ?: projectId, prereqFromId)

        DependencyCheckResult dependencyCheckResult = validateLearningPathItem(skillDef, prereqSkillDef)
        return dependencyCheckResult
    }

    @Profile
    DependencyCheckResult validateLearningPathItem(SkillDef skillDef, SkillDef prereqSkillDef) {
        if (skillDef.type == SkillDef.ContainerType.SkillsGroup || prereqSkillDef.type == SkillDef.ContainerType.SkillsGroup) {
            return new DependencyCheckResult(possible: false,
                    failureType: DependencyCheckResult.FailureType.NotEligible,
                    reason: 'Skills groups cannot be added to a learning path. Only skills and badges are supported.')
        }

        assert skillDef.skillId != prereqSkillDef.skillId || skillDef.projectId != prereqSkillDef.projectId

        if ("false" == skillDef.enabled) {
            return new DependencyCheckResult(possible: false,
                    failureType: DependencyCheckResult.FailureType.NotEligible,
                    reason: "Disabled nodes cannot be added. [${skillDef.projectId}-${skillDef.skillId}] is disabled")
        }
        if ("false" == prereqSkillDef.enabled) {
            return new DependencyCheckResult(possible: false,
                    failureType: DependencyCheckResult.FailureType.NotEligible,
                    reason: "Disabled nodes cannot be added. [${prereqSkillDef.projectId}-${prereqSkillDef.skillId}] is disabled")
        }

        if (skillDef.projectId != prereqSkillDef.projectId) {
            try {
                dependencyValidator.validateDependencyEligibility(skillDef.projectId, prereqSkillDef)
            } catch (SkillException e) {
                return new DependencyCheckResult(possible: false,
                        failureType: DependencyCheckResult.FailureType.NotEligible,
                        reason: e.message)
            }
        }

        if (skillCatalogService.isAvailableInCatalog(skillDef)) {
            return new DependencyCheckResult(possible: false,
                    failureType: DependencyCheckResult.FailureType.SkillInCatalog,
                    reason: "Skill [${skillDef.skillId}] was exported to the Skills Catalog. A skill in the catalog cannot have prerequisites on the learning path.")
        }

        if (skillDefRepo.wasThisSkillReusedElsewhere(skillDef.id)) {
            return new DependencyCheckResult(possible: false,
                    failureType: DependencyCheckResult.FailureType.ReusedSkill,
                    reason: "Skill [${skillDef.skillId}] was reused in another subject or group and cannot have prerequisites in the learning path.")
        }
        if (skillDef.version < prereqSkillDef.version) {
            String msg = "Not allowed to depend on skill with a later version. " +
                    "Skill [ID:${skillDef.skillId}, version ${skillDef.version}] can not depend on [ID:${prereqSkillDef.skillId}, version ${prereqSkillDef.version}]".toString()
            return new DependencyCheckResult(possible: false, failureType: DependencyCheckResult.FailureType.SkillVersion, reason: msg)
        }

        SkillsGraphRes existingGraph = getDependentSkillsGraph(skillDef.projectId)
        List<CircularLearningPathChecker.BadgeAndSkills> loadedBadges = loadBadgeSkills(skillDef.projectId)

        if (skillDef.type == SkillDef.ContainerType.Badge || prereqSkillDef.type == SkillDef.ContainerType.Badge) {
            SkillDef badge = skillDef.type == SkillDef.ContainerType.Badge ? skillDef : prereqSkillDef
            SkillDef skill = skillDef.type == SkillDef.ContainerType.Skill ? skillDef : prereqSkillDef
            String msg = "A badge cannot have a dependency with a skill it contains. " +
                    "Badge [ID:${badge.skillId}] can not have a dependency with [ID:${skill.skillId}]".toString()
            CircularLearningPathChecker.BadgeAndSkills badgeToCheck = loadedBadges.find({it.badgeGraphNode.skillId == badge.skillId})
            if(badgeToCheck?.skills?.find({ it.skillId == skill.skillId})) {
                return new DependencyCheckResult(possible: false, failureType: DependencyCheckResult.FailureType.SkillExistsInBadge, reason: msg, violatingSkillId: skill.skillId, violatingSkillInBadgeId: badge.skillId)
            }
        }

        CircularLearningPathChecker circularLearningPathChecker = new CircularLearningPathChecker(
                circularLearningPathCheckerMaxIterations: circularLearningPathCheckerMaxIterations,
                skillDef: skillDef,
                prereqSkillDef: prereqSkillDef,
                existingGraph: existingGraph,
                badgeAndSkills: loadedBadges)
        return circularLearningPathChecker.check()
    }

    @Profile
    List<CircularLearningPathChecker.BadgeAndSkills> loadBadgeSkills(String projectId) {
        List<SkillRelDefRepo.ParentChildSkillIds> parentChildSkillIds = skillRelDefRepo.findParentAndChildrenSkillIdsForProject(projectId, SkillRelDef.RelationshipType.BadgeRequirement)
        if (!parentChildSkillIds) {
            return []
        }
        Map<String, List<SkillRelDefRepo.ParentChildSkillIds>> byBadgeId = parentChildSkillIds.groupBy { it.parentSkillId }
        return byBadgeId.collect {
            List<CircularLearningPathChecker.SkillInfo> badgeSkillInfos = it.value?.collect {
                new CircularLearningPathChecker.SkillInfo(projectId: projectId, skillId: it.childSkillId, name: it.childSkillName, type: SkillDef.ContainerType.Skill, belongsToBadge: true, belongsToBadgeId: it.parentSkillId)
            }
            return new CircularLearningPathChecker.BadgeAndSkills(
                    badgeGraphNode: new CircularLearningPathChecker.SkillInfo(projectId: projectId, skillId: it.key, name: it.value[0].parentSkillName, type: SkillDef.ContainerType.Badge),
                    skills: badgeSkillInfos
            )
        }
    }
}
