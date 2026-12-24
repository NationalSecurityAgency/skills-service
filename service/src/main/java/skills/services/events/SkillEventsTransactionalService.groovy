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
package skills.services.events

import callStack.profiler.Profile
import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j
import org.hibernate.exception.ConstraintViolationException
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import skills.auth.AuthMode
import skills.auth.UserAuthService
import skills.auth.UserInfo
import skills.auth.UserInfoService
import skills.controller.exceptions.ErrorCode
import skills.controller.exceptions.SkillException
import skills.controller.exceptions.SkillExceptionBuilder
import skills.controller.exceptions.SkillsValidator
import skills.quizLoading.QuizRunService
import skills.services.LockingService
import skills.services.CatalogParticipantBackfillService
import skills.services.SelfReportingService
import skills.services.UserEventService
import skills.services.admin.SkillCatalogService
import skills.services.admin.SkillsGroupAdminService
import skills.services.attributes.ExpirationAttrs
import skills.services.attributes.SkillAttributeService
import skills.services.events.pointsAndAchievements.PointsAndAchievementsHandler
import skills.services.userActions.UserActionsHistoryService
import skills.storage.model.*
import skills.storage.repos.*
import skills.tasks.TaskSchedulerService
import skills.tasks.config.TaskConfig
import skills.utils.InputSanitizer

import static skills.services.events.CompletionItem.CompletionItemType
import static skills.services.events.SkillEventsService.AppliedCheckRes
import static skills.services.events.SkillEventsService.SkillApprovalParams

@Service
@CompileStatic
@Slf4j
class SkillEventsTransactionalService {

    private static final String PENDING_NOTIFICATION_EXPLANATION = "Achieved due to a modification " +
            "in the training profile (such as: skill deleted, occurrences modified, badge published, etc..)"

    @Value('${skills.authorization.authMode:#{T(skills.auth.AuthMode).DEFAULT_AUTH_MODE}}')
    AuthMode authMode

    @Autowired
    UserPerformedSkillRepo performedSkillRepository

    @Autowired
    SkillEventsSupportRepo skillEventsSupportRepo

    @Autowired
    ReportingSkillResolver reportingSkillResolver

    @Autowired
    UserAchievedLevelRepo achievedLevelRepo

    @Autowired
    TimeWindowHelper timeWindowHelper

    @Autowired
    CheckDependenciesHelper checkDependenciesHelper

    @Autowired
    PointsAndAchievementsHandler pointsAndAchievementsHandler

    @Autowired
    AchievedBadgeHandler achievedBadgeHandler

    @Autowired
    AchievedGlobalBadgeHandler achievedGlobalBadgeHandler

    @Autowired
    AchievedSkillsGroupHandler achievedSkillsGroupHandler

    @Autowired
    LockingService lockingService

    @Autowired
    SkillEventPublisher skillEventPublisher

    @Autowired
    UserPointsRepo userPointsRepo

    @Autowired
    ExpiredUserAchievementRepo expiredUserAchievementRepo

    @Autowired
    UserEventService userEventService

    @Autowired
    SelfReportingService selfReportingService

    @Autowired
    SkillsGroupAdminService skillsGroupAdminService

    @Autowired
    SkillCatalogService skillCatalogService

    @Autowired
    SkillDefRepo skillDefRepo

    @Autowired
    TaskSchedulerService taskSchedulerService

    @Autowired
    SkillAttributeService skillAttributeService

    @Autowired
    TaskConfig taskConfig

    @Autowired
    UserActionsHistoryService userActionsHistoryService

    @Autowired
    UserAttrsRepo userAttrsRepo

    @Autowired
    QuizRunService quizRunService

    @Autowired
    CatalogParticipantBackfillService catalogBackfillService

    @Autowired
    UserAuthService userAuthService

    @Autowired
    UserInfoService userInfoService

