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
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import skills.controller.request.model.ProjectSettingsRequest
import skills.controller.result.model.LevelDefinitionRes
import skills.controller.result.model.SettingsResult
import skills.services.BadgeUtils
import skills.services.LevelDefinitionStorageService
import skills.services.LockingService
import skills.services.RuleSetDefGraphService
import skills.services.RuleSetDefinitionScoreUpdater
import skills.services.events.SkillDate
import skills.services.events.AchievedGlobalBadgeHandler
import skills.services.UserAchievementsAndPointsManagement
import skills.services.settings.Settings
import skills.services.settings.SettingsService
import skills.services.admin.SkillCatalogFinalizationService.FinalizeState
import skills.storage.model.SkillDef
import skills.storage.model.SkillRelDef
import skills.storage.repos.SkillDefRepo
import skills.storage.repos.CatalogParticipationCleanupRepo
import skills.storage.repos.SkillRelDefRepo
import skills.storage.repos.UserAchievedLevelRepo
import skills.storage.repos.UserEventsRepo
import skills.storage.repos.UserPerformedSkillRepo
import skills.storage.repos.UserPointsRepo
import skills.storage.repos.UserPointsRepo.ImportedCreditDiscrepancy
import skills.storage.repos.nativeSql.PostgresQlNativeRepo
import skills.tasks.TaskSchedulerService

import java.util.stream.Stream

@Service
@Slf4j
class BatchOperationsTransactionalAccessor {

    @Autowired CatalogParticipationCleanupRepo catalogCleanupRepo
    @Autowired @Lazy SkillCatalogFinalizationService catalogFinalizationService

