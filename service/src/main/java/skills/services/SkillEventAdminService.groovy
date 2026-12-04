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
import callStack.utils.CachedThreadPool
import callStack.utils.ThreadPoolUtils
import groovy.util.logging.Slf4j
import jakarta.annotation.PostConstruct
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Lazy
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import skills.auth.AuthMode
import skills.auth.UserInfoService
import skills.controller.exceptions.ErrorCode
import skills.controller.exceptions.SkillException
import skills.controller.exceptions.SkillsValidator
import skills.controller.result.model.RequestResult
import skills.services.admin.BatchOperationsTransactionalAccessor
import skills.services.admin.SkillCatalogService
import skills.services.admin.SkillCatalogFinalizationService
import skills.services.admin.SkillCatalogFinalizationService.FinalizeState
import skills.services.events.*
import skills.services.events.SkillEventsService.SkillApprovalParams
import skills.services.events.pointsAndAchievements.ImportedSkillsAchievementsHandler
import skills.services.userActions.DashboardAction
import skills.services.userActions.DashboardItem
import skills.services.userActions.UserActionInfo
import skills.services.userActions.UserActionsHistoryService
import skills.storage.accessors.ProjDefAccessor
import skills.storage.model.*
import skills.storage.repos.*
import skills.storage.repos.SkillDefRepo.ProjectIdAndSkill
import skills.storage.repos.UserAttrsRepo.UserIdForDn
import skills.tasks.TaskSchedulerService
import skills.utils.MatomoReporter
import skills.utils.MetricsLogger
import skills.utils.RetryUtil

import java.util.concurrent.Callable

@Component
@Slf4j
class SkillEventAdminService {

    @Autowired
    UserPerformedSkillRepo performedSkillRepository

    @Autowired
    UserPointsRepo userPointsRepo

    @Autowired
    SkillEventsSupportRepo skillEventsSupportRepo

    @Autowired
    UserAchievedLevelRepo achievedLevelRepo

    @Autowired
    ExpiredUserAchievementRepo expiredUserAchievementRepo

    @Autowired
    SkillRelDefRepo skillRelDefRepo

    @Autowired
    SkillApprovalRepo skillApprovalRepo

    @Autowired
    ProjDefAccessor projDefAccessor

    @Autowired
    LevelDefinitionStorageService levelDefService

    @Autowired
    UserEventService userEventService

    @Autowired
    private UserInfoService userInfoService

    @Autowired
    SkillEventPublisher skillEventPublisher

    @Autowired
    MetricsLogger metricsLogger

    @Autowired
    MatomoReporter matomoReporter;

    @Autowired
    SkillEventsTransactionalService skillEventsTransactionalService

    @Autowired
    SkillCatalogService skillCatalogService

    @Autowired
    SkillDefRepo skillDefRepo

    @Autowired
    QuizToSkillDefRepo quizToSkillDefRepo

    @Autowired
    UserQuizAttemptRepo userQuizAttemptRepo

    @Autowired
    TaskSchedulerService taskSchedulerService

    @Autowired
    UserActionsHistoryService userActionsHistoryService

    @Autowired
    UserAttrsRepo userAttrsRepo

    @Autowired
    BatchOperationsTransactionalAccessor batchOperationsTransactionalAccessor

    @Autowired CatalogParticipantBackfillService catalogBackfillService
    @Autowired LockingService lockingService
    @Autowired AchievedGlobalBadgeHandler achievedGlobalBadgeHandler
    @Autowired @Lazy ImportedSkillsAchievementsHandler importedSkillsAchievementsHandler
    @Autowired ProjectParticipationRepo projectParticipationRepo
    @Autowired ArchivedUsersRepo archivedUsersRepo
    @Autowired SkillCatalogFinalizationService catalogFinalizationService

    @Value('${skills.authorization.authMode:#{T(skills.auth.AuthMode).DEFAULT_AUTH_MODE}}')
    AuthMode authMode

    @Value('#{"${skills.bulkUserLookup.minNumOfThreads:1}"}')
    Integer minNumOfThreads

    @Value('#{"${skills.bulkUserLookup.maxNumOfThreads:10}"}')
    Integer maxNumOfThreads

    private CachedThreadPool pool

    @PostConstruct
    void init() {
        pool = new CachedThreadPool('user-lookup', minNumOfThreads, maxNumOfThreads)
    }

    @Profile
    BulkSkillEventResult bulkReportSkills(String projectId, String skillId, List<String> userIds, Date incomingSkillDate) {
        // collect userIds outside of the DB transaction
        List<Map.Entry<String, String>> users = bulkLookupUserNames(userIds, projectId, skillId)
        List<String> userIdsErrored = []
        Map<String, SkillEventResult> results = bulkReportSkillsInternal(projectId, skillId, users, incomingSkillDate, userIdsErrored)

        // perform notification and metrics logging
        performBulkReportSkillNotifications(results)

        BulkSkillEventResult bulkResult = new BulkSkillEventResult(
                projectId: projectId,
                skillId: skillId,
                name: results ? results.values().first().name : null,
                userIdsAppliedCount: results.values().count { it.skillApplied },
                userIdsNotAppliedCount: results.values().count { !it.skillApplied },
                userIdsErrored: userIdsErrored,
        )

        log.debug("Completed bulk skill report [${bulkResult}]")
        return bulkResult
    }

