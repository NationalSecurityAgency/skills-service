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
import groovy.json.JsonOutput
import groovy.util.logging.Slf4j
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Lazy
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageRequest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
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
import skills.storage.repos.ExpiredUserAchievementRepo.DailyExpirationRow

import java.sql.SQLException
import java.time.Clock
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

import static java.time.temporal.TemporalAdjusters.lastDayOfMonth
import static skills.storage.model.SkillAttributesDef.SkillAttributesType.AchievementExpiration

@Service
@Slf4j
class UserAchievementExpirationService {

    static final String EXPIRATION_WARNING_NOTIFICATION_SENT = "EXPIRATION_WARNING_NOTIFICATION_SENT"
    private static final int DISCOVERY_BATCH_SIZE = 100
    private static final String LOCK_NOT_AVAILABLE_SQL_STATE = '55P03'

    Clock clock = Clock.systemDefaultZone()

    private static class ExpirationCheck {
        SkillAttributesDef settings
        ExpirationAttrs attrs
        Date expireBefore
        Date warnBefore
    }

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
    JdbcTemplate jdbcTemplate

    @Value('${skills.config.skillExpirationLockTimeoutMillis:2000}')
    int lockTimeoutMillis

    @Value('${skills.config.dailySkillExpirationPageSize:500}')
    int dailyExpirationPageSize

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
    @Profile
    List<SkillAttributesDef> getSkillAttributesForExpirationCheck() {
        return withExpirationLockTimeoutLogging('load expiration settings', null, null) {
            skillAttributesDefRepo.findAllByType(AchievementExpiration)
        }
    }

    @Profile
    void checkAndExpireIfNecessary(SkillAttributesDef skillAttributesDef) {
        ExpirationCheck check = buildExpirationCheck(skillAttributesDef, LocalDateTime.now(clock))
        if (check == null) {
            return
        }
        if (check.expireBefore == null) {
            expireCalendarCycle(check.settings, check.attrs)
        } else {
            List<Closure> deferred = []
            scanDailyExpirations([check], false, deferred)
            retryDeferred(deferred)
        }
    }

    @Profile
    int checkAndExpireSkills(List<SkillAttributesDef> settings) {
        int skippedSkills = 0
        List<Closure> deferred = []
        LocalDateTime now = LocalDateTime.now(clock)
        for (List<SkillAttributesDef> batch : settings.collate(DISCOVERY_BATCH_SIZE)) {
            List<ExpirationCheck> daily = []
            for (SkillAttributesDef skill : batch) {
                ExpirationCheck check
                try {
                    check = buildExpirationCheck(skill, now)
                } catch (Exception ex) {
                    log.error("Unexpected error checking expiration settings - ${skill}", ex)
                    skippedSkills++
                    continue
                }
                if (check == null) {
                    continue
                }
                if (check.expireBefore != null) {
                    daily.add(check)
                    continue
                }

                skippedSkills += scanDailyExpirations(daily, true, deferred)
                daily.clear()
                try {
                    expireCalendarCycle(check.settings, check.attrs, deferred)
                } catch (Exception ex) {
                    if (isLockUnavailable(ex)) {
                        throw ex
                    }
                    log.error("Unexpected error expiring skill - ${check.settings}", ex)
                    skippedSkills++
                }
            }
            skippedSkills += scanDailyExpirations(daily, true, deferred)
        }
        retryDeferred(deferred)
        return skippedSkills
    }

    private ExpirationCheck buildExpirationCheck(SkillAttributesDef skillAttributesDef, LocalDateTime now) {
        ExpirationAttrs expirationAttrs = skillAttributeService.convertAttrs(skillAttributesDef, ExpirationAttrs)
        String expirationType = expirationAttrs.expirationType
        boolean calendarExpiration = expirationType == ExpirationAttrs.YEARLY || expirationType == ExpirationAttrs.MONTHLY
        boolean dailyExpiration = expirationType == ExpirationAttrs.DAILY
        if ((calendarExpiration || dailyExpiration) && (expirationAttrs.every == null || expirationAttrs.every <= 0)) {
            throw new IllegalArgumentException("${expirationType} expiration interval must be positive for skill [${skillAttributesDef.skillRefId}]")
        }

        ExpirationCheck check = new ExpirationCheck(settings: skillAttributesDef, attrs: expirationAttrs)
        if (calendarExpiration) {
            return expirationAttrs.nextExpirationDate.toLocalDateTime().isBefore(now) ? check : null
        } else if (dailyExpiration) {
            LocalDateTime achievedOnOlderThan = calculateDailyExpirationCutoff(expirationAttrs.every, now)
            check.expireBefore = achievedOnOlderThan.toDate()
            if (expirationAttrs.emailNotificationsEnabled) {
                check.warnBefore = achievedOnOlderThan.plusDays(calculateNotificationDays(expirationAttrs.every)).toDate()
            }
            return check
        } else if (expirationType != ExpirationAttrs.NEVER) {
            log.error("Unexpected expirationType [${expirationType}] - ${expirationAttrs}")
        }
        return null
    }