    @Transactional
    void notifyUserOfAchievements(String userId){
        try {
            List<UserAchievement> pendingNotificationAchievements = achievedLevelRepo.findAllByUserIdAndNotifiedOrderByCreatedAsc(userId, Boolean.FALSE.toString())

            SkillEventResult ser

            pendingNotificationAchievements?.each {
                SkillDefMin skill

                if(it.projectId && it.skillId) {
                    skill = skillEventsSupportRepo.findByProjectIdAndSkillId(it.projectId, it.skillId)
                } else if (it.skillId) {
                    skill = skillEventsSupportRepo.findBySkillRefId(it.skillRefId)
                }

                if (!ser) {
                    ser = new SkillEventResult(projectId: it.projectId, skillId: it.skillId, name: skill? skill.name : 'OVERALL')
                    ser.completed = []
                }

                CompletionItem completionItem
                if (it.level != null) {
                    UserPoints points = userPointsRepo.findByProjectIdAndUserIdAndSkillId(it.projectId, userId, it.skillId)

                    completionItem = new CompletionItem(
                            level: it.level, name: skill?.name ?: "OVERALL",
                            id: points?.skillId ?: "OVERALL",
                            type: points?.skillId ? CompletionItemType.Subject : CompletionItemType.Overall)
                } else {
                    if(skill && SkillDef.ContainerType.Skill == skill.type) {
                        completionItem = new CompletionItem(type: CompletionItemType.Skill, id: skill.skillId, name: skill.name)
                    } else {
                        //why doesn't CompletionTypeUtil support Skill?
                        completionItem = new CompletionItem(type: CompletionTypeUtil.getCompletionType(skill.type), id: skill.skillId, name: skill.name)
                    }
                }

                if (completionItem) {
                    ser.completed.add(completionItem)
                }

                it.notified = Boolean.TRUE.toString()
            }

            if (ser) {
                ser.explanation = PENDING_NOTIFICATION_EXPLANATION
                skillEventPublisher.publishSkillUpdate(ser, userId)
                achievedLevelRepo.saveAll(pendingNotificationAchievements)
            }
        } catch (Exception e) {
            log.error("unable to notify user [${userId}] of pending achievements", e)
            throw e
        }
    }

    @Profile
    @Transactional
    SkillEventResult reportSkillInternal(String projectId, String skillId, String userId, Date incomingSkillDateParam, SkillApprovalParams approvalParams = new SkillApprovalParams()) {
        return reportSkillWithDate(projectId, skillId, userId, SkillDate.fromIncomingDate(incomingSkillDateParam), approvalParams)
    }