    @Profile
    private List<Map.Entry<String, String>> bulkLookupUserNames(List<String> userIds, String projectId, String skillId) {
        Map<String, List<UserIdForDn>> localMatchesByDn = [:]
        if (authMode == AuthMode.PKI && userIds) {
            String[] dns = userIds.unique(false) as String[]
            localMatchesByDn = userAttrsRepo.findUserIdsByDnsIgnoreCase(dns).groupBy { UserIdForDn match -> match.dn }
        }

        List<Callable<Map.Entry<String, String>>> listToSubmit = userIds.collect { String requestedUserId ->
            ThreadPoolUtils.callable {
                List<UserIdForDn> localMatches = localMatchesByDn.get(requestedUserId)
                if (localMatches?.size() == 1) {
                    return new AbstractMap.SimpleImmutableEntry<String, String>(requestedUserId, localMatches[0].userId)
                }

                String userId
                try {
                    userId = userInfoService.getUserName(requestedUserId, false)
                } catch (Exception e) {
                    log.warn("Error reporting skillId [${projectId}], [${skillId}] for user [${requestedUserId}]: [${e.message}]")
                }
                return new AbstractMap.SimpleImmutableEntry<String, String>(requestedUserId, userId)
            }
        }
        return pool.submitAndGetResults(listToSubmit)
    }

    @Profile
    private Map<String, SkillEventResult> bulkReportSkillsInternal(String projectId, String skillId, List<Map.Entry<String, String>> users, Date incomingSkillDate, List<String> userIdsErrored) {
        Map<String, SkillEventResult> results = [:]
        Set<String> processedUsers = new HashSet<>()
        String callerId = userInfoService.currentUserId
        // Authorize the whole batch before any award, even if the first recipient is the caller.
        SkillApprovalParams approvalParams = new SkillApprovalParams(
                bulkReportForAnotherUser: users.any { it.value && !it.value.equalsIgnoreCase(callerId) })
        for (Map.Entry<String, String> user : users) {
            String userId = user.value
            if (!userId) {
                userIdsErrored.add(user.key)
                continue
            }
            // Multiple request IDs can resolve to the same learner. Keep the first for any retry.
            if (!processedUsers.add(userId)) {
                continue
            }
            // A prerequisite award can deadlock with a shared quiz. Each learner has a separate
            // transaction, so retry only the rolled-back award, never earlier committed awards.
            try {
                SkillEventResult result = RetryUtil.retryPostgresDeadlockOnce("bulk skill report for project [${projectId}], skill [${skillId}]") {
                    skillEventsTransactionalService.reportSkillInternal(projectId, skillId, userId, incomingSkillDate, approvalParams)
                }
                results.put(userId, result)
            } catch (RuntimeException failure) {
                // Preserve request-wide validation errors when no learner outcome has committed.
                if (!results && (failure instanceof AccessDeniedException ||
                        (failure instanceof SkillException && isBulkRequestValidationError(failure, projectId, skillId)))) {
                    throw failure
                }
                log.warn('Failed bulk skill report for user [{}], project [{}], skill [{}]', userId, projectId, skillId, failure)
                userIdsErrored.add(user.key)
            }
        }
        return results
    }

    private boolean isBulkRequestValidationError(SkillException failure, String projectId, String skillId) {
        if (failure.fromDependentSkillAward) {
            return false
        }
        // Only a direct report can hit this check; quiz awards triggered by a prerequisite bypass it.
        if (failure.errorCode == ErrorCode.SkillEventForQuizSkillIsNotAllowed) {
            return true
        }
        // Subject validation puts the subject ID in the exception's skillId field.
        if (failure.errorCode in [ErrorCode.InsufficientProjectPoints, ErrorCode.InsufficientSubjectPoints]) {
            return resolveBulkReportProjectId(projectId, skillId).equalsIgnoreCase(failure.projectId)
        }
        return projectId.equalsIgnoreCase(failure.projectId) && skillId.equalsIgnoreCase(failure.skillId) &&
                failure.errorCode in [ErrorCode.SkillNotFound, ErrorCode.ReadOnlySkill]
    }

    private String resolveBulkReportProjectId(String projectId, String skillId) {
        SkillDefMin requestedSkill = skillEventsSupportRepo.findByProjectIdAndSkillIdAndType(projectId, skillId, SkillDef.ContainerType.Skill)
        // Direct reports to self-reportable imports validate points on the source skill.
        return requestedSkill?.selfReportingType && requestedSkill.copiedFromProjectId ? requestedSkill.copiedFromProjectId : projectId
    }