    @Profile
    private int scanDailyExpirations(List<ExpirationCheck> checks, boolean continueOnSkillError, List<Closure> deferred) {
        if (!checks) {
            return 0
        }

        boolean sendWarnings = checks.any { ExpirationCheck check -> check.warnBefore != null } && featureService.isEmailServiceFeatureEnabled()
        Map<Integer, ExpirationCheck> activeChecks = checks.collectEntries { ExpirationCheck check -> [(check.settings.id): check] }
        int pageSize = Math.max(1, dailyExpirationPageSize)
        // Don't chase new achievements indefinitely while a run is processing pages.
        Integer lastAchievementId = withExpirationLockTimeoutLogging('find the last achievement for daily discovery', null, null) {
            expiredUserAchievementRepo.findLatestAchievementId()
        }
        Integer afterAchievementId = 0
        Integer afterSettingsId = 0
        int skippedSkills = 0
        while (activeChecks) {
            String windows = JsonOutput.toJson(activeChecks.values().collect { ExpirationCheck check ->
                [settings_id: check.settings.id, skill_ref_id: check.settings.skillRefId, expire_before: check.expireBefore.toLocalDateTime().toString(),
                 warn_before: sendWarnings ? check.warnBefore?.toLocalDateTime()?.toString() : null]
            })
            List<DailyExpirationRow> page = readDailyExpirationPage(windows, afterAchievementId, afterSettingsId, lastAchievementId, pageSize)
            if (!page) {
                break
            }
            // Advance past every scanned row, including ones that need no write.
            afterAchievementId = page.last().achievementId
            afterSettingsId = page.last().settingsId
            Map<Integer, List<DailyExpirationRow>> candidates = page.findAll { DailyExpirationRow row -> row.expired || row.warn }
                    .groupBy { DailyExpirationRow row -> row.settingsId }
            for (ExpirationCheck check : checks) {
                Integer settingsId = check.settings.id
                List<DailyExpirationRow> rows = candidates[settingsId]
                if (!rows) {
                    continue
                }
                rows.sort { DailyExpirationRow row -> row.userId }
                try {
                    if (!expireDailyAchievements(check, rows.findAll { DailyExpirationRow row -> row.expired }, deferred) ||
                            !warnDailyAchievements(check, rows.findAll { DailyExpirationRow row -> row.warn }, deferred)) {
                        activeChecks.remove(settingsId)
                    }
                } catch (Exception ex) {
                    if (!continueOnSkillError || isLockUnavailable(ex)) {
                        throw ex
                    }
                    log.error("Unexpected error expiring skill - ${check.settings}", ex)
                    skippedSkills++
                    activeChecks.remove(settingsId)
                }
            }
            if (page.size() < pageSize) {
                break
            }
        }
        return skippedSkills
    }

    @Profile
    private List<DailyExpirationRow> readDailyExpirationPage(String windows, Integer afterAchievementId, Integer afterSettingsId,
                                                               Integer lastAchievementId, int pageSize) {
        return withExpirationLockTimeoutLogging('read daily discovery page', null, null) {
            expiredUserAchievementRepo.scanDailyExpirationPage(windows, EXPIRATION_WARNING_NOTIFICATION_SENT,
                    afterAchievementId, afterSettingsId, lastAchievementId, pageSize)
        }
    }

