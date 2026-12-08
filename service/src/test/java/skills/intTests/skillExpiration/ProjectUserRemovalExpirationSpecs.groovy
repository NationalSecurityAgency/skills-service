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

import com.github.kagkarlsson.scheduler.task.TaskInstance
import com.github.kagkarlsson.scheduler.task.helper.RecurringTask
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContext
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import skills.auth.UserInfo
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.QuizDefFactory
import skills.intTests.utils.SkillsService
import skills.quizLoading.QuizSettings
import skills.services.LockingService
import skills.services.SkillEventAdminService
import skills.services.UserEventService
import skills.services.admin.UserAchievementExpirationService
import skills.services.attributes.ExpirationAttrs
import skills.services.userActions.DashboardAction
import skills.services.userActions.DashboardItem
import skills.services.attributes.SkillAttributeService
import skills.services.events.SkillEventsTransactionalService
import skills.services.settings.SettingsService
import skills.storage.model.SkillAttributesDef
import skills.storage.model.SkillDef.SelfReportingType
import skills.storage.model.UserPerformedSkill
import skills.storage.repos.ProjectParticipationRepo
import skills.storage.repos.UserPerformedSkillRepo
import skills.tasks.data.ExpireUserAchievements
import skills.tasks.executors.ExpireUserAchievementsTaskExecutor
import spock.lang.Unroll
import spock.util.concurrent.PollingConditions

import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

import static skills.intTests.utils.SkillsFactory.*

class ProjectUserRemovalExpirationSpecs extends DefaultIntSpec {


    @Autowired ExpireUserAchievementsTaskExecutor expirationExecutor
    @Autowired
    @Qualifier('expireUserAchievements')
    RecurringTask<ExpireUserAchievements> expirationTask
    @Autowired SettingsService settingsService
    @Autowired ProjectParticipationRepo participationRepo
    @Autowired UserPerformedSkillRepo userPerformedSkillRepo
    @Autowired UserAchievementExpirationService expirationService
    @Autowired SkillAttributeService skillAttributeService
    @Autowired SkillEventsTransactionalService skillEventsTransactionalService
    @Autowired LockingService lockingService
    @Autowired SkillEventAdminService skillEventAdminService
    @Autowired UserEventService userEventService
    @Autowired PlatformTransactionManager transactionManager
    @Autowired JdbcTemplate jdbcTemplate

    def cleanup() {
        settingsService.deleteGlobalSetting(ExpireUserAchievementsTaskExecutor.SKILL_EXPIRATION_LAST_RUN_DATE)
    }

    def "#container deletion removes catalog copies and recalculates importing project totals"() {
        Map project = createProject(1)
        Map subject = createSubject(1, 1)
        Map skill = createSkill(1, 1, 1, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(project, subject, [skill])
        Map destination = createProject(2)
        Map destinationSubject = createSubject(2, 1)
        skillsService.createProjectAndSubjectAndSkills(destination, destinationSubject, [])
        skillsService.exportSkillToCatalog(project.projectId, skill.skillId)
        skillsService.bulkImportSkillsFromCatalogAndFinalize(destination.projectId, destinationSubject.subjectId,
                [[projectId: project.projectId, skillId: skill.skillId]])
        assert skillsService.getProject(destination.projectId).totalPoints == 100
        Integer skillRefId = skillDefRepo.findByProjectIdAndSkillId(project.projectId, skill.skillId).id
        ExecutorService callers = container == 'subject' ? Executors.newSingleThreadExecutor() : null
        Map deletionResult

        when:
        if (container == 'subject') {
            Future<Map> deletion
            new TransactionTemplate(transactionManager).executeWithoutResult {
                lockingService.lockForSkillExpirationOrDeletion(skillRefId)
                int barrierPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
                deletion = callers.submit({ skillsService.deleteSubject(subject) } as Callable<Map>)
                waitForBlockedTransaction(barrierPid)
            }
            deletionResult = deletion.get(20, TimeUnit.SECONDS)
        } else {
            deletionResult = skillsService.deleteProject(project.projectId.toUpperCase(Locale.ROOT))
        }

        then:
        deletionResult.success
        container == 'project' ? !skillsService.getProjects().any { it.projectId == project.projectId } : skillsService.getSubjects(project.projectId).empty
        !skillDefRepo.findByProjectIdAndSkillId(project.projectId, skill.skillId)
        skillsService.getSkillsForSubject(destination.projectId, destinationSubject.subjectId).empty
        skillsService.getProject(destination.projectId).totalPoints == 0

        cleanup:
        callers?.shutdown()
        assert callers == null || callers.awaitTermination(30, TimeUnit.SECONDS)

        where:
        container << ['subject', 'project']
    }

    def "catalog removal waits for the source deletion lock before removing any copy"() {
        Map source = createSkill(1, 1, 1, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [source])
        skillsService.exportSkillToCatalog(source.projectId, source.skillId)
        List<Map> destinations = [createSubject(2, 1), createSubject(3, 1)]
        destinations.eachWithIndex { Map subject, int index ->
            skillsService.createProjectAndSubjectAndSkills(createProject(index + 2), subject, [])
            skillsService.bulkImportSkillsFromCatalog(subject.projectId, subject.subjectId,
                    [[projectId: source.projectId, skillId: source.skillId]])
        }
        Integer sourceRefId = skillDefRepo.findByProjectIdAndSkillId(source.projectId, source.skillId).id
        ExecutorService caller = Executors.newSingleThreadExecutor()
        Future<Map> removal

        when:
        new TransactionTemplate(transactionManager).executeWithoutResult {
            lockingService.lockForSkillExpirationOrDeletion(sourceRefId)
            int barrierPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
            removal = caller.submit({ skillsService.removeSkillFromCatalog(source.projectId, source.skillId) } as Callable<Map>)
            waitForBlockedTransaction(barrierPid)
        }

        then:
        removal.get(20, TimeUnit.SECONDS).success
        skillsService.getSkillsForSubject(source.projectId, source.subjectId)*.skillId == [source.skillId]
        destinations.every { Map subject -> skillsService.getSkillsForSubject(subject.projectId, subject.subjectId).empty }

        cleanup:
        caller?.shutdown()
        assert caller == null || caller.awaitTermination(30, TimeUnit.SECONDS)
    }

    def "an import queued behind catalog removal cannot copy the unlisted skill"() {
        Map source = createSkill(1, 1, 1, 0, 1, 0, 100)
        Map destination = createSubject(2, 1)
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [source])
        skillsService.createProjectAndSubjectAndSkills(createProject(2), destination, [])
        skillsService.exportSkillToCatalog(source.projectId, source.skillId)
        Integer sourceRefId = skillDefRepo.findByProjectIdAndSkillId(source.projectId, source.skillId).id
        TransactionTemplate transaction = new TransactionTemplate(transactionManager)
        // Commit the lock row first so both requests queue for the row rather than its insertion.
        transaction.executeWithoutResult {
            lockingService.lockForSkillExpirationOrDeletion(sourceRefId)
        }
        ExecutorService callers = Executors.newFixedThreadPool(2)
        Future<Map> removal
        Future<?> importing

        when:
        transaction.executeWithoutResult {
            lockingService.lockForSkillExpirationOrDeletion(sourceRefId)
            int barrierPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
            removal = callers.submit({ skillsService.removeSkillFromCatalog(source.projectId, source.skillId) } as Callable<Map>)
            waitForBlockedTransaction(barrierPid)
            importing = callers.submit({
                skillsService.bulkImportSkillsFromCatalog(destination.projectId, destination.subjectId,
                        [[projectId: source.projectId, skillId: source.skillId]])
            } as Runnable)
            waitForSecondBlockedTransaction(new PollingConditions(timeout: 15), barrierPid)
        }
        then:
        removal.get(20, TimeUnit.SECONDS).success

        when:
        importing.get(20, TimeUnit.SECONDS)

        then:
        ExecutionException failure = thrown()
        failure.cause.message.contains('has not been shared to the catalog and may not be imported')
        skillsService.getSkillsForSubject(source.projectId, source.subjectId)*.skillId == [source.skillId]
        skillsService.getSkillsForSubject(destination.projectId, destination.subjectId).empty
        !skillDefRepo.findByProjectIdAndSkillId(destination.projectId, source.skillId)

        cleanup:
        callers?.shutdown()
        assert callers == null || callers.awaitTermination(30, TimeUnit.SECONDS)
    }

    def "#container deletion waits for activity compaction before deleting skills"() {
        Map subject = createSubject(1, 1)
        Map group = createSkillsGroup(1, 1, 20)
        Map skill = createSkill(1, 1, 1)
        skillsService.createProjectAndSubjectAndSkills(createProject(1), subject, [group])
        skillsService.assignSkillToSkillsGroup(group.skillId, skill)
        Integer skillRefId = skillDefRepo.findByProjectIdAndSkillId(skill.projectId, skill.skillId).id
        userEventService.recordEvent(skill.projectId, skillRefId, getRandomUsers(1)[0], new Date() - 14)
        ExecutorService caller = Executors.newSingleThreadExecutor()
        Future<Map> deletion

        when:
        new TransactionTemplate(transactionManager).executeWithoutResult {
            lockingService.lockEventCompaction()
            int barrierPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
            deletion = caller.submit({
                container == 'subject' ? skillsService.deleteSubject(subject) : skillsService.deleteSkill(group)
            } as Callable<Map>)
            waitForBlockedTransaction(barrierPid)
            userEventService.compactDailyEvents()
        }

        then:
        deletion.get(20, TimeUnit.SECONDS).success
        !skillDefRepo.findByProjectIdAndSkillId(skill.projectId, skill.skillId)

        cleanup:
        caller?.shutdown()
        assert caller == null || caller.awaitTermination(30, TimeUnit.SECONDS)

        where:
        container << ['subject', 'group']
    }

    def "group deletion can be retried when a child is added while it waits for locks"() {
        Map group = createSkillsGroup(1, 1, 20)
        Map firstSkill = createSkill(1, 1, 1)
        Map newSkill = createSkill(1, 1, 2)
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [group])
        skillsService.assignSkillToSkillsGroup(group.skillId, firstSkill)
        Integer firstSkillRefId = skillDefRepo.findByProjectIdAndSkillId(firstSkill.projectId, firstSkill.skillId).id
        ExecutorService caller = Executors.newSingleThreadExecutor()
        Future<Map> deletion

        when:
        new TransactionTemplate(transactionManager).executeWithoutResult {
            lockingService.lockForSkillExpirationOrDeletion(firstSkillRefId)
            int barrierPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
            deletion = caller.submit({ skillsService.deleteSkill(group) } as Callable<Map>)
            waitForBlockedTransaction(barrierPid)
            skillsService.assignSkillToSkillsGroup(group.skillId, newSkill)
        }
        deletion.get(20, TimeUnit.SECONDS)

        then:
        ExecutionException failure = thrown()
        failure.cause.message.contains('Skills changed while preparing deletion')
        skillsService.getSkillsForGroup(group.projectId, group.skillId)*.skillId.toSet() == [firstSkill.skillId, newSkill.skillId].toSet()

        when:
        skillsService.deleteSkill(group)

        then:
        skillsService.getSkillsForSubject(group.projectId, group.subjectId, true).empty