    @Profile
    @Transactional
    RequestResult bulkDeleteSkillEventsForUser(String projectId, String userId) {
        // Compaction can wait on activity written by a report. Take its lock before any progress locks.
        lockingService.lockEventCompaction()
        List<Integer> attemptIds = lockQuizAttemptsForProgressDeletion(projectId, userId)
        lockingService.lockForLearnerProgress(userId)
        lockingService.lockForSkillReporting(userId, projectId)
        boolean hadLocalEvents = performedSkillRepository.existsLocalEventByProjectIdAndUserId(projectId, userId)
        if (!hasProjectUserData(projectId, userId, hadLocalEvents)) {
            // Unapplied reports can leave local activity without awarding credit.
            long deletedActivityRows = userEventService.removeAllEvents(projectId, userId)
            if (deletedActivityRows > 0) {
                recordUserProgressDeletion(projectId, userId, false, [deletedActivityRows: deletedActivityRows])
            }
            return RequestResult.success()
        }
        List<Integer> deletedQuizIds = deleteUserProgress(projectId, userId, attemptIds)

        catalogBackfillService.reset(projectId, userId, hadLocalEvents)
        achievedGlobalBadgeHandler.reconcileGlobalBadgesForProject(userId, projectId)

        propagateUpdatesToQuizSkillsAndImportedSkills(projectId, userId, deletedQuizIds)
        recordUserProgressDeletion(projectId, userId, false)
        return RequestResult.success()
    }

    @Profile
    @Transactional
    RequestResult removeUserFromProject(String projectId, String userId) {
        String canonicalUserId = userId.toLowerCase(Locale.ROOT)
        // Match Delete All and scoped activity cleanup: compaction precedes progress locks.
        lockingService.lockEventCompaction()
        // Project ID changes take the same lock, so resolve the current ID after acquiring it.
        String canonicalProjectId = projDefAccessor.getProjDef(projectId).projectId
        List<Integer> attemptIds = lockQuizAttemptsForProgressDeletion(canonicalProjectId, canonicalUserId)
        lockingService.lockForLearnerProgress(canonicalUserId)
        // Match qualification/delivery lock order. Hold init through commit so a new
        // finalization cannot start between the state check and the removal.
        lockingService.lockForSkillReporting(canonicalUserId, canonicalProjectId)
        lockingService.lockForSkillsCatalogFinalizationInit(canonicalProjectId)
        FinalizeState state = catalogFinalizationService.getCurrentState(canonicalProjectId)
        SkillsValidator.isTrue(state != FinalizeState.RUNNING,
                'This user cannot be removed while Skills Catalog finalization is running. Please try again after finalization completes.', canonicalProjectId)
        SkillsValidator.isTrue(state != FinalizeState.FAILED,
                'This user cannot be removed because Skills Catalog finalization failed. Please resolve finalization before trying again.', canonicalProjectId)

        boolean hadLocalEvents = performedSkillRepository.existsLocalEventByProjectIdAndUserId(canonicalProjectId, canonicalUserId)
        // Archived membership can outlive all active progress (for example, after expiration).
        // Remove it independently; it must not authorize cross-project shared-quiz cleanup.
        ArchivedUser archivedUser = archivedUsersRepo.findByProjectIdAndUserId(canonicalProjectId, canonicalUserId)
        if (archivedUser) {
            archivedUsersRepo.delete(archivedUser)
        }
        if (!hasProjectUserData(canonicalProjectId, canonicalUserId, hadLocalEvents)) {
            long deletedActivityRows = userEventService.removeAllEvents(canonicalProjectId, canonicalUserId)
            // A pending request can predate all project progress and still authorize queued conversion credit.
            long deletedApprovals = skillApprovalRepo.deleteAllByProjectIdAndUserId(canonicalProjectId, canonicalUserId)
            if (archivedUser || deletedActivityRows > 0 || deletedApprovals > 0) {
                recordUserProgressDeletion(canonicalProjectId, canonicalUserId, true, [
                        deletedActivityRows: deletedActivityRows,
                        deletedApprovals: deletedApprovals,
                        deletedArchivedMembership: archivedUser != null,
                ])
            }
            return RequestResult.success()
        }
        List<Integer> deletedQuizIds = deleteUserProgress(canonicalProjectId, canonicalUserId, attemptIds, true)
        projectParticipationRepo.deleteByProjectIdAndUserId(canonicalProjectId, canonicalUserId)
        // Unlike Delete All, do not reset participation or restore imported credit.
        achievedGlobalBadgeHandler.reconcileGlobalBadgesForProject(canonicalUserId, canonicalProjectId)
        propagateUpdatesToQuizSkillsAndImportedSkills(canonicalProjectId, canonicalUserId, deletedQuizIds)
        recordUserProgressDeletion(canonicalProjectId, canonicalUserId, true)
        return RequestResult.success()
    }

    private boolean hasProjectUserData(String projectId, String userId, boolean hadLocalEvents) {
        // Called under the reporting lock. A quiz association alone must not authorize
        // deleting an absent user's passed attempts and credit in other projects.
        // Check stored project-local data, not catalog source events from another project.
        return hadLocalEvents ||
                projectParticipationRepo.existsByProjectIdAndUserId(projectId, userId) ||
                userPointsRepo.existsByProjectIdAndUserId(projectId, userId)
    }