    @Profile
    @Transactional
    SkillEventResult reportSkillWithDate(String projectId, String skillId, String userId, SkillDate skillDate, SkillApprovalParams approvalParams) {
        assert projectId
        assert skillId

        String contextProjectId = approvalParams.contextProjectId ?: projectId
        boolean crossProjectReport = contextProjectId != projectId

        if (authMode !== AuthMode.PKI && approvalParams.forAnotherUser) {
            if (!userId.equalsIgnoreCase(InputSanitizer.sanitizeNoSafeList(userId))) {
                SkillException e = new SkillException("Provided userId [${userId}]is not the supported format.", projectId, skillId, ErrorCode.BadParam)
                e.doNotRetry = true
                throw e;
            }
        }

        SkillDefMin skillDefinition = getSkillDef(userId, projectId, skillId)
        // Imported reports write against the source, but missing-skill errors identify the request.
        SkillDefMin requestedSkill = skillDefinition
        if (skillDefinition.enabled != null && !Boolean.valueOf(skillDefinition.enabled)) {
            throw new SkillException("Cannot report skill events for a skill that is disabled.", projectId, skillId, ErrorCode.ReadOnlySkill)
        }
        if (skillDefinition.selfReportingType && skillDefinition.copiedFrom != null) {
            if (approvalParams?.doNotRequireApproval) {
                throw new SkillException("doNotRequireApproval property is not allowed for imported skills", projectId, skillId, ErrorCode.AccessDenied);
            }
            skillDefinition = resolveReportingSkill(requestedSkill)
            if (!skillDefinition) {
                throw skillNotFound(userId, projectId, skillId, "Failed to report skill event because copied from skill definition does not exist.")
            }
            projectId = skillDefinition.projectId
            skillId = skillDefinition.skillId
        }

        SkillDef.SelfReportingType reportingType = skillDefinition.selfReportingType
        if (crossProjectReport && (!requestedSkill.selfReportingType || !reportingType)) {
            throw new SkillException('Cross-project skill events can only be reported for self-reportable skills.',
                    requestedSkill.projectId, requestedSkill.skillId, ErrorCode.ReadOnlySkill)
        }
        if (Boolean.valueOf(requestedSkill.readOnly) && (!requestedSkill.selfReportingType || !reportingType)) {
            throw new SkillException('Skills imported from the catalog can only be reported if the original skill is configured for Self Reporting',
                    requestedSkill.projectId, requestedSkill.skillId, ErrorCode.ReadOnlySkill)
        }
        if (!approvalParams.isFromPassingQuiz && (requestedSkill.selfReportingType == SkillDef.SelfReportingType.Quiz ||
                reportingType == SkillDef.SelfReportingType.Quiz)) {
            SkillException e = new SkillException("Cannot report skill events directly to a quiz-based skill. Can only achieve by completing quiz/survey.", projectId, skillId, ErrorCode.SkillEventForQuizSkillIsNotAllowed)
            e.doNotRetry = true
            throw e
        }
        if (crossProjectReport && skillDefRepo.readAndLockSelfReportingType(skillDefinition.id) != reportingType.name()) {
            throw new SkillException('The skill self-reporting type changed. Please report the skill again.', projectId, skillId, ErrorCode.BadParam)
        }

        boolean requiresApproval = !approvalParams.disableChecks && !approvalParams.doNotRequireApproval &&
                skillDefinition.getSelfReportingType() == SkillDef.SelfReportingType.Approval
        // A catalog export shares the skill even when its source project is invite-only.
        // A learner may self-report through a finalized import, including with the importing
        // project's token for that learner. The source skill's approval rules still apply.
        // Source admin access is required to report for another learner or explicitly change a performance date.
        if ((approvalParams.forAnotherUser || approvalParams.bulkReportForAnotherUser || approvalParams.updatePerformedOn) &&
                !requestedSkill.projectId.equalsIgnoreCase(projectId)) {
            UserInfo caller = userInfoService.currentUser
            if (caller == null || caller.isProxied() || !userAuthService.isUserProjectAdmin(caller, projectId, false)) {
                throw new AccessDeniedException(approvalParams.updatePerformedOn ?
                        'Only admins of the native skill project can use updatePerformedOn for an imported skill' :
                        'Only admins of the native skill project can report an imported skill for another user')
            }
        }
        ExpirationAttrs expirationAttrs = skillAttributeService.getExpirationAttrs(projectId, skillId)
        boolean isMotivationalSkill = expirationAttrs.hasValidDailyExpiration()
        boolean allowRepeatPerformance = isMotivationalSkill || approvalParams.updatePerformedOn
        SkillEventResult res = new SkillEventResult(projectId: projectId, skillId: skillId, name: skillDefinition.name, selfReportType: skillDefinition.getSelfReportingType()?.toString(), userId: userId)

        long numExistingSkills = getNumExistingSkills(userId, projectId, skillId)
        AppliedCheckRes checkRes = checkIfSkillApplied(userId, numExistingSkills, skillDate.date, skillDefinition, allowRepeatPerformance)
        // A passing retake must keep the reporting lock through commit even at maximum points.
        // Queued quiz cleanup checks for a replacement pass under this same lock.
        if (!checkRes.skillApplied && !approvalParams.isFromPassingQuiz) {
            // record event should happen AFTER the lock OR if it does not need the lock;
            // otherwise there is a chance of a deadlock (although unlikely); this can happen because record event
            // mutates the row - so that row is locked in addition to the explicit lock
            if (approvalParams.recordUnappliedReport) {
                recordEvent(skillDefinition, requestedSkill, userId, skillDate)
            }

            res.skillApplied = checkRes.skillApplied
            res.explanation = checkRes.explanation
            return res
        }

        /**
         * Check if skill needs to be applied, if so then we'll need to db-lock to enforce cross-service lock;
         * once transaction is locked must redo all of the checks
         */
        if (requiresApproval && !crossProjectReport) {
            // Match the edit's definition-before-learner lock order.
            if (skillDefRepo.readAndLockSelfReportingType(skillDefinition.id) != SkillDef.SelfReportingType.Approval.name()) {
                throw new SkillException('The skill self-reporting type changed. Please report the skill again.',
                        projectId, skillId, ErrorCode.BadParam)
            }
        }
        lockTransaction(userId, projectId)

        numExistingSkills = getNumExistingSkills(userId, projectId, skillId)
        boolean atMaxPoints = hasReachedMaxPoints(numExistingSkills, skillDefinition)
        checkRes = checkIfSkillApplied(userId, numExistingSkills, skillDate.date, skillDefinition, allowRepeatPerformance)
        if (checkRes.skillApplied && atMaxPoints && approvalParams.updatePerformedOn && !isMotivationalSkill) {
            // Require a new latest date so retrying a multi-occurrence report does not move another occurrence.
            Date latestPerformedOn = performedSkillRepository.findLatestPerformedOn(skillDefinition.id, userId).orElse(null)
            if (!latestPerformedOn?.before(skillDate.date)) {
                checkRes.skillApplied = false
                checkRes.explanation = 'This skill reached its maximum points'
            }
        }
        if (!checkRes.skillApplied) {
            if (!requiresApproval && approvalParams.recordUnappliedReport) {
                recordEvent(skillDefinition, requestedSkill, userId, skillDate)
            }
            res.skillApplied = checkRes.skillApplied
            res.explanation = checkRes.explanation
            return res
        }

        if (requiresApproval) {
            checkRes = selfReportingService.requestApproval(userId, skillDefinition, skillDate.date,
                    approvalParams.approvalRequestedMsg, approvalParams.updatePerformedOn, contextProjectId.equalsIgnoreCase(projectId))
            res.skillApplied = checkRes.skillApplied
            res.explanation = checkRes.explanation
            return res
        }

        applySkill(skillDefinition, requestedSkill, skillId, userId, skillDate, numExistingSkills, atMaxPoints, isMotivationalSkill, res)
        if (isMotivationalSkill && res.mostRecentlyPerformedOn) {
            res.daysOfInactivityBeforeExp = expirationAttrs.every
            Date expirationDate = res.mostRecentlyPerformedOn + expirationAttrs.every
            res.expirationDate = taskConfig.getExpireUserAchievementsTaskExecutionTime(expirationDate.toInstant())?.toDate()
        }
        if (res.skillApplied || approvalParams.recordUnappliedReport) {
            recordEvent(skillDefinition, requestedSkill, userId, skillDate)
        }
        return res
    }