    /** Temporary pre-5.1 remediation. No reporting/init gate; later admission may overlap. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    Map cleanupCatalogParticipation(String projectId) {
        Map result = [projectId: projectId, status: 'SKIPPED', deletedRecords: 0L,
                      deletedPointRows: 0, deletedAchievementRows: 0]
        if (catalogFinalizationService.getCurrentState(projectId) in [FinalizeState.RUNNING, FinalizeState.FAILED]) {
            return result + [reason: 'Catalog finalization is RUNNING or FAILED; retry after recovery']
        }
        if (!skillDefRepo.existsEnabledCatalogImport(projectId)) {
            return result + [reason: 'No enabled cross-project catalog imports']
        }
        result.deletedPointRows = catalogCleanupRepo.deletePoints(projectId)
        log.info('Legacy catalog cleanup UNCOMMITTED points delete: project=[{}], deletedPointRows=[{}]', projectId, result.deletedPointRows)
        result.deletedAchievementRows = catalogCleanupRepo.deleteAchievements(projectId)
        result.deletedRecords = (long) result.deletedPointRows + result.deletedAchievementRows
        log.info('Legacy catalog cleanup UNCOMMITTED achievements delete: project=[{}], counts=[{}]', projectId, result)
        result.status = result.deletedRecords > 0 ? 'CLEANED' : 'SKIPPED'
        if (result.status == 'SKIPPED') { result.reason = 'No removable destination credit' }
        result
    }

    @Autowired
    LockingService lockingService

    @Autowired
    SkillDefRepo skillDefRepo

    @Autowired
    SkillRelDefRepo skillRelDefRepo

    @Autowired
    UserPointsRepo userPointsRepo

    @Autowired
    UserAchievedLevelRepo userAchievedLevelRepo

    @Autowired
    RuleSetDefGraphService ruleSetDefGraphService

    @Autowired
    PostgresQlNativeRepo PostgresQlNativeRepo

    @Autowired
    UserAchievementsAndPointsManagement userAchievementsAndPointsManagement

    @Autowired
    RuleSetDefinitionScoreUpdater ruleSetDefinitionScoreUpdater

    @Autowired
    SkillsGroupAdminService skillsGroupAdminService

    @Autowired
    SettingsService settingsService

    @Autowired
    UserEventsRepo userEventsRepo

    @Autowired
    UserPerformedSkillRepo userPerformedSkillRepo


    @Autowired
    UserCommunityService userCommunityService

    @Autowired TaskSchedulerService taskSchedulerService
    @Autowired BadgeAdminService badgeAdminService
    @Autowired LevelDefinitionStorageService levelDefinitionStorageService
    @Autowired AchievedGlobalBadgeHandler achievedGlobalBadgeHandler

    @Transactional
    void addMissingCatalogLevels(String projectId, String subjectId = null, String userId = null) {
        if (skillDefRepo.existsCatalogImport(projectId)) {
            Integer refId = subjectId ? skillDefRepo.findByProjectIdAndSkillId(projectId, subjectId).id : null
            levelDefinitionStorageService.getLevels(projectId, subjectId).each { LevelDefinitionRes level ->
                if (level.pointsFrom != null) {
                    userAchievedLevelRepo.addMissingCatalogLevel(projectId, subjectId, refId, userId, level.level, level.pointsFrom)
                }
            }
        }
    }

    @Transactional
    void completeCatalogFinalization(String projectId, List<SkillDef> imports, long startOfFinalization) {
        // State publication also locks the project; acquire it before activation to match admission ordering.
        lockingService.lockProject(projectId)
        // Fence the completion snapshot and durable handoff even when there are no imports to enable.
        lockingService.lockCatalogActivation(projectId)
        enableSkills(imports)
        settingsService.saveSetting(new ProjectSettingsRequest(projectId: projectId,
                setting: SkillCatalogFinalizationService.PROJ_FINALIZE_STATE_PROP,
                value: FinalizeState.COMPLETED.toString()))
        if (imports) {
            // Persist the original replay window with activation so acknowledgment failures cannot lose it.
            taskSchedulerService.scheduleCatalogFinalizationReplay(projectId,
                    imports.collect { SkillDef skill -> skill.id }, startOfFinalization, System.currentTimeMillis())
        }
        taskSchedulerService.scheduleCatalogParticipantBackfill(projectId)
        // Commit activation and its catch-up tasks together. Repeated finalization is safe:
        // tasks reconcile current state, including changes missed during an earlier failed run.
        userPointsRepo.findCatalogCreditDiscrepancies(projectId, userCommunityService.userCommunityUserTagKey ?: '',
                userCommunityService.userCommunityUserTagValue ?: '').withCloseable { Stream<ImportedCreditDiscrepancy> discrepancies ->
            discrepancies.forEach { ImportedCreditDiscrepancy discrepancy ->
                taskSchedulerService.scheduleImportedSkillAchievement(discrepancy.userId, discrepancy.skillRefId,
                        new SkillDate(date: new Date(), isProvided: false), false, false)
            }
        }
    }

    @Transactional
    void awardCatalogBadges(String projectId) {
        skillDefRepo.findAllByProjectIdAndType(projectId, SkillDef.ContainerType.Badge).each { SkillDef badge ->
            if (Boolean.valueOf(badge.enabled)) {
                badgeAdminService.awardBadgeToUsersMeetingRequirements(badge, true)
            }
        }
    }

    @Transactional
    @Profile
    void enableSkills(List<SkillDef> disabledImportedSkills) {
        disabledImportedSkills.each {
            it.enabled = Boolean.TRUE.toString()
        }
        skillDefRepo.saveAll(disabledImportedSkills)
    }

    // Reject a stale bulk sum if a local award commits while its aggregate UPDATE waits for the row.
    // Failed attempts roll back totals and awards together; retries get a fresh transaction and snapshot.
    @Transactional(isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW)
    void handleCatalogPointsAndAchievementsForSubject(String projectId, String subjectId) {
        SkillDef subject = skillDefRepo.findByProjectIdAndSkillId(projectId, subjectId)
        handlePointsAndAchievementsForSubject(subject)
    }

    // Project totals need the same protection against awards committing during bulk replacement.
    @Transactional(isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW)
    void handleCatalogPointsAndAchievementsForProject(String projectId) {
        handlePointsAndAchievementsForProject(projectId)
    }

    /**
     * Handle subject after there has been user points change in one of its skills
     * (1) create user points for new users
     * (2) update existing
     * (3) calculate achievements
     */
    @Transactional
    void handlePointsAndAchievementsForSubject(SkillDef subject) {
        String projectId = subject.projectId
        String subjectId = subject.skillId

        createSubjectUserPointsForTheNewUsers(projectId, subjectId)

        log.info("Updating UserPoints for the existing users for [{}-{}] subject", projectId, subjectId)
        updateUserPointsForSubject(projectId, subjectId)


        identifyAndAddSubjectLevelAchievements(subject.projectId, subjectId)
        addMissingCatalogLevels(projectId, subjectId)
    }