        cleanup:
        caller?.shutdown()
        assert caller == null || caller.awaitTermination(30, TimeUnit.SECONDS)
    }

    def "groups that import from each other lock their shared copies in the same order"() {
        Map firstProject = createProject(1)
        Map secondProject = createProject(2)
        Map firstSubject = createSubject(1, 1)
        Map secondSubject = createSubject(2, 1)
        Map firstGroup = createSkillsGroup(1, 1, 20)
        Map secondGroup = createSkillsGroup(2, 1, 20)
        Map firstSkill = createSkill(1, 1, 1, 0, 1, 0, 100)
        Map secondSkill = createSkill(2, 1, 2, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(firstProject, firstSubject, [firstGroup])
        skillsService.createProjectAndSubjectAndSkills(secondProject, secondSubject, [secondGroup])
        skillsService.assignSkillToSkillsGroup(firstGroup.skillId, firstSkill)
        skillsService.assignSkillToSkillsGroup(secondGroup.skillId, secondSkill)
        skillsService.exportSkillToCatalog(firstProject.projectId, firstSkill.skillId)
        skillsService.exportSkillToCatalog(secondProject.projectId, secondSkill.skillId)
        skillsService.bulkImportSkillsIntoGroupFromCatalog(secondProject.projectId, secondSubject.subjectId, secondGroup.skillId,
                [[projectId: firstProject.projectId, skillId: firstSkill.skillId]])
        skillsService.bulkImportSkillsIntoGroupFromCatalog(firstProject.projectId, firstSubject.subjectId, firstGroup.skillId,
                [[projectId: secondProject.projectId, skillId: secondSkill.skillId]])
        Integer lastCopyId = skillDefRepo.findByProjectIdAndSkillId(firstProject.projectId, secondSkill.skillId).id
        ExecutorService callers = Executors.newFixedThreadPool(2)
        Future<Map> firstDeletion
        Future<Map> secondDeletion

        when:
        new TransactionTemplate(transactionManager).executeWithoutResult {
            lockingService.lockForSkillExpirationOrDeletion(lastCopyId)
            int barrierPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
            firstDeletion = callers.submit({ skillsService.deleteSkill(firstGroup) } as Callable<Map>)
            waitForBlockedTransaction(barrierPid)
            secondDeletion = callers.submit({ skillsService.deleteSkill(secondGroup) } as Callable<Map>)
            waitForSecondBlockedTransaction(new PollingConditions(timeout: 15), barrierPid)
        }

        then:
        firstDeletion.get(20, TimeUnit.SECONDS).success
        secondDeletion.get(20, TimeUnit.SECONDS).success
        skillsService.getSkillsForSubject(firstProject.projectId, firstSubject.subjectId, true).empty
        skillsService.getSkillsForSubject(secondProject.projectId, secondSubject.subjectId, true).empty

        cleanup:
        callers?.shutdown()
        assert callers == null || callers.awaitTermination(30, TimeUnit.SECONDS)
    }

    def "deleting an individual event preserves a concurrent activity increment"() {
        Map project = createProject(1)
        Map skill = createSkill(1, 1, 1, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(project, createSubject(1, 1), [skill])
        SkillsService learner = createService(getRandomUsers(1)[0])
        assert skillsService.addSkill(skill, learner.userName).body.skillApplied
        Integer skillRefId = skillDefRepo.findByProjectIdAndSkillId(project.projectId, skill.skillId).id
        Map event = skillsService.getPerformedSkills(learner.userName, project.projectId).data.first()
        Date performedOn = userPerformedSkillRepo.findById(event.id as Integer).orElseThrow().performedOn
        ExecutorService callers = Executors.newSingleThreadExecutor()
        Future<Map> deletion

        when:
        new TransactionTemplate(transactionManager).executeWithoutResult {
            // Unapplied reports increment activity without acquiring the learner's progress locks.
            userEventService.recordEvent(project.projectId, skillRefId, learner.userName, performedOn)
            int barrierPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
            deletion = callers.submit({ skillsService.deleteSkillEvent([
                    projectId: project.projectId, skillId: skill.skillId, userId: learner.userName, timestamp: performedOn.time]) } as Callable<Map>)
            waitForBlockedTransaction(barrierPid)
        }

        then:
        deletion.get(20, TimeUnit.SECONDS).success
        learner.getSkillsSummaryForCurrentUser(project.projectId).points == 0
        userEventService.getUserEventCountsForSkillId(project.projectId, skill.skillId, performedOn - 1)*.count.sum(0) == 1

        cleanup:
        callers?.shutdown()
        assert callers == null || callers.awaitTermination(30, TimeUnit.SECONDS)
    }

    private void waitForBlockedTransaction(int barrierPid) {
        new PollingConditions(timeout: 15).eventually {
            assert jdbcTemplate.queryForObject('''select count(*) from pg_locks
                where not granted and ? = any(pg_blocking_pids(pid))''', Integer, barrierPid) > 0
        }
    }

    def "#expirationType expiration waits for Remove User before moving the learner's achievement"() {
        String projectId = 'TestProject1'
        Map skill = createSkill(1, 1, 1, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [skill])
        String userId = getRandomUsers(1)[0]
        SkillsService learner = createService(userId)
        assert skillsService.addSkill(skill, userId, new Date() - 10).body.skillApplied
        skillAttributeService.saveAttrs(projectId, skill.skillId, SkillAttributesDef.SkillAttributesType.AchievementExpiration,
                new ExpirationAttrs(expirationType: expirationType, every: 7, nextExpirationDate: new Date() - 1))
        SkillAttributesDef attributes = expirationService.getSkillAttributesForExpirationCheck().first()
        ExecutorService callers = Executors.newFixedThreadPool(2)
        Future<Map> removal
        Future<?> expiration

        when:
        new TransactionTemplate(transactionManager).executeWithoutResult {
            // Pause removal after it takes the reporting lock but before it deletes progress.
            lockingService.lockForSkillsCatalogFinalizationInit(projectId)
            int barrierPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
            removal = callers.submit({ skillsService.removeUserFromProject(projectId, userId) } as Callable<Map>)
            PollingConditions conditions = new PollingConditions(timeout: 15)
            conditions.eventually {
                assert jdbcTemplate.queryForObject('''select count(*) from pg_locks
                    where not granted and ? = any(pg_blocking_pids(pid))''', Integer, barrierPid) > 0
            }
            expiration = callers.submit({ expirationService.checkAndExpireIfNecessary(attributes) } as Runnable)
            conditions.eventually {
                assert jdbcTemplate.queryForObject('''select count(*) from pg_locks expiration
                    where not expiration.granted and exists (
                        select 1 from pg_locks removal where not removal.granted
                        and ? = any(pg_blocking_pids(removal.pid))
                        and removal.pid = any(pg_blocking_pids(expiration.pid))
                    )''', Integer, barrierPid) > 0
            }
        }
        Map removed = removal.get(20, TimeUnit.SECONDS)
        expiration.get(20, TimeUnit.SECONDS)

        then:
        removed.success
        skillsService.getProjectUsers(projectId).count == 0
        skillsService.getPerformedSkills(userId, projectId).totalCount == 0
        skillsService.getExpiredSkills(projectId, '', '').totalCount == 0
        learner.getSkillsSummaryForCurrentUser(projectId).points == 0

        cleanup:
        callers?.shutdown()
        assert callers == null || callers.awaitTermination(30, TimeUnit.SECONDS)

        where:
        expirationType << [ExpirationAttrs.DAILY, ExpirationAttrs.MONTHLY, ExpirationAttrs.YEARLY]
    }

    def "daily expiration releases each learner lock before waiting for the next learner and preserves renewed credit"() {
        String projectId = 'TestProject1'
        Map skill = createSkill(1, 1, 1, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [skill])
        List<String> users = getRandomUsers(2).sort()
        String userId = users[1]
        SkillsService learner = createService(userId)
        users.each { String user -> assert skillsService.addSkill(skill, user, new Date() - 10).body.skillApplied }
        skillsService.saveSkillExpirationAttributes(projectId, skill.skillId, [expirationType: ExpirationAttrs.DAILY, every: 7])
        SkillAttributesDef attributes = expirationService.getSkillAttributesForExpirationCheck().first()
        ExecutorService caller = Executors.newSingleThreadExecutor()
        Future<?> expiration

        when:
        new TransactionTemplate(transactionManager).executeWithoutResult {
            lockingService.lockForLearnerProgress(userId)
            lockingService.lockForSkillReporting(userId, projectId)
            int barrierPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
            expiration = caller.submit({ expirationService.checkAndExpireIfNecessary(attributes) } as Runnable)
            new PollingConditions(timeout: 15).eventually {
                assert jdbcTemplate.queryForObject('''select count(*) from pg_locks
                    where not granted and ? = any(pg_blocking_pids(pid))''', Integer, barrierPid) > 0
            }
            // The first learner's expiration is committed even though the second is blocked.
            assert skillsService.getExpiredSkills(projectId, '', '').data*.userId == [users[0]]
            jdbcTemplate.execute("set local lock_timeout = '5s'")
            lockingService.lockForLearnerProgress(users[0])
            def renewed = skillEventsTransactionalService.reportSkillInternal(projectId, skill.skillId, userId, new Date())
            assert renewed.skillApplied
            assert renewed.explanation == 'Skill Achievement retained'
        }
        expiration.get(20, TimeUnit.SECONDS)

        then:
        learner.getSkillsSummaryForCurrentUser(projectId).points == 100
        skillsService.getPerformedSkills(userId, projectId).totalCount == 1
        skillsService.getExpiredSkills(projectId, '', '').data*.userId == [users[0]]

        cleanup:
        caller?.shutdown()
        assert caller == null || caller.awaitTermination(30, TimeUnit.SECONDS)
    }

    def "#expirationType expiration defers a blocked learner and processes later learners and projects"() {
        String projectId = 'TestProject1'
        Map skill = createSkill(1, 1, 1, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [skill])
        Map unrelatedSkill = createSkill(2, 1, 1, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(createProject(2), createSubject(2, 1), [unrelatedSkill])
        List<String> users = getRandomUsers(2).sort()
        for (String userId : users) {
            assert skillsService.addSkill(skill, userId, new Date() - 10).body.skillApplied
        }
        assert skillsService.addSkill(unrelatedSkill, users[1], new Date() - 10).body.skillApplied
        skillAttributeService.saveAttrs(projectId, skill.skillId, SkillAttributesDef.SkillAttributesType.AchievementExpiration,
                new ExpirationAttrs(expirationType: expirationType, every: 7, nextExpirationDate: new Date() - 1))
        skillsService.saveSkillExpirationAttributes('TestProject2', unrelatedSkill.skillId, [expirationType: ExpirationAttrs.DAILY, every: 7])
        ExecutorService caller = Executors.newSingleThreadExecutor()

        when:
        new TransactionTemplate(transactionManager).executeWithoutResult {
            lockingService.lockForLearnerProgress(users[0])
            Future<Boolean> deferred = caller.submit({
                try {
                    expirationExecutor.removeExpiredUserAchievements()
                    return false
                } catch (Exception ex) {
                    assert UserAchievementExpirationService.isLockUnavailable(ex)
                    return true
                }
            } as Callable<Boolean>)
            assert deferred.get(15, TimeUnit.SECONDS)
            // Expiration must release the global lock even though the learner is still blocked.
            jdbcTemplate.execute("set local lock_timeout = '1s'")
            assert lockingService.lockEventCompaction()
            assert skillsService.getExpiredSkills(projectId, '', '').data*.userId == [users[1]]
            assert skillsService.getExpiredSkills('TestProject2', '', '').data*.userId == [users[1]]
            assert !settingsService.getGlobalSetting(ExpireUserAchievementsTaskExecutor.SKILL_EXPIRATION_LAST_RUN_DATE,
                    ExpireUserAchievementsTaskExecutor.SCHEDULED_SETTING_GROUP)
        }
        expirationExecutor.removeExpiredUserAchievements()

        then:
        skillsService.getExpiredSkills(projectId, '', '').data*.userId.sort() == users
        skillsService.getPerformedSkills(users[0], projectId).totalCount == 0
        settingsService.getGlobalSetting(ExpireUserAchievementsTaskExecutor.SKILL_EXPIRATION_LAST_RUN_DATE,
                ExpireUserAchievementsTaskExecutor.SCHEDULED_SETTING_GROUP)

        cleanup:
        caller?.shutdown()
        assert caller == null || caller.awaitTermination(30, TimeUnit.SECONDS)
        where:
        expirationType << [ExpirationAttrs.DAILY, ExpirationAttrs.MONTHLY]
    }

    def "daily expiration skips a stored out-of-range interval and expires skills in another project"() {
        Map invalidSkill = createSkill(1, 1, 1, 0, 1, 0, 100)
        Map validSkill = createSkill(2, 1, 1, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [invalidSkill])
        skillsService.createProjectAndSubjectAndSkills(createProject(2), createSubject(2, 1), [validSkill])
        String userId = getRandomUsers(1)[0]
        Date performedOn = new Date() - 10
        assert skillsService.addSkill(invalidSkill, userId, performedOn).body.skillApplied
        assert skillsService.addSkill(validSkill, userId, performedOn).body.skillApplied

        // Bypass the save endpoint to simulate a policy stored before validation was added.
        skillAttributeService.saveAttrs(invalidSkill.projectId, invalidSkill.skillId, SkillAttributesDef.SkillAttributesType.AchievementExpiration,
                new ExpirationAttrs(expirationType: ExpirationAttrs.DAILY, every: Integer.MAX_VALUE))
        skillsService.saveSkillExpirationAttributes(validSkill.projectId, validSkill.skillId,
                [expirationType: ExpirationAttrs.DAILY, every: 7])

        when:
        int skippedSkills = expirationService.checkAndExpireSkills(expirationService.getSkillAttributesForExpirationCheck())

        then:
        skippedSkills == 1
        skillsService.getPerformedSkills(userId, invalidSkill.projectId).data*.skillId == [invalidSkill.skillId]
        skillsService.getExpiredSkills(invalidSkill.projectId, '', '').data.empty
        skillsService.getPerformedSkills(userId, validSkill.projectId).totalCount == 0
        skillsService.getExpiredSkills(validSkill.projectId, '', '').data*.userId == [userId]
    }

    def "#expirationType expiration processes later projects when calendar #phase is blocked"() {
        String projectId = 'TestProject1'
        String otherProjectId = 'TestProject2'
        Map skill = createSkill(1, 1, 1, 0, 1, 0, 100)
        Map otherSkill = createSkill(2, 1, 1, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [skill])
        skillsService.createProjectAndSubjectAndSkills(createProject(2), createSubject(2, 1), [otherSkill])
        String userId = getRandomUsers(1)[0]
        assert skillsService.addSkill(skill, userId, new Date() - 10).body.skillApplied
        assert skillsService.addSkill(otherSkill, userId, new Date() - 10).body.skillApplied
        skillAttributeService.saveAttrs(projectId, skill.skillId, SkillAttributesDef.SkillAttributesType.AchievementExpiration,
                new ExpirationAttrs(expirationType: expirationType, every: 1, nextExpirationDate: new Date() - 1))
        skillsService.saveSkillExpirationAttributes(otherProjectId, otherSkill.skillId, [expirationType: ExpirationAttrs.DAILY, every: 7])
        List<SkillAttributesDef> settings = expirationService.getSkillAttributesForExpirationCheck().sort { it.id }
        Integer calendarSettingsId = settings.first().id
        // Reject the chosen phase when it writes its settings, after acquiring its locks.
        String cutoffCondition = phase == 'start' ? 'is null' : 'is not null'
        jdbcTemplate.execute("""create function calendar_expiration_test_failure() returns trigger language plpgsql as \$\$
            begin
                if old.id = ${calendarSettingsId} and (old.attributes::jsonb ->> 'calendarCycleCutoff') ${cutoffCondition} then
                    raise exception 'simulated calendar expiration lock timeout' using errcode = '55P03';
                end if;
                return new;
            end;
            \$\$""")
        jdbcTemplate.execute('''create trigger calendar_expiration_test_failure before update on skill_attributes_definition
            for each row execute function calendar_expiration_test_failure()''')

        when:
        expirationService.checkAndExpireSkills(settings)

        then:
        Exception failure = thrown()
        UserAchievementExpirationService.isLockUnavailable(failure)
        skillsService.getExpiredSkills(otherProjectId, '', '').data*.userId == [userId]
        skillsService.getExpiredSkills(projectId, '', '').data*.userId == (phase == 'start' ? [] : [userId])

        when:
        jdbcTemplate.execute('drop trigger calendar_expiration_test_failure on skill_attributes_definition')
        expirationExecutor.removeExpiredUserAchievements()

        then:
        skillsService.getExpiredSkills(projectId, '', '').data*.userId == [userId]
        skillsService.getPerformedSkills(userId, projectId).totalCount == 0
        SkillAttributesDef updated = expirationService.getSkillAttributesForExpirationCheck().find { it.id == calendarSettingsId }
        ExpirationAttrs updatedAttrs = skillAttributeService.convertAttrs(updated, ExpirationAttrs)
        updatedAttrs.calendarCycleCutoff == null
        updatedAttrs.nextExpirationDate.after(new Date())
        settingsService.getGlobalSetting(ExpireUserAchievementsTaskExecutor.SKILL_EXPIRATION_LAST_RUN_DATE,
                ExpireUserAchievementsTaskExecutor.SCHEDULED_SETTING_GROUP)

        cleanup:
        jdbcTemplate.execute('drop trigger if exists calendar_expiration_test_failure on skill_attributes_definition')
        jdbcTemplate.execute('drop function if exists calendar_expiration_test_failure()')

        where:
        expirationType         | phase
        ExpirationAttrs.MONTHLY | 'start'
        ExpirationAttrs.MONTHLY | 'finish'
        ExpirationAttrs.YEARLY  | 'start'
        ExpirationAttrs.YEARLY  | 'finish'
    }

    def "the #expirationType expiration sweep retries a transient #failureType before marking the day complete"() {
        String projectId = 'TestProject1'
        Map skill = createSkill(1, 1, 1, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [skill])
        String userId = getRandomUsers(1)[0]
        assert skillsService.addSkill(skill, userId, new Date() - 10).body.skillApplied
        skillAttributeService.saveAttrs(projectId, skill.skillId, SkillAttributesDef.SkillAttributesType.AchievementExpiration,
                new ExpirationAttrs(expirationType: expirationType, every: 7, nextExpirationDate: new Date() - 1))
        jdbcTemplate.execute('create sequence expiration_retry_test_attempts')
        jdbcTemplate.execute("""create function expiration_retry_test_failure() returns trigger language plpgsql as \$\$
            begin
                if nextval('expiration_retry_test_attempts') = 1 then
                    raise exception 'simulated expiration candidate failure' using errcode = '${sqlState}';
                end if;
                return new;
            end;
            \$\$""")
        jdbcTemplate.execute('''create trigger expiration_retry_test_failure before insert on expired_user_achievement
            for each row execute function expiration_retry_test_failure()''')

        when:
        expirationExecutor.removeExpiredUserAchievements()

        then:
        skillsService.getExpiredSkills(projectId, '', '').data*.userId == [userId]
        skillsService.getPerformedSkills(userId, projectId).totalCount == 0
        settingsService.getGlobalSetting(ExpireUserAchievementsTaskExecutor.SKILL_EXPIRATION_LAST_RUN_DATE,
                ExpireUserAchievementsTaskExecutor.SCHEDULED_SETTING_GROUP)

        cleanup:
        jdbcTemplate.execute('drop trigger if exists expiration_retry_test_failure on expired_user_achievement')
        jdbcTemplate.execute('drop function if exists expiration_retry_test_failure()')
        jdbcTemplate.execute('drop sequence if exists expiration_retry_test_attempts')

        where:
        expirationType          | failureType    | sqlState
        ExpirationAttrs.DAILY   | 'lock timeout' | '55P03'
        ExpirationAttrs.DAILY   | 'deadlock'     | '40P01'
        ExpirationAttrs.MONTHLY | 'deadlock'     | '40P01'
        ExpirationAttrs.YEARLY  | 'deadlock'     | '40P01'
    }

    def "a persistent daily expiration failure leaves only the failing learner's credit for the next sweep"() {
        String projectId = 'TestProject1'
        Map skill = createSkill(1, 1, 1, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [skill])
        List<String> userIds = getRandomUsers(3).sort()
        SkillsService failing = createService(userIds[0])
        SkillsService successful = createService(userIds[1])
        SkillsService later = createService(userIds[2])
        assert skillsService.addSkill(skill, failing.userName, new Date() - 10).body.skillApplied
        assert skillsService.addSkill(skill, successful.userName, new Date() - 10).body.skillApplied
        skillAttributeService.saveAttrs(projectId, skill.skillId, SkillAttributesDef.SkillAttributesType.AchievementExpiration,
                new ExpirationAttrs(expirationType: ExpirationAttrs.DAILY, every: 7))
        jdbcTemplate.execute("""create function daily_expiration_test_failure() returns trigger language plpgsql as \$\$
            begin
                if new.user_id = '${failing.userName}' and new.project_id = '${projectId}' then
                    raise exception 'injected daily expiration failure';
                end if;
                return new;
            end;
            \$\$""")
        jdbcTemplate.execute('''create trigger daily_expiration_test_failure before insert on expired_user_achievement
            for each row execute function daily_expiration_test_failure()''')

        when:
        expirationExecutor.removeExpiredUserAchievements()

        then:
        Exception firstFailure = thrown()
        firstFailure.message.contains('injected daily expiration failure')
        failing.getSkillsSummaryForCurrentUser(projectId).points == 100
        successful.getSkillsSummaryForCurrentUser(projectId).points == 0
        skillsService.getExpiredSkills(projectId, '', '').data*.userId == [successful.userName]

        when:
        assert skillsService.addSkill(skill, later.userName, new Date() - 10).body.skillApplied
        expirationExecutor.removeExpiredUserAchievements()

        then:
        Exception secondFailure = thrown()
        secondFailure.message.contains('injected daily expiration failure')
        failing.getSkillsSummaryForCurrentUser(projectId).points == 100
        later.getSkillsSummaryForCurrentUser(projectId).points == 0
        skillsService.getExpiredSkills(projectId, '', '').data*.userId.sort() == userIds.tail()

        cleanup:
        jdbcTemplate.execute('drop trigger if exists daily_expiration_test_failure on expired_user_achievement')
        jdbcTemplate.execute('drop function if exists daily_expiration_test_failure()')
    }

    @Unroll
    def "#entryPoint expiration removes quiz credit and the passed attempt without an audit actor"() {
        Map quiz = QuizDefFactory.createQuiz(1)
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs(QuizDefFactory.createChoiceQuestions(1, 1, 2))
        Map skill = createSkill(1, 1, 1, 0, 1, 0, 100) + [selfReportingType: SelfReportingType.Quiz, quizId: quiz.quizId]
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [skill])
        SkillsService learner = createService(getRandomUsers(1)[0])
        Map attempt = learner.startQuizAttempt(quiz.quizId).body
        learner.reportQuizAnswer(quiz.quizId, attempt.id, attempt.questions[0].answerOptions[0].id)
        assert learner.completeQuizAttempt(quiz.quizId, attempt.id).body.passed
        assert learner.getSkillsSummaryForCurrentUser('TestProject1').points == 100
        skillAttributeService.saveAttrs('TestProject1', skill.skillId, SkillAttributesDef.SkillAttributesType.AchievementExpiration,
                new ExpirationAttrs(expirationType: ExpirationAttrs.MONTHLY, every: 1, nextExpirationDate: new Date() - 1))

        when:
        if (entryPoint == 'scheduled') {
            TaskInstance<ExpireUserAchievements> instance = new TaskInstance<>(expirationTask.name, RecurringTask.INSTANCE)
            expirationTask.execute(instance, null)
        } else {
            expirationExecutor.removeExpiredUserAchievements()
        }
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        then:
        learner.getSkillsSummaryForCurrentUser('TestProject1').points == 0
        skillsService.getQuizRuns(quiz.quizId).totalCount == 0
        skillsService.getExpiredSkills('TestProject1', '', '').data*.skillId == [skill.skillId]

        where:
        entryPoint << ['scheduled', 'direct']
    }

    def "Honor System conversion keeps approved credit and applies the pending request once"() {
        String projectId = 'TestProject1'
        Map skill = createSkill(1, 1, 1, 0, 3, 0, 100) + [selfReportingType: SelfReportingType.Approval]
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [skill])
        SkillsService learner = createService(getRandomUsers(1)[0])
        assert learner.addSkill(skill).body.explanation == 'Skill was submitted for approval'
        List<Integer> approvalIds = skillsService.getApprovals(projectId, 20, 1, 'requestedOn', false, '', '').data*.id
        skillsService.approve(projectId, approvalIds)
        assert learner.getSkillsSummaryForCurrentUser(projectId).points == 100
        assert learner.addSkill(skill).body.explanation == 'Skill was submitted for approval'

        when:
        skillsService.createSkill(skill + [selfReportingType: SelfReportingType.HonorSystem])

        then:
        learner.getSkillsSummaryForCurrentUser(projectId).points == 200
        skillsService.getPerformedSkills(learner.userName, projectId).totalCount == 2
        skillsService.getApprovals(projectId, 20, 1, 'requestedOn', false, '', '').data.isEmpty()
    }

    def "an Honor System edit includes an approval request already in flight"() {
        String projectId = 'TestProject1'
        Map skill = createSkill(1, 1, 1, 0, 1, 0, 100) + [selfReportingType: SelfReportingType.Approval]
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [skill])
        SkillsService learner = createService(getRandomUsers(1)[0])
        ExecutorService caller = Executors.newFixedThreadPool(2)
        Future<Map> report
        Future<?> conversion

        when:
        new TransactionTemplate(transactionManager).executeWithoutResult {
            lockingService.lockForLearnerProgress(learner.userName)
            int barrierPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
            report = caller.submit({ learner.addSkill(skill).body } as Callable<Map>)
            PollingConditions conditions = new PollingConditions(timeout: 15)
            conditions.eventually {
                assert jdbcTemplate.queryForObject('''select count(*) from pg_locks
                    where not granted and ? = any(pg_blocking_pids(pid))''', Integer, barrierPid) > 0
            }
            conversion = caller.submit({ skillsService.createSkill(skill + [selfReportingType: SelfReportingType.HonorSystem]) } as Runnable)
            waitForSecondBlockedTransaction(conditions, barrierPid)
        }
        conversion.get(20, TimeUnit.SECONDS)

        then:
        report.get(20, TimeUnit.SECONDS).explanation == 'Skill was submitted for approval'
        learner.getSkillsSummaryForCurrentUser(projectId).points == 100
        skillsService.getApprovals(projectId, 20, 1, 'requestedOn', false, '', '').data.isEmpty()

        cleanup:
        caller?.shutdown()
        assert caller == null || caller.awaitTermination(30, TimeUnit.SECONDS)
    }

    def "a concurrent #decision cannot change a request already approved by another reviewer"() {
        String projectId = 'TestProject1'
        Map skill = createSkill(1, 1, 1, 0, 2, 0, 100) + [selfReportingType: SelfReportingType.Approval]
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [skill])
        List<String> users = getRandomUsers(2)
        SkillsService learner = createService(users[0])
        SkillsService secondReviewer = createService(users[1])
        skillsService.addProjectAdmin(projectId, secondReviewer.userName)
        assert learner.addSkill(skill).body.explanation == 'Skill was submitted for approval'
        List<Integer> approvalIds = skillsService.getApprovals(projectId, 20, 1, 'requestedOn', false).data*.id
        assert approvalIds.size() == 1
        ExecutorService callers = Executors.newFixedThreadPool(2)
        Future<?> firstDecision
        Future<?> secondDecision

        when:
        new TransactionTemplate(transactionManager).executeWithoutResult {
            lockingService.lockForLearnerProgress(learner.userName)
            int barrierPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
            firstDecision = callers.submit({ skillsService.approve(projectId, approvalIds, 'First decision') } as Runnable)
            PollingConditions conditions = new PollingConditions(timeout: 15)
            conditions.eventually {
                assert jdbcTemplate.queryForObject('''select count(*) from pg_locks
                    where not granted and ? = any(pg_blocking_pids(pid))''', Integer, barrierPid) > 0
            }
            secondDecision = callers.submit({
                if (decision == 'rejection') {
                    secondReviewer.rejectSkillApprovals(projectId, approvalIds, 'Second decision')
                } else {
                    secondReviewer.approve(projectId, approvalIds, 'Second decision')
                }
            } as Runnable)
            waitForSecondBlockedTransaction(conditions, barrierPid)
        }
        firstDecision.get(20, TimeUnit.SECONDS)
        secondDecision.get(20, TimeUnit.SECONDS)

        then:
        learner.getSkillsSummaryForCurrentUser(projectId).points == 100
        skillsService.getPerformedSkills(learner.userName, projectId).totalCount == 1
        Map history = skillsService.getApprovalsHistory(projectId, 20, 1, 'requestedOn', false)
        history.data*.message == ['First decision']
        history.data*.rejectedOn == [null]

        cleanup:
        callers?.shutdown()
        assert callers == null || callers.awaitTermination(30, TimeUnit.SECONDS)

        where:
        decision << ['approval', 'rejection']
    }

    def "failed approval conversion rolls back the edit and retry cannot restore a removed learner"() {
        String projectId = 'TestProject1'
        Map skill = createSkill(1, 1, 1, 0, 1, 0, 100) + [selfReportingType: SelfReportingType.Approval]
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [skill])
        List<SkillsService> learners = getRandomUsers(3).collect { createService(it) }
        SkillsService successful = learners[0]
        SkillsService retrying = learners[1]
        SkillsService removed = learners[2]
        learners.each { SkillsService learner ->
            assert learner.addSkill(skill).body.explanation == 'Skill was submitted for approval'
        }
        jdbcTemplate.execute("""create function skill_edit_credit_test_failure() returns trigger language plpgsql as \$\$
            begin
                if new.user_id = '${retrying.userName}' and new.project_id = '${projectId}' then
                    raise exception 'injected skill edit credit failure';
                end if;
                return new;
            end;
            \$\$""")
        jdbcTemplate.execute('''create trigger skill_edit_credit_test_failure before insert on user_performed_skill
            for each row execute function skill_edit_credit_test_failure()''')
        ExecutorService caller = Executors.newSingleThreadExecutor()
        Future<?> conversion

        when:
        new TransactionTemplate(transactionManager).executeWithoutResult {
            lockingService.lockEventCompaction()
            lockingService.lockForLearnerProgress(removed.userName)
            int barrierPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
            conversion = caller.submit({ skillsService.createSkill(skill + [selfReportingType: SelfReportingType.HonorSystem]) } as Runnable)
            new PollingConditions(timeout: 15).eventually {
                assert jdbcTemplate.queryForObject('''select count(*) from pg_locks
                    where not granted and ? = any(pg_blocking_pids(pid))''', Integer, barrierPid) > 0
            }
            // Call on this thread to retain the transaction's locks, with the same actor as the admin API.
            SecurityContext previousContext = SecurityContextHolder.getContext()
            SecurityContext adminContext = SecurityContextHolder.createEmptyContext()
            adminContext.authentication = UsernamePasswordAuthenticationToken.authenticated(
                    new UserInfo(username: skillsService.userName), null, [])
            SecurityContextHolder.setContext(adminContext)
            try {
                assert skillEventAdminService.removeUserFromProject(projectId, removed.userName).success
            } finally {
                SecurityContextHolder.setContext(previousContext)
            }
        }
        conversion.get(20, TimeUnit.SECONDS)

        then:
        thrown(ExecutionException)
        successful.getSkillsSummaryForCurrentUser(projectId).points == 0
        retrying.getSkillsSummaryForCurrentUser(projectId).points == 0
        removed.getSkillsSummaryForCurrentUser(projectId).points == 0
        skillsService.getApprovals(projectId, 20, 1, 'requestedOn', false, '', '').data*.userId.sort() ==
                [successful.userName, retrying.userName].sort()

        when:
        jdbcTemplate.execute('drop trigger skill_edit_credit_test_failure on user_performed_skill')
        skillsService.createSkill(skill + [selfReportingType: SelfReportingType.HonorSystem])

        then:
        successful.getSkillsSummaryForCurrentUser(projectId).points == 100
        retrying.getSkillsSummaryForCurrentUser(projectId).points == 100
        removed.getSkillsSummaryForCurrentUser(projectId).points == 0
        skillsService.getPerformedSkills(successful.userName, projectId).totalCount == 1
        skillsService.getPerformedSkills(retrying.userName, projectId).totalCount == 1
        skillsService.getProjectUsers(projectId).count == 2

        cleanup:
        caller?.shutdown()
        assert caller == null || caller.awaitTermination(30, TimeUnit.SECONDS)
        jdbcTemplate.execute('drop trigger if exists skill_edit_credit_test_failure on user_performed_skill')
        jdbcTemplate.execute('drop function if exists skill_edit_credit_test_failure()')

    }

    def "expiring a group child reconciles only the affected learners and retains qualifying groups"() {
        String projectId = 'TestProject1'
        String subjectId = 'TestSubject1'
        Map group = createSkillsGroup(1, 1, 1)
        Map expiring = createSkill(1, 1, 2, 0, 1, 0, 100)
        Map remaining = createSkill(1, 1, 3, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [group])
        [expiring, remaining].each { Map child -> skillsService.assignSkillToSkillsGroup(group.skillId, child) }
        skillsService.updateSkill(group + [numSkillsRequired: 1], null)
        List<SkillsService> learners = getRandomUsers(3).collect { createService(it) }
        assert skillsService.addSkill(expiring, learners[0].userName, new Date() - 10).body.skillApplied
        assert skillsService.addSkill(expiring, learners[1].userName, new Date() - 10).body.skillApplied
        assert learners[1].addSkill(remaining).body.skillApplied
        assert learners[2].addSkill(expiring).body.skillApplied
        Closure groupAchievement = { SkillsService learner ->
            learner.getSubjectDescriptions(projectId, subjectId).find { it.skillId == group.skillId }.achievedOn
        }
        List before = learners.collect { groupAchievement(it) }
        assert before.every { it }
        skillsService.saveSkillExpirationAttributes(projectId, expiring.skillId, [expirationType: ExpirationAttrs.DAILY, every: 7])

        when:
        expirationService.checkAndExpireIfNecessary(expirationService.getSkillAttributesForExpirationCheck().first())

        then:
        learners.collect { groupAchievement(it) } == [null, before[1], before[2]]
        learners.collect { it.getSkillsSummaryForCurrentUser(projectId).points } == [0, 100, 100]
    }

    def "#expirationType expiration continues past a persistently failing learner and retries with its original cutoff"() {
        String projectId = 'TestProject1'
        Map skill = createSkill(1, 1, 1, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [skill])
        List<String> users = getRandomUsers(3)
        users.each { String userId -> assert skillsService.addSkill(skill, userId, new Date() - 10).body.skillApplied }
        Map<String, String> usernamesByStoredId = users.collectEntries { String username ->
            [(userAttrsRepo.findByUserIdIgnoreCase(username).userId): username]
        }
        // Calendar expiration processes learners in stored user ID order.
        List<String> storedUserIds = usernamesByStoredId.keySet().sort()
        SkillsService firstLearner = createService(usernamesByStoredId[storedUserIds[0]])
        SkillsService failingLearner = createService(usernamesByStoredId[storedUserIds[1]])
        SkillsService laterLearner = createService(usernamesByStoredId[storedUserIds[2]])
        Date dueDate = new Date() - 1
        skillAttributeService.saveAttrs(projectId, skill.skillId, SkillAttributesDef.SkillAttributesType.AchievementExpiration,
                new ExpirationAttrs(expirationType: expirationType, every: 1, nextExpirationDate: dueDate))
        jdbcTemplate.execute("""create function calendar_expiration_test_failure() returns trigger language plpgsql as \$\$
            begin
                if new.user_id = '${storedUserIds[1]}' then
                    raise exception 'injected calendar expiration failure';
                end if;
                return new;
            end;
            \$\$""")
        jdbcTemplate.execute('''create trigger calendar_expiration_test_failure before insert on expired_user_achievement
            for each row execute function calendar_expiration_test_failure()''')

        when:
        expirationExecutor.removeExpiredUserAchievements()

        then:
        Exception failure = thrown()
        failure.message.contains('injected calendar expiration failure')
        firstLearner.getSkillsSummaryForCurrentUser(projectId).points == 0
        failingLearner.getSkillsSummaryForCurrentUser(projectId).points == 100
        laterLearner.getSkillsSummaryForCurrentUser(projectId).points == 0
        skillsService.getExpiredSkills(projectId, '', '').data*.userId.sort() == [storedUserIds[0], storedUserIds[2]]
        ExpirationAttrs pendingCycle = skillAttributeService.convertAttrs(expirationService.getSkillAttributesForExpirationCheck().first(), ExpirationAttrs)
        pendingCycle.nextExpirationDate == dueDate
        pendingCycle.calendarCycleCutoff != null
        !settingsService.getGlobalSetting(ExpireUserAchievementsTaskExecutor.SKILL_EXPIRATION_LAST_RUN_DATE,
                ExpireUserAchievementsTaskExecutor.SCHEDULED_SETTING_GROUP)

        when:
        jdbcTemplate.execute('drop trigger calendar_expiration_test_failure on expired_user_achievement')
        // The report is backdated, but its credit was recorded after the persisted cutoff.
        assert skillsService.addSkill(skill, firstLearner.userName, new Date() - 10).body.skillApplied
        expirationExecutor.removeExpiredUserAchievements()

        then:
        firstLearner.getSkillsSummaryForCurrentUser(projectId).points == 100
        failingLearner.getSkillsSummaryForCurrentUser(projectId).points == 0
        laterLearner.getSkillsSummaryForCurrentUser(projectId).points == 0
        skillsService.getExpiredSkills(projectId, '', '').data*.userId.sort() == storedUserIds
        ExpirationAttrs completedCycle = skillAttributeService.convertAttrs(expirationService.getSkillAttributesForExpirationCheck().first(), ExpirationAttrs)
        completedCycle.nextExpirationDate.after(new Date())
        completedCycle.calendarCycleCutoff == null
        settingsService.getGlobalSetting(ExpireUserAchievementsTaskExecutor.SKILL_EXPIRATION_LAST_RUN_DATE,
                ExpireUserAchievementsTaskExecutor.SCHEDULED_SETTING_GROUP)

        cleanup:
        jdbcTemplate.execute('drop trigger if exists calendar_expiration_test_failure on expired_user_achievement')
        jdbcTemplate.execute('drop function if exists calendar_expiration_test_failure()')

        where:
        expirationType << [ExpirationAttrs.MONTHLY, ExpirationAttrs.YEARLY]
    }

    def "#expirationType expiration preserves a retake submitted before the cutoff and passed after it at maximum points"() {
        Map quiz = QuizDefFactory.createQuiz(1)
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs([QuizDefFactory.createTextInputQuestion(1, 1)])
        skillsService.saveQuizSettings(quiz.quizId, [[setting: QuizSettings.MultipleTakes.setting, value: true]])
        Map skill = createSkill(1, 1, 1, 0, 1, 0, 100) + [selfReportingType: SelfReportingType.Quiz, quizId: quiz.quizId]
        String projectId = skill.projectId
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [skill])
        SkillsService learner = createService(getRandomUsers(1)[0])

        Map firstAttempt = learner.startQuizAttempt(quiz.quizId).body
        Integer firstAnswerId = firstAttempt.questions[0].answerOptions[0].id
        learner.reportQuizAnswer(quiz.quizId, firstAttempt.id, firstAnswerId, [isSelected: true, answerText: 'First answer'])
        assert learner.completeQuizAttempt(quiz.quizId, firstAttempt.id).body.needsGrading
        assert skillsService.gradeAnswer(learner.userName, quiz.quizId, firstAttempt.id, firstAnswerId, true).body.doneGradingAttempt
        assert learner.getSkillsSummaryForCurrentUser(projectId).points == 100
        Integer eventId = skillsService.getPerformedSkills(learner.userName, projectId).data.first().id as Integer
        UserPerformedSkill event = userPerformedSkillRepo.findById(eventId).orElseThrow()

        Map retake = learner.startQuizAttempt(quiz.quizId).body
        Integer retakeAnswerId = retake.questions[0].answerOptions[0].id
        learner.reportQuizAnswer(quiz.quizId, retake.id, retakeAnswerId, [isSelected: true, answerText: 'Retake answer'])
        assert learner.completeQuizAttempt(quiz.quizId, retake.id).body.needsGrading

        // Reconstruct a cycle that started after submission but has not processed this learner yet.
        Date cutoff = new Date() - 1
        Date oldCredit = cutoff - 1
        jdbcTemplate.update('update user_quiz_attempt set completed = ?, updated = ? where id in (?, ?)',
                oldCredit, oldCredit, firstAttempt.id, retake.id)
        jdbcTemplate.update('update user_performed_skill set created = ?, updated = ? where id = ?', oldCredit, oldCredit, eventId)
        jdbcTemplate.update('update user_achievement set created = ? where skill_ref_id = ? and user_id = ?',
                oldCredit, event.skillRefId, event.userId)
        skillAttributeService.saveAttrs(projectId, skill.skillId, SkillAttributesDef.SkillAttributesType.AchievementExpiration,
                new ExpirationAttrs(expirationType: expirationType, every: 1, nextExpirationDate: cutoff, calendarCycleCutoff: cutoff))

        when:
        assert skillsService.gradeAnswer(learner.userName, quiz.quizId, retake.id, retakeAnswerId, true).body.doneGradingAttempt
        assert skillsService.getPerformedSkills(learner.userName, projectId).totalCount == 1
        assert userPerformedSkillRepo.findById(eventId).orElseThrow().updated.before(cutoff)
        expirationService.checkAndExpireIfNecessary(expirationService.getSkillAttributesForExpirationCheck().first())

        then:
        learner.getSkillsSummaryForCurrentUser(projectId).points == 100
        skillsService.getPerformedSkills(learner.userName, projectId).data.collect { it.id as Integer } == [eventId]
        skillsService.getQuizRuns(quiz.quizId).data.collect { it.attemptId as Integer }.toSet() ==
                [firstAttempt.id as Integer, retake.id as Integer].toSet()
        skillsService.getExpiredSkills(projectId, '', '').totalCount == 0
        skillAttributeService.getExpirationAttrs(projectId, skill.skillId).nextExpirationDate.after(new Date())

        where:
        expirationType << [ExpirationAttrs.MONTHLY, ExpirationAttrs.YEARLY]
    }

    def "daily expiration preserves credit when an admin #policyChange while it waits for the learner"() {
        Map skill = createSkill(1, 1, 1, 0, 1, 0, 100)
        String projectId = skill.projectId
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [skill])
        SkillsService learner = createService(getRandomUsers(1)[0])
        assert skillsService.addSkill(skill, learner.userName, new Date() - 10).body.skillApplied
        assert learner.getSkillsSummaryForCurrentUser(projectId).points == 100
        skillsService.saveSkillExpirationAttributes(projectId, skill.skillId, [expirationType: ExpirationAttrs.DAILY, every: 7])
        SkillAttributesDef attributes = expirationService.getSkillAttributesForExpirationCheck().first()
        String userId = skillsService.getUsername(learner.userName)
        ExecutorService caller = Executors.newSingleThreadExecutor()
        Future<?> expiration

        when:
        new TransactionTemplate(transactionManager).executeWithoutResult {
            lockingService.lockForLearnerProgress(userId)
            int barrierPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
            expiration = caller.submit({ expirationService.checkAndExpireIfNecessary(attributes) } as Runnable)
            new PollingConditions(timeout: 15).eventually {
                assert jdbcTemplate.queryForObject('''select count(*) from pg_locks
                    where not granted and ? = any(pg_blocking_pids(pid))''', Integer, barrierPid) > 0
            }
            if (disableExpiration) {
                skillsService.deleteSkillExpirationAttributes(projectId, skill.skillId)
            } else {
                skillsService.saveSkillExpirationAttributes(projectId, skill.skillId, [expirationType: ExpirationAttrs.DAILY, every: 30])
            }
        }
        expiration.get(20, TimeUnit.SECONDS)

        then:
        learner.getSkillsSummaryForCurrentUser(projectId).points == 100
        skillsService.getPerformedSkills(learner.userName, projectId).totalCount == 1
        skillsService.getExpiredSkills(projectId, '', '').totalCount == 0

        cleanup:
        caller?.shutdown()
        assert caller == null || caller.awaitTermination(30, TimeUnit.SECONDS)

        where:
        policyChange            | disableExpiration
        'disables expiration'   | true
        'extends retention'     | false
    }

    def "#expirationType expiration and skill deletion wait for the same per-skill lock"() {
        Map skill = createSkill(1, 1, 1, 0, 1, 0, 100)
        String projectId = skill.projectId
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [skill])
        SkillsService learner = createService(getRandomUsers(1)[0])
        assert skillsService.addSkill(skill, learner.userName, new Date() - 10).body.skillApplied
        assert learner.getSkillsSummaryForCurrentUser(projectId).points == 100
        skillAttributeService.saveAttrs(projectId, skill.skillId, SkillAttributesDef.SkillAttributesType.AchievementExpiration,
                new ExpirationAttrs(expirationType: expirationType, every: 1, nextExpirationDate: new Date() - 1))
        SkillAttributesDef attributes = expirationService.getSkillAttributesForExpirationCheck().first()
        ExecutorService callers = Executors.newFixedThreadPool(2)
        Future<?> expiration
        Future<?> deletion

        when:
        new TransactionTemplate(transactionManager).executeWithoutResult {
            int barrierPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
            lockingService.lockForSkillExpirationOrDeletion(attributes.skillRefId)
            expiration = callers.submit({ expirationService.checkAndExpireIfNecessary(attributes) } as Runnable)
            deletion = callers.submit({ assert skillsService.deleteSkill(skill).success } as Runnable)
            new PollingConditions(timeout: 15).eventually {
                // PostgreSQL can report an earlier waiter as a blocker as well as the lock holder.
                assert jdbcTemplate.queryForObject('''with recursive waiters(pid) as (
                    select cast(? as integer)
                    union
                    select waiting.pid from pg_locks waiting join waiters blocker
                        on blocker.pid = any(pg_blocking_pids(waiting.pid))
                    where not waiting.granted
                ) select count(*) from waiters''', Integer, barrierPid) == 3
            }
        }
        expiration.get(20, TimeUnit.SECONDS)
        deletion.get(20, TimeUnit.SECONDS)

        then:
        skillsService.getSkillsForSubject(projectId, skill.subjectId).isEmpty()
        learner.getSkillsSummaryForCurrentUser(projectId).points == 0

        cleanup:
        callers?.shutdown()
        assert callers == null || callers.awaitTermination(30, TimeUnit.SECONDS)

        where:
        expirationType << [ExpirationAttrs.MONTHLY, ExpirationAttrs.YEARLY]
    }

    def "#operation clears shared quiz credit (concurrent Remove User: #removeUser)"() {
        Map quiz = QuizDefFactory.createQuiz(1)
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs(QuizDefFactory.createChoiceQuestions(1, 1, 2))
        skillsService.saveQuizSettings(quiz.quizId, [[setting: QuizSettings.MultipleTakes.setting, value: true]])
        Map quizLink = [selfReportingType: SelfReportingType.Quiz, quizId: quiz.quizId]
        Map source = createSkill(1, 1, 1, 0, 1, 0, 100) + quizLink
        Map shared = createSkill(2, 1, 1, 0, 1, 0, 100) + quizLink
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [source])
        skillsService.createProjectAndSubjectAndSkills(createProject(2), createSubject(2, 1), [shared])
        SkillsService learner = createService(getRandomUsers(1)[0])
        2.times {
            Map attempt = learner.startQuizAttempt(quiz.quizId).body
            learner.reportQuizAnswer(quiz.quizId, attempt.id, attempt.questions[0].answerOptions[0].id)
            assert learner.completeQuizAttempt(quiz.quizId, attempt.id).body.passed
        }
        assert learner.getSkillsSummaryForCurrentUser('TestProject2').points == 100
        Date activityStart = new Date() - 1
        assert userEventService.getUserEventCountsForSkillId('TestProject2', shared.skillId, activityStart)*.count.sum(0) == 2
        skillAttributeService.saveAttrs('TestProject1', source.skillId, SkillAttributesDef.SkillAttributesType.AchievementExpiration,
                new ExpirationAttrs(expirationType: ExpirationAttrs.MONTHLY, every: 1, nextExpirationDate: new Date() - 1))
        SkillAttributesDef attributes = expirationService.getSkillAttributesForExpirationCheck().first()
        Map event = skillsService.getPerformedSkills(learner.userName, 'TestProject1').data.first()
        long timestamp = userPerformedSkillRepo.findById(event.id as Integer).orElseThrow().performedOn.time
        ExecutorService callers = Executors.newFixedThreadPool(2)
        Future<Map> removal
        Future<?> revocation

        when:
        new TransactionTemplate(transactionManager).executeWithoutResult {
            int barrierPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
            PollingConditions conditions = new PollingConditions(timeout: 15)
            if (removeUser) {
                lockingService.lockForSkillsCatalogFinalizationInit('TestProject2')
                removal = callers.submit({ skillsService.removeUserFromProject('TestProject2', learner.userName) } as Callable<Map>)
                conditions.eventually {
                    assert jdbcTemplate.queryForObject('''select count(*) from pg_locks
                        where not granted and ? = any(pg_blocking_pids(pid))''', Integer, barrierPid) > 0
                }
            } else {
                lockingService.lockForSkillReporting(learner.userName, 'TestProject2')
            }
            revocation = callers.submit({
                if (operation == 'Expiration') {
                    expirationService.checkAndExpireIfNecessary(attributes)
                } else {
                    assert skillsService.deleteSkillEvent([projectId: 'TestProject1', skillId: source.skillId,
                                                           userId: learner.userName, timestamp: timestamp]).success
                }
            } as Runnable)
            if (removeUser) {
                waitForSecondBlockedTransaction(conditions, barrierPid)
            } else {
                revocation.get(20, TimeUnit.SECONDS)
            }
        }
        assert !removeUser || removal.get(20, TimeUnit.SECONDS).success
        revocation.get(20, TimeUnit.SECONDS)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        then:
        learner.getSkillsSummaryForCurrentUser('TestProject1').points == 0
        learner.getSkillsSummaryForCurrentUser('TestProject2').points == 0
        skillsService.getQuizRuns(quiz.quizId).totalCount == 0
        userEventService.getUserEventCountsForSkillId('TestProject2', shared.skillId, activityStart)*.count.sum(0) == (removeUser ? 0 : 1)

        cleanup:
        callers?.shutdown()
        assert callers == null || callers.awaitTermination(30, TimeUnit.SECONDS)

        where:
        operation        | removeUser
        'Expiration'     | true
        'Expiration'     | false
        'Event deletion' | false
    }

    def "batch deletion processes selected events for the same quiz only once"() {
        Map quiz = QuizDefFactory.createQuiz(1)
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs(QuizDefFactory.createChoiceQuestions(1, 1, 2))
        Map association = [selfReportingType: SelfReportingType.Quiz, quizId: quiz.quizId]
        Map firstSkill = createSkill(1, 1, 1, 0, 1, 0, 100) + association
        Map secondSkill = createSkill(1, 1, 2, 0, 1, 0, 100) + association
        String projectId = firstSkill.projectId
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [firstSkill, secondSkill])
        SkillsService learner = createService(getRandomUsers(1)[0])
        Map attempt = learner.startQuizAttempt(quiz.quizId).body
        learner.reportQuizAnswer(quiz.quizId, attempt.id, attempt.questions[0].answerOptions[0].id)
        assert learner.completeQuizAttempt(quiz.quizId, attempt.id).body.passed
        assert learner.getSkillsSummaryForCurrentUser(projectId).points == 200
        List<Integer> eventIds = skillsService.getPerformedSkills(learner.userName, projectId).data.collect { it.id as Integer }
        assert eventIds.size() == 2

        when:
        Map response = skillsService.deleteSkillEventBatch(projectId, learner.userName, eventIds)

        then:
        response.body.success
        learner.getSkillsSummaryForCurrentUser(projectId).points == 0
        skillsService.getPerformedSkills(learner.userName, projectId).totalCount == 0
        skillsService.getQuizRuns(quiz.quizId).totalCount == 0
    }

    def "#operation waits for source activity compaction and decrements the weekly bucket"() {
        Map skill = createSkill(1, 1, 1, 0, 1, 0, 100)
        String projectId = skill.projectId
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [skill])
        SkillsService learner = createService(getRandomUsers(1)[0])
        Date performedOn = new Date() - 45
        Date queryStart = performedOn - 7
        assert skillsService.addSkill(skill, learner.userName, performedOn).body.skillApplied
        Integer eventId = skillsService.getPerformedSkills(learner.userName, projectId).data.first().id as Integer
        UserPerformedSkill event = userPerformedSkillRepo.findById(eventId).orElseThrow()
        assert userEventService.getUserEventCountsForSkillId(projectId, skill.skillId, queryStart)*.count.sum(0) == 1
        skillAttributeService.saveAttrs(projectId, skill.skillId, SkillAttributesDef.SkillAttributesType.AchievementExpiration,
                new ExpirationAttrs(expirationType: ExpirationAttrs.MONTHLY, every: 1, nextExpirationDate: new Date() - 1))
        SkillAttributesDef attributes = expirationService.getSkillAttributesForExpirationCheck().first()
        TransactionTemplate transaction = new TransactionTemplate(transactionManager)
        String learnerLock = transaction.execute { lockingService.lockForLearnerProgress(event.userId).lock }
        ExecutorService caller = Executors.newSingleThreadExecutor()
        Future<?> removal

        when:
        transaction.executeWithoutResult {
            lockingService.lockEventCompaction()
            int barrierPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
            removal = caller.submit({
                if (operation == 'Expiration') {
                    expirationService.checkAndExpireIfNecessary(attributes)
                } else {
                    assert skillsService.deleteSkillEvent([projectId: projectId, skillId: skill.skillId,
                                                          userId: learner.userName, timestamp: event.performedOn.time]).success
                }
            } as Runnable)
            new PollingConditions(timeout: 15).eventually {
                assert jdbcTemplate.queryForObject('''select count(*) from pg_locks
                    where not granted and ? = any(pg_blocking_pids(pid))''', Integer, barrierPid) > 0
            }
            assert jdbcTemplate.queryForObject('select lock from skills_db_locks where lock = ? for update nowait',
                    String, learnerLock) == learnerLock
            userEventService.compactDailyEvents()
        }
        removal.get(20, TimeUnit.SECONDS)

        then:
        learner.getSkillsSummaryForCurrentUser(projectId).points == 0
        userEventService.getUserEventCountsForSkillId(projectId, skill.skillId, queryStart)*.count.sum(0) == 0

        cleanup:
        caller?.shutdown()
        assert caller == null || caller.awaitTermination(30, TimeUnit.SECONDS)

        where:
        operation << ['Event deletion', 'Expiration']
    }

    def "queued shared quiz cleanup waits for compaction before locking the destination and decrements the weekly bucket"() {
        Map quiz = QuizDefFactory.createQuiz(1)
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs(QuizDefFactory.createChoiceQuestions(1, 1, 2))
        Map association = [selfReportingType: SelfReportingType.Quiz, quizId: quiz.quizId]
        Map source = createSkill(1, 1, 1, 0, 1, 0, 100) + association
        Map destination = createSkill(2, 1, 1, 0, 1, 0, 100) + association
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [source])
        skillsService.createProjectAndSubjectAndSkills(createProject(2), createSubject(2, 1), [destination])
        String userId = getRandomUsers(1)[0]
        SkillsService learner = createService(userId)
        Map attempt = learner.startQuizAttempt(quiz.quizId).body
        learner.reportQuizAnswer(quiz.quizId, attempt.id, attempt.questions[0].answerOptions[0].id)
        assert learner.completeQuizAttempt(quiz.quizId, attempt.id).body.passed
        Integer sourceEventId = skillsService.getPerformedSkills(userId, source.projectId).data.first().id as Integer
        long sourceTimestamp = userPerformedSkillRepo.findById(sourceEventId).orElseThrow().performedOn.time
        Integer destinationEventId = skillsService.getPerformedSkills(userId, destination.projectId).data.first().id as Integer
        UserPerformedSkill destinationEvent = userPerformedSkillRepo.findById(destinationEventId).orElseThrow()
        Date performedOn = new Date() - 14
        // Backdate the destination credit and move its activity to a bucket eligible for compaction.
        userEventService.removeEvent(destinationEvent.performedOn, destinationEvent.userId, destinationEvent.skillRefId)
        destinationEvent.performedOn = performedOn
        userPerformedSkillRepo.saveAndFlush(destinationEvent)
        userEventService.recordEvent(destination.projectId, destinationEvent.skillRefId, destinationEvent.userId, performedOn, 2)
        Date queryStart = performedOn - 7
        assert userEventService.getUserEventCountsForSkillId(destination.projectId, destination.skillId, queryStart)*.count.sum(0) == 2
        String reportingLock = new TransactionTemplate(transactionManager).execute {
            lockingService.lockForSkillReporting(destinationEvent.userId, destination.projectId).lock
        }

        ExecutorService callers = Executors.newFixedThreadPool(2)
        Future<?> deletion
        Future<?> compaction
        TransactionTemplate transaction = new TransactionTemplate(transactionManager)
        PollingConditions conditions = new PollingConditions(timeout: 15)

        when:
        transaction.executeWithoutResult {
            lockingService.lockEventCompaction()
            int barrierPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
            deletion = callers.submit({
                assert skillsService.deleteSkillEvent([projectId: source.projectId, skillId: source.skillId,
                                                       userId: userId, timestamp: sourceTimestamp]).success
            } as Runnable)
            conditions.eventually {
                assert jdbcTemplate.queryForObject('''select count(*) from pg_locks
                    where not granted and ? = any(pg_blocking_pids(pid))''', Integer, barrierPid) > 0
            }
            compaction = callers.submit({
                transaction.executeWithoutResult {
                    lockingService.lockEventCompaction()
                    int compactionPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
                    conditions.eventually {
                        assert jdbcTemplate.queryForObject('''select count(*) from pg_locks
                            where not granted and ? = any(pg_blocking_pids(pid))''', Integer, compactionPid) > 0
                    }
                    // The waiting cleanup must leave the destination reporting lock available.
                    assert jdbcTemplate.queryForObject('select lock from skills_db_locks where lock = ? for update nowait',
                            String, reportingLock) == reportingLock
                    userEventService.compactDailyEvents()
                }
            } as Runnable)
            waitForSecondBlockedTransaction(conditions, barrierPid)
        }
        deletion.get(20, TimeUnit.SECONDS)
        compaction.get(20, TimeUnit.SECONDS)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        then:
        learner.getSkillsSummaryForCurrentUser(destination.projectId).points == 0
        userEventService.getUserEventCountsForSkillId(destination.projectId, destination.skillId, queryStart)*.count.sum(0) == 1

        cleanup:
        callers?.shutdown()
        assert callers == null || callers.awaitTermination(30, TimeUnit.SECONDS)
    }

    def "#operation and its linked project cleanup wait for compaction before taking progress locks"() {
        Map quiz = QuizDefFactory.createQuiz(1)
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs(QuizDefFactory.createChoiceQuestions(1, 1, 2))
        Map association = [selfReportingType: SelfReportingType.Quiz, quizId: quiz.quizId]
        Map source = createSkill(1, 1, 1, 0, 1, 0, 100) + association
        Map destination = createSkill(2, 1, 1, 0, 1, 0, 100) + association
        String projectId = source.projectId
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [source])
        skillsService.createProjectAndSubjectAndSkills(createProject(2), createSubject(2, 1), [destination])
        SkillsService learner = createService(getRandomUsers(1)[0])
        Map attempt = learner.startQuizAttempt(quiz.quizId).body
        learner.reportQuizAnswer(quiz.quizId, attempt.id, attempt.questions[0].answerOptions[0].id)
        assert learner.completeQuizAttempt(quiz.quizId, attempt.id).body.passed
        Date performedOn = new Date() - 45
        Date queryStart = performedOn - 7
        // Move both buckets back so compaction can roll them up during their respective cleanups.
        [source, destination].each { Map skill ->
            Integer eventId = skillsService.getPerformedSkills(learner.userName, skill.projectId).data.first().id as Integer
            UserPerformedSkill event = userPerformedSkillRepo.findById(eventId).orElseThrow()
            userEventService.removeEvent(event.performedOn, event.userId, event.skillRefId)
            userEventService.recordEvent(skill.projectId, event.skillRefId, event.userId, performedOn)
        }
        TransactionTemplate transaction = new TransactionTemplate(transactionManager)
        String username = skillsService.getUsername(learner.userName)
        String learnerLock = transaction.execute {
            lockingService.lockForLearnerProgress(username).lock
        }
        String destinationLock = transaction.execute {
            lockingService.lockForSkillReporting(username, destination.projectId).lock
        }
        ExecutorService caller = Executors.newFixedThreadPool(2)
        Future<Map> deletion
        Future<?> compaction

        when:
        transaction.executeWithoutResult {
            lockingService.lockEventCompaction()
            int barrierPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
            deletion = caller.submit({
                removeUser ? skillsService.removeUserFromProject(projectId, learner.userName) :
                        skillsService.deleteAllSkillEvents([projectId: projectId, userId: learner.userName])
            } as Callable<Map>)
            PollingConditions conditions = new PollingConditions(timeout: 15)
            conditions.eventually {
                assert jdbcTemplate.queryForObject('''select count(*) from pg_locks
                    where not granted and ? = any(pg_blocking_pids(pid))''', Integer, barrierPid) > 0
            }
            // The waiting request must leave progress locks available until compaction commits.
            assert jdbcTemplate.queryForObject('select lock from skills_db_locks where lock = ? for update nowait',
                    String, learnerLock) == learnerLock
            // Queue compaction behind source deletion so it holds the lock when the worker starts.
            compaction = caller.submit({
                transaction.executeWithoutResult {
                    lockingService.lockEventCompaction()
                    int compactionPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
                    conditions.eventually {
                        assert jdbcTemplate.queryForObject('''select count(*) from pg_locks
                            where not granted and ? = any(pg_blocking_pids(pid))''', Integer, compactionPid) > 0
                    }
                    assert jdbcTemplate.queryForObject('select lock from skills_db_locks where lock = ? for update nowait',
                            String, destinationLock) == destinationLock
                    userEventService.compactDailyEvents()
                    assert userEventService.getUserEventCountsForSkillId(destination.projectId, destination.skillId, queryStart)*.count.sum(0) == 1
                }
            } as Runnable)
            waitForSecondBlockedTransaction(conditions, barrierPid)
        }
        Map result = deletion.get(20, TimeUnit.SECONDS)
        compaction.get(20, TimeUnit.SECONDS)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        then:
        result.success
        learner.getSkillsSummaryForCurrentUser(projectId).points == 0
        learner.getSkillsSummaryForCurrentUser(destination.projectId).points == 0
        userEventService.getUserEventCountsForSkillId(projectId, source.skillId, queryStart)*.count.sum(0) == 0
        userEventService.getUserEventCountsForSkillId(destination.projectId, destination.skillId, queryStart)*.count.sum(0) == 0

        cleanup:
        caller?.shutdown()
        assert caller == null || caller.awaitTermination(30, TimeUnit.SECONDS)

        where:
        operation     | removeUser
        'Remove User' | true
        'Delete All'  | false
    }

    def "a passing retake at maximum points waits for the reporting lock used by quiz cleanup"() {
        Map quiz = QuizDefFactory.createQuiz(1)
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs(QuizDefFactory.createChoiceQuestions(1, 1, 2))
        skillsService.saveQuizSettings(quiz.quizId, [[setting: QuizSettings.MultipleTakes.setting, value: true]])
        Map skill = createSkill(1, 1, 1, 0, 1, 0, 100) + [selfReportingType: SelfReportingType.Quiz, quizId: quiz.quizId]
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [skill])
        SkillsService learner = createService(getRandomUsers(1)[0])
        Map firstAttempt = learner.startQuizAttempt(quiz.quizId).body
        learner.reportQuizAnswer(quiz.quizId, firstAttempt.id, firstAttempt.questions[0].answerOptions[0].id)
        assert learner.completeQuizAttempt(quiz.quizId, firstAttempt.id).body.passed
        Map retake = learner.startQuizAttempt(quiz.quizId).body
        learner.reportQuizAnswer(quiz.quizId, retake.id, retake.questions[0].answerOptions[0].id)
        ExecutorService caller = Executors.newSingleThreadExecutor()
        Future<Boolean> completion

        when:
        new TransactionTemplate(transactionManager).executeWithoutResult {
            lockingService.lockForSkillReporting(learner.userName, 'TestProject1')
            int barrierPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
            completion = caller.submit({ learner.completeQuizAttempt(quiz.quizId, retake.id).body.passed } as Callable<Boolean>)
            new PollingConditions(timeout: 15).eventually {
                assert jdbcTemplate.queryForObject('''select count(*) from pg_locks
                    where not granted and ? = any(pg_blocking_pids(pid))''', Integer, barrierPid) > 0
            }
        }

        then:
        completion.get(20, TimeUnit.SECONDS)
        learner.getSkillsSummaryForCurrentUser('TestProject1').points == 100

        cleanup:
        caller?.shutdown()
        assert caller == null || caller.awaitTermination(30, TimeUnit.SECONDS)
    }

    def "shared quiz retake #operation waits for a cross-project prerequisite award before locking projects"() {
        Map quiz = QuizDefFactory.createQuiz(1)
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs(manualGrading ? [QuizDefFactory.createTextInputQuestion(1, 1)] : QuizDefFactory.createChoiceQuestions(1, 1, 2))
        skillsService.saveQuizSettings(quiz.quizId, [[setting: QuizSettings.MultipleTakes.setting, value: true]])
        Map quizAssociation = [selfReportingType: SelfReportingType.Quiz, quizId: quiz.quizId]
        Map first = createSkill(1, 1, 1, 0, 1, 0, 100) + quizAssociation
        Map dependent = createSkill(1, 1, 2, 0, 1, 0, 100) + quizAssociation
        Map shared = createSkill(2, 1, 1, 0, 1, 0, 100) + quizAssociation
        Map prerequisite = createSkill(2, 1, 2, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [first, dependent])
        skillsService.createProjectAndSubjectAndSkills(createProject(2), createSubject(2, 1), [shared, prerequisite])
        skillsService.shareSkill(prerequisite.projectId, prerequisite.skillId, dependent.projectId)
        skillsService.addLearningPathPrerequisite(dependent.projectId, dependent.skillId, prerequisite.projectId, prerequisite.skillId)
        SkillsService learner = createService(getRandomUsers(1)[0])
        Map firstAttempt = learner.startQuizAttempt(quiz.quizId).body
        Map answer = manualGrading ? [isSelected: true, answerText: 'My answer'] : [isSelected: true]
        Integer firstAnswerId = firstAttempt.questions[0].answerOptions[0].id
        learner.reportQuizAnswer(quiz.quizId, firstAttempt.id, firstAnswerId, answer)
        Map firstResult = learner.completeQuizAttempt(quiz.quizId, firstAttempt.id).body
        if (manualGrading) {
            assert skillsService.gradeAnswer(learner.userName, quiz.quizId, firstAttempt.id, firstAnswerId, true).body.doneGradingAttempt
        } else {
            assert firstResult.passed
        }
        assert learner.getSkillsSummaryForCurrentUser(first.projectId).points == 100
        assert learner.getSkillsSummaryForCurrentUser(shared.projectId).points == 100
        Map retake = learner.startQuizAttempt(quiz.quizId).body
        Integer retakeAnswerId = retake.questions[0].answerOptions[0].id
        learner.reportQuizAnswer(quiz.quizId, retake.id, retakeAnswerId, answer)
        if (manualGrading) {
            learner.completeQuizAttempt(quiz.quizId, retake.id)
        }
        ExecutorService caller = Executors.newSingleThreadExecutor()
        Future<Boolean> completion

        when:
        new TransactionTemplate(transactionManager).executeWithoutResult {
            lockingService.lockForLearnerProgress(learner.userName)
            lockingService.lockForSkillReporting(learner.userName, prerequisite.projectId)
            int barrierPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
            completion = caller.submit({
                if (manualGrading) {
                    return skillsService.gradeAnswer(learner.userName, quiz.quizId, retake.id, retakeAnswerId, true).body.doneGradingAttempt
                }
                return learner.completeQuizAttempt(quiz.quizId, retake.id).body.passed
            } as Callable<Boolean>)
            new PollingConditions(timeout: 15).eventually {
                assert jdbcTemplate.queryForObject('''select count(*) from pg_locks
                    where not granted and ? = any(pg_blocking_pids(pid))''', Integer, barrierPid) > 0
            }
            // The retake must wait before taking the reporting lock this award needs.
            jdbcTemplate.execute("set local lock_timeout = '5s'")
            def award = skillEventsTransactionalService.reportSkillInternal(prerequisite.projectId, prerequisite.skillId, learner.userName, null)
            assert award.skillApplied
            assert award.completed*.id.contains(dependent.skillId)
        }

        then:
        completion.get(20, TimeUnit.SECONDS)
        learner.getSkillsSummaryForCurrentUser(first.projectId).points == 200
        learner.getSkillsSummaryForCurrentUser(shared.projectId).points == 200

        cleanup:
        caller?.shutdown()
        assert caller == null || caller.awaitTermination(30, TimeUnit.SECONDS)

        where:
        operation             | manualGrading
        'submission'          | false
        'final manual grade'  | true
    }

    def "a timely quiz submission can retry a deadlock after the deadline"() {
        Map quiz = QuizDefFactory.createQuiz(1)
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs(QuizDefFactory.createChoiceQuestions(1, 1, 2))
        int timeLimit = 5
        skillsService.saveQuizSettings(quiz.quizId, [[setting: QuizSettings.QuizTimeLimit.setting, value: timeLimit]])
        Map skill = createSkill(1, 1, 1, 0, 1, 0, 100) + [selfReportingType: SelfReportingType.Quiz, quizId: quiz.quizId]
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [skill])
        String userId = getRandomUsers(1)[0]
        SkillsService learner = createService(userId)
        String username = skillsService.getUsername(userId).toLowerCase(Locale.ROOT)
        jdbcTemplate.execute('create sequence quiz_deadline_retry_test_attempts')
        jdbcTemplate.execute("""create function quiz_deadline_retry_test_failure() returns trigger language plpgsql as \$\$
            begin
                if new.user_id = '${username}' and new.project_id = '${skill.projectId}' then
                    if nextval('quiz_deadline_retry_test_attempts') = 1 then
                        perform pg_sleep_until((select started + interval '${timeLimit + 1} seconds'
                            from user_quiz_attempt where user_id = new.user_id order by id desc limit 1));
                        raise exception 'injected deadlock after quiz deadline' using errcode = '40P01';
                    end if;
                end if;
                return new;
            end;
            \$\$""")
        jdbcTemplate.execute('''create trigger quiz_deadline_retry_test_failure before insert on user_performed_skill
            for each row execute function quiz_deadline_retry_test_failure()''')
        Map attempt = learner.startQuizAttempt(quiz.quizId).body
        learner.reportQuizAnswer(quiz.quizId, attempt.id, attempt.questions[0].answerOptions[0].id)

        when:
        Map result = learner.completeQuizAttempt(quiz.quizId, attempt.id).body

        then:
        result.passed
        jdbcTemplate.queryForObject('select case when is_called then last_value else 0 end from quiz_deadline_retry_test_attempts', Long) == 2L
        learner.getSkillsSummaryForCurrentUser(skill.projectId).points == 100

        cleanup:
        jdbcTemplate.execute('drop trigger if exists quiz_deadline_retry_test_failure on user_performed_skill')
        jdbcTemplate.execute('drop function if exists quiz_deadline_retry_test_failure()')
        jdbcTemplate.execute('drop sequence if exists quiz_deadline_retry_test_attempts')
    }

    def "Remove User and a bulk prerequisite award leave no revoked credit (shared: #shared, award first: #awardFirst)"() {
        Map quiz = QuizDefFactory.createQuiz(1)
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs(QuizDefFactory.createChoiceQuestions(1, 1, 2))
        Map dependent = createSkill(1, 1, 1, 0, 1, 0, 100) + [selfReportingType: SelfReportingType.Quiz, quizId: quiz.quizId]
        Map prerequisite = createSkill(2, 1, 1, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [dependent])
        skillsService.createProjectAndSubjectAndSkills(createProject(2), createSubject(2, 1), [prerequisite])
        String removalProject = dependent.projectId
        if (shared) {
            Map otherQuizSkill = createSkill(3, 1, 1, 0, 1, 0, 100) + [selfReportingType: SelfReportingType.Quiz, quizId: quiz.quizId]
            skillsService.createProjectAndSubjectAndSkills(createProject(3), createSubject(3, 1), [otherQuizSkill])
            removalProject = otherQuizSkill.projectId
        }
        skillsService.shareSkill(prerequisite.projectId, prerequisite.skillId, dependent.projectId)
        skillsService.addLearningPathPrerequisite(dependent.projectId, dependent.skillId, prerequisite.projectId, prerequisite.skillId)
        String userId = getRandomUsers(1)[0]
        SkillsService learner = createService(userId)
        learner.initializeProjectProgress(dependent.projectId)
        Map attempt = learner.startQuizAttempt(quiz.quizId).body
        learner.reportQuizAnswer(quiz.quizId, attempt.id, attempt.questions[0].answerOptions[0].id)
        assert learner.completeQuizAttempt(quiz.quizId, attempt.id).body.passed
        assert learner.getSkillsSummaryForCurrentUser(dependent.projectId).points == 0
        assert learner.getSkillsSummaryForCurrentUser(removalProject).points == (shared ? 100 : 0)
        ExecutorService callers = Executors.newFixedThreadPool(2)
        Future<Map> removal
        Future<Map> award

        when:
        new TransactionTemplate(transactionManager).executeWithoutResult {
            int barrierPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
            Callable<Map> removeLearner = { skillsService.removeUserFromProject(removalProject, userId) }
            Callable<Map> awardPrerequisite = { skillsService.bulkAddSkill(prerequisite, [userId], new Date()).body }
            if (awardFirst) {
                lockingService.lockForSkillReporting(learner.userName, dependent.projectId)
                award = callers.submit(awardPrerequisite)
            } else {
                lockingService.lockForSkillsCatalogFinalizationInit(removalProject)
                removal = callers.submit(removeLearner)
            }
            PollingConditions conditions = new PollingConditions(timeout: 15)
            conditions.eventually {
                assert jdbcTemplate.queryForObject('''select count(*) from pg_locks
                    where not granted and ? = any(pg_blocking_pids(pid))''', Integer, barrierPid) > 0
            }
            if (awardFirst) {
                removal = callers.submit(removeLearner)
            } else {
                award = callers.submit(awardPrerequisite)
            }
            waitForSecondBlockedTransaction(conditions, barrierPid)
        }
        Map removalResult = removal.get(20, TimeUnit.SECONDS)
        Map awardResult = award.get(20, TimeUnit.SECONDS)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        then:
        removalResult.success
        awardResult.userIdsAppliedCount == 1
        learner.getSkillsSummaryForCurrentUser(prerequisite.projectId).points == 100
        learner.getSkillsSummaryForCurrentUser(dependent.projectId).points == 0
        skillsService.getProjectUsers(removalProject).count == 0
        skillsService.getQuizRuns(quiz.quizId).totalCount == 0

        when:
        Map retake = learner.startQuizAttempt(quiz.quizId).body
        learner.reportQuizAnswer(quiz.quizId, retake.id, retake.questions[0].answerOptions[0].id)

        then:
        learner.completeQuizAttempt(quiz.quizId, retake.id).body.passed
        learner.getSkillsSummaryForCurrentUser(dependent.projectId).points == 100

        cleanup:
        callers?.shutdown()
        assert callers == null || callers.awaitTermination(30, TimeUnit.SECONDS)

        where:
        shared | awardFirst
        false  | false
        true   | false
        true   | true
    }

    private void waitForSecondBlockedTransaction(PollingConditions conditions, int barrierPid) {
        conditions.eventually {
            assert jdbcTemplate.queryForObject('''select count(*) from pg_locks second_waiter
                where not second_waiter.granted and exists (
                    select 1 from pg_locks first_waiter where not first_waiter.granted
                    and ? = any(pg_blocking_pids(first_waiter.pid))
                    and first_waiter.pid = any(pg_blocking_pids(second_waiter.pid))
                )''', Integer, barrierPid) > 0
        }
    }

    def "bulk reporting retries the deadlocked prerequisite award without replaying earlier awards"() {
        Map quiz = QuizDefFactory.createQuiz(1)
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs(QuizDefFactory.createChoiceQuestions(1, 1, 2))
        skillsService.saveQuizSettings(quiz.quizId, [[setting: QuizSettings.MultipleTakes.setting, value: true]])
        Map association = [selfReportingType: SelfReportingType.Quiz, quizId: quiz.quizId]
        Map dependent = createSkill(1, 1, 1, 0, 1, 0, 100) + association
        Map shared = createSkill(2, 1, 1, 0, 1, 0, 100) + association
        Map prerequisite = createSkill(2, 1, 2, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [dependent])
        skillsService.createProjectAndSubjectAndSkills(createProject(2), createSubject(2, 1), [shared, prerequisite])
        skillsService.shareSkill(prerequisite.projectId, prerequisite.skillId, dependent.projectId)
        skillsService.addLearningPathPrerequisite(dependent.projectId, dependent.skillId, prerequisite.projectId, prerequisite.skillId)
        List<String> users = getRandomUsers(2)
        SkillsService learner = createService(users[1])
        Map firstAttempt = learner.startQuizAttempt(quiz.quizId).body
        learner.reportQuizAnswer(quiz.quizId, firstAttempt.id, firstAttempt.questions[0].answerOptions[0].id)
        assert learner.completeQuizAttempt(quiz.quizId, firstAttempt.id).body.passed
        assert learner.getSkillsSummaryForCurrentUser(dependent.projectId).points == 0
        assert learner.getSkillsSummaryForCurrentUser(shared.projectId).points == 100
        Date reportDate = new Date()
        Integer dependentSkillRefId = skillDefRepo.findByProjectIdAndSkillId(dependent.projectId, dependent.skillId).id
        // Sequence increments survive rollback, so only the first dependent award fails.
        jdbcTemplate.execute('create sequence bulk_retry_test_attempts')
        jdbcTemplate.execute('''create function bulk_retry_test_failure() returns trigger language plpgsql as $$
            begin
                if nextval('bulk_retry_test_attempts') = 1 then
                    raise exception 'injected dependent award deadlock' using errcode = '40P01';
                end if;
                return new;
            end;
            $$''')
        // Only the second learner passed the quiz and can earn this dependent skill.
        jdbcTemplate.execute("""create trigger bulk_retry_test_failure before insert on user_performed_skill
            for each row when (new.skill_ref_id = ${dependentSkillRefId}) execute function bulk_retry_test_failure()""")

        when:
        Map bulkReport = skillsService.bulkAddSkill(prerequisite, users, reportDate).body

        then:
        bulkReport.userIdsAppliedCount == 2
        bulkReport.userIdsNotAppliedCount == 0
        bulkReport.userIdsErrored == []
        jdbcTemplate.queryForObject('select case when is_called then last_value else 0 end from bulk_retry_test_attempts', Long) == 2L
        learner.getSkillsSummaryForCurrentUser(dependent.projectId).points == 100
        learner.getSkillsSummaryForCurrentUser(shared.projectId).points == 200
        userEventService.getUserEventCountsForSkillId(prerequisite.projectId, prerequisite.skillId, reportDate - 1)*.count.sum(0) == 2

        cleanup:
        jdbcTemplate.execute('drop trigger if exists bulk_retry_test_failure on user_performed_skill')
        jdbcTemplate.execute('drop function if exists bulk_retry_test_failure()')
        jdbcTemplate.execute('drop sequence if exists bulk_retry_test_attempts')
    }

    def "#operation clears all expired history and summaries only for the project user, including after initialization"() {
        List<Map> skills = (1..2).collect { int id -> createSkill(1, 1, id, 0, 1, 0, 100) }
        Map otherSkill = createSkill(2, 1, 1, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), skills)
        skillsService.createProjectAndSubjectAndSkills(createProject(2), createSubject(2, 1), [otherSkill])
        List<String> users = getRandomUsers(2)
        SkillsService learner = createService(users[0])
        SkillsService peer = createService(users[1])
        learner.initializeProjectProgress('TestProject1')
        peer.initializeProjectProgress('TestProject1')
        (1..2).each { int cycle ->
            Date earned = new Date() - (cycle == 1 ? 20 : 10)
            skills.each { Map skill ->
                users.each { String userId -> assert skillsService.addSkill(skill, userId, earned).body.skillApplied }
            }
            assert skillsService.addSkill(otherSkill, users[0], earned).body.skillApplied
            expire(skills + [otherSkill])
        }

        expect:
        skillsService.getExpiredSkills('TestProject1', '', '').data*.skillId.sort() ==
                ['skill1', 'skill1', 'skill1', 'skill1', 'skill2', 'skill2', 'skill2', 'skill2']
        skillsService.getExpiredSkills('TestProject2', '', '').data*.skillId == ['skill1', 'skill1']
        learner.getSingleSkillSummaryForCurrentUser('TestProject1', 'skill1').lastExpirationDate != null
        learner.getSubjectSummaryForCurrentUser('TestProject1', 'TestSubject1').skills*.lastExpirationDate.every { String date -> date != null }
        skillsService.getProjectUsers('TestProject1').data*.userId.sort() == users.sort(false)

        when:
        if (operation == 'removal') {
            skillsService.removeUserFromProject('testproject1', users[0].toUpperCase(Locale.ROOT))
        } else {
            skillsService.deleteAllSkillEvents([projectId: 'TestProject1', userId: users[0]])
        }

        then:
        skillsService.getExpiredSkills('TestProject1', '', '').data*.userId == [users[1]] * 4
        skillsService.getExpiredSkills('TestProject1', '', '').data*.skillId.sort() == ['skill1', 'skill1', 'skill2', 'skill2']
        skillsService.getExpiredSkills('TestProject2', '', '').data*.skillId == ['skill1', 'skill1']
        learner.getSingleSkillSummaryForCurrentUser('TestProject1', 'skill1').lastExpirationDate == null
        learner.getSubjectSummaryForCurrentUser('TestProject1', 'TestSubject1').skills*.lastExpirationDate == [null, null]
        peer.getSingleSkillSummaryForCurrentUser('TestProject1', 'skill1').lastExpirationDate != null
        learner.getSingleSkillSummaryForCurrentUser('TestProject2', 'skill1').lastExpirationDate != null
        skillsService.getProjectUsers('TestProject1').data*.userId.sort() ==
                (operation == 'removal' ? [users[1]] : users.sort(false))

        when:
        learner.initializeProjectProgress('TestProject1')

        then:
        learner.getSkillsSummaryForCurrentUser('TestProject1').points == 0
        learner.getSingleSkillSummaryForCurrentUser('TestProject1', 'skill1').lastExpirationDate == null
        learner.getSubjectSummaryForCurrentUser('TestProject1', 'TestSubject1').skills*.lastExpirationDate == [null, null]
        skillsService.getProjectUsers('TestProject1').data*.userId.sort() == users.sort(false)

        when:
        skills.each { Map skill -> assert learner.addSkill(skill).body.skillApplied }

        then:
        learner.getSkillsSummaryForCurrentUser('TestProject1').points == 200
        learner.getSkillsSummaryForCurrentUser('TestProject1').skillsAchieved == 2
        skillsService.getExpiredSkills('TestProject1', '', '').data*.userId == [users[1]] * 4

        where:
        operation << ['removal', 'Delete All']
    }

    def "#operation preserves expired-only history without participation or active progress - archived #archived"() {
        Map skill = createSkill(1, 1, 1, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [skill])
        String userId = getRandomUsers(1)[0]
        SkillsService learner = createService(userId)
        assert skillsService.addSkill(skill, userId, new Date() - 10).body.skillApplied
        if (archived) {
            skillsService.archiveUsers([userId], 'TestProject1')
        }
        expire([skill])
        String lastExpirationDate = learner.getSingleSkillSummaryForCurrentUser('TestProject1', skill.skillId).lastExpirationDate
        Long actionsBefore = skillsService.getUserActionsForProject('TestProject1').totalCount

        expect:
        skillsService.getProjectUsers('TestProject1').count == 0
        skillsService.getPerformedSkills(userId, 'TestProject1').totalCount == 0
        learner.getSkillsSummaryForCurrentUser('TestProject1').points == 0
        skillsService.getArchivedUsers('TestProject1').data*.userId == (archived ? [userId] : [])
        !userPointsRepo.existsByProjectIdAndUserId('TestProject1', userId)
        !participationRepo.existsByProjectIdAndUserId('TestProject1', userId)
        skillsService.getExpiredSkills('TestProject1', '', '').data*.skillId == [skill.skillId]
        lastExpirationDate != null

        when:
        if (removeFromProject) {
            skillsService.removeUserFromProject('testproject1', userId.toUpperCase(Locale.ROOT))
        } else {
            skillsService.deleteAllSkillEvents([projectId: 'TestProject1', userId: userId])
        }

        then:
        skillsService.getExpiredSkills('TestProject1', '', '').data*.skillId == [skill.skillId]
        learner.getSingleSkillSummaryForCurrentUser('TestProject1', skill.skillId).lastExpirationDate == lastExpirationDate
        skillsService.getProjectUsers('TestProject1').count == 0
        skillsService.getUserActionsForProject('TestProject1').totalCount == actionsBefore + (archived && removeFromProject ? 1 : 0)
        skillsService.getArchivedUsers('TestProject1').data*.userId == (archived && !removeFromProject ? [userId] : [])

        when:
        learner.initializeProjectProgress('TestProject1')

        then:
        skillsService.getArchivedUsers('TestProject1').data*.userId == (archived && !removeFromProject ? [userId] : [])
        skillsService.getProjectUsers('TestProject1').data*.userId == (archived && !removeFromProject ? [] : [userId])

        where:
        operation     | removeFromProject | archived
        'Remove User' | true              | false
        'Delete All'  | false             | false
        'Remove User' | true              | true
        'Delete All'  | false             | true
    }

    def "Delete All audits activity-only deletion once"() {
        Map project = createProject(1)
        Map skill = createSkill(1, 1, 1, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(project, createSubject(1, 1), [skill])
        String userId = getRandomUsers(1)[0]
        createService(userId)
        Integer skillRefId = skillDefRepo.findByProjectIdAndSkillId(project.projectId, skill.skillId).id
        Date performedOn = new Date()
        userEventService.recordEvent(project.projectId, skillRefId, userId, performedOn)
        Long actionsBefore = skillsService.getUserActionsForProject(project.projectId).totalCount

        expect:
        skillsService.getPerformedSkills(userId, project.projectId).totalCount == 0
        skillsService.getProjectUsers(project.projectId).count == 0
        userEventService.getUserEventCountsForSkillId(project.projectId, skill.skillId, performedOn - 1)*.count.sum(0) == 1

        when:
        skillsService.deleteAllSkillEvents([projectId: project.projectId, userId: userId])

        then:
        userEventService.getUserEventCountsForSkillId(project.projectId, skill.skillId, performedOn - 1)*.count.sum(0) == 0
        skillsService.getUserActionsForProject(project.projectId).totalCount == actionsBefore + 1
        Map history = skillsService.getUserActionsForProject(project.projectId, 10, 1, 'created', false,
                DashboardItem.SkillEvents, '', '', DashboardAction.Delete)
        history.totalCount == 1
        skillsService.getProjectUserActionAttributes(project.projectId, history.data.first().id).deletedActivityRows == 1

        when:
        skillsService.deleteAllSkillEvents([projectId: project.projectId, userId: userId])

        then:
        skillsService.getUserActionsForProject(project.projectId).totalCount == actionsBefore + 1
    }

    def "Delete All clears active progress and expired history and summary state"() {
        List<Map> skills = (1..2).collect { int id -> createSkill(1, 1, id, 0, 1, 0, 100) }
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), skills)
        String userId = getRandomUsers(1)[0]
        SkillsService learner = createService(userId)
        assert skillsService.addSkill(skills[0], userId, new Date() - 10).body.skillApplied
        expire([skills[0]])
        assert learner.addSkill(skills[1]).body.skillApplied

        expect:
        learner.getSingleSkillSummaryForCurrentUser('TestProject1', 'skill1').lastExpirationDate != null
        skillsService.getExpiredSkills('TestProject1', '', '').data*.skillId == ['skill1']
        learner.getSkillsSummaryForCurrentUser('TestProject1').points == 100

        when:
        skillsService.deleteAllSkillEvents([projectId: 'TestProject1', userId: userId])

        then:
        learner.getSkillsSummaryForCurrentUser('TestProject1').points == 0
        learner.getSkillsSummaryForCurrentUser('TestProject1').skillsAchieved == 0
        skillsService.getPerformedSkills(userId, 'TestProject1').totalCount == 0
        skillsService.getExpiredSkills('TestProject1', '', '').totalCount == 0
        learner.getSingleSkillSummaryForCurrentUser('TestProject1', 'skill1').lastExpirationDate == null
        learner.getSubjectSummaryForCurrentUser('TestProject1', 'TestSubject1').skills*.lastExpirationDate == [null, null]
    }

    def "individual skill event deletion preserves expired history and summary state"() {
        List<Map> skills = (1..2).collect { int id -> createSkill(1, 1, id, 0, 1, 0, 100) }
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), skills)
        String userId = getRandomUsers(1)[0]
        SkillsService learner = createService(userId)
        assert skillsService.addSkill(skills[0], userId, new Date() - 10).body.skillApplied
        expire([skills[0]])
        Date performedOn = new Date()
        assert skillsService.addSkill(skills[1], userId, performedOn).body.skillApplied
        String lastExpirationDate = learner.getSingleSkillSummaryForCurrentUser('TestProject1', 'skill1').lastExpirationDate

        expect:
        lastExpirationDate != null
        learner.getSkillsSummaryForCurrentUser('TestProject1').points == 100

        when:
        skillsService.deleteSkillEvent(skills[1] + [userId: userId, timestamp: performedOn.time])

        then:
        learner.getSkillsSummaryForCurrentUser('TestProject1').points == 0
        skillsService.getExpiredSkills('TestProject1', '', '').data*.skillId == ['skill1']
        learner.getSingleSkillSummaryForCurrentUser('TestProject1', 'skill1').lastExpirationDate == lastExpirationDate
        learner.getSubjectSummaryForCurrentUser('TestProject1', 'TestSubject1').skills*.lastExpirationDate == [lastExpirationDate, null]
    }

    private void expire(List<Map> skills) {
        skills.each { Map skill ->
            skillsService.saveSkillExpirationAttributes(skill.projectId, skill.skillId,
                    [expirationType: ExpirationAttrs.DAILY, every: 7])
        }
        expirationExecutor.removeExpiredUserAchievements()
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        settingsService.deleteGlobalSetting(ExpireUserAchievementsTaskExecutor.SKILL_EXPIRATION_LAST_RUN_DATE)
    }
}