    private List<Integer> lockQuizAttemptsForProgressDeletion(String projectId, String userId) {
        // Grading and completion take the attempt lock before reporting credit.
        // Match that order, and lock multiple attempts in ascending ID order.
        // Only pending attempts need this coordination. Cleanup assumes admins do not
        // override completed grades concurrently; that overlap is not protected.
        List<UserQuizAttemptRepo.ProjectCleanupAttempt> attempts = userQuizAttemptRepo.findAttemptsForProjectCleanup(projectId, userId)
        attempts.each { UserQuizAttemptRepo.ProjectCleanupAttempt attempt ->
            if (attempt.status in ['INPROGRESS', 'NEEDS_GRADING']) {
                lockingService.lockUserQuizAttempt(attempt.id)
            }
        }
        return attempts.collect { UserQuizAttemptRepo.ProjectCleanupAttempt attempt -> attempt.id }
    }

    private List<Integer> deleteUserProgress(String projectId, String userId, List<Integer> attemptIds, boolean cancelPendingQuizGrading = false) {
        performedSkillRepository.deleteAllByUserIdAndProjectId(userId, projectId)
        userEventService.removeAllEvents(projectId, userId)
        achievedLevelRepo.deleteAllByProjectIdAndUserId(projectId, userId)
        expiredUserAchievementRepo.deleteAllByProjectIdAndUserId(projectId, userId)
        userPointsRepo.deleteAllByProjectIdAndUserId(projectId, userId)
        // Reviewers re-read requests under the same learner lock after cleanup commits.
        skillApprovalRepo.deleteAllByProjectIdAndUserId(projectId, userId)
        // Remove User is intended for inactive learners. Only attempts found before
        // taking the reporting lock are eligible; a newly started attempt is not covered.
        // Concurrent quiz linking can still backfill credit that cleanup does not see.
        // Removal must invalidate pending grading as well as earned quiz credit;
        // otherwise an outstanding manual or AI grade can restore deleted progress.
        // Queued AI grading tasks are not canceled: they may still submit the stored
        // answer to the provider and retry after removal, but their results cannot
        // restore deleted progress. This is an accepted tradeoff for infrequent removals.
        // Keep failed attempts for quiz history. If a quiz admin later regrades one
        // as passing, it can award skill credit and re-add the learner to the project.
        List<String> quizStatuses = cancelPendingQuizGrading ? ['PASSED', 'NEEDS_GRADING'] : ['PASSED']
        // Deleting quiz attempts removes their answer records, not uploaded attachments.
        // Existing attachment links may remain usable. Asynchronous cleanup is planned.
        List<UserQuizAttemptRepo.DeletedProjectCleanupAttempt> deletedAttempts = attemptIds ?
                userQuizAttemptRepo.deleteAttemptsForProjectAndUser(projectId, userId, quizStatuses, attemptIds) : []
        recordQuizAttemptDeletions(deletedAttempts, projectId, userId, cancelPendingQuizGrading ? 'Remove User' : 'Delete All Skill Events')
        return deletedAttempts.findAll { it.status == 'PASSED' }.collect { it.quizRefId }.unique()
    }

    private void recordQuizAttemptDeletions(List<UserQuizAttemptRepo.DeletedProjectCleanupAttempt> attempts, String projectId, String userId, String source) {
        if (attempts) {
            userActionsHistoryService.saveUserActions(attempts.collect { UserQuizAttemptRepo.DeletedProjectCleanupAttempt attempt ->
                new UserActionInfo(
                        action: DashboardAction.Delete,
                        item: DashboardItem.QuizAttempt,
                        itemId: attempt.attemptId.toString(),
                        quizId: attempt.quizId,
                        actionAttributes: [attemptId: attempt.attemptId, status: attempt.status, userId: userId,
                                            // Project IDs are non-sensitive audit metadata. Quiz audit readers can see
                                            // which project initiated the deletion; this does not grant project access.
                                            originatingProjectId: projectId,
                                            deletionSource: source],
                )
            })
        }
    }

    private void recordUserProgressDeletion(String projectId, String userId, boolean removedFromProject, Map deletionDetails = [:]) {
        String userIdToDisplay = userAttrsRepo.findByUserIdIgnoreCase(userId)?.userIdForDisplay ?: userId
        Map actionAttributes = removedFromProject ? [userId: userIdToDisplay, removedFromProject: true] :
                [deletedAllForThisUser: true, userId: userIdToDisplay]
        userActionsHistoryService.saveUserAction(new UserActionInfo(
                action: DashboardAction.Delete,
                item: removedFromProject ? DashboardItem.ProjectUser : DashboardItem.SkillEvents,
                actionAttributes: actionAttributes + deletionDetails,
                itemId: userIdToDisplay,
                projectId: projectId,
        ))
    }

