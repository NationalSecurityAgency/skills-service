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

import groovy.util.logging.Slf4j
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Lazy
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import skills.UIConfigProperties
import skills.auth.UserAuthService
import skills.controller.result.model.ExpiredSkillRes
import skills.controller.result.model.TableResult
import skills.notify.Notifier
import skills.services.FeatureService
import skills.services.LockingService
import skills.services.SkillEventAdminService
import skills.services.attributes.ExpirationAttrs
import skills.services.attributes.SkillAttributeService
import skills.storage.model.Notification
import skills.storage.model.SkillAttributesDef
import skills.storage.model.SkillDefMin
import skills.storage.model.UserAchievement
import skills.storage.model.auth.RoleName
import skills.storage.model.auth.UserRole
import skills.storage.repos.*
import skills.tasks.config.TaskConfig

import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

import static java.time.temporal.TemporalAdjusters.lastDayOfMonth
import static skills.storage.model.SkillAttributesDef.SkillAttributesType.AchievementExpiration

@Service
@Slf4j
class UserAchievementExpirationService {

    static final String EXPIRATION_WARNING_NOTIFICATION_SENT = "EXPIRATION_WARNING_NOTIFICATION_SENT"

    @Autowired
    SkillAttributesDefRepo skillAttributesDefRepo

    @Autowired
    SkillAttributeService skillAttributeService

    @Autowired
    SkillEventAdminService skillEventAdminService

    @Autowired
    LockingService lockingService

    @Autowired
    PlatformTransactionManager transactionManager

    @Autowired
    InviteOnlyProjectService inviteOnlyProjectService

    @Autowired
    @Lazy
    UserAuthService userAuthService

    @Autowired
    @Lazy
    UserCommunityService userCommunityService

    @Autowired
    UserRoleRepo userRoleRepo

    @Autowired
    ExpiredUserAchievementRepo expiredUserAchievementRepo

    @Autowired
    UserAchievedLevelRepo userAchievementRepo

    @Autowired
    UserPerformedSkillRepo userPerformedSkillRepo

    @Autowired
    SkillDefRepo skillDefRepo

    @Autowired
    TaskConfig taskConfig

    @Autowired
    FeatureService featureService

    @Autowired
    Notifier notifier

    @Autowired
    UIConfigProperties uiConfigProperties

    @Value('#{"${skills.config.dailySkillExpirationNotificationThreshold:0.1}"}')
    Double dailySkillExpirationNotificationThreshold = 0.1

    TableResult findAllExpiredAchievements(String projectId, String userId, String skillName, PageRequest pageRequest) {
        Page<ExpiredSkillRes> results = expiredUserAchievementRepo.findAllExpiredAchievements(projectId, userId, skillName, pageRequest)
        def totalExpirations = results.getTotalElements()
        def data = results.getContent();
        return new TableResult(data: data, count: data.size(), totalCount: totalExpirations)
    }

