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

import callStack.profiler.Profile
import groovy.util.logging.Slf4j
import org.apache.commons.lang3.StringUtils
import org.apache.commons.lang3.tuple.Pair
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import skills.controller.exceptions.SkillsValidator
import skills.controller.result.model.*
import skills.metrics.UserTagMetricsValidator
import skills.skillLoading.RankingLoader
import skills.skillLoading.model.UsersPerLevel
import skills.storage.model.DayCountItem
import skills.storage.model.MonthlyCountItem
import skills.storage.model.UserAttrs
import skills.storage.model.UserPoints
import skills.storage.model.UserTag
import skills.storage.repos.ArchivedUsersRepo
import skills.storage.repos.ProjDefRepo
import skills.storage.repos.ProjectParticipationRepo
import skills.storage.repos.SkillApprovalRepo
import skills.storage.repos.SkillDefRepo
import skills.storage.repos.UserAchievedLevelRepo
import skills.storage.repos.UserPointsRepo
import skills.storage.repos.UserPointsRepo.ProjectUserWithCount
import skills.storage.repos.UserTagRepo
import skills.storage.repos.nativeSql.PostgresQlNativeRepo

import java.time.LocalDateTime
import java.time.LocalTime
import java.util.stream.Stream

@Service
@Slf4j
class AdminUsersService {

    @Autowired
    UserPointsRepo userPointsRepo

    @Autowired
    ProjectParticipationRepo projectParticipationRepo

    @Autowired
    ArchivedUsersRepo archivedUsersRepo

    @Autowired
    SkillApprovalRepo skillApprovalRepo

    @Autowired
    ProjDefRepo projDefRepo

    @Autowired
    SkillDefRepo skillDefRepo

    @Autowired
    UserAchievedLevelRepo userAchievedRepo

    @Autowired
    RankingLoader rankingLoader

    @Autowired
    AccessSettingsStorageService accessSettingsStorageService

    @Autowired
    UserEventService userEventService

    @Autowired
    GlobalBadgesService globalBadgesService

    @Autowired
    PostgresQlNativeRepo PostgresQlNativeRepo

    @Value('${skills.config.ui.usersTableAdditionalUserTagKey:}')
    String usersTableAdditionalUserTagKey

    @Value('${skills.config.ui.userPageTagsToDisplay:}')
    String userPageTagsToDisplay

    @Autowired
    UserTagRepo userTagRepo

    @Autowired
    UserTagMetricsValidator userTagMetricsValidator

    @Profile
    List<TimestampCountItem> getUsage(String projectId, String skillId, Date start, Boolean newUsersOnly = false) {
        Date startDate = LocalDateTime.of(start.toLocalDate(), LocalTime.MIN).toDate()
        List<DayCountItem> res

        if(skillId) {
            res = userEventService.getDistinctUserCountForSkillId(projectId, skillId, startDate, newUsersOnly)
        } else {
            res = userEventService.getDistinctUserCountsForProject(projectId, startDate, newUsersOnly)
        }

        List<TimestampCountItem> countsPerDay = []
        res?.each {
            countsPerDay << new TimestampCountItem(value: it.day.time, count: it.count)
        }

        return countsPerDay
    }

    @Profile
    List<TimestampCountItem> getUsagePerMonth(String projectId, String subjectId, Date start, Boolean newUsersOnly = false) {
        Date startDate = LocalDateTime.of(start.toLocalDate(), LocalTime.MIN).toDate()
        List<MonthlyCountItem> users

        if(subjectId) {
            users = userEventService.getDistinctUserCountForSubjectByMonth(projectId, subjectId, startDate, newUsersOnly)
        } else {
            users = userEventService.getDistinctUserCountsForProjectByMonth(projectId, startDate, newUsersOnly)
        }

        List<TimestampCountItem> countsPerMonth = []
        users?.each {
            countsPerMonth << new TimestampCountItem(value: it.month.time, count: it.count)
        }

        return countsPerMonth
    }

