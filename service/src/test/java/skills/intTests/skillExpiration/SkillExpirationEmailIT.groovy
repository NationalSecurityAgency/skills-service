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
package skills.intTests.skillExpiration

import groovy.json.JsonOutput
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import skills.SpringBootApp
import skills.controller.exceptions.SkillException
import skills.intTests.inviteOnly.InviteOnlyBaseSpec
import skills.intTests.utils.EmailUtils
import skills.intTests.utils.SkillsFactory
import skills.intTests.utils.SkillsService
import skills.notify.EmailNotifier
import skills.services.admin.UserAchievementExpirationService
import skills.services.attributes.ExpirationAttrs
import skills.services.attributes.SkillAttributeService
import skills.settings.EmailSettingsService
import skills.storage.model.SkillAttributesDef
import skills.storage.model.UserAchievement
import skills.storage.model.UserAttrs
import skills.storage.repos.ExpiredUserAchievementRepo
import skills.storage.repos.ExpiredUserAchievementRepo.DailyExpirationRow
import skills.tasks.config.TaskConfig
import skills.tasks.executors.ExpireUserAchievementsTaskExecutor
import skills.utils.WaitFor
import spock.util.concurrent.PollingConditions

import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

import static skills.services.admin.UserAchievementExpirationService.getEXPIRATION_WARNING_NOTIFICATION_SENT

@SpringBootTest(properties = ['skills.config.expirationGracePeriod=0', 'skills.config.dailySkillExpirationPageSize=2'],
        webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT, classes = SpringBootApp)
class SkillExpirationEmailIT extends InviteOnlyBaseSpec {

    @Autowired
    UserAchievementExpirationService userAchievementExpirationService

    @Autowired
    ExpireUserAchievementsTaskExecutor expireUserAchievementsTaskExecutor

    @Autowired
    SkillAttributeService skillAttributeService

    @Autowired
    TaskConfig taskConfig

    @Autowired
    JdbcTemplate jdbcTemplate

    @Autowired
    EmailNotifier emailNotifier

    @Autowired
    ExpiredUserAchievementRepo expiredUserAchievementRepo

    def "daily discovery scans past an ineligible page and processes later pages across policies"() {
        Map project = SkillsFactory.createProject()
        Map shorterRetention = SkillsFactory.createSkill(1, 1, 1, 0, 1, 0, 100)
        Map longerRetention = SkillsFactory.createSkill(1, 1, 2, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(project, SkillsFactory.createSubject(), [shorterRetention, longerRetention])
        skillsService.saveSkillExpirationAttributes(project.projectId, shorterRetention.skillId,
                [expirationType: ExpirationAttrs.DAILY, every: 7, emailNotificationsEnabled: true])
        skillsService.saveSkillExpirationAttributes(project.projectId, longerRetention.skillId,
                [expirationType: ExpirationAttrs.DAILY, every: 30])
        List<String> users = getRandomUsers(6, true, ['skills@skills.org', DEFAULT_ROOT_USER_ID])
        List<String> storedUserIds = users.collect { String userId -> skillsService.getUsername(userId).toLowerCase(Locale.ROOT) }
        Date warningDate = new Date(System.currentTimeMillis() - TimeUnit.HOURS.toMillis(156))
        assert skillsService.addSkill(shorterRetention, users[0], new Date() - 1).body.skillApplied
        assert skillsService.addSkill(longerRetention, users[1], new Date() - 1).body.skillApplied
        assert skillsService.addSkill(shorterRetention, users[2], new Date() - 10).body.skillApplied
        assert skillsService.addSkill(longerRetention, users[3], new Date() - 10).body.skillApplied
        assert skillsService.addSkill(shorterRetention, users[4], warningDate).body.skillApplied
        assert skillsService.addSkill(longerRetention, users[5], new Date() - 35).body.skillApplied

        // The first page should be full even though none of its rows are actionable.
        LocalDateTime now = LocalDateTime.now()
        String windows = JsonOutput.toJson(userAchievementExpirationService.getSkillAttributesForExpirationCheck().collect { SkillAttributesDef settings ->
            int retentionDays = skillAttributeService.convertAttrs(settings, ExpirationAttrs).every
            [settings_id: settings.id, skill_ref_id: settings.skillRefId,
             expire_before: now.minusDays(retentionDays).toString(), warn_before: now.minusDays(retentionDays - 1).toString()]
        })
        List<DailyExpirationRow> firstPage = expiredUserAchievementRepo.scanDailyExpirationPage(windows,
                EXPIRATION_WARNING_NOTIFICATION_SENT, 0, 0, expiredUserAchievementRepo.findLatestAchievementId(), 2)
        assert firstPage*.userId == storedUserIds.take(2)
        assert firstPage.every { DailyExpirationRow row -> !row.expired && !row.warn }

        when:
        createRootSkillService().expireSkills()
        Map expired = skillsService.getExpiredSkills(project.projectId, '', '')
        assert WaitFor.wait { greenMail.getReceivedMessages().size() == 1 }

        then:
        expired.totalCount == 2
        expired.data.collectEntries { [(it.skillId): it.userId] } == [
                (shorterRetention.skillId): storedUserIds[2],
                (longerRetention.skillId): storedUserIds[5]
        ]
        [users[0], users[1], users[3], users[4]].every { String userId ->
            skillsService.getPerformedSkills(userId, project.projectId).totalCount == 1
        }
        EmailUtils.getEmails(greenMail)*.recipients == [[userAttrsRepo.findByUserIdIgnoreCase(storedUserIds[4]).email]]
    }

    def "removing a warning candidate does not interrupt daily warnings for other learners"() {
        Map project = SkillsFactory.createProject()
        Map skill = SkillsFactory.createSkill(1, 1, 1, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(project, SkillsFactory.createSubject(), [skill])
        skillsService.saveSkillExpirationAttributes(project.projectId, skill.skillId, [
                expirationType: ExpirationAttrs.DAILY, every: 47, emailNotificationsEnabled: true])
        List<String> users = getRandomUsers(2, true, ['skills@skills.org', DEFAULT_ROOT_USER_ID])
        users.each { String userId -> assert skillsService.addSkill(skill, userId, new Date() - 45).body.skillApplied }
        SkillAttributesDef attributes = userAchievementExpirationService.getSkillAttributesForExpirationCheck().first()
        ExecutorService callers = Executors.newFixedThreadPool(2)
        Future<Map> removal
        Future<?> warnings

        when:
        new TransactionTemplate(transactionManager).executeWithoutResult {
            lockingService.lockForSkillsCatalogFinalizationInit(project.projectId)
            int barrierPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
            PollingConditions conditions = new PollingConditions(timeout: 15)
            removal = callers.submit({ skillsService.removeUserFromProject(project.projectId, users[0]) } as Callable<Map>)
            conditions.eventually {
                assert jdbcTemplate.queryForObject('''select count(*) from pg_locks
                    where not granted and ? = any(pg_blocking_pids(pid))''', Integer, barrierPid) > 0
            }
            warnings = callers.submit({ userAchievementExpirationService.checkAndExpireIfNecessary(attributes) } as Runnable)
            conditions.eventually {
                assert jdbcTemplate.queryForObject('''select count(*) from pg_locks warning
                    where not warning.granted and exists (
                        select 1 from pg_locks removal where not removal.granted
                        and ? = any(pg_blocking_pids(removal.pid))
                        and removal.pid = any(pg_blocking_pids(warning.pid))
                    )''', Integer, barrierPid) > 0
            }
        }
        assert removal.get(20, TimeUnit.SECONDS).success
        warnings.get(20, TimeUnit.SECONDS)
        assert WaitFor.wait { greenMail.getReceivedMessages().size() == 1 }

        then:
        EmailUtils.getEmails(greenMail)*.recipients == [[userAttrsRepo.findByUserIdIgnoreCase(users[1]).email]]
        userAchievedRepo.findAllByUserIdAndSkillId(users[0], skill.skillId).empty
        userAchievedRepo.findAllByUserIdAndSkillId(users[1], skill.skillId).first().expirationNotificationState == EXPIRATION_WARNING_NOTIFICATION_SENT

        cleanup:
        callers?.shutdown()
        assert callers == null || callers.awaitTermination(30, TimeUnit.SECONDS)
    }

    def "send expiration warning email notifications for DAILY"() {
        Map settingRequest = [
                settingGroup : EmailSettingsService.settingsGroup,
                setting : EmailSettingsService.htmlHeader,
                value : 'For {{ community.descriptor }} Only'
        ]
        SkillsService rootSkillsService = createRootSkillService()
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextHeader
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.htmlFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)

        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(3, 1, 1, 100)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        String userId = getRandomUsers(1, true, ['skills@skills.org', DEFAULT_ROOT_USER_ID]).first()
        Date achievementDate = new Date() - 45 // 45 days ago

        // Configure skill expiration
        skillsService.saveSkillExpirationAttributes(proj.projectId, skills[0].skillId.toString(), [
                expirationType: ExpirationAttrs.DAILY,
                every: 47,
                emailNotificationsEnabled: true
        ])

        // Create user achievement
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId.toString()], userId, achievementDate)

        // Set expiration notification state to NONE
        UserAchievement achievement = userAchievedRepo.findAllByUserIdAndSkillId(userId, skills[0].skillId.toString())[0]
        achievement.expirationNotificationState = 'NONE'
        userAchievedRepo.save(achievement)

        UserAttrs userAttrs = userAttrsRepo.findByUserIdIgnoreCase(userId)

        LocalDateTime retentionDeadline = LocalDateTime.ofInstant((achievementDate + 47).toInstant(), ZoneId.systemDefault())