    @Transactional(readOnly = true)
    List<SkillAttributesDef> getSkillAttributesForExpirationCheck() {
        return skillAttributesDefRepo.findAllByType(AchievementExpiration)
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    void checkAndExpireIfNecessary(SkillAttributesDef skillAttributesDef) {
        LocalDateTime now = LocalDateTime.now()
        ExpirationAttrs expirationAttrs = skillAttributeService.convertAttrs(skillAttributesDef, ExpirationAttrs)
        log.info("Checking expiration for skill: ${skillAttributesDef.skillRefId}, expiration attributes: ${expirationAttrs}")
        if (expirationAttrs.expirationType == ExpirationAttrs.YEARLY || expirationAttrs.expirationType == ExpirationAttrs.MONTHLY) {
            LocalDateTime nextExpirationDate = expirationAttrs.nextExpirationDate.toLocalDateTime()
            if (nextExpirationDate.isBefore(now)) {
                expireCalendarCycle(skillAttributesDef, expirationAttrs)
            }
        } else if (expirationAttrs.expirationType == ExpirationAttrs.DAILY) {
            LocalDateTime achievedOnOlderThan = now.minusDays(expirationAttrs.every)
            if (!expireDailyAchievements(skillAttributesDef, expirationAttrs, achievedOnOlderThan.toDate())) {
                return
            }

            // notify users about expiring achievements
            if (expirationAttrs.emailNotificationsEnabled && featureService.isEmailServiceFeatureEnabled()) {
                // For daily expiration, find achievements that will expire within N days
                int days = calculateNotificationDays(expirationAttrs.every)
                LocalDateTime expirationThreshold = achievedOnOlderThan.plusDays(days)
                List<UserAchievement> achievementsThatWillExpire = expiredUserAchievementRepo.findUserAchievementsBySkillRefIdWithMostRecentUserPerformedSkillBefore(
                    skillAttributesDef.skillRefId, expirationThreshold.toDate()
                )
                log.info("Sending warning emails for [${achievementsThatWillExpire.size()}] achievements for skill: ${skillAttributesDef.skillRefId}")
                TransactionTemplate learnerTransaction = newTransaction()
                for (UserAchievement candidate : achievementsThatWillExpire) {
                    boolean stillCurrent = learnerTransaction.execute {
                        Integer skillRefId = skillAttributesDef.skillRefId
                        // Project ID changes take this lock too. Hold it through enqueueing so
                        // the reporting lock, access check, and email all use the same project.
                        lockingService.lockEventCompaction()
                        SkillDefRepo.SkillProjectAndSubjectIdsAndNames skill = skillDefRepo.getSkillProjectAndSubjectIdsAndNamesBySkillRefId(skillRefId)
                        if (skill == null) {
                            return false
                        }
                        lockingService.lockForLearnerProgress(candidate.userId)
                        lockingService.lockForSkillReporting(candidate.userId, skill.projectId)
                        lockingService.lockForSkillExpirationOrDeletion(skillRefId)
                        SkillAttributesDef current = skillAttributesDefRepo.findAndLockById(skillAttributesDef.id)
                        if (current == null || skillAttributeService.convertAttrs(current, ExpirationAttrs) != expirationAttrs) {
                            return false
                        }
                        UserAchievement achievement = userAchievementRepo.findById(candidate.id).orElse(null)
                        Date latestPerformedOn = userPerformedSkillRepo.findLatestPerformedOn(skillRefId, candidate.userId).orElse(null)
                        if (!achievement || achievement.expirationNotificationState == EXPIRATION_WARNING_NOTIFICATION_SENT ||
                                !latestPerformedOn?.before(expirationThreshold.toDate()) || latestPerformedOn.before(achievedOnOlderThan.toDate()) ||
                                !isUserStillPermitted(skill.projectId, candidate.userId)) {
                            return true
                        }
                        String publicUrl = featureService.getPublicUrl()
                        LocalDateTime retentionDeadline = LocalDateTime.ofInstant((latestPerformedOn + expirationAttrs.every).toInstant(), ZoneId.systemDefault())
                        Notifier.NotificationRequest request = new Notifier.NotificationRequest(
                                userIds: [achievement.userId],
                                type: Notification.Type.SkillDailyExpirationWarning.toString(),
                                keyValParams: [
                                        skillName           : skill.skillName,
                                        projectName         : skill.projectName,
                                        retentionDeadline   : formatWithOrdinal(retentionDeadline),
                                        skillTrainingUrl    : buildSkillTrainingUrl(publicUrl, skill),
                                        contactProjectUrl   : "${publicUrl}progress-and-rankings/projects/${skill.projectId}?openContact=true",
                                        communityHeaderDescriptor: uiConfigProperties.ui.defaultCommunityDescriptor
                                ]
                        )
                        log.info("Sending daily skill expiration warning to user [${achievement.userId}] for skill [${achievement.skillId}] - expiring on [${retentionDeadline.format(DateTimeFormatter.ISO_DATE)}]")
                        notifier.sendNotification(request)

                        achievement.expirationNotificationState = EXPIRATION_WARNING_NOTIFICATION_SENT
                        userAchievementRepo.save(achievement)
                        return true
                    }
                    if (!stillCurrent) {
                        return
                    }
                }
            }
        } else if (expirationAttrs.expirationType != ExpirationAttrs.NEVER) {
            log.error("Unexpected expirationType [${expirationAttrs?.expirationType}] - ${expirationAttrs}")
        }
    }

    private void expireCalendarCycle(SkillAttributesDef skillAttributesDef, ExpirationAttrs expectedAttrs) {
        Integer attributesId = skillAttributesDef.id
        Integer skillRefId = skillAttributesDef.skillRefId
        TransactionTemplate transaction = newTransaction()
        ExpirationAttrs cycle = transaction.execute {
            lockingService.lockForSkillExpirationOrDeletion(skillRefId)
            SkillAttributesDef current = skillAttributesDefRepo.findAndLockById(attributesId)
            if (current == null) {
                return null
            }
            ExpirationAttrs attrs = skillAttributeService.convertAttrs(current, ExpirationAttrs)
            if (attrs != expectedAttrs) {
                return null
            }
            // Persist the first run's cutoff before expiring anyone. Retries use the
            // same cutoff even if they run later or the service restarts.
            if (attrs.calendarCycleCutoff == null) {
                attrs.calendarCycleCutoff = new Date()
                current.attributes = skillAttributeService.mapper.writeValueAsString(attrs)
            }
            return attrs
        }
        if (cycle == null) {
            return
        }
        boolean sendEmails = cycle.emailNotificationsEnabled && featureService.isEmailServiceFeatureEnabled()
        for (String userId : expiredUserAchievementRepo.findUsersWithAchievementsOrEvents(skillRefId).sort()) {
            boolean stillCurrent = transaction.execute {
                // Resolve the project only after any in-flight project ID change commits.
                lockingService.lockEventCompaction()
                SkillDefMin skill = skillDefRepo.findSkillDefMinById(skillRefId)
                if (skill == null) {
                    return false
                }
                lockingService.lockForLearnerProgress(userId)
                lockingService.lockForSkillReporting(userId, skill.projectId)
                lockingService.lockForSkillExpirationOrDeletion(skillRefId)
                SkillAttributesDef current = skillAttributesDefRepo.findAndLockById(attributesId)
                if (current == null || skillAttributeService.convertAttrs(current, ExpirationAttrs) != cycle) {
                    return false
                }
                // Calendar expiration is all-or-nothing per learner. Keep all credit if a
                // new event, achievement, or quiz pass was recorded since the cycle began.
                // Use recorded timestamps so backdated reports still count as new credit.
                if (!expiredUserAchievementRepo.hasCalendarCreditSince(skillRefId, userId, cycle.calendarCycleCutoff)) {
                    expiredUserAchievementRepo.expireAchievementsForSkillAndUser(skillRefId, userId)
                    boolean removedEvents = skillEventAdminService.deleteAllSkillEventsForSkillAndUser(skillRefId, userId)
                    // Preserve notifications for partial credit. Queue them with deletion so a
                    // retry finds no events left to remove and cannot queue a duplicate.
                    if (removedEvents && sendEmails) {
                        SkillDefRepo.SkillProjectAndSubjectIdsAndNames notificationSkill = skillDefRepo.getSkillProjectAndSubjectIdsAndNamesBySkillRefId(skillRefId)
                        if (notificationSkill != null && isUserStillPermitted(notificationSkill.projectId, userId)) {
                            notifyCalendarExpiration(notificationSkill, userId, cycle)
                        }
                    }
                }
                return true
            }
            if (!stillCurrent) {
                return
            }
        }
        transaction.executeWithoutResult {
            lockingService.lockForSkillExpirationOrDeletion(skillRefId)
            SkillAttributesDef current = skillAttributesDefRepo.findAndLockById(attributesId)
            if (current == null) {
                return
            }
            ExpirationAttrs attrs = skillAttributeService.convertAttrs(current, ExpirationAttrs)
            if (attrs == cycle) {
                attrs.nextExpirationDate = getNextExpirationDate(attrs)?.toDate()
                attrs.calendarCycleCutoff = null
                current.attributes = skillAttributeService.mapper.writeValueAsString(attrs)
                log.info("Expired achievements for skill: ${skillRefId}, next expiration date: ${attrs.nextExpirationDate}")
            }
        }
    }

    private void notifyCalendarExpiration(SkillDefRepo.SkillProjectAndSubjectIdsAndNames skill, String userId, ExpirationAttrs cycle) {
        String publicUrl = featureService.getPublicUrl()
        notifier.sendNotification(new Notifier.NotificationRequest(
                userIds: [userId],
                type: Notification.Type.SkillExpiration.toString(),
                keyValParams: [
                        skillName                 : skill.skillName,
                        projectName               : skill.projectName,
                        expirationType            : cycle.expirationType,
                        expirationDate            : formatWithOrdinal(cycle.nextExpirationDate.toLocalDateTime()),
                        skillTrainingUrl          : buildSkillTrainingUrl(publicUrl, skill),
                        contactProjectUrl         : "${publicUrl}progress-and-rankings/projects/${skill.projectId}?openContact=true",
                        communityHeaderDescriptor : uiConfigProperties.ui.defaultCommunityDescriptor
                ]
        ))
    }

    private TransactionTemplate newTransaction() {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager)
        transaction.propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
        return transaction
    }