    List<LabelCountItem> getUserCountsPerLevel(String projectId, subjectId = null, String tagKey = null, String tagFilter = null) {
        List<UsersPerLevel> levels = rankingLoader.getUserCountsPerLevel(projectId, false, subjectId, tagKey, tagFilter)

        return levels.collect{
            new LabelCountItem(value: "Level ${it.level}", count: it.numUsers)
        }
    }

    @Transactional(readOnly = true)
    TableResultWithTotalPoints loadUsersPageForProject(String projectId, String userFilter, PageRequest pageRequest, int minimumPointsPercent, int maximumPointsPercent, String userTagFilter) {
        userFilter = userFilter ? userFilter.trim() : ''
        Integer totalPoints = projDefRepo.getTotalPointsByProjectId(projectId) ?: 0
        Pair<Integer, Integer> minMax = calcProjectMinMaxPoints(totalPoints, minimumPointsPercent, maximumPointsPercent)
        List<ProjectUserWithCount> users = findDistinctUsersForProject(projectId, userFilter, pageRequest, minMax.left, minMax.right, userTagFilter)
        int count = 0
        if (!users.isEmpty()) {
            count = (int) users.first().totalMatchingUsers
        } else if (pageRequest.offset > 0) {
            // An out-of-range page has no row to carry the window count.
            count = (int) userPointsRepo.countDistinctProjectUsersAndUserIdLike(projectId, usersTableAdditionalUserTagKey, userFilter, minMax.left, minMax.right, userTagFilter)
        }
        return new TableResultWithTotalPoints(users, count, totalPoints)
    }

    @Profile
    private List<ProjectUserWithCount> findDistinctUsersForProject(String projectId, String query, PageRequest pageRequest, int minimumPoints, int maximumPoints, String userTagFilter) {
        return userPointsRepo.findDistinctProjectUsersAndUserIdLike(projectId, usersTableAdditionalUserTagKey, query, minimumPoints, maximumPoints, userTagFilter, projectUsersPaging(pageRequest))
    }

    @Profile
    Stream<ProjectUser> streamAllDistinctUsersForProject(String projectId, String query, PageRequest pageRequest, int minimumPoints, int maximumPoints, String userTagFilter) {
        return userPointsRepo.streamDistinctProjectUsersAndUserIdLike(projectId, usersTableAdditionalUserTagKey, query?.trim() ?: '', minimumPoints, maximumPoints, userTagFilter, projectUsersPaging(pageRequest))
    }

    private static PageRequest projectUsersPaging(PageRequest request) {
        Sort sort = request.sort
        if (sort.getOrderFor('lastUpdated')) {
            sort = Sort.by('lastUpdatedMissing').and(sort)
        }
        if (!sort.getOrderFor('userId')) {
            sort = sort.and(Sort.by('userId'))
        }
        return PageRequest.of(request.pageNumber, request.pageSize, sort)
    }

    static Pair<Integer, Integer> calcProjectMinMaxPoints(Integer totalPoints, int minimumPercent, int maximumPercent) {
        Pair<Integer, Integer> bounds = calcMinMaxPointsQueryParams(totalPoints, minimumPercent, maximumPercent)
        // A positive percentage must not round down to include event-free participants.
        int minimum = minimumPercent > 0 ? Math.max(1, bounds.left) : bounds.left
        int maximum = totalPoints == 0 && maximumPercent > 0 ? 1 : bounds.right
        return Pair.of(minimum, maximum)
    }

    @Profile
    long countTotalProjUsers(String projectId) {
        userPointsRepo.countDistinctUserIdByProjectId(projectId)
    }

    TableResultWithTotalPoints loadUsersPageForUserTag(String projectId, String userTagKey, String userTagValue, String query, PageRequest pageRequest) {
        userTagMetricsValidator.validateDrillDownKey(userTagKey, projectId)
        if (!userTagValue) {
            return TableResultWithTotalPoints.EMPTY
        }
        query = query ? query.trim() : ''
        Integer totalPoints = projDefRepo.getTotalPointsByProjectId(projectId) ?: 0
        Page<ProjectUser> usersPage = userPointsRepo.findDistinctProjectUsersByProjectIdAndUserTagAndUserIdLike(projectId, usersTableAdditionalUserTagKey, userTagKey, userTagValue, query, pageRequest)
        return new TableResultWithTotalPoints(usersPage, totalPoints)
    }