    private void applySkill(SkillDefMin skillDefinition, SkillDefMin requestedSkill, String skillId, String userId, SkillDate skillDate,
                            long numExistingSkills, boolean atMaxPoints, boolean isMotivationalSkill, SkillEventResult res) {
        if (atMaxPoints) {
            // Take the definition lock as part of reading the credit: renewal's update has no FK check.
            UserPerformedSkill userPerformedSkill = performedSkillRepository.findOldestCreditForRenewal(skillDefinition.id, userId)
            if (userPerformedSkill == null) {
                throw skillNotFound(userId, requestedSkill.projectId, requestedSkill.skillId)
            }
            if (userPerformedSkill.performedOn.before(skillDate.date)) {
                userPerformedSkill.performedOn = skillDate.date
                performedSkillRepository.save(userPerformedSkill)
                UserPerformedSkillRepo.SkillCreditDates dates = performedSkillRepository.findSkillCreditDates(userId, [skillDefinition.id]).find()
                res.achievedOn = dates?.achievedOn
                res.mostRecentlyPerformedOn = dates?.performedOn
                scheduleImportedSkills(skillDefinition, userId, skillDate, true, isMotivationalSkill)
                if (isMotivationalSkill) {
                    expiredUserAchievementRepo.resetExpirationNotificationState(skillDefinition.id, userId)
                }
                res.skillApplied = true
                res.explanation = isMotivationalSkill ? 'Skill Achievement retained' : 'Skill performance date updated'
                return
            } else {
                log.warn("incomingSkillDate [${skillDate.date}] is before oldest user_performed_skill [${userPerformedSkill}]")
                res.skillApplied = false
                res.explanation = "This skill reached its maximum points"
                return
            }
        }

        boolean firstLocalAward = numExistingSkills == 0
        UserPerformedSkill performedSkill = new UserPerformedSkill(userId: userId,
                skillId: skillId, projectId: skillDefinition.projectId,
                performedOn: skillDate.date, skillRefId: skillDefinition.id)
        savePerformedSkill(performedSkill, requestedSkill)
        if (isMotivationalSkill) {
            res.mostRecentlyPerformedOn = firstLocalAward ? skillDate.date :
                    performedSkillRepository.findLatestPerformedOn(skillDefinition.id, userId).orElse(null)
        }

        res.pointsEarned = skillDefinition.pointIncrement
        res.totalPointsEarned = ((int)numExistingSkills + 1) * skillDefinition.pointIncrement
        res.totalPoints = skillDefinition.totalPoints
        res.numOccurrencesToCompletion = (int)(skillDefinition.totalPoints / skillDefinition.pointIncrement)

        List<CompletionItem> achievements = pointsAndAchievementsHandler.updatePointsAndAchievements(userId, skillDefinition, skillDate)
        if (achievements) {
            res.completed.addAll(achievements)
        }

        boolean requestedSkillCompleted = hasReachedMaxPoints(numExistingSkills + 1, skillDefinition)
        if (requestedSkillCompleted) {
            pointsAndAchievementsHandler.documentSkillAchieved(userId, skillDefinition, res, skillDate)
            achievedBadgeHandler.checkForBadges(res, userId, skillDefinition, skillDate)
            achievedSkillsGroupHandler.checkForSkillsGroup(res, userId, skillDefinition, skillDate)
            quizRunService.checkForDependentQuizzes(res, userId, skillDefinition)
        }

        // if requestedSkillCompleted OR overall level achieved, then need to check for global badges
        boolean overallLevelAchieved = res.completed.find { it.level != null && it.type == CompletionItemType.Overall }
        if (requestedSkillCompleted || overallLevelAchieved) {
            achievedGlobalBadgeHandler.checkForGlobalBadges(res, userId, skillDefinition.projectId, skillDefinition)
        }

        scheduleImportedSkills(skillDefinition, userId, skillDate, requestedSkillCompleted, false)

        if (firstLocalAward) {
            catalogBackfillService.qualify(skillDefinition.projectId, userId)
        }
    }