    @Profile
    private boolean warnDailyAchievements(ExpirationCheck check, List<DailyExpirationRow> candidates, List<Closure> deferred) {
        Integer skillRefId = check.settings.skillRefId
        TransactionTemplate transaction = newTransaction()
        for (DailyExpirationRow row : candidates) {
            DailyExpirationRow candidate = row
            boolean stillCurrent = executeExpirationTransaction(transaction, 'send daily expiration warning', skillRefId, candidate.userId, deferred) {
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
                SkillAttributesDef current = skillAttributesDefRepo.findAndLockById(check.settings.id)
                if (current == null || skillAttributeService.convertAttrs(current, ExpirationAttrs) != check.attrs) {
                    return false
                }
                UserAchievement achievement = userAchievementRepo.findById(candidate.achievementId).orElse(null)
                if (!achievement || achievement.expirationNotificationState == EXPIRATION_WARNING_NOTIFICATION_SENT) {
                    return true
                }
                Date latestPerformedOn = userPerformedSkillRepo.findLatestPerformedOn(skillRefId, candidate.userId).orElse(null)
                if (!latestPerformedOn?.before(check.warnBefore) || latestPerformedOn.before(check.expireBefore) ||
                        !isUserStillPermitted(skill.projectId, candidate.userId)) {
                    return true
                }
                String publicUrl = featureService.getPublicUrl()
                LocalDateTime retentionDeadline = LocalDateTime.ofInstant((latestPerformedOn + check.attrs.every).toInstant(), ZoneId.systemDefault())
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
                return false
            }
        }
        return true
    }

    @Profile
    private void expireCalendarCycle(SkillAttributesDef skillAttributesDef, ExpirationAttrs expectedAttrs, List<Closure> deferred = null) {
        Integer attributesId = skillAttributesDef.id
        Integer skillRefId = skillAttributesDef.skillRefId
        // Validate the recurrence before saving a cutoff or committing any learner revocations.
        calculateNextCalendarExpirationDate(expectedAttrs, LocalDateTime.now(clock))
        TransactionTemplate transaction = newTransaction()
        ExpirationAttrs cycle
        try {
            cycle = startCalendarCycle(transaction, skillRefId, attributesId, expectedAttrs)
        } catch (Exception ex) {
            if (deferred == null || !isLockUnavailable(ex)) {
                throw ex
            }
            // Starting the cycle did not commit, so retry the entire cycle after the sweep.
            deferred.add { expireCalendarCycle(skillAttributesDef, expectedAttrs) }
            return
        }
        if (cycle == null) {
            return
        }
        boolean sendEmails = cycle.emailNotificationsEnabled && featureService.isEmailServiceFeatureEnabled()
        List<Closure> failedLearners = []
        for (String userId : findCalendarExpirationLearners(skillRefId).sort()) {
            try {
                if (!expireCalendarLearner(transaction, skillRefId, attributesId, userId, cycle, sendEmails)) {
                    return
                }
            } catch (Exception ex) {
                if (!isLockUnavailable(ex)) {
                    log.warn("Calendar expiration failed for skill [${skillRefId}] and learner [${userId}]; will retry after the sweep", ex)
                }
                String failedUserId = userId
                failedLearners.add { expireCalendarLearner(transaction, skillRefId, attributesId, failedUserId, cycle, sendEmails) }
            }
        }
        if (!failedLearners) {
            finishCalendarCycle(transaction, skillRefId, attributesId, cycle, deferred)
            return
        }

        Closure retryAndFinish = {
            // Failed transactions leave the learner's credit available for rediscovery.
            // Keep the persisted cutoff and due date until every retry succeeds.
            retryDeferred(failedLearners)
            finishCalendarCycle(transaction, skillRefId, attributesId, cycle, null)
        }
        if (deferred == null) {
            retryAndFinish.call()
        } else {
            deferred.add(retryAndFinish)
        }
    }