    TableResultWithTotalPoints loadUsersPageForSkills(String projectId, List<String> skillIds, String query, PageRequest pageRequest, int minimumPointsPercent, int maximumPointsPercent, String userTagFilter, includeAchievedSkills=false) {
        if (!skillIds) {
            return TableResultWithTotalPoints.EMPTY
        }
        query = query ? query.trim() : ''
        Integer totalPoints = skillDefRepo.getTotalPointsSumForSkills(projectId, skillIds) ?: 0
        Pair<Integer, Integer> minMax = calcMinMaxPointsQueryParams(totalPoints, minimumPointsPercent, maximumPointsPercent)

        Page<ProjectUser> usersPage = includeAchievedSkills
                        ? userPointsRepo.findDistinctProjectUsersByProjectIdAndSkillIdInAndUserIdLikeWithAchievedSkills(projectId, usersTableAdditionalUserTagKey, skillIds, query, minMax.left, minMax.right, userTagFilter, pageRequest)
                        : userPointsRepo.findDistinctProjectUsersByProjectIdAndSkillIdInAndUserIdLikeWithoutAchievedSkills(projectId, usersTableAdditionalUserTagKey, skillIds, query, minMax.left, minMax.right, userTagFilter, pageRequest)

        return new TableResultWithTotalPoints(usersPage, totalPoints, skillIds.size())
    }

    TableResultWithTotalPoints loadUsersPageForSubject(String projectId, String subjectId, String query, PageRequest pageRequest, int minimumPointsPercent, int maximumPointsPercent, String userTagFilter) {
        if (!subjectId) {
            return TableResultWithTotalPoints.EMPTY
        }
        query = query ? query.trim() : ''
        Integer totalPoints = skillDefRepo.getTotalPointsByProjectIdAndSkillId(projectId, subjectId) ?: 0
        Pair<Integer, Integer> minMax = calcMinMaxPointsQueryParams(totalPoints, minimumPointsPercent, maximumPointsPercent)
        Page<ProjectUser> usersDataPage = userPointsRepo.findDistinctProjectUsersByProjectIdAndParentSkillIdAndUserIdLike(projectId, usersTableAdditionalUserTagKey, subjectId, query, minMax.left, minMax.right, userTagFilter, pageRequest)
        return new TableResultWithTotalPoints(usersDataPage, totalPoints)
    }

    TableResultWithTotalPoints loadUsersPageForSkillTag(String projectId, String tagId, String query, PageRequest pageRequest, int minimumPointsPercent, int maximumPointsPercent, String userTagFilter) {
        if (!tagId) {
            return TableResultWithTotalPoints.EMPTY
        }
        tagId = tagId.toLowerCase()
        query = query ? query.trim() : ''
        Integer totalPoints = skillDefRepo.getTotalPointsForTag(projectId, tagId) ?: 0
        Pair<Integer, Integer> minMax = calcMinMaxPointsQueryParams(totalPoints, minimumPointsPercent, maximumPointsPercent)
        Page<ProjectUser> usersDataPage = userPointsRepo.findDistinctProjectUsersByProjectIdAndParentSkillIdAndUserIdLike(projectId, usersTableAdditionalUserTagKey, tagId, query, minMax.left, minMax.right, userTagFilter, pageRequest)
        return new TableResultWithTotalPoints(usersDataPage, totalPoints)
    }