    @Profile
    private void propagateUpdatesToQuizSkillsAndImportedSkills(String projectId, String userId, List<Integer> deletedQuizIds,
                                                               boolean includeAllSourceImports = true) {
        Map<Integer, Integer> quizBySkill = [:]
        List<QuizToSkillDefRepo.ProjectIdAndSkillId> skillsToUpdateInOtherProjects = deletedQuizIds.collectMany { Integer quizRefId ->
            List<QuizToSkillDefRepo.ProjectIdAndSkillId> skills = quizToSkillDefRepo.getSkillsForQuiz(quizRefId)
            skills.each { quizBySkill[it.skillRefId] = quizRefId }
            skills
        }.findAll { !it.projectId.equalsIgnoreCase(projectId) }
        List<Integer> quizSkillIds = skillsToUpdateInOtherProjects.collect { it.skillRefId }.unique()
        // Capture existing credit identity even if a retake kept an older event at max points.
        // Captured IDs protect events recorded after cleanup is queued; they do not identify
        // which quiz awarded the credit. If a skill was reassigned to this quiz, cleanup may
        // also remove existing credit earned under the previous quiz. This is intentional.
        Map<Integer, List<Integer>> eventIdsBySkill = quizSkillIds ?
                performedSkillRepository.findSkillEventIds(userId, quizSkillIds).groupBy { it.skillRefId }
                        .collectEntries { skillRefId, events -> [(skillRefId): events.collect { it.eventId }] } : [:]
        Map<String, List<Integer>> projAndSkillIds = [:]
        Closure addToProjAndSkillIds = { String proj, List<Integer> toAdd ->
            if (toAdd) {
                List<Integer> skillRefIds = projAndSkillIds[proj]
                if (!skillRefIds) {
                    projAndSkillIds[proj] = toAdd.toList()
                } else {
                    skillRefIds.addAll(toAdd)
                    skillRefIds = skillRefIds.unique()
                    projAndSkillIds[proj] = skillRefIds
                }
            }
        }

        // collect all of the skills that utilize the same quizzes of this project in another project(s)
        Map<String, List<QuizToSkillDefRepo.ProjectIdAndSkillId>> byProjId = skillsToUpdateInOtherProjects.groupBy { it.getProjectId() }
        byProjId.each {
            List<Integer> skillRefIds = it.value.collect { it.skillRefId }
            addToProjAndSkillIds(it.key, skillRefIds)

            // follow the projects where quizzes are used to see if those skills were imported elsewhere
            List<SkillDefRepo.ProjectIdAndSkill> importedSkillsFromQuizFollowedProjects = skillDefRepo.getAllImportedCopiesByOriginalSkillRefIds(skillRefIds)
            if (importedSkillsFromQuizFollowedProjects) {
                Map<String, List<SkillDefRepo.ProjectIdAndSkill>> importedByProjectId = importedSkillsFromQuizFollowedProjects.groupBy { it.projectId }
                importedByProjectId.each {
                    addToProjAndSkillIds(it.key, it.value.collect { it.skillRefId })
                }
            }
        }

        // Same-project reuse is handled by the reset transaction; only propagate deletion to other projects.
        List<ProjectIdAndSkill> imported = includeAllSourceImports ? skillDefRepo.getAllImportedByOriginalProject(projectId)
                .findAll { ProjectIdAndSkill copy -> !copy.projectId.equalsIgnoreCase(projectId) } : []
        if (imported) {
            Map<String, List<SkillDefRepo.ProjectIdAndSkill>> importedByProjectId = imported.groupBy { it.projectId }
            importedByProjectId.each {
                addToProjAndSkillIds(it.key, it.value.collect { it.skillRefId })
            }
        }

        // notify other projects
        projAndSkillIds.each {
            taskSchedulerService.removeSkillEventsForAUser(userId, it.key, it.value,
                    quizBySkill.subMap(it.value), eventIdsBySkill.subMap(it.value), !includeAllSourceImports)
        }
    }

    @Transactional
    @Profile
    RequestResult deleteSkillEvent(String projectId, String skillId, String userId, Long timestamp) {
        lockingService.lockEventCompaction()
        lockingService.lockForLearnerProgress(userId)
        if (skillCatalogService.isSkillImportedFromCatalog(projectId, skillId)) {
            throw new SkillException("Cannot delete skill events on skills imported from the catalog", projectId, skillId)
        }

        List<UserPerformedSkill> performedSkills = performedSkillRepository.findAllByProjectIdAndSkillIdAndUserIdAndPerformedOn(projectId, skillId, userId, new Date(timestamp))
        if (!performedSkills) {
            throw new SkillException("This skill event does not exist", projectId, skillId, ErrorCode.BadParam)
        }
        // may have more than 1 event with the same exact timestamp, this happens when multiple events may fall
        // within configured time window and client send the same timestamp (example UI calendar control)
        UserPerformedSkill performedSkill = performedSkills.first()
        log.debug("Deleting skill [{}] for user [{}]", performedSkill, userId)

        RequestResult res = new RequestResult()

        List<SkillDef> performedDependencies = performedSkillRepository.findPerformedParentSkills(userId, projectId, skillId)
        if (performedDependencies) {
            res.success = false
            res.explanation = "You cannot delete a skill event when a parent skill dependency has already been performed. You must first delete " +
                    "the performed skills for the parent dependencies: ${performedDependencies.collect({ it.projectId + ":" + it.skillId })}."
            return res
        }

        SkillEventResult skillEventResult = removePerformedSkillEvent(performedSkill)
        removeAssociatedQuizAttempts(performedSkill, true, [performedSkill.id] as Set<Integer>)

        String userIdToDisplay = userAttrsRepo.findByUserIdIgnoreCase(userId)?.userIdForDisplay ?: userId
        userActionsHistoryService.saveUserAction(new UserActionInfo(
                action: DashboardAction.Delete,
                item: DashboardItem.SkillEvents,
                actionAttributes: [
                        deletedAllForThisUser: false,
                        timeOfSkillEvent: performedSkill.performedOn.time,
                        userId: userIdToDisplay,
                ],
                itemId: userIdToDisplay,
                projectId: projectId,
        ))

        res.success = skillEventResult.skillApplied
        res.explanation = skillEventResult.explanation
        return res
    }