    /**
     * Handle project after there has been user points change in one of its subjects or skills
     * (1) create user points for new users
     * (2) update existing
     * (3) calculate achievements
     * @param projectId
     */
    @Transactional
    void handlePointsAndAchievementsForProject(String projectId) {
        SettingsResult settingsResult = settingsService.getProjectSetting(projectId, Settings.LEVEL_AS_POINTS.settingName)
        boolean pointsBased = settingsResult ? settingsResult.isEnabled() : false

        createProjectUserPointsForTheNewUsers(projectId)
        updateUserPointsForProject(projectId)
        identifyAndAddProjectLevelAchievements(projectId, pointsBased)
        addMissingCatalogLevels(projectId)
    }

    @Transactional
    @Profile
    void updateSubjectTotalPoints(String projectId, String subjectId, Boolean enabledSkillsOnly = false) {
        ruleSetDefinitionScoreUpdater.updateSubjectTotalPoints(projectId, subjectId, enabledSkillsOnly)
    }


    @Transactional
    @Profile
    void updateGroupTotalPoints(String projectId, String groupId, Boolean enabledSkillsOnly = false) {
        ruleSetDefinitionScoreUpdater.updateGroupTotalPoints(projectId, groupId, enabledSkillsOnly)
    }

    @Transactional
    @Profile
    void updateProjectsTotalPoints(String projectId, Boolean enabledSkillsOnly = false) {
        skillDefRepo.updateProjectsTotalPoints(projectId, enabledSkillsOnly)
    }

    @Transactional
    @Profile
    void copySkillUserPointsToTheImportedProjects(String toProjectId, List<Integer> fromSkillRefIds) {
        log.info("Copying [{}] skills UserPoints to the imported project [{}]", fromSkillRefIds.size(), toProjectId)
        userPointsRepo.copySkillUserPointsToTheImportedProjects(toProjectId, fromSkillRefIds, userCommunityService.userCommunityUserTagKey ?: '', userCommunityService.userCommunityUserTagValue ?: '')
        log.info("Done copying [{}] skills UserPoints to the imported project [{}]", fromSkillRefIds.size(), toProjectId)
    }

    @Transactional
    @Profile
    void copySingleUserSkillUserPointsToTheImportedProjects(String userId, String toProjectId, List<Integer> fromSkillRefIds) {
        log.debug("Copying [{}] skills UserPoints to the imported project [{}] for user=[{}]", fromSkillRefIds.size(), toProjectId, userId)
        userPointsRepo.copySingleUserSkillUserPointsToTheImportedProjects(userId, toProjectId, fromSkillRefIds)
        log.debug("Done copying [{}] skills UserPoints to the imported project [{}] for user=[{}]", fromSkillRefIds.size(), toProjectId, userId)
    }

    @Transactional
    @Profile
    void copySkillAchievementsToTheImportedProjects(String projectId, List<Integer> fromSkillRefIds) {
        log.info("Copying [{}] skills achievements to the imported project [{}]", fromSkillRefIds.size(), projectId)
        userAchievedLevelRepo.copySkillAchievementsToTheImportedProjects(projectId, fromSkillRefIds, userCommunityService.userCommunityUserTagKey ?: '', userCommunityService.userCommunityUserTagValue ?: '')
        log.info("Done copying [{}] skills achievements to the imported project [{}]", fromSkillRefIds.size(), projectId)
    }

    @Transactional
    @Profile
    void copyForSingleUserSkillAchievementsToTheImportedProjects(String userId, String projectId, List<Integer> fromSkillRefIds) {
        log.debug("Copying [{}] skills achievements to the imported project [{}] for user=[{}]", fromSkillRefIds.size(), projectId, userId)
        userAchievedLevelRepo.copyForSingleUserSkillAchievementsToTheImportedProjects(userId, projectId, fromSkillRefIds)
        log.debug("Done copying [{}] skills achievements to the imported project [{}] for user=[{}]", fromSkillRefIds.size(), projectId, userId)
    }

    @Transactional
    @Profile
    Integer createSubjectUserPointsForTheNewUsers(String toProjectId, String toSubjectId) {
        log.info("Creating UserPoints for the new users for [{}-{}] subject", toProjectId, toSubjectId)
        int numRows = userPointsRepo.createSubjectUserPointsForTheNewUsers(toProjectId, toSubjectId)
        log.info("Created [{}] UserPoints for the new users for [{}-{}] subject", numRows, toProjectId, toSubjectId)

        return numRows
    }


