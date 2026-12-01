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

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.QuizDefFactory
import skills.intTests.utils.SkillsService
import skills.quizLoading.QuizSettings
import skills.services.LockingService
import skills.services.UserEventService
import skills.services.admin.UserAchievementExpirationService
import skills.services.attributes.ExpirationAttrs
import skills.services.attributes.SkillAttributeService
import skills.services.events.SkillEventsTransactionalService
import skills.services.settings.SettingsService
import skills.storage.model.SkillAttributesDef
import skills.storage.model.SkillDef.SelfReportingType
import skills.storage.model.UserPerformedSkill
import skills.storage.repos.ProjectParticipationRepo
import skills.storage.repos.UserPerformedSkillRepo
import skills.tasks.executors.ExpireUserAchievementsTaskExecutor
import skills.utils.RetryUtil
import spock.util.concurrent.PollingConditions

import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

import static skills.intTests.utils.SkillsFactory.*

class ProjectUserRemovalExpirationSpecs extends DefaultIntSpec {


    @Autowired ExpireUserAchievementsTaskExecutor expirationExecutor
    @Autowired SettingsService settingsService
    @Autowired ProjectParticipationRepo participationRepo
    @Autowired UserPerformedSkillRepo userPerformedSkillRepo
    @Autowired UserAchievementExpirationService expirationService
    @Autowired SkillAttributeService skillAttributeService
    @Autowired SkillEventsTransactionalService skillEventsTransactionalService
    @Autowired LockingService lockingService
    @Autowired UserEventService userEventService
    @Autowired PlatformTransactionManager transactionManager
    @Autowired JdbcTemplate jdbcTemplate