    private boolean expireDailyAchievements(SkillAttributesDef settings, ExpirationAttrs expectedAttrs, Date expirationDate) {
        Integer skillRefId = settings.skillRefId
        // find any UserAchievement's for this skill where the most recent associated UserPerformedSkill.performedOn is older than the expiration date
        List<UserAchievement> expiredUserAchievements = expiredUserAchievementRepo.findUserAchievementsBySkillRefIdWithMostRecentUserPerformedSkillBefore(skillRefId, expirationDate)

        log.info("Expiring [${expiredUserAchievements.size()}] achievements for skill: ${skillRefId}, expiration date: ${expirationDate}")
        TransactionTemplate learnerTransaction = newTransaction()
        for (UserAchievement ua : expiredUserAchievements.sort { it.userId }) {
            boolean stillCurrent = learnerTransaction.execute {
                lockingService.lockEventCompaction()
                SkillDefMin skill = skillDefRepo.findSkillDefMinById(skillRefId)
                if (skill == null) {
                    return false
                }
                lockingService.lockForLearnerProgress(ua.userId)
                lockingService.lockForSkillReporting(ua.userId, skill.projectId)
                lockingService.lockForSkillExpirationOrDeletion(skillRefId)
                SkillAttributesDef current = skillAttributesDefRepo.findAndLockById(settings.id)
                if (current == null || skillAttributeService.convertAttrs(current, ExpirationAttrs) != expectedAttrs) {
                    return false
                }
                // A report or a prior expiration may have changed this candidate while we waited.
                Date latestPerformedOn = userPerformedSkillRepo.findLatestPerformedOn(skillRefId, ua.userId).orElse(null)
                if (latestPerformedOn?.before(expirationDate) && expiredUserAchievementRepo.expireAchievementById(ua.id) > 0) {
                    skillEventAdminService.deleteAllSkillEventsForSkillAndUser(skillRefId, ua.userId)
                }
                return true
            }
            if (!stillCurrent) {
                return false
            }
        }
        return true
    }