    @Transactional
    @Profile
    Integer createSubjectUserPointsForSingleNewUser(String userId, String toProjectId, String toSubjectId) {
        log.debug("Creating subject UserPoints: projectId=[{}], subjectId=[{}], userId=[{}]", toProjectId, toSubjectId, userId)
        int numRows = userPointsRepo.createSubjectUserPointsForSingleNewUser(userId, toProjectId, toSubjectId)
        log.debug("Created [{}] subject UserPoints: projectId=[{}], subjectId=[{}], userId=[{}]", numRows, toProjectId, toSubjectId, userId)

        return numRows
    }

    @Transactional
    @Profile
    void createSkillUserPointsFromPassedQuizzes(Integer quizRefId, Integer skillRefId) {
        log.info("Creating UserPoints for users that passed the quiz: quizRefId=[{}], skillId=[{}]", quizRefId, skillRefId)
        userPointsRepo.createSkillUserPointsFromPassedQuizzes(quizRefId, skillRefId, userCommunityService.userCommunityUserTagKey ?: '', userCommunityService.userCommunityUserTagValue ?: '')
        log.info("Completed creating UserPoints for users that passed the quiz: quizRefId=[{}], skillId=[{}]", quizRefId, skillRefId)
    }

    @Transactional
    @Profile
    void createSkillUserPointsFromPassedQuizzesForProject(String projectId) {
        log.info("Creating UserPoints for users that passed the quiz: projectId=[{}]", projectId)
        userPointsRepo.createSkillUserPointsFromPassedQuizzesForProject(projectId, userCommunityService.userCommunityUserTagKey ?: '', userCommunityService.userCommunityUserTagValue ?: '')
        log.info("Completed creating UserPoints for users that passed the quiz: projectId=[{}]", projectId)
    }


    @Transactional
    @Profile
    void createUserPerformedEntriesFromPassedQuizzes(Integer quizRefId, Integer skillRefId) {
        log.info("Creating UserPerformedSkills for users that passed the quiz: quizRefId=[{}], skillId=[{}]", quizRefId, skillRefId)
        userPointsRepo.createUserPerformedEntriesFromPassedQuizzes(quizRefId, skillRefId, userCommunityService.userCommunityUserTagKey ?: '', userCommunityService.userCommunityUserTagValue ?: '')
        log.info("Completed creating UserPerformedSkills for users that passed the quiz: quizRefId=[{}], skillId=[{}]", quizRefId, skillRefId)
    }


    @Transactional
    @Profile
    void createUserEventEntriesFromPassedQuizzes(Integer quizRefId, Integer skillRefId) {
        log.info("Creating UserEvents for users that passed the quiz: quizRefId=[{}], skillId=[{}]", quizRefId, skillRefId)
        userEventsRepo.createUserEventEntriesFromPassedQuizzes(quizRefId, skillRefId, userCommunityService.userCommunityUserTagKey ?: '', userCommunityService.userCommunityUserTagValue ?: '')
        log.info("Completed creating UserEvents for users that passed the quiz: quizRefId=[{}], skillId=[{}]", quizRefId, skillRefId)
    }

    @Transactional
    @Profile
    void createUserPerformedEntriesFromPassedQuizzesForProject(String projectId) {
        log.info("Creating UserPerformedSkills for users that passed the quiz: projectId=[{}]", projectId)
        userPointsRepo.createUserPerformedEntriesFromPassedQuizzesForProject(projectId, userCommunityService.userCommunityUserTagKey ?: '', userCommunityService.userCommunityUserTagValue ?: '')
        log.info("Completed creating UserPerformedSkills for users that passed the quiz: projectId=[{}]", projectId)
    }

    @Transactional
    @Profile
    void createUserAchievementsFromPassedQuizzes(Integer quizRefId, Integer skillRefId) {
        log.info("Creating UserAchievements for users that passed the quiz: quizRefId=[{}], skillRefId=[{}]", quizRefId, skillRefId)
        userPointsRepo.createUserAchievementsFromPassedQuizzes(quizRefId, skillRefId, userCommunityService.userCommunityUserTagKey ?: '', userCommunityService.userCommunityUserTagValue ?: '')
        log.info("Completed creating UserAchievements for users that passed the quiz: quizRefId=[{}], skillRefId=[{}]", quizRefId, skillRefId)
    }