    @Transactional
    @Profile
    RequestResult deleteSkillEventBatch(String projectId, String userId, List<Integer> ids) {
        lockingService.lockEventCompaction()
        lockingService.lockForLearnerProgress(userId)
        List<UserPerformedSkill> performedSkills = performedSkillRepository.findNativeSkillEventsForBatchDeletion(projectId, userId, ids)
        if (!performedSkills) {
            throw new SkillException("These skill events do not exist", ErrorCode.BadParam)
        }

        performedSkills.each{ skill ->
            if (skillCatalogService.isSkillImportedFromCatalog(projectId, skill.skillId)) {
                throw new SkillException("Cannot delete skill events on skills imported from the catalog", projectId, skill.skillId)
            }
        }

        log.debug("Deleting skills with ids [{}] for user [{}]", ids, userId)

        List<SkillDef> performedDependencies = performedSkillRepository.findPerformedParentSkillsById(userId, projectId, ids)
        if (performedDependencies) {
            RequestResult res = new RequestResult()
            res.success = false
            res.explanation = "You cannot delete a skill event when a parent skill dependency has already been performed. You must first delete " +
                    "the performed skills for the parent dependencies: ${performedDependencies.collect({ it.projectId + ":" + it.skillId })}."
            return res
        }

        removePerformedSkillEvents(performedSkills, true)

        String userIdToDisplay = userAttrsRepo.findByUserIdIgnoreCase(userId)?.userIdForDisplay ?: userId
        userActionsHistoryService.saveUserAction(new UserActionInfo(
                action: DashboardAction.Delete,
                item: DashboardItem.SkillEvents,
                actionAttributes: [
                        deletedAllForThisUser: false,
                        userId: userIdToDisplay,
                        skillIds: performedSkills.collect{ it.skillId}
                ],
                itemId: userIdToDisplay,
                projectId: projectId,
        ))

        return RequestResult.success()
    }

    @Transactional
    @Profile
    boolean deleteAllSkillEventsForSkillAndUser(Integer skillRefId, String userId) {
        lockingService.lockForLearnerProgress(userId)
        SkillDefMin skillDef = skillEventsSupportRepo.findBySkillRefId(skillRefId)
        String projectId = skillDef.projectId
        String skillId = skillDef.skillId
        if (skillCatalogService.isSkillImportedFromCatalog(projectId, skillId)) {
            throw new SkillException("Cannot delete skill events on skills imported from the catalog", projectId, skillId)
        }

        List<UserPerformedSkill> performedSkills = performedSkillRepository.findAllBySkillRefIdAndUserId(skillRefId, userId)
        removePerformedSkillEvents(performedSkills)
        return !performedSkills.isEmpty()
    }

    @Profile
    private void removeAssociatedQuizAttempts(UserPerformedSkill performedSkill, boolean auditDeletion, Set<Integer> removedEventIds) {
        List<Integer> quizRefIds = quizToSkillDefRepo.getQuizRefIdsBySkillRefId(performedSkill.skillRefId)
        if (quizRefIds) {
            quizRefIds.each {Integer quizRefId ->
                List<UserQuizAttemptRepo.DeletedProjectCleanupAttempt> attempts = userQuizAttemptRepo.deletePassedAttemptsForQuizAndUser(quizRefId, performedSkill.userId)
                if (attempts) {
                    if (auditDeletion) {
                        recordQuizAttemptDeletions(attempts, performedSkill.projectId, performedSkill.userId, 'Delete Skill Event')
                    }
                    // Do not acquire other projects' reporting locks while holding the deleted attempt row lock.
                    propagateUpdatesToQuizSkillsAndImportedSkills(performedSkill.projectId, performedSkill.userId, [quizRefId], false)
                    List<QuizToSkillDefRepo.ProjectIdAndSkillId> linkedSkills = quizToSkillDefRepo.getSkillsForQuiz(quizRefId)
                            .findAll { it.projectId.equalsIgnoreCase(performedSkill.projectId) }
                    linkedSkills.each {
                        List<UserPerformedSkill> userPerformedSkills = performedSkillRepository.findAllBySkillRefIdAndUserId(it.skillRefId, performedSkill.userId)
                        userPerformedSkills.each { UserPerformedSkill event ->
                            if (removedEventIds.add(event.id)) {
                                removePerformedSkillEvent(event)
                            }
                        }
                    }
                }
            }
        }
    }

    @Profile
    private void removePerformedSkillEvents(List<UserPerformedSkill> performedSkills, boolean auditDeletion = false) {
        if (performedSkills) {
            log.info("Deleting [{}] performed skills [{}] for user [{}]", performedSkills.size(), performedSkills.first(), performedSkills.first().userId)
            Set<Integer> removedEventIds = new HashSet<>()
            for (UserPerformedSkill performedSkill : performedSkills) {
                if (!removedEventIds.add(performedSkill.id)) {
                    continue
                }
                String userId = performedSkill.userId
                log.debug("Deleting skill [{}] for user [{}]", performedSkill, userId)

                removePerformedSkillEvent(performedSkill)
                removeAssociatedQuizAttempts(performedSkill, auditDeletion, removedEventIds)
            }
        }
    }