    def cleanup() {
        settingsService.deleteGlobalSetting(ExpireUserAchievementsTaskExecutor.SKILL_EXPIRATION_LAST_RUN_DATE)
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

    def "daily expiration preserves credit renewed while it waits for the reporting lock"() {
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
            lockingService.lockForSkillReporting(userId, projectId)
            int barrierPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
            expiration = caller.submit({ expirationService.checkAndExpireIfNecessary(attributes) } as Runnable)
            new PollingConditions(timeout: 15).eventually {
                assert jdbcTemplate.queryForObject('''select count(*) from pg_locks
                    where not granted and ? = any(pg_blocking_pids(pid))''', Integer, barrierPid) > 0
            }
            // Expiration has moved the first learner's achievement and is waiting on the second.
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

    def "scheduled expiration removes quiz credit and the passed attempt without an audit actor"() {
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
        expirationExecutor.removeExpiredUserAchievements()
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        then:
        learner.getSkillsSummaryForCurrentUser('TestProject1').points == 0
        skillsService.getQuizRuns(quiz.quizId).totalCount == 0
        skillsService.getExpiredSkills('TestProject1', '', '').data*.skillId == [skill.skillId]
    }

    def "#operation commits while the shared project reporting lock is held (Remove User: #removeUser)"() {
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

        when:
        new TransactionTemplate(transactionManager).executeWithoutResult {
            if (removeUser) {
                lockingService.lockForSkillsCatalogFinalizationInit('TestProject2')
                int barrierPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
                removal = callers.submit({ skillsService.removeUserFromProject('TestProject2', learner.userName) } as Callable<Map>)
                new PollingConditions(timeout: 15).eventually {
                    assert jdbcTemplate.queryForObject('''select count(*) from pg_locks
                        where not granted and ? = any(pg_blocking_pids(pid))''', Integer, barrierPid) > 0
                }
            } else {
                lockingService.lockForSkillReporting(learner.userName, 'TestProject2')
            }
            callers.submit({
                if (operation == 'Expiration') {
                    expirationService.checkAndExpireIfNecessary(attributes)
                } else {
                    assert skillsService.deleteSkillEvent([projectId: 'TestProject1', skillId: source.skillId,
                                                           userId: learner.userName, timestamp: timestamp]).success
                }
            } as Runnable).get(20, TimeUnit.SECONDS)
        }
        assert !removeUser || removal.get(20, TimeUnit.SECONDS).success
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
        'Event deletion' | true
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
        String username = skillsService.getUsername(userId)
        Map attempt = learner.startQuizAttempt(quiz.quizId).body
        learner.reportQuizAnswer(quiz.quizId, attempt.id, attempt.questions[0].answerOptions[0].id)
        assert learner.completeQuizAttempt(quiz.quizId, attempt.id).body.passed
        Integer sourceEventId = skillsService.getPerformedSkills(userId, source.projectId).data.first().id as Integer
        long sourceTimestamp = userPerformedSkillRepo.findById(sourceEventId).orElseThrow().performedOn.time
        Integer destinationEventId = skillsService.getPerformedSkills(userId, destination.projectId).data.first().id as Integer
        UserPerformedSkill destinationEvent = userPerformedSkillRepo.findById(destinationEventId).orElseThrow()
        Date performedOn = new Date() - 14
        // Backdate the destination credit and move its activity to a bucket eligible for compaction.
        userEventService.removeEvent(destinationEvent.performedOn, username, destinationEvent.skillRefId)
        destinationEvent.performedOn = performedOn
        userPerformedSkillRepo.saveAndFlush(destinationEvent)
        userEventService.recordEvent(destination.projectId, destinationEvent.skillRefId, username, performedOn, 2)
        Date queryStart = performedOn - 7
        assert userEventService.getUserEventCountsForSkillId(destination.projectId, destination.skillId, queryStart)*.count.sum(0) == 2
        String reportingLock = new TransactionTemplate(transactionManager).execute {
            lockingService.lockForSkillReporting(username, destination.projectId).lock
        }

        when:
        new TransactionTemplate(transactionManager).executeWithoutResult {
            lockingService.lockEventCompaction()
            int barrierPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
            assert skillsService.deleteSkillEvent([projectId: source.projectId, skillId: source.skillId,
                                                  userId: userId, timestamp: sourceTimestamp]).success
            new PollingConditions(timeout: 15).eventually {
                assert jdbcTemplate.queryForObject('''select count(*) from pg_locks
                    where not granted and ? = any(pg_blocking_pids(pid))''', Integer, barrierPid) > 0
            }
            // Fail immediately if the waiting worker already holds the destination reporting lock.
            assert jdbcTemplate.queryForObject('select lock from skills_db_locks where lock = ? for update nowait',
                    String, reportingLock) == reportingLock
            userEventService.compactDailyEvents()
        }
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        then:
        learner.getSkillsSummaryForCurrentUser(destination.projectId).points == 0
        userEventService.getUserEventCountsForSkillId(destination.projectId, destination.skillId, queryStart)*.count.sum(0) == 1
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

    def "shared quiz retake #operation and a cross-project prerequisite both succeed after a deadlock"() {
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
        // Match the skill reporting endpoint's retry boundary: PostgreSQL can abort either transaction.
        RetryUtil.withRetry(3, false) {
            new TransactionTemplate(transactionManager).executeWithoutResult {
                lockingService.lockForSkillReporting(learner.userName, prerequisite.projectId)
                if (!completion) {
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
                }
                // The retake holds project 1's lock and waits for project 2. This award needs project 1.
                def award = skillEventsTransactionalService.reportSkillInternal(prerequisite.projectId, prerequisite.skillId, learner.userName, null)
                assert award.skillApplied
                assert award.completed*.id.contains(dependent.skillId)
            }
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
        String username = skillsService.getUsername(userId)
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
        jdbcTemplate.queryForObject('select last_value from quiz_deadline_retry_test_attempts', Long) == 2L
        learner.getSkillsSummaryForCurrentUser(skill.projectId).points == 100

        cleanup:
        jdbcTemplate.execute('drop trigger if exists quiz_deadline_retry_test_failure on user_performed_skill')
        jdbcTemplate.execute('drop function if exists quiz_deadline_retry_test_failure()')
        jdbcTemplate.execute('drop sequence if exists quiz_deadline_retry_test_attempts')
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
        Date reportDate = new Date()
        String username = skillsService.getUsername(users[1])
        // Sequence increments survive rollback, so only the first dependent award fails.
        jdbcTemplate.execute('create sequence bulk_retry_test_attempts')
        jdbcTemplate.execute("""create function bulk_retry_test_failure() returns trigger language plpgsql as \$\$
            begin
                if new.user_id = '${username}' and new.project_id = '${dependent.projectId}' then
                    if nextval('bulk_retry_test_attempts') = 1 then
                        raise exception 'injected dependent award deadlock' using errcode = '40P01';
                    end if;
                end if;
                return new;
            end;
            \$\$""")
        jdbcTemplate.execute('''create trigger bulk_retry_test_failure before insert on user_performed_skill
            for each row execute function bulk_retry_test_failure()''')

        when:
        Map bulkReport = skillsService.bulkAddSkill(prerequisite, users, reportDate).body

        then:
        bulkReport.userIdsAppliedCount == 2
        bulkReport.userIdsNotAppliedCount == 0
        bulkReport.userIdsErrored == []
        jdbcTemplate.queryForObject('select last_value from bulk_retry_test_attempts', Long) == 2L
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