    @Transactional
    @Profile
    void createUserAchievementsFromPassedQuizzes(String projectId) {
        log.info("Creating UserAchievements for users that passed the quiz: projectId=[{}]", projectId)
        userPointsRepo.createUserAchievementsFromPassedQuizzesForProject(projectId, userCommunityService.userCommunityUserTagKey ?: '', userCommunityService.userCommunityUserTagValue ?: '')
        log.info("Completed creating UserAchievements for users that passed the quiz: projectId=[{}]", projectId)
    }

    @Transactional
    @Profile
    void updateUserPointsForSubject(String projectId, String subjectId, Boolean enabledSkillsOnly = false) {
        log.info("Updating UserPoints for subject: projectId=[{}], subjectId=[{}]", projectId, subjectId)
        PostgresQlNativeRepo.updateUserPointsForSubject(projectId, subjectId, enabledSkillsOnly)
        log.info("Completed updating UserPoints for subject: projectId=[{}], subjectId=[{}]", projectId, subjectId)
    }

    @Transactional
    @Profile
    void removeSubjectUserPointsForNonExistentSkillDef(String projectId, String subjectId) {
        log.info("Removing UserPoints for subject that doesn't have any child points: projectId=[{}], subjectId=[{}]", projectId, subjectId)
        userPointsRepo.removeSubjectUserPointsForNonExistentSkillDef(projectId, subjectId)
        log.info("Completed removing UserPoints for subject that doesn't have any child points: projectId=[{}], subjectId=[{}]", projectId, subjectId)
    }

    @Transactional
    @Profile
    void identifyAndAddGroupAchievements(List<SkillDef> groups, List<SkillDef> skillsBeingFinalized = []) {
        groups.each { SkillDef skillsGroupSkillDef ->
            int numSkillsRequired = skillsGroupAdminService.getActualNumSkillsRequred(skillsGroupSkillDef.numSkillsRequired, skillsGroupSkillDef.id)
            if (skillsGroupSkillDef.numSkillsRequired == -1) {
                // Finalization evaluates achievements before enabling the imported children.
                numSkillsRequired += skillsBeingFinalized.count { SkillDef skill ->
                    skill.projectId == skillsGroupSkillDef.projectId && skill.groupId == skillsGroupSkillDef.skillId && skill.enabled == 'false'
                }
            }
            log.info("Identifying group achievements groupRefId=[{}], groupId=[{}.{}], numSkillsRequired=[{}]",
                    skillsGroupSkillDef.id, skillsGroupSkillDef.projectId, skillsGroupSkillDef.skillId, numSkillsRequired)
            userAchievedLevelRepo.identifyAndAddGroupAchievements(
                    skillsGroupSkillDef.projectId,
                    skillsGroupSkillDef.skillId,
                    skillsGroupSkillDef.id,
                    numSkillsRequired,
                    Boolean.FALSE.toString(),
                    userCommunityService.userCommunityUserTagKey ?: '',
                    userCommunityService.userCommunityUserTagValue ?: '',
            )
            log.info("Finished identifying group achievements groupRefId=[{}], groupId=[{}.{}], numSkillsRequired=[{}]",
                    skillsGroupSkillDef.id, skillsGroupSkillDef.projectId, skillsGroupSkillDef.skillId, numSkillsRequired)
        }
    }

    @Transactional
    @Profile
    void identifyAndAddGroupAchievementsForSingleUser(String userId, List<SkillDef> groups) {
        groups.each { SkillDef skillsGroupSkillDef ->
            int numSkillsRequired = skillsGroupAdminService.getActualNumSkillsRequred(skillsGroupSkillDef.numSkillsRequired, skillsGroupSkillDef.id)
            log.debug("Identifying group achievements userId=[{}], groupRefId=[{}], groupId=[{}.{}], numSkillsRequired=[{}]",
                    userId, skillsGroupSkillDef.id, skillsGroupSkillDef.projectId, skillsGroupSkillDef.skillId, numSkillsRequired)
            userAchievedLevelRepo.identifyAndAddGroupAchievementsForSingleUser(
                    userId,
                    skillsGroupSkillDef.projectId,
                    skillsGroupSkillDef.skillId,
                    skillsGroupSkillDef.id,
                    numSkillsRequired,
                    Boolean.FALSE.toString(),
            )
            log.debug("Finished identifying group achievements userId=[{}], groupRefId=[{}], groupId=[{}.{}], numSkillsRequired=[{}]",
                    userId, skillsGroupSkillDef.id, skillsGroupSkillDef.projectId, skillsGroupSkillDef.skillId, numSkillsRequired)
        }
    }