    @Profile
    private void scheduleImportedSkills(SkillDefMin skillDefinition, String userId, SkillDate skillDate, boolean requestedSkillCompleted, boolean isMotivationalSkill) {
        // Queue synchronization even for disabled imports. The worker orders deferral
        // with activation after source commit, without taking destination locks here.
        List<Integer> importedSkillIds = skillDefRepo.findSkillDefIdsByCopiedFromIncludingDisabled(skillDefinition.id)
        if (importedSkillIds) {
            importedSkillIds.each { Integer importedSkillId ->
                taskSchedulerService.scheduleImportedSkillAchievement(userId, importedSkillId, skillDate, requestedSkillCompleted, isMotivationalSkill)
            }
        }
    }

    @Profile
    private void recordEvent(SkillDefMin skillDefinition, SkillDefMin requestedSkill, String userId, SkillDate skillDate) {
        try {
            userEventService.recordEvent(skillDefinition.projectId, skillDefinition.id, userId, skillDate.date)
        } catch (ConstraintViolationException | DataIntegrityViolationException failure) {
            Throwable cause = failure instanceof ConstraintViolationException ? failure : failure.cause
            if (cause instanceof ConstraintViolationException && cause.constraintName == 'fk_user_events_skill_id') {
                throw skillNotFound(userId, requestedSkill.projectId, requestedSkill.skillId)
            }
            throw failure
        }
    }

    @Profile
    private void lockTransaction(String userId, String projectId) {
        log.debug("locking user-project [{}-{}]", userId, projectId)
        lockingService.lockForLearnerProgress(userId)
        lockingService.lockForSkillReporting(userId, projectId)
    }

    @Profile
    private AppliedCheckRes checkIfSkillApplied(String userId, long numExistingSkills, Date incomingSkillDate, SkillDefMin skillDefinition, boolean allowRepeatPerformance) {
        AppliedCheckRes res = new AppliedCheckRes()
        if (!allowRepeatPerformance && hasReachedMaxPoints(numExistingSkills, skillDefinition)) {
            res.skillApplied = false
            res.explanation = "This skill reached its maximum points"
            return res
        }

        TimeWindowHelper.TimeWindowRes timeWindowRes = timeWindowHelper.checkTimeWindow(skillDefinition, userId, incomingSkillDate)
        if (timeWindowRes.isFull()) {
            res.skillApplied = false
            res.explanation = timeWindowRes.msg
            return res
        }

        CheckDependenciesHelper.DependencyCheckRes dependencyCheckRes = checkDependenciesHelper.check(userId, skillDefinition.projectId, skillDefinition.skillId)
        if (dependencyCheckRes.hasNotAchievedDependents) {
            res.skillApplied = false
            res.explanation = dependencyCheckRes.msg
            return res
        }

        if (skillDefinition.groupId && (!Boolean.valueOf(skillDefinition.enabled) || !skillsGroupAdminService.isParentSkillsGroupEnabled(skillDefinition.projectId, skillDefinition.groupId))) {
            res.skillApplied = false
            res.explanation = "This skill belongs to a Skill Group that is not yet enabled"
            return res
        }
        return  res
    }