    TableResultWithTotalPoints loadUsersPageForSkillsAcrossProjects(String badgeId, String query, String userTagFilter, PageRequest pageRequest) {
        List<SkillDefPartialRes> skills = globalBadgesService.getSkillsForBadge(badgeId)
        query = query ? query.trim() : ''

        List<GlobalBadgeLevelRes> levels = globalBadgesService.getGlobalBadgeLevels(badgeId)
        Integer totalLevels = levels.sum(0) { level -> level.level } as Integer
        List<GlobalBadgeUser> usersPage = userPointsRepo.findDistinctUsersForGlobalBadge(badgeId, usersTableAdditionalUserTagKey, query, userTagFilter, pageRequest)
        Integer count = usersPage.size() < pageRequest.pageSize && pageRequest.pageNumber == 0 ? usersPage.size()
                : userPointsRepo.countDistinctUsersForGlobalBadge(badgeId, usersTableAdditionalUserTagKey, query, userTagFilter)

        return new TableResultWithTotalPointsAndLevel(usersPage, count, skills.size(), totalLevels)
    }

    @Profile
    Stream<GlobalBadgeUser> streamAllDistinctUsersForGlobalBadge(String badgeId, String query, PageRequest pageRequest, String userTagFilter) {
        return userPointsRepo.streamDistinctUsersForGlobalBadge(badgeId, usersTableAdditionalUserTagKey, query, userTagFilter, pageRequest)
    }

    private static Pair<Integer, Integer> calcMinMaxPointsQueryParams(Integer totalPoints, int minimumPointsPercent, int maximumPointsPercent) {
        int minimumPoints = (int)Math.floor((minimumPointsPercent / 100) * totalPoints)
        int maximumPoints = (int)Math.ceil((maximumPointsPercent / 100) * totalPoints)

        // Because the database query uses "less than" logic, special consideration must be made
        // for when maximum points are not filtered at all so as not to exclude users who have
        // reached 100% completion; thus, a single point is added to the high end of the search
        if(maximumPointsPercent == 100) {
            maximumPoints += 1
        }
        return Pair.of(minimumPoints, maximumPoints)
    }

    @Transactional
    UserInfoRes getUserForProject(String projectId, String userId) {
        if (hasProjectProgressOrParticipation(projectId, userId)) {
            return accessSettingsStorageService.loadUserInfo(userId)
        }
        UserAttrs userForRemoval = archivedUsersRepo.findUserAttrsByProjectIdAndUserId(projectId, userId) ?:
                skillApprovalRepo.findUserAttrsByProjectIdAndUserId(projectId, userId)
        return userForRemoval ? new UserInfoRes(userId: userForRemoval.userId, userIdForDisplay: userForRemoval.userIdForDisplay) : null
    }

    private boolean hasProjectProgressOrParticipation(String projectId, String userId) {
        UserPoints userPoints = userPointsRepo.findByProjectIdAndUserIdAndSkillId(projectId, userId, null)
        return userPoints != null || projectParticipationRepo.existsByProjectIdAndUserId(projectId, userId)
    }

    @Transactional(readOnly = true)
    List<UserTagResult> getUserTagsForProject(String projectId, String userId) {
        if (!hasProjectProgressOrParticipation(projectId, userId)) {
            SkillsValidator.isTrue(archivedUsersRepo.existsByProjectIdAndUserId(projectId, userId) ||
                    skillApprovalRepo.existsByProjectIdAndUserId(projectId, userId),
                    "User [${userId}] is not an existing user of project [${projectId}]", projectId)
            // Archive entries and approval records support removal without granting access to tags.
            return []
        }

        // This deployment-controlled allowlist is a disclosure policy, not proof of user consent:
        // a project admin can establish participation by reporting a skill for a user.
        Set<String> allowedKeys = [] as Set<String>
        if (StringUtils.isNotBlank(userPageTagsToDisplay)) {
            userPageTagsToDisplay.split('\\|', -1).each { String section ->
                String[] parts = section.split('/', -1)
                // Ignore malformed entries rather than accidentally allowing an unintended key.
                if (parts.length == 2 && StringUtils.isNotBlank(parts[0]) && StringUtils.isNotBlank(parts[1])) {
                    allowedKeys.add(parts[0])
                }
            }
        }
        if (!allowedKeys) {
            return []
        }
        return userTagRepo.findAllByUserIdAndExactKeyIn(userId, allowedKeys).collect { UserTag tag ->
            new UserTagResult(key: tag.key, value: tag.value)
        }
    }
}