    @Transactional
    @Profile
    void identifyAndAddSubjectLevelAchievements(String projectId, String subjectId) {
        log.info("Identifying subject level achievements for [{}-{}] subject", projectId, subjectId)
        SkillDef subject = skillDefRepo.findByProjectIdAndSkillId(projectId, subjectId)
        userAchievementsAndPointsManagement.identifyAndAddSubjectLevelAchievements(subject)
        log.info("Completed import for subject. projectIdTo=[{}], subjectIdTo=[{}]", projectId, subjectId)
    }

    @Transactional
    @Profile
    void identifyAndAddSubjectLevelAchievementsForSingleUser(String userId, String projectId, String subjectId) {
        log.debug("Identifying subject level achievements for [{}-{}] subject for user=[{}]", projectId, subjectId, userId)
        SkillDef subject = skillDefRepo.findByProjectIdAndSkillId(projectId, subjectId)
        userAchievementsAndPointsManagement.identifyAndAddSubjectLevelAchievementsForSingleUser(userId, subject)
        log.debug("Completed import for subject. projectIdTo=[{}], subjectIdTo=[{}] for user=[{}]", projectId, subjectId, userId)
    }

    @Transactional
    @Profile
    void createProjectUserPointsForTheNewUsers(String toProjectId) {
        log.info("Creating UserPoints for the new users for [{}] project", toProjectId)
        userPointsRepo.createProjectUserPointsForTheNewUsers(toProjectId)
        log.info("Competed creating UserPoints for the new users for [{}] project", toProjectId)
    }

    @Transactional
    @Profile
    void createProjectUserPointsForSingleNewUser(String userId, String toProjectId) {
        log.debug("Creating UserPoints for the new users for [{}] project for user [{}]", toProjectId, userId)
        userPointsRepo.createProjectUserPointsForSingleNewUser(userId, toProjectId)
        log.debug("Completed creating UserPoints for the new users for [{}] project for user [{}]", toProjectId, userId)
    }

    @Transactional
    @Profile
    void updateUserPointsForProject(String projectId) {
        log.info("Updating UserPoints for the existing users for [{}] project", projectId)
        PostgresQlNativeRepo.updateUserPointsForProject(projectId)
        log.info("Completed updating UserPoints for the existing users for [{}] project", projectId)
    }

    @Transactional
    @Profile
    void identifyAndAddProjectLevelAchievements(String projectId, boolean pointsBasedLevels){
        log.info("Identifying and adding project level achievements for [{}] project, pointsBased=[{}]", projectId, pointsBasedLevels)
        userAchievementsAndPointsManagement.identifyAndAddProjectLevelAchievements(projectId)
        log.info("Completed identifying and adding project level achievements for [{}] project, pointsBased=[{}]", projectId, pointsBasedLevels)
    }

    @Transactional
    @Profile
    void identifyAndAddProjectLevelAchievements(String userId, String projectId){
        log.debug("Identifying and adding project level achievements for [{}] project, userId=[{}]", projectId, userId)
        userAchievementsAndPointsManagement.identifyAndAddProjectLevelAchievementsForSingleUser(userId, projectId)
        log.debug("Completed identifying and adding project level achievements for [{}] project, userId=[{}]", projectId, userId)
    }