        when:
        expireUserAchievementsTaskExecutor.removeExpiredUserAchievements()
        ExpirationAttrs expirationAttrsAfter = skillAttributeService.getExpirationAttrs(proj.projectId, skills[0].skillId.toString())

        assert WaitFor.wait { greenMail.getReceivedMessages().size() == 1 }
        List<EmailUtils.EmailRes> emails = EmailUtils.getEmails(greenMail)

        Pattern plaintTextMatch = ~/(?s)For All Dragons Only.*Hello.*This is a reminder that your achievements for the skill ${skills[0].name} in project ${proj.name} is approaching its expiration deadline.*For All Dragons Only/

        Pattern h1 = ~/(?s)For All Dragons Only.*<h1>Action Required: Retain Your Skill Achievements<\/h1>.+?/
        Pattern p1 = ~/(?s)<p>This is a reminder that your achievements for the skill <strong>${skills[0].name}<\/strong> in project <strong>${proj.name}<\/strong> is approaching its expiration deadline.<\/p>.+?/
        Pattern p2 = ~/(?s)<p>You need to perform the skill activity again before the deadline to <strong>retain your achievements and points<\/strong>. If you don't take action by <strong>${UserAchievementExpirationService.formatWithOrdinal(retentionDeadline)}<\/strong>/
        Pattern p3 = ~/(?s)<p>Each training is managed by dedicated administrators who have specialized knowledge of that training. To reach them, <a href="http:\/\/localhost:\d+\/progress-and-rankings\/projects\/${proj.projectId}\?openContact=true">click here<\/a> to contact the training administrators.<\/p>.+?/

        then:
        emails.size() == 1
        emails[0].recipients == [userAttrs.email]
        emails[0].subj == "Skill Achievements Expiring Soon"
        plaintTextMatch.matcher(emails[0].plainText).find()
        h1.matcher(emails[0].html).find()
        p1.matcher(emails[0].html).find()
        p2.matcher(emails[0].html).find()
        p3.matcher(emails[0].html).find()

        // Verify notification state was updated
        UserAchievement updatedAchievement = userAchievedRepo.findAllByUserIdAndSkillId(userId, skills[0].skillId.toString())[0]
        updatedAchievement.expirationNotificationState == EXPIRATION_WARNING_NOTIFICATION_SENT