    @Profile
    SkillEventResult removePerformedSkillEvent(UserPerformedSkill performedSkill) {
        log.info("Removing UserPerformedSkill {}", performedSkill)
        String projectId = performedSkill.projectId;
        String skillId = performedSkill.skillId
        String userId = performedSkill.userId
        lockingService.lockForSkillReporting(userId, projectId)

        SkillDefMin skillDefinitionMin = getSkillDef(projectId, skillId)
        Long numExistingSkills = performedSkillRepository.countByUserIdAndProjectIdAndSkillId(userId, projectId, skillId) ?: 0
        // account for null

        SkillEventResult skillEventResult = updateUserPointsAndAchievementsWhenPerformedSkillRemoved(userId, skillDefinitionMin, numExistingSkills)
        achievedGlobalBadgeHandler.reconcileGlobalBadgesForProject(userId, projectId)
        performedSkillRepository.delete(performedSkill)
        userEventService.removeEvent(performedSkill.performedOn, performedSkill.userId, performedSkill.skillRefId)

        // Same-project reuse shares the reporting lock and must be consistent at commit.
        // Queue cross-project copies to avoid inverted reporting locks for reciprocal imports.
        // Also queue disabled copies so a concurrent activation snapshot cannot miss deletion.
        skillDefRepo.findSkillDefIdsByCopiedFromIncludingDisabled(performedSkill.skillRefId)
                .each { Integer id ->
            SkillDefMin copy = skillDefRepo.findSkillDefMinById(id)
            SkillDate skillDate = new SkillDate(date: performedSkill.performedOn, isProvided: true)
            if (copy.projectId == projectId && Boolean.valueOf(copy.enabled)) {
                importedSkillsAchievementsHandler.handleAchievementsForImportedSkills(userId, copy, skillDate, false, false)
            } else {
                taskSchedulerService.scheduleImportedSkillAchievement(userId, id, skillDate, false, false)
            }
        }

        return skillEventResult
    }

    private SkillEventResult updateUserPointsAndAchievementsWhenPerformedSkillRemoved(String userId, SkillDefMin skillDefinitionMin, Long numExistingPerformedSkills) {
        log.info("Updating points and achievements after skill was removed for userId=[{}], projectId=[{}], skillId=[{}], numExistingPerformedSkills=[{}]",
                userId, skillDefinitionMin.projectId, skillDefinitionMin.skillId, numExistingPerformedSkills)
        updateUserPoints(userId, skillDefinitionMin, skillDefinitionMin.skillId)
        if (hasReachedMaxPoints(numExistingPerformedSkills, skillDefinitionMin) &&
                !hasReachedMaxPoints(numExistingPerformedSkills - 1, skillDefinitionMin)) {
            checkForBadgesAchieved(userId, skillDefinitionMin)
            //this removes the skill achievements
            achievedLevelRepo.deleteByProjectIdAndSkillIdAndUserIdAndLevel(skillDefinitionMin.projectId, skillDefinitionMin.skillId, userId, null)
        }
        if (skillDefinitionMin.groupId) {
            batchOperationsTransactionalAccessor.removeGroupAchievementsForSkillsForASpecificUser([skillDefinitionMin.id], userId)
        }
        SkillEventResult skillEventResult = new SkillEventResult(projectId: skillDefinitionMin.projectId, skillId: skillDefinitionMin.skillId, name: skillDefinitionMin.name)
        checkParentGraph(skillEventResult, userId, skillDefinitionMin)
        deleteProjectLevelIfNecessary(skillDefinitionMin.projectId, userId, numExistingPerformedSkills.toInteger())
        return skillEventResult
    }

    @Profile
    private void performBulkReportSkillNotifications(Map<String, SkillEventResult> results) {
        results.each { String userId, SkillEventResult result ->
            try {
                if (result.skillApplied) {
                    skillEventPublisher.publishSkillUpdate(result, userId)
                }
                metricsLogger.logSkillReported(userId, result)
                matomoReporter.reportSkill(userId, result.projectId, result.skillId)
            } catch (RuntimeException failure) {
                // A publication failure must not turn committed awards into retry candidates.
                log.error('Failed to publish committed bulk skill report for user [{}], project [{}], skill [{}]',
                        userId, result.projectId, result.skillId, failure)
            }
        }
    }


    @Profile
    private void deleteProjectLevelIfNecessary(String projectId, String userId, int numberOfExistingEvents) {
        List<UserAchievement> projAchievements = achievedLevelRepo.findAllByUserIdAndProjectIdAndSkillId(userId, projectId, null)
        Integer userProjectPoints = userPointsRepo.getPointsByProjectIdAndUserId(projectId, userId)
        if (userProjectPoints == null && (numberOfExistingEvents - 1) <= 0 ){
            log.info("There are no skill events for user [{}] proj [{}]. Will remove all of them", userId, projectId)
            deleteAchievements(projAchievements)
        } else {
            if (projAchievements && userProjectPoints != null) {
                ProjDef projDef = projDefAccessor.getProjDef(projectId)
                LevelDefinitionStorageService.LevelInfo userCurrentLevelShouldBe = levelDefService.getOverallLevelInfo(projDef, userProjectPoints)
                List<UserAchievement> toDelete = projAchievements.findAll { it.level > userCurrentLevelShouldBe.level }
                deleteAchievements(toDelete)
            }
        }
    }