    private ExpirationAttrs startCalendarCycle(TransactionTemplate transaction, Integer skillRefId, Integer attributesId, ExpirationAttrs expectedAttrs) {
        return executeExpirationTransaction(transaction, 'start calendar expiration cycle', skillRefId, null) {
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
                attrs.calendarCycleCutoff = Date.from(clock.instant())
                current.attributes = skillAttributeService.mapper.writeValueAsString(attrs)
            }
            return attrs
        }
    }

    private void finishCalendarCycle(TransactionTemplate transaction, Integer skillRefId, Integer attributesId, ExpirationAttrs cycle,
                                      List<Closure> deferred) {
        executeExpirationTransaction(transaction, 'finish calendar expiration cycle', skillRefId, null, deferred) {
            lockingService.lockForSkillExpirationOrDeletion(skillRefId)
            SkillAttributesDef current = skillAttributesDefRepo.findAndLockById(attributesId)
            if (current == null) {
                return false
            }
            ExpirationAttrs attrs = skillAttributeService.convertAttrs(current, ExpirationAttrs)
            if (attrs == cycle) {
                // Learner processing or a deferred retry may have crossed a recurrence boundary.
                attrs.nextExpirationDate = calculateNextCalendarExpirationDate(attrs, LocalDateTime.now(clock))
                attrs.calendarCycleCutoff = null
                current.attributes = skillAttributeService.mapper.writeValueAsString(attrs)
                log.info("Expired achievements for skill: ${skillRefId}, next expiration date: ${attrs.nextExpirationDate}")
            }
            return true
        }
    }

    @Profile
    private List<String> findCalendarExpirationLearners(Integer skillRefId) {
        return withExpirationLockTimeoutLogging('discover calendar expiration learners', skillRefId, null) {
            expiredUserAchievementRepo.findUsersWithAchievementsOrEvents(skillRefId)
        }
    }

    @Profile
    private boolean expireCalendarLearner(TransactionTemplate transaction, Integer skillRefId, Integer attributesId,
                                          String userId, ExpirationAttrs cycle, boolean sendEmails) {
        return executeExpirationTransaction(transaction, 'expire calendar learner', skillRefId, userId) {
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

    private static void retryDeferred(List<Closure> deferred) {
        Exception failure = null
        for (Closure retry : deferred) {
            try {
                retry.call()
            } catch (Exception ex) {
                if (failure == null) {
                    failure = ex
                } else {
                    failure.addSuppressed(ex)
                }
            }
        }
        if (failure != null) {
            throw failure
        }
    }

    private boolean executeExpirationTransaction(TransactionTemplate transaction, String phase, Integer skillRefId,
                                                 String userId, List<Closure> deferred, Closure<Boolean> work) {
        try {
            return executeExpirationTransaction(transaction, phase, skillRefId, userId, work)
        } catch (Exception ex) {
            boolean lockUnavailable = isLockUnavailable(ex)
            if (deferred == null || (userId == null && !lockUnavailable)) {
                throw ex
            }
            // The candidate transaction has rolled back; retry it after the sweep.
            if (!lockUnavailable) {
                log.warn("Failed to ${phase} for skill [${skillRefId}] and learner [${userId}]; will retry after the sweep", ex)
            }
            deferred.add { executeExpirationTransaction(transaction, phase, skillRefId, userId, work) }
            return true
        }
    }

    private <T> T executeExpirationTransaction(TransactionTemplate transaction, String phase, Integer skillRefId,
                                                String userId, Closure<T> work) {
        return withExpirationLockTimeoutLogging(phase, skillRefId, userId) {
            transaction.execute {
                setExpirationLockTimeout()
                return work.call()
            }
        }
    }

    <T> T withExpirationLockTimeoutLogging(String phase, Integer skillRefId, String userId, Closure<T> work) {
        try {
            return work.call()
        } catch (Exception ex) {
            if (isLockUnavailable(ex)) {
                log.warn('Skill expiration encountered a database lock timeout: phase=[{}], skillRefId=[{}], userId=[{}]',
                        phase, skillRefId, userId)
            }
            throw ex
        }
    }

    void setExpirationLockTimeout() {
        // Only this transaction should use the timeout, even when its connection is returned to the pool.
        jdbcTemplate.queryForObject("select set_config('lock_timeout', ?, true)", String, "${Math.max(1, lockTimeoutMillis)}ms".toString())
    }

    static boolean isLockUnavailable(Throwable failure) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>())
        return containsLockTimeout(failure, visited)
    }

    private static boolean containsLockTimeout(Throwable failure, Set<Throwable> visited) {
        if (failure == null || !visited.add(failure)) {
            return false
        }
        if (failure instanceof SQLException && ((SQLException) failure).SQLState == LOCK_NOT_AVAILABLE_SQL_STATE) {
            return true
        }
        if (containsLockTimeout(failure.cause, visited)) {
            return true
        }
        for (Throwable suppressed : failure.suppressed) {
            if (containsLockTimeout(suppressed, visited)) {
                return true
            }
        }
        return false
    }

    @Profile
    private boolean expireDailyAchievements(ExpirationCheck check, List<DailyExpirationRow> candidates, List<Closure> deferred) {
        Integer skillRefId = check.settings.skillRefId
        TransactionTemplate learnerTransaction = newTransaction()
        for (DailyExpirationRow row : candidates) {
            DailyExpirationRow candidate = row
            boolean stillCurrent = executeExpirationTransaction(learnerTransaction, 'expire daily learner', skillRefId, candidate.userId, deferred) {
                lockingService.lockEventCompaction()
                SkillDefMin skill = skillDefRepo.findSkillDefMinById(skillRefId)
                if (skill == null) {
                    return false
                }
                lockingService.lockForLearnerProgress(candidate.userId)
                lockingService.lockForSkillReporting(candidate.userId, skill.projectId)
                lockingService.lockForSkillExpirationOrDeletion(skillRefId)
                SkillAttributesDef current = skillAttributesDefRepo.findAndLockById(check.settings.id)
                if (current == null || skillAttributeService.convertAttrs(current, ExpirationAttrs) != check.attrs) {
                    return false
                }
                // A report or a prior expiration may have changed this candidate while we waited.
                Date latestPerformedOn = userPerformedSkillRepo.findLatestPerformedOn(skillRefId, candidate.userId).orElse(null)
                if (latestPerformedOn?.before(check.expireBefore) && expiredUserAchievementRepo.expireAchievementById(candidate.achievementId) > 0) {
                    skillEventAdminService.deleteAllSkillEventsForSkillAndUser(skillRefId, candidate.userId)
                }
                return true
            }
            if (!stillCurrent) {
                return false
            }
        }
        return true
    }

    static LocalDateTime calculateDailyExpirationCutoff(int interval, LocalDateTime asOf) {
        LocalDateTime cutoff = asOf.minusDays(interval)
        // Discovery casts ISO local timestamps in PostgreSQL. Keep the year unsigned and
        // four digits, and check before converting to Date, which can lose the era.
        if (cutoff.year < 1 || cutoff.year > 9999) {
            throw new IllegalArgumentException('Expiration interval (every) places the daily cutoff outside the supported timestamp range.')
        }
        return cutoff
    }

    static Date calculateNextCalendarExpirationDate(ExpirationAttrs expirationAttrs, LocalDateTime asOf) {
        LocalDateTime dueDate = expirationAttrs.nextExpirationDate.toLocalDateTime()
        boolean monthly = expirationAttrs.expirationType == ExpirationAttrs.MONTHLY
        long intervalMonths = monthly ? expirationAttrs.every : expirationAttrs.every * 12L
        String monthlyDay = monthly ? expirationAttrs.monthlyDay : null

        YearMonth dueMonth = YearMonth.from(dueDate)
        long elapsedMonths = dueMonth.until(YearMonth.from(asOf), ChronoUnit.MONTHS)
        long intervals = Math.max(1L, Math.floorDiv(elapsedMonths, intervalMonths))
        long monthsToAdvance = intervals * intervalMonths
        LocalDateTime candidate = calendarBoundary(dueDate, monthsToAdvance, monthlyDay)
        // Keep the original interval anchor when checking the following boundary.
        if (!candidate.isAfter(asOf)) {
            candidate = calendarBoundary(dueDate, monthsToAdvance + intervalMonths, monthlyDay)
        }
        return Date.from(candidate.atZone(ZoneId.systemDefault()).toInstant())
    }

    private static LocalDateTime calendarBoundary(LocalDateTime dueDate, long monthsToAdvance, String monthlyDay) {
        LocalDateTime boundary = dueDate.plusMonths(monthsToAdvance)
        if (monthlyDay == ExpirationAttrs.LAST_DAY_OF_MONTH) {
            return boundary.with(lastDayOfMonth())
        }
        Integer configuredDay = monthlyDay?.isInteger() ? monthlyDay.toInteger() : null
        // A browser-local deadline can fall on a different day on the server. Preserve that stored day.
        if (configuredDay != null && configuredDay >= 1 && configuredDay <= 31 &&
                dueDate.dayOfMonth == Math.min(configuredDay, dueDate.toLocalDate().lengthOfMonth())) {
            return boundary.withDayOfMonth(Math.min(configuredDay, boundary.toLocalDate().lengthOfMonth()))
        }
        return boundary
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