        // Verify expiration attributes were updated properly
        expirationAttrsAfter.nextExpirationDate == null // null for DAILY expiration type
        expirationAttrsAfter.expirationType == ExpirationAttrs.DAILY
        expirationAttrsAfter.every == 47
        expirationAttrsAfter.emailNotificationsEnabled == true
    }

    def "send expiration warning email notifications for user community protected project"() {
        Map settingRequest = [
                settingGroup : EmailSettingsService.settingsGroup,
                setting : EmailSettingsService.htmlHeader,
                value : 'For {{ community.descriptor }} Only'
        ]
        SkillsService rootSkillsService = createRootSkillService()
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextHeader
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.htmlFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)

        List<String> users = getRandomUsers(2, false, ['skills@skills.org', DEFAULT_ROOT_USER_ID])
        SkillsService divineDragonUser1SkillsService = createService(users.first())
        SkillsService divineDragonUser2SkillsService = createService(users.last())
        divineDragonUser1SkillsService.getPublicConfigs() // will create user_attrs entry
        divineDragonUser2SkillsService.getPublicConfigs() // will create user_attrs entry
        rootSkillsService.saveUserTag(divineDragonUser1SkillsService.userName, 'dragons', ['DivineDragon'])
        rootSkillsService.saveUserTag(divineDragonUser2SkillsService.userName, 'dragons', ['DivineDragon'])

        def proj = SkillsFactory.createProject()
        proj.enableProtectedUserCommunity = true
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(3, 1, 1, 100)

        divineDragonUser1SkillsService.createProject(proj)
        divineDragonUser1SkillsService.createSubject(subj)
        divineDragonUser1SkillsService.createSkills(skills)

        String userId = divineDragonUser1SkillsService.userName
        Date achievementDate = new Date() - 6 // 6 days ago

        // Configure skill expiration
        divineDragonUser1SkillsService.saveSkillExpirationAttributes(proj.projectId, skills[0].skillId.toString(), [
                expirationType: ExpirationAttrs.DAILY,
                every: 7,
                emailNotificationsEnabled: true
        ])

        // Create user achievement
        divineDragonUser1SkillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId.toString()], userId, achievementDate)

        // Set expiration notification state to NONE
        UserAchievement achievement = userAchievedRepo.findAllByUserIdAndSkillId(userId, skills[0].skillId.toString())[0]
        achievement.expirationNotificationState = 'NONE'
        userAchievedRepo.save(achievement)

        UserAttrs userAttrs = userAttrsRepo.findByUserIdIgnoreCase(userId)

        LocalDateTime retentionDeadline = LocalDateTime.ofInstant((achievementDate + 7).toInstant(), ZoneId.systemDefault())

        when:
        expireUserAchievementsTaskExecutor.removeExpiredUserAchievements()

        assert WaitFor.wait { greenMail.getReceivedMessages().size() == 1 }
        List<EmailUtils.EmailRes> emails = EmailUtils.getEmails(greenMail)

        Pattern plaintTextMatch = ~/(?s)For All Dragons Only.*Hello.*This is a reminder that your achievements for the skill ${skills[0].name} in project ${proj.name} is approaching its expiration deadline.*For All Dragons Only/

        Pattern h1 = ~/(?s)For All Dragons Only.*<h1>Action Required: Retain Your Skill Achievements<\/h1>.+?/
        Pattern p1 = ~/(?s)<p>This is a reminder that your achievements for the skill <strong>${skills[0].name}<\/strong> in project <strong>${proj.name}<\/strong> is approaching its expiration deadline.<\/p>.+?/
        Pattern p2 = ~/(?s)<p>You need to perform the skill activity again before the deadline to <strong>retain your achievements and points<\/strong>. If you don't take action by <strong>${UserAchievementExpirationService.formatWithOrdinal(retentionDeadline)}<\/strong>/

        then:
        emails.size() == 1
        emails[0].recipients == [userAttrs.email]
        emails[0].subj == "Skill Achievements Expiring Soon"
        plaintTextMatch.matcher(emails[0].plainText).find()
        h1.matcher(emails[0].html).find()
        p1.matcher(emails[0].html).find()
        p2.matcher(emails[0].html).find()

        // Verify notification state was updated
        UserAchievement updatedAchievement = userAchievedRepo.findAllByUserIdAndSkillId(userId, skills[0].skillId.toString())[0]
        updatedAchievement.expirationNotificationState == EXPIRATION_WARNING_NOTIFICATION_SENT
    }

    def "do not send expiration warning email notifications for user community protected project if user is not a member of the protected community any more"() {
        Map settingRequest = [
                settingGroup : EmailSettingsService.settingsGroup,
                setting : EmailSettingsService.htmlHeader,
                value : 'For {{ community.descriptor }} Only'
        ]
        SkillsService rootSkillsService = createRootSkillService()
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextHeader
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.htmlFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)

        List<String> users = getRandomUsers(2, false, ['skills@skills.org', DEFAULT_ROOT_USER_ID])
        SkillsService divineDragonUser1SkillsService = createService(users.first())
        SkillsService divineDragonUser2SkillsService = createService(users.last())
        divineDragonUser1SkillsService.getPublicConfigs() // will create user_attrs entry
        divineDragonUser2SkillsService.getPublicConfigs() // will create user_attrs entry
        rootSkillsService.saveUserTag(divineDragonUser1SkillsService.userName, 'dragons', ['DivineDragon'])
        rootSkillsService.saveUserTag(divineDragonUser2SkillsService.userName, 'dragons', ['DivineDragon'])

        def proj = SkillsFactory.createProject()
        proj.enableProtectedUserCommunity = true
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(3, 1, 1, 100)

        divineDragonUser1SkillsService.createProject(proj)
        divineDragonUser1SkillsService.createSubject(subj)
        divineDragonUser1SkillsService.createSkills(skills)

        String userId = divineDragonUser1SkillsService.userName
        Date achievementDate = new Date() - 6 // 6 days ago

        // Configure skill expiration
        divineDragonUser1SkillsService.saveSkillExpirationAttributes(proj.projectId, skills[0].skillId.toString(), [
                expirationType: ExpirationAttrs.DAILY,
                every: 7,
                emailNotificationsEnabled: true
        ])

        // Create user achievement
        divineDragonUser1SkillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId.toString()], userId, achievementDate)

        // Set expiration notification state to NONE
        UserAchievement achievement = userAchievedRepo.findAllByUserIdAndSkillId(userId, skills[0].skillId.toString())[0]
        achievement.expirationNotificationState = 'NONE'
        userAchievedRepo.save(achievement)

        jdbcTemplate.execute("delete from user_tags where user_id='${userId}' and key='dragons'")

        when:
        expireUserAchievementsTaskExecutor.removeExpiredUserAchievements()

        then:
        greenMail.getReceivedMessages().size() == 0
    }

    def "send skill expired email notifications for user community protected project"() {
        Map settingRequest = [
                settingGroup : EmailSettingsService.settingsGroup,
                setting : EmailSettingsService.htmlHeader,
                value : 'For {{ community.descriptor }} Only'
        ]
        SkillsService rootSkillsService = createRootSkillService()
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextHeader
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.htmlFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)


        List<String> users = getRandomUsers(2, false, ['skills@skills.org', DEFAULT_ROOT_USER_ID])
        SkillsService divineDragonUser1SkillsService = createService(users.first())
        SkillsService divineDragonUser2SkillsService = createService(users.last())
        divineDragonUser1SkillsService.getPublicConfigs() // will create user_attrs entry
        divineDragonUser2SkillsService.getPublicConfigs() // will create user_attrs entry
        rootSkillsService.saveUserTag(divineDragonUser1SkillsService.userName, 'dragons', ['DivineDragon'])
        rootSkillsService.saveUserTag(divineDragonUser2SkillsService.userName, 'dragons', ['DivineDragon'])

        def proj = SkillsFactory.createProject()
        proj.enableProtectedUserCommunity = true
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(3, 1, 1, 100)

        divineDragonUser1SkillsService.createProject(proj)
        divineDragonUser1SkillsService.createSubject(subj)
        divineDragonUser1SkillsService.createSkills(skills)

        String userId = divineDragonUser1SkillsService.userName
        Date achievementDate = new Date() - 10 // 10 days ago

        // Configure skill expiration
        LocalDateTime expirationDate = (new Date()-1).toLocalDateTime() // yesterday
        divineDragonUser1SkillsService.saveSkillExpirationAttributes(proj.projectId, skills[0].skillId.toString(), [
                expirationType: ExpirationAttrs.MONTHLY,
                every: 1,
                monthlyDay: expirationDate.dayOfMonth,
                nextExpirationDate: expirationDate.toDate(),
                emailNotificationsEnabled: true
        ])

        // Create user achievement
        divineDragonUser1SkillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId.toString()], userId, achievementDate)

        // Set expiration notification state to EXPIRATION_WARNING_NOTIFICATION_SENT
        UserAchievement achievement = userAchievedRepo.findAllByUserIdAndSkillId(userId, skills[0].skillId.toString())[0]
        achievement.expirationNotificationState = EXPIRATION_WARNING_NOTIFICATION_SENT
        userAchievedRepo.save(achievement)

        UserAttrs userAttrs = userAttrsRepo.findByUserIdIgnoreCase(userId)

        when:
        expireUserAchievementsTaskExecutor.removeExpiredUserAchievements()

        assert WaitFor.wait { greenMail.getReceivedMessages().size() == 1 }
        List<EmailUtils.EmailRes> emails = EmailUtils.getEmails(greenMail)

        Pattern plaintTextMatch = ~/(?s)For All Dragons Only.*Hello.*We're writing to inform you that your achievements for the skill ${skills[0].name} in project ${proj.name} expired on ${UserAchievementExpirationService.formatWithOrdinal(expirationDate)}.*For All Dragons Only/

        Pattern h1 = ~/(?s)For All Dragons Only.*<h1>Your Skill Achievements Have Expired<\/h1>.+?/
        Pattern p1 = ~/(?s)<p>We're writing to inform you that your achievements for the skill <strong>${skills[0].name}<\/strong> in project <strong>${proj.name}<\/strong> expired on <strong>${UserAchievementExpirationService.formatWithOrdinal(expirationDate)}<\/strong>.<\/p>.+?/

        then:
        emails.size() == 1
        emails[0].recipients == [userAttrs.email]
        emails[0].subj == "Your Skill Achievements Have Expired"
        plaintTextMatch.matcher(emails[0].plainText).find()
        h1.matcher(emails[0].html).find()
        p1.matcher(emails[0].html).find()

        // Verify notification state was updated
        UserAchievement updatedAchievement = userAchievedRepo.findAllByUserIdAndSkillId(userId, skills[0].skillId.toString())[0]
    }

    def "do not send skill expired email notifications for user community protected project if user is not a member of the protected community any more"() {
        Map settingRequest = [
                settingGroup : EmailSettingsService.settingsGroup,
                setting : EmailSettingsService.htmlHeader,
                value : 'For {{ community.descriptor }} Only'
        ]
        SkillsService rootSkillsService = createRootSkillService()
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextHeader
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.htmlFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)

        List<String> users = getRandomUsers(2, false, ['skills@skills.org', DEFAULT_ROOT_USER_ID])
        SkillsService divineDragonUser1SkillsService = createService(users.first())
        SkillsService divineDragonUser2SkillsService = createService(users.last())
        divineDragonUser1SkillsService.getPublicConfigs() // will create user_attrs entry
        divineDragonUser2SkillsService.getPublicConfigs() // will create user_attrs entry
        rootSkillsService.saveUserTag(divineDragonUser1SkillsService.userName, 'dragons', ['DivineDragon'])
        rootSkillsService.saveUserTag(divineDragonUser2SkillsService.userName, 'dragons', ['DivineDragon'])

        def proj = SkillsFactory.createProject()
        proj.enableProtectedUserCommunity = true
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(3, 1, 1, 100)

        divineDragonUser1SkillsService.createProject(proj)
        divineDragonUser1SkillsService.createSubject(subj)
        divineDragonUser1SkillsService.createSkills(skills)

        String userId = divineDragonUser1SkillsService.userName
        Date achievementDate = new Date() - 6 // 6 days ago

        // Configure skill expiration
        LocalDateTime expirationDate = (new Date()-1).toLocalDateTime() // yesterday
        divineDragonUser1SkillsService.saveSkillExpirationAttributes(proj.projectId, skills[0].skillId.toString(), [
                expirationType: ExpirationAttrs.YEARLY,
                every: 1,
                monthlyDay: expirationDate.dayOfMonth,
                nextExpirationDate: expirationDate.toDate(),
                emailNotificationsEnabled: true
        ])

        // Create user achievement
        divineDragonUser1SkillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId.toString()], userId, achievementDate)

        // Set expiration notification state to NONE
        UserAchievement achievement = userAchievedRepo.findAllByUserIdAndSkillId(userId, skills[0].skillId.toString())[0]
        achievement.expirationNotificationState = 'NONE'
        userAchievedRepo.save(achievement)

        jdbcTemplate.execute("delete from user_tags where user_id='${userId}' and key='dragons'")

        when:
        expireUserAchievementsTaskExecutor.removeExpiredUserAchievements()

        then:
        greenMail.getReceivedMessages().size() == 0
    }

    def "send skill expired email notifications for YEARLY"() {
        Map settingRequest = [
                settingGroup : EmailSettingsService.settingsGroup,
                setting : EmailSettingsService.htmlHeader,
                value : 'For {{ community.descriptor }} Only'
        ]
        SkillsService rootSkillsService = createRootSkillService()
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextHeader
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.htmlFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)

        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(3, 1, 1, 100)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        String userId = getRandomUsers(1, true, ['skills@skills.org', DEFAULT_ROOT_USER_ID]).first()
        Date achievementDate = new Date() - 10 // 10 days ago

        // Configure skill expiration
        LocalDateTime expirationDate = (new Date()-1).toLocalDateTime() // yesterday
        skillsService.saveSkillExpirationAttributes(proj.projectId, skills[0].skillId.toString(), [
                expirationType: ExpirationAttrs.YEARLY,
                every: 1,
                monthlyDay: expirationDate.dayOfMonth,
                nextExpirationDate: expirationDate.toDate(),
                emailNotificationsEnabled: true
        ])

        // Create user achievement
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId.toString()], userId, achievementDate)

        // Set expiration notification state to EXPIRATION_WARNING_NOTIFICATION_SENT
        UserAchievement achievement = userAchievedRepo.findAllByUserIdAndSkillId(userId, skills[0].skillId.toString())[0]
        achievement.expirationNotificationState = EXPIRATION_WARNING_NOTIFICATION_SENT
        userAchievedRepo.save(achievement)

        UserAttrs userAttrs = userAttrsRepo.findByUserIdIgnoreCase(userId)

        when:
        expireUserAchievementsTaskExecutor.removeExpiredUserAchievements()
        ExpirationAttrs expirationAttrsAfter = skillAttributeService.getExpirationAttrs(proj.projectId, skills[0].skillId.toString())

        assert WaitFor.wait { greenMail.getReceivedMessages().size() == 1 }
        List<EmailUtils.EmailRes> emails = EmailUtils.getEmails(greenMail)

        Pattern plaintTextMatch = ~/(?s)For All Dragons Only.*Hello.*We're writing to inform you that your achievements for the skill ${skills[0].name} in project ${proj.name} expired on ${UserAchievementExpirationService.formatWithOrdinal(expirationDate)}.*For All Dragons Only/

        Pattern h1 = ~/(?s)For All Dragons Only.*<h1>Your Skill Achievements Have Expired<\/h1>.+?/
        Pattern p1 = ~/(?s)<p>We're writing to inform you that your achievements for the skill <strong>${skills[0].name}<\/strong> in project <strong>${proj.name}<\/strong> expired on <strong>${UserAchievementExpirationService.formatWithOrdinal(expirationDate)}<\/strong>.<\/p>.+?/
        Pattern p2 = ~/(?s)<p>Each training is managed by dedicated administrators who have specialized knowledge of that training. To reach them, <a href="http:\/\/localhost:\d+\/progress-and-rankings\/projects\/${proj.projectId}\?openContact=true">click here<\/a> to contact the training administrators.<\/p>.+?/

        then:
        emails.size() == 1
        emails[0].recipients == [userAttrs.email]
        emails[0].subj == "Your Skill Achievements Have Expired"
        plaintTextMatch.matcher(emails[0].plainText).find()
        h1.matcher(emails[0].html).find()
        p1.matcher(emails[0].html).find()
        p2.matcher(emails[0].html).find()

        // Verify expiration attributes were updated properly
        expirationAttrsAfter.nextExpirationDate == expirationDate.plusYears(1).toDate()
        expirationAttrsAfter.expirationType == ExpirationAttrs.YEARLY
        expirationAttrsAfter.every == 1
        expirationAttrsAfter.monthlyDay == "${expirationDate.dayOfMonth}"
        expirationAttrsAfter.emailNotificationsEnabled == true
    }

    def "send skill expired email notifications for MONTHLY"() {
        Map settingRequest = [
                settingGroup : EmailSettingsService.settingsGroup,
                setting : EmailSettingsService.htmlHeader,
                value : 'For {{ community.descriptor }} Only'
        ]
        SkillsService rootSkillsService = createRootSkillService()
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextHeader
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.htmlFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)

        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(3, 1, 1, 100)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        String userId = getRandomUsers(1, true, ['skills@skills.org', DEFAULT_ROOT_USER_ID]).first()
        Date achievementDate = new Date() - 10 // 10 days ago

        // Configure skill expiration
        LocalDateTime expirationDate = (new Date()-1).toLocalDateTime() // yesterday
        skillsService.saveSkillExpirationAttributes(proj.projectId, skills[0].skillId.toString(), [
                expirationType: ExpirationAttrs.MONTHLY,
                every: 1,
                monthlyDay: expirationDate.dayOfMonth,
                nextExpirationDate: expirationDate.toDate(),
                emailNotificationsEnabled: true
        ])

        // Create user achievement
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId.toString()], userId, achievementDate)

        // Set expiration notification state to EXPIRATION_WARNING_NOTIFICATION_SENT
        UserAchievement achievement = userAchievedRepo.findAllByUserIdAndSkillId(userId, skills[0].skillId.toString())[0]
        achievement.expirationNotificationState = EXPIRATION_WARNING_NOTIFICATION_SENT
        userAchievedRepo.save(achievement)

        UserAttrs userAttrs = userAttrsRepo.findByUserIdIgnoreCase(userId)

        when:
        expireUserAchievementsTaskExecutor.removeExpiredUserAchievements()
        ExpirationAttrs expirationAttrsAfter = skillAttributeService.getExpirationAttrs(proj.projectId, skills[0].skillId.toString())

        assert WaitFor.wait { greenMail.getReceivedMessages().size() == 1 }
        List<EmailUtils.EmailRes> emails = EmailUtils.getEmails(greenMail)

        Pattern plaintTextMatch = ~/(?s)For All Dragons Only.*Hello.*We're writing to inform you that your achievements for the skill ${skills[0].name} in project ${proj.name} expired on ${UserAchievementExpirationService.formatWithOrdinal(expirationDate)}.*For All Dragons Only/

        Pattern h1 = ~/(?s)For All Dragons Only.*<h1>Your Skill Achievements Have Expired<\/h1>.+?/
        Pattern p1 = ~/(?s)<p>We're writing to inform you that your achievements for the skill <strong>${skills[0].name}<\/strong> in project <strong>${proj.name}<\/strong> expired on <strong>${UserAchievementExpirationService.formatWithOrdinal(expirationDate)}<\/strong>.<\/p>.+?/
        Pattern p2 = ~/(?s)<p>Each training is managed by dedicated administrators who have specialized knowledge of that training. To reach them, <a href="http:\/\/localhost:\d+\/progress-and-rankings\/projects\/${proj.projectId}\?openContact=true">click here<\/a> to contact the training administrators.<\/p>.+?/

        then:
        emails.size() == 1
        emails[0].recipients == [userAttrs.email]
        emails[0].subj == "Your Skill Achievements Have Expired"
        plaintTextMatch.matcher(emails[0].plainText).find()
        h1.matcher(emails[0].html).find()
        p1.matcher(emails[0].html).find()
        p2.matcher(emails[0].html).find()

        // Verify expiration attributes were updated properly
        expirationAttrsAfter.nextExpirationDate == expirationDate.plusMonths(1).toDate()
        expirationAttrsAfter.expirationType == ExpirationAttrs.MONTHLY
        expirationAttrsAfter.every == 1
        expirationAttrsAfter.monthlyDay == "${expirationDate.dayOfMonth}"
        expirationAttrsAfter.emailNotificationsEnabled == true
    }

    def "do not send skill expired email notifications for DAILY"() {

        Map settingRequest = [
                settingGroup : EmailSettingsService.settingsGroup,
                setting : EmailSettingsService.htmlHeader,
                value : 'For {{ community.descriptor }} Only'
        ]
        SkillsService rootSkillsService = createRootSkillService()
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextHeader
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.htmlFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)

        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(3, 1, 1, 100)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        String userId = getRandomUsers(1, true, ['skills@skills.org', DEFAULT_ROOT_USER_ID]).first()
        Date achievementDate = new Date() - 6 // 6 days ago

        // Configure skill expiration
        skillsService.saveSkillExpirationAttributes(proj.projectId, skills[0].skillId.toString(), [
                expirationType: ExpirationAttrs.DAILY,
                every: 7,
                emailNotificationsEnabled: true
        ])

        // Create user achievement
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId.toString()], userId, achievementDate)

        // Set expiration notification state to NONE
        UserAchievement achievement = userAchievedRepo.findAllByUserIdAndSkillId(userId, skills[0].skillId.toString())[0]
        achievement.expirationNotificationState = 'NONE'
        userAchievedRepo.save(achievement)

        UserAttrs userAttrs = userAttrsRepo.findByUserIdIgnoreCase(userId)

        when:
        expireUserAchievementsTaskExecutor.removeExpiredUserAchievements()

        then:
        greenMail.getReceivedMessages().size() == 0
    }

    def "do not send email if notifications are disabled"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(3, 1, 1, 100)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        String userId = getRandomUsers(1, true, ['skills@skills.org', DEFAULT_ROOT_USER_ID]).first()
        Date achievementDate = new Date() - 6

        // Configure skill expiration with email notifications disabled
        skillsService.saveSkillExpirationAttributes(proj.projectId, skills[0].skillId.toString(), [
                expirationType: ExpirationAttrs.DAILY,
                every: 7,
                emailNotificationsEnabled: false
        ])

        // Create user achievement
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId.toString()], userId, achievementDate)

        when:
        expireUserAchievementsTaskExecutor.removeExpiredUserAchievements()

        then:
        greenMail.getReceivedMessages().size() == 0
    }

    def "do not send duplicate warning emails"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(3, 1, 1, 100)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        String userId = getRandomUsers(1, true, ['skills@skills.org', DEFAULT_ROOT_USER_ID]).first()
        Date achievementDate = new Date(System.currentTimeMillis() - TimeUnit.HOURS.toMillis(156))

        // Configure skill expiration
        skillsService.saveSkillExpirationAttributes(proj.projectId, skills[0].skillId.toString(), [
                expirationType: ExpirationAttrs.DAILY,
                every: 7,
                emailNotificationsEnabled: true
        ])

        // Create user achievement
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId.toString()], userId, achievementDate)

        // Set expiration notification state to NOTIFIED (already sent)
        UserAchievement achievement = userAchievedRepo.findAllByUserIdAndSkillId(userId, skills[0].skillId.toString())[0]
        achievement.expirationNotificationState = EXPIRATION_WARNING_NOTIFICATION_SENT
        userAchievedRepo.save(achievement)

        SkillAttributesDef attributes = userAchievementExpirationService.getSkillAttributesForExpirationCheck().first()
        ExecutorService caller = Executors.newSingleThreadExecutor()

        when:
        new TransactionTemplate(transactionManager).executeWithoutResult {
            // An already-warned learner must be filtered out before expiration tries to take this lock.
            lockingService.lockEventCompaction()
            caller.submit({ userAchievementExpirationService.checkAndExpireIfNecessary(attributes) } as Runnable)
                    .get(15, TimeUnit.SECONDS)
        }

        then:
        greenMail.getReceivedMessages().size() == 0

        cleanup:
        caller?.shutdown()
        assert caller == null || caller.awaitTermination(30, TimeUnit.SECONDS)
    }

    def "do not send duplicate expired emails"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(3, 1, 1, 100)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        String userId = getRandomUsers(1, true, ['skills@skills.org', DEFAULT_ROOT_USER_ID]).first()
        Date achievementDate = new Date() - 10

        // Configure skill expiration
        skillsService.saveSkillExpirationAttributes(proj.projectId, skills[0].skillId.toString(), [
                expirationType: ExpirationAttrs.DAILY,
                every: 7,
                emailNotificationsEnabled: true
        ])

        // Create user achievement
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId.toString()], userId, achievementDate)

        // Set expiration notification state to EXPIRED_SENT (already sent)
        UserAchievement achievement = userAchievedRepo.findAllByUserIdAndSkillId(userId, skills[0].skillId.toString())[0]
        achievement.expirationNotificationState = 'EXPIRED_SENT'
        userAchievedRepo.save(achievement)

        when:
        expireUserAchievementsTaskExecutor.removeExpiredUserAchievements()

        then:
        greenMail.getReceivedMessages().size() == 0
    }

    def "handle multiple expiring achievements for same user"() {
        Map settingRequest = [
                settingGroup : EmailSettingsService.settingsGroup,
                setting : EmailSettingsService.htmlHeader,
                value : 'For {{ community.descriptor }} Only'
        ]
        SkillsService rootSkillsService = createRootSkillService()
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextHeader
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.htmlFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)

        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(3, 1, 1, 100)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        String userId = getRandomUsers(1, true, ['skills@skills.org', DEFAULT_ROOT_USER_ID]).first()
        Date achievementDate = new Date() - 6

        // Configure multiple skills for expiration
        skills.each { skill ->
            skillsService.saveSkillExpirationAttributes(proj.projectId, skill.skillId, [
                    expirationType: ExpirationAttrs.DAILY,
                    every: 7,
                    emailNotificationsEnabled: true
            ])
            skillsService.addSkill([projectId: proj.projectId, skillId: skill.skillId], userId, achievementDate)
            
            UserAchievement achievement = userAchievedRepo.findAllByUserIdAndSkillId(userId, skill.skillId)[0]
            achievement.expirationNotificationState = 'NONE'
            userAchievedRepo.save(achievement)
        }

        UserAttrs userAttrs = userAttrsRepo.findByUserIdIgnoreCase(userId)

        when:
        expireUserAchievementsTaskExecutor.removeExpiredUserAchievements()

        assert WaitFor.wait { greenMail.getReceivedMessages().size() == 3 }
        List<EmailUtils.EmailRes> emails = EmailUtils.getEmails(greenMail)

        then:
        emails.size() == 3
        emails.every { it.recipients == [userAttrs.email] }
        emails.every { it.subj == "Skill Achievements Expiring Soon" }
        
        // Verify all notification states were updated
        skills.each { skill ->
            UserAchievement updatedAchievement = userAchievedRepo.findAllByUserIdAndSkillId(userId, skill.skillId)[0]
            assert updatedAchievement.expirationNotificationState == EXPIRATION_WARNING_NOTIFICATION_SENT
        }
    }

    def "handle multiple users with some hitting expiration threshold and others not"() {
        Map settingRequest = [
                settingGroup : EmailSettingsService.settingsGroup,
                setting : EmailSettingsService.htmlHeader,
                value : 'For {{ community.descriptor }} Only'
        ]
        SkillsService rootSkillsService = createRootSkillService()
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextHeader
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.htmlFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)

        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(2, 1, 1, 100)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        // Create multiple users with different achievement dates
        List<String> userIds = getRandomUsers(4, true, ['skills@skills.org', DEFAULT_ROOT_USER_ID])
        
        // User 1: Achievement 6 days ago - should get email (within 7-day threshold)
        Date user1Date = new Date() - 6
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], userIds[0], user1Date)
        
        // User 2: Achievement 8 days ago - should not get email (outside 7-day threshold)
        Date user2Date = new Date() - 8
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], userIds[1], user2Date)
        
        // User 3: Achievement 6 days ago - should get email (within 7-day threshold)
        Date user3Date = new Date() - 6
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[1].skillId], userIds[2], user3Date)
        
        // User 4: Achievement 10 days ago - should not get email (outside 7-day threshold)
        Date user4Date = new Date() - 10
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[1].skillId], userIds[3], user4Date)

        // Configure skills for expiration with 7-day warning threshold
        skills.each { skill ->
            skillsService.saveSkillExpirationAttributes(proj.projectId, skill.skillId, [
                    expirationType: ExpirationAttrs.DAILY,
                    every: 7,
                    emailNotificationsEnabled: true
            ])
            
            // Reset notification states to NONE
            userIds.each { userId ->
                UserAchievement achievement = userAchievedRepo.findAllByUserIdAndSkillId(userId, skill.skillId)[0]
                if (achievement) {
                    achievement.expirationNotificationState = 'NONE'
                    userAchievedRepo.save(achievement)
                }
            }
        }

        List<UserAttrs> userAttrs = userIds.collect { userId -> 
            userAttrsRepo.findByUserIdIgnoreCase(userId)
        }

        when:
        expireUserAchievementsTaskExecutor.removeExpiredUserAchievements()

        assert WaitFor.wait { greenMail.getReceivedMessages().size() == 2 }
        List<EmailUtils.EmailRes> emails = EmailUtils.getEmails(greenMail)

        then:
        emails.size() == 2
        
        // Verify users 1 and 3 received emails (within threshold)
        emails.any { it.recipients == [userAttrs[0].email] } // User 1 should get email
        emails.any { it.recipients == [userAttrs[2].email] } // User 3 should get email
        
        // Verify users 2 and 4 did not receive emails (outside threshold)
        !emails.any { it.recipients == [userAttrs[1].email] } // User 2 should not get email
        !emails.any { it.recipients == [userAttrs[3].email] } // User 4 should not get email
        
        emails.every { it.subj == "Skill Achievements Expiring Soon" }
        
        // Verify notification states were updated correctly
        UserAchievement user1Achievement = userAchievedRepo.findAllByUserIdAndSkillId(userIds[0], skills[0].skillId)[0]
        user1Achievement.expirationNotificationState == EXPIRATION_WARNING_NOTIFICATION_SENT
        
        !userAchievedRepo.findAllByUserIdAndSkillId(userIds[1], skills[0].skillId)[0]  // this user achievement was expired

        UserAchievement user3Achievement = userAchievedRepo.findAllByUserIdAndSkillId(userIds[2], skills[1].skillId)[0]
        user3Achievement.expirationNotificationState == EXPIRATION_WARNING_NOTIFICATION_SENT
        
        !userAchievedRepo.findAllByUserIdAndSkillId(userIds[3], skills[1].skillId)[0]  // this user achievement was expired
    }

    def "send expiration emails for local skills even when an imported skill fails expiration"() {
        Map settingRequest = [
                settingGroup : EmailSettingsService.settingsGroup,
                setting : EmailSettingsService.htmlHeader,
                value : 'For {{ community.descriptor }} Only'
        ]
        SkillsService rootSkillsService = createRootSkillService()
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextHeader
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.htmlFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)

        def proj1 = SkillsFactory.createProject(1)
        def proj2 = SkillsFactory.createProject(2)
        def subj1 = SkillsFactory.createSubject(1, 1)
        def subj2 = SkillsFactory.createSubject(2, 2)

        def skill1 = SkillsFactory.createSkill(1, 1, 1, 1, 1, 0, 100)
        def skill2 = SkillsFactory.createSkill(1, 1, 2, 1, 1, 0, 100)
        def skill3_imported = SkillsFactory.createSkill(2, 2, 3, 1, 1, 0, 100)
        def skill4 = SkillsFactory.createSkill(1, 1, 4, 1, 1, 0, 100)
        def skill5 = SkillsFactory.createSkill(1, 1, 5, 1, 1, 0, 100)

        skillsService.createProject(proj1)
        skillsService.createProject(proj2)
        skillsService.createSubject(subj1)
        skillsService.createSubject(subj2)
        skillsService.createSkill(skill1)
        skillsService.createSkill(skill2)
        skillsService.createSkill(skill3_imported)
        skillsService.createSkill(skill4)
        skillsService.createSkill(skill5)

        skillsService.exportSkillToCatalog(proj2.projectId, skill3_imported.skillId)
        skillsService.importSkillFromCatalog(proj1.projectId, subj1.subjectId, proj2.projectId, skill3_imported.skillId)
        skillsService.finalizeSkillsImportFromCatalog(proj1.projectId, true)

        String userId = getRandomUsers(1, true, ['skills@skills.org', DEFAULT_ROOT_USER_ID]).first()
        Date date = new Date()
        skillsService.addSkill([projectId: proj1.projectId, skillId: skill1.skillId], userId, date)
        skillsService.addSkill([projectId: proj1.projectId, skillId: skill2.skillId], userId, date)
        skillsService.addSkill([projectId: proj2.projectId, skillId: skill3_imported.skillId], userId, date)
        skillsService.addSkill([projectId: proj1.projectId, skillId: skill4.skillId], userId, date)
        skillsService.addSkill([projectId: proj1.projectId, skillId: skill5.skillId], userId, date)

        // Wait for the achievement to be copied to the importing project.
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        // Bypass endpoint validation to exercise a failure during the expiration sweep.
        LocalDateTime expirationDate = (new Date() - 1).toLocalDateTime() // yesterday
        skillAttributeService.saveAttrs(proj1.projectId, skill3_imported.skillId, SkillAttributesDef.SkillAttributesType.AchievementExpiration, new ExpirationAttrs(
                expirationType           : ExpirationAttrs.YEARLY,
                every                    : 1,
                monthlyDay               : expirationDate.dayOfMonth,
                nextExpirationDate       : expirationDate.toDate(),
                emailNotificationsEnabled: true,
        ))
        def nonImportedSkills = [skill1, skill2, skill4, skill5]
        nonImportedSkills.each { skill ->
            skillsService.saveSkillExpirationAttributes(proj1.projectId, skill.skillId.toString(), [
                    expirationType: ExpirationAttrs.YEARLY,
                    every: 1,
                    monthlyDay: expirationDate.dayOfMonth,
                    nextExpirationDate: expirationDate.toDate(),
                    emailNotificationsEnabled: true
            ])
        }

        UserAttrs userAttrs = userAttrsRepo.findByUserIdIgnoreCase(userId)

        when:
        expireUserAchievementsTaskExecutor.removeExpiredUserAchievements()

        then:
        SkillException exception = thrown()
        exception.message == 'Cannot delete skill events on skills imported from the catalog'

        when:
        emailNotifier.dispatchNotifications()
        List<EmailUtils.EmailRes> emails = EmailUtils.getEmails(greenMail)

        then:
        emails.size() == 4
        emails.every { it.recipients == [userAttrs.email] }
        emails.every { it.subj == "Your Skill Achievements Have Expired" }

        nonImportedSkills.every { skill -> emails.any { it.html.contains(skill.name) } }
        !emails.any { it.html.contains(skill3_imported.name) }
        notificationsRepo.count() == 0
    }

    def "do send skill expired emails for invite only project for permitted user"() {
        Map proj = SkillsFactory.createProject()
        Map skill = SkillsFactory.createSkill(1, 1, 1, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(proj, SkillsFactory.createSubject(), [skill])
        skillsService.changeSetting(proj.projectId, "invite_only", [projectId: proj.projectId, setting: "invite_only", value: "true"])

        String userId = getRandomUsers(1).first()
        SkillsService learner = createService(userId)
        String learnerEmail = userAttrsRepo.findByUserIdIgnoreCase(skillsService.getUsername(userId)).email
        Date today = new Date()

        // Configure skill expiration
        LocalDateTime expirationDate = (today - 1).toLocalDateTime()
        skillsService.saveSkillExpirationAttributes(proj.projectId, skill.skillId, [
                expirationType: ExpirationAttrs.MONTHLY,
                every: 1,
                monthlyDay: expirationDate.dayOfMonth,
                nextExpirationDate: expirationDate.toDate(),
                emailNotificationsEnabled: true
        ])

        skillsService.inviteUsersToProject(proj.projectId, [validityDuration: 'PT5M', recipients: [learnerEmail]])
        emailNotifier.dispatchNotifications()
        assert greenMail.getReceivedMessages().size() == 1
        String invite = extractInviteFromEmail(EmailUtils.getEmail(greenMail).html)
        assert learner.joinProject(proj.projectId, invite).success
        greenMail.purgeEmailFromAllMailboxes()
        assert skillsService.addSkill(skill, userId, today - 10).body.skillApplied

        when:
        expireUserAchievementsTaskExecutor.removeExpiredUserAchievements()
        emailNotifier.dispatchNotifications()
        List<EmailUtils.EmailRes> emails = EmailUtils.getEmails(greenMail)

        then:
        emails*.recipients == [[learnerEmail]]
        emails[0].subj == "Your Skill Achievements Have Expired"
        emails[0].html.contains(skill.name)
    }

    def "#expirationType expiration emails require access to the invite-only project even for admins of another project (concurrent rename: #renameProject)"() {
        Map project = SkillsFactory.createProject()
        Map subject = SkillsFactory.createSubject()
        Map skill = SkillsFactory.createSkill(1, 1, 1, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(project, subject, [skill])
        skillsService.changeSetting(project.projectId, 'invite_only', [projectId: project.projectId, setting: 'invite_only', value: 'true'])
        Map otherProject = SkillsFactory.createProject(2)
        skillsService.createProject(otherProject)

        Date today = new Date()
        LocalDateTime expirationDate = (today - 1).toLocalDateTime()
        Map expirationSettings = expirationType == ExpirationAttrs.DAILY ? [every: 47] :
                [every: 1, monthlyDay: expirationDate.dayOfMonth, nextExpirationDate: expirationDate.toDate()]
        skillsService.saveSkillExpirationAttributes(project.projectId, skill.skillId,
                expirationSettings + [expirationType: expirationType, emailNotificationsEnabled: true])

        List<String> userIds = getRandomUsers(2)
        String revokedUserId = userIds[0]
        String permittedUserId = userIds[1]
        List<SkillsService> learners = userIds.collect { String userId -> createService(userId) }
        List<String> usernames = userIds.collect { String userId -> skillsService.getUsername(userId).toLowerCase(Locale.ROOT) }
        List<String> learnerEmails = usernames.collect { String username ->
            userAttrsRepo.findByUserIdIgnoreCase(username).email
        }

        skillsService.inviteUsersToProject(project.projectId, [validityDuration: 'PT5M', recipients: learnerEmails])
        emailNotifier.dispatchNotifications()
        List<EmailUtils.EmailRes> invitations = EmailUtils.getEmails(greenMail)
        assert invitations*.recipients.flatten().sort() == learnerEmails.toSorted()

        learners.eachWithIndex { SkillsService learner, int index ->
            EmailUtils.EmailRes invitation = invitations.find { it.recipients == [learnerEmails[index]] }
            String invite = extractInviteFromEmail(invitation.html)
            assert learner.joinProject(project.projectId, invite).success
            assert skillsService.addSkill(skill, userIds[index], today - achievementAge).body.skillApplied
        }

        assert skillsService.addProjectAdmin(otherProject.projectId, revokedUserId).success
        skillsService.revokeInviteOnlyProjectAccess(project.projectId, revokedUserId)
        assert skillsService.canAccessProject(project.projectId, revokedUserId) == false
        assert userAchievedRepo.findAllByUserIdAndSkillId(usernames[0], skill.skillId)
        String permittedEmail = learnerEmails[1]
        Map currentProject = renameProject ? project + [projectId: 'RenamedProject', name: 'Renamed Project'] : project

        // Deliver the admin assignment email before clearing the setup messages.
        emailNotifier.dispatchNotifications()
        greenMail.purgeEmailFromAllMailboxes()

        when:
        if (renameProject) {
            expireWhileRenamingProject(project.projectId, currentProject, usernames)
        } else {
            expireUserAchievementsTaskExecutor.removeExpiredUserAchievements()
        }
        emailNotifier.dispatchNotifications()
        List<EmailUtils.EmailRes> emails = EmailUtils.getEmails(greenMail)

        then:
        skillsService.getProject(currentProject.projectId).name == currentProject.name
        skillsService.canAccessProject(currentProject.projectId, revokedUserId) == false
        skillsService.canAccessProject(currentProject.projectId, permittedUserId) == true
        emails*.recipients == [[permittedEmail]]
        emails[0].subj == expectedSubject
        emails[0].html.contains(currentProject.name)
        emails[0].html.contains(skill.name)
        emails[0].html.contains("/projects/${currentProject.projectId}/subjects/${subject.subjectId}/skills/${skill.skillId}\"")
        emails[0].html.contains("/projects/${currentProject.projectId}?openContact=true\"")

        where:
        expirationType         | achievementAge | renameProject | expectedSubject
        ExpirationAttrs.DAILY   | 45             | false         | 'Skill Achievements Expiring Soon'
        ExpirationAttrs.DAILY   | 45             | true          | 'Skill Achievements Expiring Soon'
        ExpirationAttrs.MONTHLY | 10             | false         | 'Your Skill Achievements Have Expired'
        ExpirationAttrs.MONTHLY | 10             | true          | 'Your Skill Achievements Have Expired'
    }

    private void expireWhileRenamingProject(String originalProjectId, Map renamedProject, List<String> userIds) {
        SkillAttributesDef attributes = userAchievementExpirationService.getSkillAttributesForExpirationCheck().first()
        ExecutorService callers = Executors.newFixedThreadPool(2)
        TransactionTemplate compactionBarrier = new TransactionTemplate(transactionManager)
        compactionBarrier.propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
        PollingConditions conditions = new PollingConditions(timeout: 15)
        Future<?> rename
        Future<?> expiration
        try {
            new TransactionTemplate(transactionManager).executeWithoutResult {
                // Keep the old daily path (which only waits for the learner lock) paused until
                // the rename has committed too.
                userIds.toSorted().each { String userId -> lockingService.lockForLearnerProgress(userId) }
                int learnerBarrierPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
                compactionBarrier.executeWithoutResult {
                    lockingService.lockEventCompaction()
                    int compactionBarrierPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
                    rename = callers.submit({ skillsService.updateProject(renamedProject, originalProjectId) } as Runnable)
                    String blockedByCompaction = '''select distinct pid from pg_locks
                        where not granted and ? = any(pg_blocking_pids(pid))'''
                    conditions.eventually {
                        assert jdbcTemplate.queryForList(blockedByCompaction, Integer, compactionBarrierPid).size() == 1
                    }
                    int renamePid = jdbcTemplate.queryForObject(blockedByCompaction, Integer, compactionBarrierPid)
                    expiration = callers.submit({ userAchievementExpirationService.checkAndExpireIfNecessary(attributes) } as Runnable)
                    conditions.eventually {
                        assert jdbcTemplate.queryForObject('''select count(*) from pg_locks
                            where not granted and pid <> ? and array[?, ?, ?] && pg_blocking_pids(pid)''',
                                Integer, renamePid, renamePid, compactionBarrierPid, learnerBarrierPid) > 0
                    }
                }
                rename.get(20, TimeUnit.SECONDS)
            }
            expiration.get(20, TimeUnit.SECONDS)
        } finally {
            callers.shutdown()
            assert callers.awaitTermination(30, TimeUnit.SECONDS)
        }
    }

    def "users that fully and partially achieve a skill receive expired email notifications for MONTHLY"() {
        Map settingRequest = [
                settingGroup : EmailSettingsService.settingsGroup,
                setting : EmailSettingsService.htmlHeader,
                value : 'For {{ community.descriptor }} Only'
        ]
        SkillsService rootSkillsService = createRootSkillService()
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextHeader
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.htmlFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)

        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(3, 1, 1, 100, 2)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        List<String> userIds = getRandomUsers(2, true, ['skills@skills.org', DEFAULT_ROOT_USER_ID])
        String user1 = userIds[0]
        String user2 = userIds[1]
        Date achievementDate = new Date() - 10 // 10 days ago

        // Configure skill expiration
        LocalDateTime expirationDate = (new Date()-1).toLocalDateTime() // yesterday
        skillsService.saveSkillExpirationAttributes(proj.projectId, skills[0].skillId.toString(), [
                expirationType: ExpirationAttrs.MONTHLY,
                every: 1,
                monthlyDay: expirationDate.dayOfMonth,
                nextExpirationDate: expirationDate.toDate(),
                emailNotificationsEnabled: true
        ])

        // Create user achievement for user 1
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId.toString()], user1, achievementDate-1)
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId.toString()], user1, achievementDate)

        // Create partial achievement for user 2
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId.toString()], user2, achievementDate-1)

        List<UserAttrs> userAttrs = userIds.collect { userId ->
            userAttrsRepo.findByUserIdIgnoreCase(userId)
        }

        when:
        expireUserAchievementsTaskExecutor.removeExpiredUserAchievements()

        assert WaitFor.wait { greenMail.getReceivedMessages().size() == 2 }
        List<EmailUtils.EmailRes> emails = EmailUtils.getEmails(greenMail)

        then:
        emails.size() == 2

        // Verify users 1 and 3 received emails (within threshold)
        emails.any { it.recipients == [userAttrs[0].email] } // User 1 should get email
        emails.any { it.recipients == [userAttrs[1].email] } // User 3 should get email

        userPerformedSkillRepo.findAll().size() == 0
        userAchievedRepo.findAll().size() == 0
        userEventsRepo.findAll().size() == 0
    }

    def "users that fully and partially achieve a skill receive expired email notifications for YEARLY"() {
        Map settingRequest = [
                settingGroup : EmailSettingsService.settingsGroup,
                setting : EmailSettingsService.htmlHeader,
                value : 'For {{ community.descriptor }} Only'
        ]
        SkillsService rootSkillsService = createRootSkillService()
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextHeader
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.htmlFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)

        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(3, 1, 1, 100, 2)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        List<String> userIds = getRandomUsers(2, true, ['skills@skills.org', DEFAULT_ROOT_USER_ID])
        String user1 = userIds[0]
        String user2 = userIds[1]
        Date achievementDate = new Date() - 10 // 10 days ago

        // Configure skill expiration
        LocalDateTime expirationDate = (new Date()-1).toLocalDateTime() // yesterday
        skillsService.saveSkillExpirationAttributes(proj.projectId, skills[0].skillId.toString(), [
                expirationType: ExpirationAttrs.YEARLY,
                every: 1,
                monthlyDay: expirationDate.dayOfMonth,
                nextExpirationDate: expirationDate.toDate(),
                emailNotificationsEnabled: true
        ])

        // Create user achievement for user 1
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId.toString()], user1, achievementDate-1)
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId.toString()], user1, achievementDate)

        // Create partial achievement for user 2
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId.toString()], user2, achievementDate-1)

        List<UserAttrs> userAttrs = userIds.collect { userId ->
            userAttrsRepo.findByUserIdIgnoreCase(userId)
        }

        when:
        expireUserAchievementsTaskExecutor.removeExpiredUserAchievements()

        assert WaitFor.wait { greenMail.getReceivedMessages().size() == 2 }
        List<EmailUtils.EmailRes> emails = EmailUtils.getEmails(greenMail)

        then:
        emails.size() == 2

        // Verify users 1 and 3 received emails (within threshold)
        emails.any { it.recipients == [userAttrs[0].email] } // User 1 should get email
        emails.any { it.recipients == [userAttrs[1].email] } // User 3 should get email

        userPerformedSkillRepo.findAll().size() == 0
        userAchievedRepo.findAll().size() == 0
        userEventsRepo.findAll().size() == 0
    }

    def "email notifications state is reset to NONE after user performs skill activity for DAILY"() {
        Map settingRequest = [
                settingGroup : EmailSettingsService.settingsGroup,
                setting : EmailSettingsService.htmlHeader,
                value : 'For {{ community.descriptor }} Only'
        ]
        SkillsService rootSkillsService = createRootSkillService()
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextHeader
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.htmlFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)

        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(3, 1, 1, 100)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        String userId = getRandomUsers(1, true, ['skills@skills.org', DEFAULT_ROOT_USER_ID]).first()
        Date achievementDate = new Date() - 45 // 45 days ago

        // Configure skill expiration
        skillsService.saveSkillExpirationAttributes(proj.projectId, skills[0].skillId.toString(), [
                expirationType: ExpirationAttrs.DAILY,
                every: 47,
                emailNotificationsEnabled: true
        ])

        // Create user achievement
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId.toString()], userId, achievementDate)

        // Set expiration notification state to NONE
        UserAchievement achievement = userAchievedRepo.findAllByUserIdAndSkillId(userId, skills[0].skillId.toString())[0]
        achievement.expirationNotificationState = 'NONE'
        userAchievedRepo.save(achievement)

        UserAttrs userAttrs = userAttrsRepo.findByUserIdIgnoreCase(userId)

        when:
        expireUserAchievementsTaskExecutor.removeExpiredUserAchievements()

        assert WaitFor.wait { greenMail.getReceivedMessages().size() == 1 }
        List<EmailUtils.EmailRes> emails = EmailUtils.getEmails(greenMail)

        UserAchievement achievementAfterNotification = userAchievedRepo.findAllByUserIdAndSkillId(userId, skills[0].skillId.toString())[0]

        // perform skills again before expiration
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId.toString()], userId, new Date())

        UserAchievement achievementAfterPerformingSkillAgain = userAchievedRepo.findAllByUserIdAndSkillId(userId, skills[0].skillId.toString())[0]

        then:
        emails.size() == 1
        emails[0].recipients == [userAttrs.email]
        emails[0].subj == "Skill Achievements Expiring Soon"

        // Verify notification state was updated
        achievementAfterNotification.expirationNotificationState == EXPIRATION_WARNING_NOTIFICATION_SENT

        achievementAfterPerformingSkillAgain.expirationNotificationState != EXPIRATION_WARNING_NOTIFICATION_SENT
        achievementAfterPerformingSkillAgain.expirationNotificationState == 'NONE'
    }

    def "send MONTHLY skill expired email notifications for subject skill with proper URL"() {
        Map settingRequest = [
                settingGroup : EmailSettingsService.settingsGroup,
                setting : EmailSettingsService.htmlHeader,
                value : 'For {{ community.descriptor }} Only'
        ]
        SkillsService rootSkillsService = createRootSkillService()
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextHeader
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.htmlFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)

        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(1, 1, 1, 100)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        String userId = getRandomUsers(1, true, ['skills@skills.org', DEFAULT_ROOT_USER_ID]).first()
        Date achievementDate = new Date() - 10 // 10 days ago

        // Configure skill expiration
        LocalDateTime expirationDate = (new Date()-1).toLocalDateTime() // yesterday
        skillsService.saveSkillExpirationAttributes(proj.projectId, skills[0].skillId.toString(), [
                expirationType: ExpirationAttrs.MONTHLY,
                every: 1,
                monthlyDay: expirationDate.dayOfMonth,
                nextExpirationDate: expirationDate.toDate(),
                emailNotificationsEnabled: true
        ])

        // Create user achievement
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId.toString()], userId, achievementDate)

        // Set expiration notification state to EXPIRATION_WARNING_NOTIFICATION_SENT
        UserAchievement achievement = userAchievedRepo.findAllByUserIdAndSkillId(userId, skills[0].skillId.toString())[0]
        achievement.expirationNotificationState = EXPIRATION_WARNING_NOTIFICATION_SENT
        userAchievedRepo.save(achievement)

        UserAttrs userAttrs = userAttrsRepo.findByUserIdIgnoreCase(userId)

        when:
        expireUserAchievementsTaskExecutor.removeExpiredUserAchievements()

        assert WaitFor.wait { greenMail.getReceivedMessages().size() == 1 }
        List<EmailUtils.EmailRes> emails = EmailUtils.getEmails(greenMail)

        Pattern skillTrainingUrlPattern = ~/<a href="http:\/\/localhost:\d+\/progress-and-rankings\/projects\/${proj.projectId}\/subjects\/${subj.subjectId}\/skills\/${skills[0].skillId}"/

        then:
        emails.size() == 1
        emails[0].recipients == [userAttrs.email]
        emails[0].subj == "Your Skill Achievements Have Expired"
        skillTrainingUrlPattern.matcher(emails[0].html).find()
    }

    def "send YEARLY skill expired email notifications for subject skill with proper URL"() {
        Map settingRequest = [
                settingGroup : EmailSettingsService.settingsGroup,
                setting : EmailSettingsService.htmlHeader,
                value : 'For {{ community.descriptor }} Only'
        ]
        SkillsService rootSkillsService = createRootSkillService()
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextHeader
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.htmlFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)

        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(1, 1, 1, 100)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        String userId = getRandomUsers(1, true, ['skills@skills.org', DEFAULT_ROOT_USER_ID]).first()
        Date achievementDate = new Date() - 10 // 10 days ago

        // Configure skill expiration
        LocalDateTime expirationDate = (new Date()-1).toLocalDateTime() // yesterday
        skillsService.saveSkillExpirationAttributes(proj.projectId, skills[0].skillId.toString(), [
                expirationType: ExpirationAttrs.YEARLY,
                every: 1,
                monthlyDay: expirationDate.dayOfMonth,
                nextExpirationDate: expirationDate.toDate(),
                emailNotificationsEnabled: true
        ])

        // Create user achievement
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId.toString()], userId, achievementDate)

        // Set expiration notification state to EXPIRATION_WARNING_NOTIFICATION_SENT
        UserAchievement achievement = userAchievedRepo.findAllByUserIdAndSkillId(userId, skills[0].skillId.toString())[0]
        achievement.expirationNotificationState = EXPIRATION_WARNING_NOTIFICATION_SENT
        userAchievedRepo.save(achievement)

        UserAttrs userAttrs = userAttrsRepo.findByUserIdIgnoreCase(userId)

        when:
        expireUserAchievementsTaskExecutor.removeExpiredUserAchievements()

        assert WaitFor.wait { greenMail.getReceivedMessages().size() == 1 }
        List<EmailUtils.EmailRes> emails = EmailUtils.getEmails(greenMail)

        Pattern skillTrainingUrlPattern = ~/<a href="http:\/\/localhost:\d+\/progress-and-rankings\/projects\/${proj.projectId}\/subjects\/${subj.subjectId}\/skills\/${skills[0].skillId}"/

        then:
        emails.size() == 1
        emails[0].recipients == [userAttrs.email]
        emails[0].subj == "Your Skill Achievements Have Expired"
        skillTrainingUrlPattern.matcher(emails[0].html).find()
    }

    def "send MONTHLY skill expired email notifications for skill group skill with proper URL"() {
        Map settingRequest = [
                settingGroup : EmailSettingsService.settingsGroup,
                setting : EmailSettingsService.htmlHeader,
                value : 'For {{ community.descriptor }} Only'
        ]
        SkillsService rootSkillsService = createRootSkillService()
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextHeader
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.htmlFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)

        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skillsGroup = SkillsFactory.createSkillsGroup(1, 1, 2)
        def skills = SkillsFactory.createSkills(1, 1, 1, 100)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills([skillsGroup])
        skillsService.assignSkillToSkillsGroup(skillsGroup.skillId, skills[0])

        String userId = getRandomUsers(1, true, ['skills@skills.org', DEFAULT_ROOT_USER_ID]).first()
        Date achievementDate = new Date() - 10 // 10 days ago

        // Configure skill expiration
        LocalDateTime expirationDate = (new Date()-1).toLocalDateTime() // yesterday
        skillsService.saveSkillExpirationAttributes(proj.projectId, skills[0].skillId.toString(), [
                expirationType: ExpirationAttrs.MONTHLY,
                every: 1,
                monthlyDay: expirationDate.dayOfMonth,
                nextExpirationDate: expirationDate.toDate(),
                emailNotificationsEnabled: true
        ])

        // Create user achievement
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId.toString()], userId, achievementDate)

        // Set expiration notification state to EXPIRATION_WARNING_NOTIFICATION_SENT
        UserAchievement achievement = userAchievedRepo.findAllByUserIdAndSkillId(userId, skills[0].skillId.toString())[0]
        achievement.expirationNotificationState = EXPIRATION_WARNING_NOTIFICATION_SENT
        userAchievedRepo.save(achievement)

        UserAttrs userAttrs = userAttrsRepo.findByUserIdIgnoreCase(userId)

        when:
        expireUserAchievementsTaskExecutor.removeExpiredUserAchievements()

        assert WaitFor.wait { greenMail.getReceivedMessages().size() == 1 }
        List<EmailUtils.EmailRes> emails = EmailUtils.getEmails(greenMail)

        Pattern skillTrainingUrlPattern = ~/<a href="http:\/\/localhost:\d+\/progress-and-rankings\/projects\/${proj.projectId}\/subjects\/${subj.subjectId}\/groups\/${skillsGroup.skillId}\/skills\/${skills[0].skillId}"/

        then:
        emails.size() == 1
        emails[0].recipients == [userAttrs.email]
        emails[0].subj == "Your Skill Achievements Have Expired"
        skillTrainingUrlPattern.matcher(emails[0].html).find()
    }

    def "send YEARLY skill expired email notifications for skill group skill with proper URL"() {
        Map settingRequest = [
                settingGroup : EmailSettingsService.settingsGroup,
                setting : EmailSettingsService.htmlHeader,
                value : 'For {{ community.descriptor }} Only'
        ]
        SkillsService rootSkillsService = createRootSkillService()
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextHeader
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.htmlFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)

        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skillsGroup = SkillsFactory.createSkillsGroup(1, 1, 2)
        def skills = SkillsFactory.createSkills(1, 1, 1, 100)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills([skillsGroup])
        skillsService.assignSkillToSkillsGroup(skillsGroup.skillId, skills[0])

        String userId = getRandomUsers(1, true, ['skills@skills.org', DEFAULT_ROOT_USER_ID]).first()
        Date achievementDate = new Date() - 10 // 10 days ago

        // Configure skill expiration
        LocalDateTime expirationDate = (new Date()-1).toLocalDateTime() // yesterday
        skillsService.saveSkillExpirationAttributes(proj.projectId, skills[0].skillId.toString(), [
                expirationType: ExpirationAttrs.YEARLY,
                every: 1,
                monthlyDay: expirationDate.dayOfMonth,
                nextExpirationDate: expirationDate.toDate(),
                emailNotificationsEnabled: true
        ])

        // Create user achievement
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId.toString()], userId, achievementDate)

        // Set expiration notification state to EXPIRATION_WARNING_NOTIFICATION_SENT
        UserAchievement achievement = userAchievedRepo.findAllByUserIdAndSkillId(userId, skills[0].skillId.toString())[0]
        achievement.expirationNotificationState = EXPIRATION_WARNING_NOTIFICATION_SENT
        userAchievedRepo.save(achievement)

        UserAttrs userAttrs = userAttrsRepo.findByUserIdIgnoreCase(userId)

        when:
        expireUserAchievementsTaskExecutor.removeExpiredUserAchievements()

        assert WaitFor.wait { greenMail.getReceivedMessages().size() == 1 }
        List<EmailUtils.EmailRes> emails = EmailUtils.getEmails(greenMail)

        Pattern skillTrainingUrlPattern = ~/<a href="http:\/\/localhost:\d+\/progress-and-rankings\/projects\/${proj.projectId}\/subjects\/${subj.subjectId}\/groups\/${skillsGroup.skillId}\/skills\/${skills[0].skillId}"/

        then:
        emails.size() == 1
        emails[0].recipients == [userAttrs.email]
        emails[0].subj == "Your Skill Achievements Have Expired"
        skillTrainingUrlPattern.matcher(emails[0].html).find()
    }

    def "send DAILY expiration warning email notifications for subject skill with proper URL"() {
        Map settingRequest = [
                settingGroup : EmailSettingsService.settingsGroup,
                setting : EmailSettingsService.htmlHeader,
                value : 'For {{ community.descriptor }} Only'
        ]
        SkillsService rootSkillsService = createRootSkillService()
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextHeader
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.htmlFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)

        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(1, 1, 1, 100)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        String userId = getRandomUsers(1, true, ['skills@skills.org', DEFAULT_ROOT_USER_ID]).first()
        Date achievementDate = new Date() - 6 // 6 days ago

        // Configure skill expiration
        skillsService.saveSkillExpirationAttributes(proj.projectId, skills[0].skillId.toString(), [
                expirationType: ExpirationAttrs.DAILY,
                every: 7,
                emailNotificationsEnabled: true
        ])

        // Create user achievement
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId.toString()], userId, achievementDate)

        // Set expiration notification state to NONE
        UserAchievement achievement = userAchievedRepo.findAllByUserIdAndSkillId(userId, skills[0].skillId.toString())[0]
        achievement.expirationNotificationState = 'NONE'
        userAchievedRepo.save(achievement)

        UserAttrs userAttrs = userAttrsRepo.findByUserIdIgnoreCase(userId)

        when:
        expireUserAchievementsTaskExecutor.removeExpiredUserAchievements()

        assert WaitFor.wait { greenMail.getReceivedMessages().size() == 1 }
        List<EmailUtils.EmailRes> emails = EmailUtils.getEmails(greenMail)

        Pattern skillTrainingUrlPattern = ~/<a href="http:\/\/localhost:\d+\/progress-and-rankings\/projects\/${proj.projectId}\/subjects\/${subj.subjectId}\/skills\/${skills[0].skillId}"/

        then:
        emails.size() == 1
        emails[0].recipients == [userAttrs.email]
        emails[0].subj == "Skill Achievements Expiring Soon"
        skillTrainingUrlPattern.matcher(emails[0].html).find()
    }

    def "send DAILY expiration warning email notifications for skill group skill with proper URL"() {
        Map settingRequest = [
                settingGroup : EmailSettingsService.settingsGroup,
                setting : EmailSettingsService.htmlHeader,
                value : 'For {{ community.descriptor }} Only'
        ]
        SkillsService rootSkillsService = createRootSkillService()
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextHeader
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.htmlFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)
        settingRequest.setting = EmailSettingsService.plaintextFooter
        rootSkillsService.addOrUpdateGlobalSetting(settingRequest.setting, settingRequest)

        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skillsGroup = SkillsFactory.createSkillsGroup(1, 1, 2)
        def skills = SkillsFactory.createSkills(1, 1, 1, 100)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills([skillsGroup])
        skillsService.assignSkillToSkillsGroup(skillsGroup.skillId, skills[0])

        String userId = getRandomUsers(1, true, ['skills@skills.org', DEFAULT_ROOT_USER_ID]).first()
        Date achievementDate = new Date() - 6 // 6 days ago

        // Configure skill expiration
        skillsService.saveSkillExpirationAttributes(proj.projectId, skills[0].skillId.toString(), [
                expirationType: ExpirationAttrs.DAILY,
                every: 7,
                emailNotificationsEnabled: true
        ])

        // Create user achievement
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId.toString()], userId, achievementDate)

        // Set expiration notification state to NONE
        UserAchievement achievement = userAchievedRepo.findAllByUserIdAndSkillId(userId, skills[0].skillId.toString())[0]
        achievement.expirationNotificationState = 'NONE'
        userAchievedRepo.save(achievement)

        UserAttrs userAttrs = userAttrsRepo.findByUserIdIgnoreCase(userId)

        when:
        expireUserAchievementsTaskExecutor.removeExpiredUserAchievements()

        assert WaitFor.wait { greenMail.getReceivedMessages().size() == 1 }
        List<EmailUtils.EmailRes> emails = EmailUtils.getEmails(greenMail)

        Pattern skillTrainingUrlPattern = ~/<a href="http:\/\/localhost:\d+\/progress-and-rankings\/projects\/${proj.projectId}\/subjects\/${subj.subjectId}\/groups\/${skillsGroup.skillId}\/skills\/${skills[0].skillId}"/

        then:
        emails.size() == 1
        emails[0].recipients == [userAttrs.email]
        emails[0].subj == "Skill Achievements Expiring Soon"
        skillTrainingUrlPattern.matcher(emails[0].html).find()
    }
}