    private void deleteAchievements(List<UserAchievement> toDelete) {
        for (UserAchievement achievement in toDelete) {
            log.debug("deleting achievement ${achievement}, User no longer has enough points")
            achievedLevelRepo.delete(achievement)
        }
    }

    private void checkForBadgesAchieved(String userId, SkillDefMin currentSkillDef) {
        List<SkillRelDef> parentsRels = skillRelDefRepo.findAllByChildIdAndType(currentSkillDef.id, SkillRelDef.RelationshipType.BadgeRequirement)
        parentsRels.each {
            if (it.parent.type == SkillDef.ContainerType.Badge && BadgeUtils.withinActiveTimeframe(it.parent)) {
                SkillDef badge = it.parent
                List<SkillDef> nonAchievedChildren = achievedLevelRepo.findNonAchievedChildren(userId, badge.projectId, badge.skillId, SkillRelDef.RelationshipType.BadgeRequirement)
                if (!nonAchievedChildren || (nonAchievedChildren.size() == 1 && nonAchievedChildren[0].skillId == currentSkillDef.skillId) ) {
                    achievedLevelRepo.deleteByProjectIdAndSkillIdAndUserIdAndLevel(badge.projectId, badge.skillId, userId, null)
                }
            }
        }
    }

    private boolean hasReachedMaxPoints(long numSkills, SkillDefMin skillDefinition) {
        return numSkills * skillDefinition.pointIncrement >= skillDefinition.totalPoints
    }

    private UserPoints updateUserPoints(String userId, SkillDefMin requestedSkill, String skillId = null) {
        return doUpdateUserPoints(requestedSkill, userId, skillId)
    }

    private UserPoints doUpdateUserPoints(SkillDefMin requestedSkill, String userId, String skillId) {
        UserPoints userPoints = userPointsRepo.findByProjectIdAndUserIdAndSkillId(requestedSkill.projectId, userId, skillId)
        if (!userPoints) {
            throw new SkillException("Failed to find UserPoints for projectId=[${requestedSkill.projectId}], skillId=[${skillId}], userId=[${userId}]", requestedSkill.projectId, skillId, ErrorCode.InternalError)
        }
        userPoints.points -= requestedSkill.pointIncrement

        if (userPoints.points <= 0) {
            userPointsRepo.delete(userPoints)
        } else {
            userPointsRepo.save(userPoints)
        }

        return userPoints
    }

    private void checkParentGraph(SkillEventResult res, String userId, SkillDefMin skillDef) {
        updateByTraversingUpSkillDefs(res, skillDef, skillDef, userId)

        // updated project level
        updateUserPoints(userId, skillDef, null)
    }

    private void updateByTraversingUpSkillDefs(SkillEventResult res,
                                               SkillDefMin currentDef,
                                               SkillDefMin requesterDef,
                                               String userId) {
        if (currentDef.type == SkillDef.ContainerType.Subject) {
            UserPoints updatedPoints = updateUserPoints(userId, requesterDef, currentDef.skillId)

            List<LevelDef> levelDefs = skillEventsSupportRepo.findLevelsBySkillId(currentDef.id)
            int currentScore = updatedPoints.points
            LevelDefinitionStorageService.LevelInfo levelInfo = levelDefService.getLevelInfo(currentDef.projectId, levelDefs, currentDef.totalPoints, currentScore)
            calculateLevels(levelInfo, updatedPoints, userId)
        }

        List<SkillDefMin> parentsRels = skillEventsSupportRepo
                .findParentSkillsByChildIdAndType(currentDef.id, [SkillRelDef.RelationshipType.RuleSetDefinition, SkillRelDef.RelationshipType.SkillsGroupRequirement])
        parentsRels?.each {
            updateByTraversingUpSkillDefs(res, it, requesterDef, userId)
        }
    }

    private CompletionItem calculateLevels(LevelDefinitionStorageService.LevelInfo levelInfo, UserPoints userPts, String userId) {
        CompletionItem res

        List<UserAchievement> userAchievedLevels = achievedLevelRepo.findAllByUserIdAndProjectIdAndSkillId(userId, userPts.projectId, userPts.skillId)

        // we are decrementing, so we need to remove any level that is greater than the current level
        List<UserAchievement> levelsToRemove = userAchievedLevels?.findAll { it.level > levelInfo.level }
        if (levelsToRemove) {
            achievedLevelRepo.deleteAll(levelsToRemove)
        }

        return res
    }

    private SkillDefMin getSkillDef(String projectId, String skillId) {
        SkillDefMin skillDefinition = skillEventsSupportRepo.findByProjectIdAndSkillIdAndType(projectId, skillId, SkillDef.ContainerType.Skill)
        if (!skillDefinition) {
            throw new SkillException("Skill definition does not exist. Must create the skill definition first!", projectId, skillId)
        }
        return skillDefinition
    }

}