    private LocalDateTime getNextExpirationDate(ExpirationAttrs expirationAttrs) {
        LocalDateTime nextExpirationDate
        LocalDateTime existingNextExpDate = expirationAttrs.nextExpirationDate.toLocalDateTime()
        if (expirationAttrs.expirationType == ExpirationAttrs.YEARLY) {
            nextExpirationDate = existingNextExpDate.plusYears(expirationAttrs.every)
        } else if (expirationAttrs.expirationType == ExpirationAttrs.MONTHLY) {
            nextExpirationDate = existingNextExpDate.plusMonths(expirationAttrs.every)
            if (expirationAttrs.monthlyDay == ExpirationAttrs.LAST_DAY_OF_MONTH) {
                nextExpirationDate = nextExpirationDate.with (lastDayOfMonth())
            }
        }
        nextExpirationDate
    }

    private int calculateNotificationDays(int daysBeforeExpiring) {
        int notificationDays = (int) Math.round(daysBeforeExpiring * dailySkillExpirationNotificationThreshold)
        return Math.max(1, Math.min(7, notificationDays))
    }

    private Boolean isUserStillPermitted(String projectId, String userId) {
        Boolean isInviteOnly = inviteOnlyProjectService.isInviteOnlyProject(projectId)
        if (isInviteOnly) {
            List<UserRole> userRoles = userRoleRepo.findAllByUserId(userId?.toLowerCase())
            boolean isAuthorized = userRoles.any { UserRole role ->
                role.roleName == RoleName.ROLE_SUPER_DUPER_USER ||
                        (projectId.equalsIgnoreCase(role.projectId) &&
                                role.roleName in [RoleName.ROLE_PRIVATE_PROJECT_USER, RoleName.ROLE_PROJECT_ADMIN, RoleName.ROLE_PROJECT_APPROVER])
            }
            if (!isAuthorized) {
                log.warn("User [${userId}] is not authorized to access private project [${projectId}]")
                return false
            }
        }

        Boolean isUserCommunityOnlyProject = userCommunityService.isUserCommunityOnlyProject(projectId)
        Boolean belongsToUserCommunity = userCommunityService.isUserCommunityMember(userId)
        if (isUserCommunityOnlyProject && !belongsToUserCommunity) {
            log.warn("User [${userId}] is not a member of the user community for project [${projectId}]")
            return false
        }
        return true
    }

    private static String buildSkillTrainingUrl(String publicUrl, SkillDefRepo.SkillProjectAndSubjectIdsAndNames skillInfo) {
        String baseUrl = "${publicUrl}progress-and-rankings/projects/${skillInfo.projectId}/subjects/${skillInfo.subjectId}"
        if (skillInfo.groupId) {
            return "${baseUrl}/groups/${skillInfo.groupId}/skills/${skillInfo.skillId}"
        } else {
            return "${baseUrl}/skills/${skillInfo.skillId}"
        }
    }

    static String formatWithOrdinal(LocalDateTime dateTime) {
        int day = dateTime.dayOfMonth
        String suffix
        if (day >= 11 && day <= 13) {
            suffix = "th"
        } else {
            switch (day % 10) {
                case 1: suffix = "st"; break
                case 2: suffix = "nd"; break
                case 3: suffix = "rd"; break
                default: suffix = "th"; break
            }
        }
        return dateTime.format(DateTimeFormatter.ofPattern("MMMM d'" + suffix + "', yyyy"))
    }

}