    @Profile
    private void savePerformedSkill(UserPerformedSkill performedSkill, SkillDefMin requestedSkill) {
        try {
            // The insert's FK check already takes the skill lock for ordinary awards.
            performedSkillRepository.save(performedSkill)
        } catch (DataIntegrityViolationException failure) {
            Throwable cause = failure.cause
            if (cause instanceof ConstraintViolationException && cause.constraintName in [
                    'fk_user_performed_skill_skill_ref_id', 'fk_user_performed_skill_proj_id_skill_id']) {
                throw skillNotFound(performedSkill.userId, requestedSkill.projectId, requestedSkill.skillId)
            }
            throw failure
        }
        log.debug("Saved skill [{}]", performedSkill)
    }

    @Profile
    private Long getNumExistingSkills(String userId, String projectId, String skillId) {
        Long numExistingSkills = performedSkillRepository.countByUserIdAndProjectIdAndSkillId(userId, projectId, skillId)
        return numExistingSkills ?: 0l // account for null
    }

    @Profile
    private SkillDefMin getSkillDef(String userId, String projectId, String skillId) {
        SkillDefMin skillDefinition = skillEventsSupportRepo.findByProjectIdAndSkillIdAndType(projectId, skillId, SkillDef.ContainerType.Skill)
        if (!skillDefinition) {
            throw skillNotFound(userId, projectId, skillId)
        }
        return skillDefinition
    }

    private SkillException skillNotFound(String userId, String projectId, String skillId,
                                         String message = "Failed to report skill event because skill definition does not exist.") {
        return new SkillExceptionBuilder()
                .msg(message)
                .logLevel(SkillException.SkillExceptionLogLevel.WARN)
                .printStackTrace(false)
                .doNotRetry(true)
                .errorCode(ErrorCode.SkillNotFound)
                .projectId(projectId).skillId(skillId).userId(userId).build()
    }

    @Profile
    SkillDefMin resolveReportingSkill(SkillDefMin skill) {
        return reportingSkillResolver.resolve(skill)
    }

    @Transactional(readOnly = true)
    String getApprovalReportingProjectId(String userId, String projectId, String skillId) {
        SkillDefMin requestedSkill = getSkillDef(userId, projectId, skillId)
        return resolveApprovalReportingSkill(userId, requestedSkill).projectId
    }

    @Transactional(readOnly = true)
    SkillDefMin findApprovalAttachmentDestination(String userId, String projectId, String skillId) {
        SkillDefMin requestedSkill = skillEventsSupportRepo.findByProjectIdAndSkillIdAndType(projectId, skillId, SkillDef.ContainerType.Skill)
        if (requestedSkill?.copiedFrom != null && requestedSkill.selfReportingType == SkillDef.SelfReportingType.Approval) {
            return resolveApprovalReportingSkill(userId, requestedSkill)
        }
        return null
    }

    private SkillDefMin resolveApprovalReportingSkill(String userId, SkillDefMin requestedSkill) {
        String projectId = requestedSkill.projectId
        String skillId = requestedSkill.skillId
        SkillsValidator.isTrue(requestedSkill.enabled == null || Boolean.valueOf(requestedSkill.enabled),
                'Cannot validate justification for a disabled skill', projectId, skillId)
        SkillsValidator.isTrue(requestedSkill.selfReportingType == SkillDef.SelfReportingType.Approval,
                'The skill must be configured for approval', projectId, skillId)
        SkillDefMin reportingSkill = resolveReportingSkill(requestedSkill)
        if (!reportingSkill) {
            throw skillNotFound(userId, projectId, skillId, 'Failed to validate justification because the source skill does not exist.')
        }
        SkillsValidator.isTrue(reportingSkill.selfReportingType == SkillDef.SelfReportingType.Approval,
                'The source skill must be configured for approval', projectId, skillId)
        return reportingSkill
    }

    private boolean hasReachedMaxPoints(long numSkills, SkillDefMin skillDefinition) {
        return numSkills * skillDefinition.pointIncrement >= skillDefinition.totalPoints
    }
}