    @Transactional
    @Profile
    void batchRemovePerformedSkillsForUserAndSpecificSkills(String userId, String projectId, List<Integer> skillRefIds,
                                                            boolean preserveOtherActivity = false) {
        if (preserveOtherActivity) {
            // Match the cleanup worker's lock order when called directly.
            lockingService.lockEventCompaction()
        }
        lockingService.lockForSkillReporting(userId, projectId)
        if (preserveOtherActivity) {
            userEventsRepo.removePerformedSkillActivity(userId, skillRefIds)
        } else {
            userEventsRepo.deleteAllByUserIdAndSkillRefIdIn(userId, skillRefIds)
        }
        userPerformedSkillRepo.deleteAllByUserIdAndSkillRefIdIn(userId, skillRefIds)
        userPointsRepo.deleteAllByUserIdAndSkillRefIdIn(userId, skillRefIds)
        userAchievedLevelRepo.deleteAllBySkillRefIdInAndUserId(skillRefIds, userId)

        removeGroupAchievementsForSkillsForASpecificUser(skillRefIds, userId)
        updateSubjectPointsAndRemoveAchievementsForSkillsAndSpecificUser(skillRefIds, userId, projectId)
        removeBadgeAchievementsForSkillsAndSpecificUser(skillRefIds, userId)

        userPointsRepo.updateUserPointsForProjectAndUser(projectId, userId)
        userPointsRepo.removeOrphanedProjectPointsForUser(projectId, userId)
        userAchievementsAndPointsManagement.removeProjectLevelAchievementsIfUserDoesNotQualify(userId, projectId)
        achievedGlobalBadgeHandler.reconcileGlobalBadgesForProject(userId, projectId)
        // Quiz-linked source cleanup can run after an import's own cleanup task.
        // Notify copies again after the actual source rows have been removed, including
        // disabled copies whose activation snapshot may precede this transaction's commit.
        skillRefIds.each { Integer skillRefId ->
            skillDefRepo.findSkillDefIdsByCopiedFromIncludingDisabled(skillRefId).each { Integer importedId ->
                taskSchedulerService.scheduleImportedSkillAchievement(userId, importedId,
                        new SkillDate(date: new Date(), isProvided: false), false, false)
            }
        }
    }

    @Transactional
    void removeCatalogSkillAchievements(String userId, String projectId, List<Integer> skillRefIds) {
        userAchievedLevelRepo.deleteAllBySkillRefIdInAndUserId(skillRefIds, userId)
        removeGroupAchievementsForSkillsForASpecificUser(skillRefIds, userId)
        removeBadgeAchievementsForSkillsAndSpecificUser(skillRefIds, userId)
    }

    @Profile
    private void removeBadgeAchievementsForSkillsAndSpecificUser(List<Integer> skillRefIds, String userId) {
        List<SkillDef> badges = skillRelDefRepo.findParentByChildIdInAndTypes(skillRefIds, SkillDef.ContainerType.Badge, [SkillRelDef.RelationshipType.BadgeRequirement])
        badges.unique { it.id }.each { SkillDef badge ->
            if (BadgeUtils.withinActiveTimeframe(badge)) {
                userAchievedLevelRepo.deleteByProjectIdAndSkillIdAndUserIdAndLevel(badge.projectId, badge.skillId, userId, null)
            }
        }
    }

    @Profile
    private void updateSubjectPointsAndRemoveAchievementsForSkillsAndSpecificUser(List<Integer> skillRefIds, String userId, String projectId) {
        List<SkillDef> subjects = skillRefIds.collect {
            ruleSetDefGraphService.getMySubjectParent(it)
        }.unique { it.id }
        subjects.each { SkillDef subject ->
            int numUpdated = userPointsRepo.updateSubjectUserPointsForUser(userId, projectId, subject.skillId, true)
            log.info("Updated [{}] Subject UserPoints For User userId=[{}], subject=[{}-{}]", numUpdated, userId, projectId, subject.skillId)
            int numRemoved = userPointsRepo.removeSubjectUserPointsForNonExistentSkillDef(projectId, subject.skillId)
            log.info("Removed [{}] Subject UserPoints For User userId=[{}], subject=[{}-{}]", numRemoved, userId, projectId, subject.skillId)
            userAchievementsAndPointsManagement.removeSubjectLevelAchievementsIfThisUserDoesNotQualify(userId, subject)
        }
    }

    @Profile
    private void removeGroupAchievementsForSkillsForASpecificUser(List<Integer> skillRefIds, String userId) {
        List<SkillDef> groups = skillRefIds.collect {
            ruleSetDefGraphService.getMyGroupParent(it)
        }.findAll { it != null }.unique { it.id }
        if (groups) {
            groups.each { SkillDef group ->
                int required = skillsGroupAdminService.getActualNumSkillsRequred(group.numSkillsRequired, group.id)
                int achieved = userAchievedLevelRepo.countAchievedChildren(userId, group.projectId, group.skillId, SkillRelDef.RelationshipType.SkillsGroupRequirement)
                if (achieved < required) {
                    long userAchievementNumRemoved = userAchievedLevelRepo.deleteAllBySkillRefIdAndUserId(group.id, userId)
                    log.info("Removed [{}] UserAchievement records for user=[{}], group.id=[{}({})]", userAchievementNumRemoved, userId, group.skillId, group.id)
                }
            }
        }
    }

}
