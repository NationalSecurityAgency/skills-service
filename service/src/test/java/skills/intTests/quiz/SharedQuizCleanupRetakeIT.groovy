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
package skills.intTests.quiz

import com.github.kagkarlsson.scheduler.task.TaskInstance
import org.aspectj.lang.ProceedingJoinPoint
import org.aspectj.lang.annotation.AfterReturning
import org.aspectj.lang.annotation.Around
import org.aspectj.lang.annotation.Aspect
import org.aspectj.lang.annotation.Before
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.core.annotation.Order
import org.springframework.http.HttpStatus
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate
import skills.intTests.utils.SkillsClientException
import skills.intTests.utils.SkillsService
import skills.quizLoading.QuizRunService
import skills.quizLoading.QuizSettings
import skills.services.LockingService
import skills.services.events.SkillEventPublisher
import skills.services.events.SkillEventResult
import skills.storage.model.SkillDef.SelfReportingType
import skills.storage.model.UserPerformedSkill
import skills.storage.repos.UserPerformedSkillRepo
import skills.tasks.data.RemoveSkillEventsForUserRequest
import skills.utils.MatomoReporter
import skills.utils.MetricsLogger
import spock.util.concurrent.PollingConditions

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

import static org.mockito.ArgumentMatchers.any
import static org.mockito.ArgumentMatchers.eq
import static org.mockito.Mockito.*
import static skills.intTests.utils.SkillsFactory.*

@Import(CleanupConfiguration)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SharedQuizCleanupRetakeIT extends QuizSkillAchievementsBaseIntSpec {

    @Autowired CleanupGate cleanupGate
    @Autowired UserPerformedSkillRepo userPerformedSkillRepo
    @Autowired PlatformTransactionManager transactionManager
    @Autowired LockingService lockingService
    @Autowired QuizRunService quizRunService
    @MockitoSpyBean SkillEventPublisher skillEventPublisher
    @MockitoSpyBean MetricsLogger metricsLogger
    @MockitoSpyBean MatomoReporter matomoReporter

    def cleanup() {
        cleanupGate.release.countDown()
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        cleanupGate.userId = null
    }

    def "shared quiz awards publish skill updates and metrics only after commit"() {
        Map quiz = createQuiz(1)
        Map association = [selfReportingType: SelfReportingType.Quiz, quizId: quiz.quizId]
        Map source = createSkill(1, 1, 1, 0, 1, 0, 100) + association
        Map shared = createSkill(2, 1, 1, 0, 1, 0, 100) + association
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [source])
        skillsService.createProjectAndSubjectAndSkills(createProject(2), createSubject(2, 1), [shared])
        SkillsService learner = createService(getRandomUsers(1)[0])
        Map attempt = learner.startQuizAttempt(quiz.quizId).body
        learner.reportQuizAnswer(quiz.quizId, attempt.id, attempt.questions[0].answerOptions[0].id)
        clearInvocations(skillEventPublisher, metricsLogger, matomoReporter)

        when:
        new TransactionTemplate(transactionManager).executeWithoutResult { status ->
            assert quizRunService.completeQuizAttempt(learner.userName, quiz.quizId, attempt.id).passed
            status.setRollbackOnly()
        }

        then:
        verifyNoInteractions(skillEventPublisher, metricsLogger, matomoReporter)
        learner.getSkillsSummaryForCurrentUser(source.projectId).points == 0
        learner.getSkillsSummaryForCurrentUser(shared.projectId).points == 0

        when:
        assert learner.completeQuizAttempt(quiz.quizId, attempt.id).body.passed

        then:
        verify(skillEventPublisher, times(2)).publishSkillUpdate(any(SkillEventResult), eq(learner.userName))
        verify(metricsLogger, times(2)).logSkillReported(eq(learner.userName), any(SkillEventResult))
        verify(matomoReporter).reportSkill(learner.userName, source.projectId, source.skillId)
        verify(matomoReporter).reportSkill(learner.userName, shared.projectId, shared.skillId)
        learner.getSkillsSummaryForCurrentUser(source.projectId).points == 100
        learner.getSkillsSummaryForCurrentUser(shared.projectId).points == 100
    }

    def "#reportType retries a prerequisite award after a deadlock at commit"() {
        Map quiz = createQuiz(1)
        Map association = [selfReportingType: SelfReportingType.Quiz, quizId: quiz.quizId]
        Map dependent = createSkill(1, 1, 1, 0, 1, 0, 100) + association
        Map shared = createSkill(2, 1, 1, 0, 1, 0, 100) + association
        Map prerequisite = createSkill(2, 1, 2, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [dependent])
        skillsService.createProjectAndSubjectAndSkills(createProject(2), createSubject(2, 1), [shared, prerequisite])
        skillsService.shareSkill(prerequisite.projectId, prerequisite.skillId, dependent.projectId)
        skillsService.addLearningPathPrerequisite(dependent.projectId, dependent.skillId, prerequisite.projectId, prerequisite.skillId)
        List<String> users = getRandomUsers(2)
        SkillsService learner = createService(users[0])
        SkillsService peer = createService(users[1])
        Integer passId = passQuiz(learner, quiz)
        assert learner.getSkillsSummaryForCurrentUser(dependent.projectId).points == 0
        assert learner.getSkillsSummaryForCurrentUser(shared.projectId).points == 100
        Date quizDate = userQuizAttemptRepo.findById(passId).orElseThrow().completed
        Date reportDate = new Date() - 1
        Integer prerequisiteRefId = skillDefRepo.findByProjectIdAndSkillId(prerequisite.projectId, prerequisite.skillId).id
        Integer dependentRefId = skillDefRepo.findByProjectIdAndSkillId(dependent.projectId, dependent.skillId).id
        jdbcTemplate.execute('create sequence shared_quiz_report_retry_attempts')
        jdbcTemplate.execute('''create function shared_quiz_report_retry_failure() returns trigger language plpgsql as $$
            begin
                if nextval('shared_quiz_report_retry_attempts') = 1 then
                    raise exception 'injected deadlock at award commit' using errcode = '40P01';
                end if;
                return new;
            end;
            $$''')
        // Fail after the dependent award has registered its publication callback. Sequence increments survive rollback.
        jdbcTemplate.execute("""create constraint trigger shared_quiz_report_retry_failure after insert on user_performed_skill
            deferrable initially deferred for each row when (new.skill_ref_id = ${dependentRefId})
            execute function shared_quiz_report_retry_failure()""")
        clearInvocations(skillEventPublisher, metricsLogger, matomoReporter)

        when:
        List<Boolean> applied
        if (manualBatch) {
            // The peer commits before the learner's award and has no saved quiz pass.
            Map response = skillsService.addBatchSkillsForBatchUsers(prerequisite.projectId, [
                    userIds: [skillsService.getUserId(users[1]), skillsService.getUserId(users[0])],
                    skillIds: [prerequisite.skillId], timestamp: reportDate.time,
            ]).body
            applied = response.results*.skillApplied
        } else {
            Map response = skillsService.addSkill(prerequisite, users[0], reportDate).body
            applied = [response.skillApplied]
        }

        then:
        applied == (manualBatch ? [true, true] : [true])
        jdbcTemplate.queryForObject('select last_value from shared_quiz_report_retry_attempts', Long) == 2L
        learner.getSkillsSummaryForCurrentUser(dependent.projectId).points == 100
        learner.getSkillsSummaryForCurrentUser(shared.projectId).points == 200
        userPerformedSkillRepo.findAllBySkillRefIdAndUserId(prerequisiteRefId, learner.userName)*.performedOn*.time == [reportDate.time]
        userPerformedSkillRepo.findAllBySkillRefIdAndUserId(dependentRefId, learner.userName)*.performedOn*.time == [quizDate.time]
        verify(skillEventPublisher, times(2)).publishSkillUpdate(any(SkillEventResult), eq(learner.userName))
        verify(metricsLogger, times(2)).logSkillReported(eq(learner.userName), any(SkillEventResult))
        verify(matomoReporter).reportSkill(learner.userName, prerequisite.projectId, prerequisite.skillId)
        verify(matomoReporter).reportSkill(learner.userName, dependent.projectId, dependent.skillId)
        peer.getSkillsSummaryForCurrentUser(prerequisite.projectId).points == (manualBatch ? 100 : 0)
        verify(skillEventPublisher, times(manualBatch ? 1 : 0)).publishSkillUpdate(any(SkillEventResult), eq(peer.userName))
        verify(metricsLogger, times(manualBatch ? 1 : 0)).logSkillReported(eq(peer.userName), any(SkillEventResult))

        cleanup:
        jdbcTemplate.execute('drop trigger if exists shared_quiz_report_retry_failure on user_performed_skill')
        jdbcTemplate.execute('drop function if exists shared_quiz_report_retry_failure()')
        jdbcTemplate.execute('drop sequence if exists shared_quiz_report_retry_attempts')

        where:
        reportType      | manualBatch
        'single report' | false
        'manual batch'  | true
    }

    def "delayed shared quiz cleanup preserves a later pass after #operation"() {
        Map quiz = createQuiz(1)
        Map otherQuiz = createQuiz(2)
        skillsService.saveQuizSettings(quiz.quizId, [[setting: QuizSettings.MultipleTakes.setting, value: false]])
        Map sourceSkill = createSkill(1, 1, 1, 0, 1, 0, 100) + [selfReportingType: SelfReportingType.Quiz, quizId: quiz.quizId]
        Map otherSourceSkill = createSkill(1, 1, 2, 0, 1, 0, 100) + [selfReportingType: SelfReportingType.Quiz, quizId: otherQuiz.quizId]
        Map sharedSkill = createSkill(2, 1, 1, 0, 1, 0, 100) + [selfReportingType: SelfReportingType.Quiz, quizId: quiz.quizId]
        Map otherSharedSkill = createSkill(2, 1, 2, 0, 1, 0, 100) + [selfReportingType: SelfReportingType.Quiz, quizId: otherQuiz.quizId]
        Map unrelated = createSkill(2, 1, 3, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [sourceSkill, otherSourceSkill])
        skillsService.createProjectAndSubjectAndSkills(createProject(2), createSubject(2, 1), [sharedSkill, otherSharedSkill, unrelated])
        Map badge = createBadge(2, 1)
        skillsService.createBadge(badge)
        [sharedSkill, unrelated].each { Map skill ->
            skillsService.assignSkillToBadge([projectId: badge.projectId, badgeId: badge.badgeId, skillId: skill.skillId])
        }
        badge.enabled = true
        skillsService.createBadge(badge)
        SkillsService learner = createService(getRandomUsers(1)[0])
        passQuiz(learner, quiz)
        passQuiz(learner, otherQuiz)
        skillsService.addSkill(unrelated, learner.userName)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        cleanupGate.arm(learner.userName)

        expect:
        learner.getSkillsSummaryForCurrentUser('TestProject1').points == 200
        learner.getSkillsSummaryForCurrentUser('TestProject2').points == 300
        learner.getBadgeSummary(null, 'TestProject2', badge.badgeId).badgeAchieved

        when:
        if (removeFromProject) {
            skillsService.removeUserFromProject('TestProject1', learner.userName)
        } else {
            skillsService.deleteAllSkillEvents([projectId: 'TestProject1', userId: learner.userName])
        }
        assert cleanupGate.arrived.await(30, TimeUnit.SECONDS): 'Shared quiz cleanup did not reach the test gate'

        then:
        skillsService.getQuizRuns(quiz.quizId).totalCount == 0
        skillsService.getQuizRuns(otherQuiz.quizId).totalCount == 0
        learner.getSkillsSummaryForCurrentUser('TestProject1').points == 0
        // Cleanup is paused before the reporting lock, leaving the old destination credit in place.
        learner.getSkillsSummaryForCurrentUser('TestProject2').points == 300

        when:
        Integer newPassedAttempt = passQuiz(learner, quiz)
        Integer newFailedAttempt = failQuiz(learner, otherQuiz)

        then:
        learner.getSkillsSummaryForCurrentUser('TestProject1').points == 100
        learner.getSkillsSummaryForCurrentUser('TestProject2').points == 300

        when:
        new TransactionTemplate(transactionManager).executeWithoutResult {
            lockingService.lockForLearnerProgress(learner.userName)
            cleanupGate.release.countDown()
            new PollingConditions(timeout: 15).eventually {
                assert learner.getSkillsSummaryForCurrentUser('TestProject2').points == 200
            }
        }
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        then:
        learner.getSkillsSummaryForCurrentUser('TestProject1').points == 100
        learner.getSkillsSummaryForCurrentUser('TestProject1').skillsAchieved == 1
        learner.getSkillsSummaryForCurrentUser('TestProject2').points == 200
        learner.getSkillsSummaryForCurrentUser('TestProject2').skillsAchieved == 2
        learner.getBadgeSummary(null, 'TestProject2', badge.badgeId).badgeAchieved
        skillsService.getPerformedSkills(learner.userName, 'TestProject2').data*.skillId.sort() == [sharedSkill.skillId, unrelated.skillId].sort()
        skillsService.getQuizRuns(quiz.quizId).data*.attemptId == [newPassedAttempt]
        skillsService.getQuizRuns(otherQuiz.quizId).data*.attemptId == [newFailedAttempt]

        when:
        learner.startQuizAttempt(quiz.quizId)

        then:
        SkillsClientException exception = thrown(SkillsClientException)
        exception.httpStatus == HttpStatus.BAD_REQUEST
        exception.message.contains('already took and passed this quiz')

        when: 'the learner is removed again after the retake kept the original destination event'
        skillsService.removeUserFromProject('TestProject1', learner.userName)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        then:
        skillsService.getQuizRuns(quiz.quizId).totalCount == 0
        learner.getSkillsSummaryForCurrentUser('TestProject2').points == 100
        learner.getSkillsSummaryForCurrentUser('TestProject2').skillsAchieved == 1
        !learner.getBadgeSummary(null, 'TestProject2', badge.badgeId).badgeAchieved
        skillsService.getPerformedSkills(learner.userName, 'TestProject2').data*.skillId == [unrelated.skillId]

        where:
        operation                  | removeFromProject
        'removal from the project' | true
        'deleting all progress'    | false
    }

    def "native shared quiz cleanup removes credit when the destination project ID changes #timing"() {
        Map quiz = createQuiz(1)
        Map association = [selfReportingType: SelfReportingType.Quiz, quizId: quiz.quizId]
        Map source = createSkill(1, 1, 1, 0, 1, 0, 100) + association
        Map destination = createSkill(2, 1, 1, 0, 1, 0, 100) + association
        Map unrelated = createSkill(2, 1, 2, 0, 1, 0, 100)
        Map destinationProject = createProject(2)
        String renamedProjectId = 'RenamedProject2'
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [source])
        skillsService.createProjectAndSubjectAndSkills(destinationProject, createSubject(2, 1), [destination, unrelated])
        SkillsService learner = createService(getRandomUsers(1)[0])
        passQuiz(learner, quiz)
        skillsService.addSkill(unrelated, learner.userName)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        cleanupGate.arm(learner.userName, stage)

        when:
        skillsService.removeUserFromProject(source.projectId, learner.userName)
        assert cleanupGate.arrived.await(30, TimeUnit.SECONDS): 'Shared quiz cleanup did not reach the test gate'
        skillsService.updateProject(destinationProject + [projectId: renamedProjectId], destination.projectId)

        then:
        learner.getSkillsSummaryForCurrentUser(renamedProjectId).points == 200

        when:
        cleanupGate.release.countDown()
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        then:
        learner.getSkillsSummaryForCurrentUser(renamedProjectId).points == 100
        learner.getSkillsSummaryForCurrentUser(renamedProjectId).skillsAchieved == 1
        skillsService.getPerformedSkills(learner.userName, renamedProjectId).data*.skillId == [unrelated.skillId]

        where:
        timing                                  | stage
        'before the worker starts'              | CleanupStage.WORKER_START
        'before acquiring the compaction lock' | CleanupStage.NATIVE_COMPACTION
    }

    def "imported quiz cleanup removes credit when the destination project ID changes #timing"() {
        Map quiz = createQuiz(1)
        Map source = createSkill(1, 1, 1, 0, 1, 0, 100) + [selfReportingType: SelfReportingType.Quiz, quizId: quiz.quizId]
        Map destinationProject = createProject(2)
        Map destinationSubject = createSubject(2, 1)
        Map unrelated = createSkill(2, 1, 2, 0, 1, 0, 100)
        String renamedProjectId = 'RenamedProject2'
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [source])
        skillsService.exportSkillToCatalog(source.projectId, source.skillId)
        skillsService.createProjectAndSubjectAndSkills(destinationProject, destinationSubject, [unrelated])
        skillsService.bulkImportSkillsFromCatalogAndFinalize(destinationProject.projectId, destinationSubject.subjectId,
                [[projectId: source.projectId, skillId: source.skillId]])
        SkillsService learner = createService(getRandomUsers(1)[0])
        learner.initializeProjectProgress(destinationProject.projectId)
        passQuiz(learner, quiz)
        skillsService.addSkill(unrelated, learner.userName)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        cleanupGate.arm(learner.userName, stage)

        when:
        skillsService.removeUserFromProject(source.projectId, learner.userName)
        assert cleanupGate.arrived.await(30, TimeUnit.SECONDS): 'Imported quiz cleanup did not reach the test gate'
        skillsService.updateProject(destinationProject + [projectId: renamedProjectId], destinationProject.projectId)

        then:
        learner.getSkillsSummaryForCurrentUser(renamedProjectId).points == 200
        learner.getSkillsSummaryForCurrentUser(renamedProjectId).skillsAchieved == 2
        userAchievedRepo.findAllByUserIdAndProjectIdAndSkillId(learner.userName, renamedProjectId, source.skillId).size() == 1

        when:
        cleanupGate.release.countDown()
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        then:
        learner.getSkillsSummaryForCurrentUser(renamedProjectId).points == 100
        learner.getSkillsSummaryForCurrentUser(renamedProjectId).skillsAchieved == 1
        !userAchievedRepo.findAllByUserIdAndProjectIdAndSkillId(learner.userName, renamedProjectId, source.skillId)
        cleanupGate.attempts.get() == expectedAttempts

        where:
        timing                               | stage                                     | expectedAttempts
        'between the cleanup transactions'   | CleanupStage.AFTER_DEFINITION_TRANSACTION | 1
        'before acquiring the reporting lock' | CleanupStage.IMPORT_REPORTING              | 2
    }

    def "delayed shared quiz cleanup preserves credit earned after conversion to a non-quiz skill"() {
        Map quiz = createQuiz(1)
        Map source = createSkill(1, 1, 1, 0, 1, 0, 100) + [selfReportingType: SelfReportingType.Quiz, quizId: quiz.quizId]
        Map destination = createSkill(2, 1, 1, 0, 1, 0, 100) + [selfReportingType: SelfReportingType.Quiz, quizId: quiz.quizId]
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [source])
        skillsService.createProjectAndSubjectAndSkills(createProject(2), createSubject(2, 1), [destination])
        SkillsService learner = createService(getRandomUsers(1)[0])
        passQuiz(learner, quiz)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        cleanupGate.arm(learner.userName)

        when:
        skillsService.removeUserFromProject(source.projectId, learner.userName)
        assert cleanupGate.arrived.await(30, TimeUnit.SECONDS): 'Shared quiz cleanup did not reach the test gate'
        destination.remove('selfReportingType')
        destination.remove('quizId')
        skillsService.createSkill(destination)
        skillsService.addSkill(destination, learner.userName)
        cleanupGate.release.countDown()
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        then:
        skillsService.getQuizRuns(quiz.quizId).totalCount == 0
        learner.getSkillsSummaryForCurrentUser(destination.projectId).points == 100
        learner.getSkillsSummaryForCurrentUser(destination.projectId).skillsAchieved == 1
        skillsService.getPerformedSkills(learner.userName, destination.projectId).data*.skillId == [destination.skillId]
    }

    def "delayed shared quiz cleanup preserves an uncaptured event for the same quiz association"() {
        Map quiz = createQuiz(1)
        Map source = createSkill(1, 1, 1, 0, 1, 0, 100) + [selfReportingType: SelfReportingType.Quiz, quizId: quiz.quizId]
        Map destination = createSkill(2, 1, 1, 0, 1, 0, 100) + [selfReportingType: SelfReportingType.Quiz, quizId: quiz.quizId]
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [source])
        skillsService.createProjectAndSubjectAndSkills(createProject(2), createSubject(2, 1), [destination])
        SkillsService learner = createService(getRandomUsers(1)[0])
        passQuiz(learner, quiz)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        cleanupGate.arm(learner.userName)

        when:
        skillsService.removeUserFromProject(source.projectId, learner.userName)
        assert cleanupGate.arrived.await(30, TimeUnit.SECONDS): 'Shared quiz cleanup did not reach the test gate'
        Map<Integer, List<Integer>> capturedEvents = cleanupGate.request.eventIdsBySkill
        assert capturedEvents.size() == 1
        Integer skillRefId = capturedEvents.keySet().first()
        assert capturedEvents[skillRefId].size() == 1
        Integer originalId = capturedEvents[skillRefId].first()
        // Replace only the event identity. Leave the timestamp, quiz association and aggregates unchanged.
        Integer replacementId = new TransactionTemplate(transactionManager).execute {
            UserPerformedSkill original = userPerformedSkillRepo.findById(originalId).orElseThrow()
            UserPerformedSkill replacement = new UserPerformedSkill(userId: original.userId, projectId: original.projectId,
                    skillId: original.skillId, skillRefId: original.skillRefId, performedOn: original.performedOn)
            userPerformedSkillRepo.delete(original)
            userPerformedSkillRepo.flush()
            userPerformedSkillRepo.saveAndFlush(replacement).id
        }
        assert replacementId != originalId
        cleanupGate.release.countDown()
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        then:
        skillsService.getQuizRuns(quiz.quizId).totalCount == 0
        learner.getSkillsSummaryForCurrentUser(destination.projectId).points == 100
        learner.getSkillsSummaryForCurrentUser(destination.projectId).skillsAchieved == 1
        skillsService.getPerformedSkills(learner.userName, destination.projectId).data*.skillId == [destination.skillId]
        userPerformedSkillRepo.findById(replacementId).isPresent()
    }

    @TestConfiguration
    static class CleanupConfiguration {
        @Bean
        CleanupGate sharedQuizCleanupGate() { new CleanupGate() }
    }

    enum CleanupStage {
        WORKER_START, NATIVE_COMPACTION, AFTER_DEFINITION_TRANSACTION, IMPORT_REPORTING
    }

    @Aspect
    @Order(0)
    static class CleanupGate {
        volatile String userId
        volatile RemoveSkillEventsForUserRequest request
        volatile CountDownLatch arrived = new CountDownLatch(1)
        volatile CountDownLatch release = new CountDownLatch(1)
        final AtomicInteger attempts = new AtomicInteger()
        private final ThreadLocal<Boolean> inCleanup = new ThreadLocal<>()
        private volatile CleanupStage stage

        void arm(String learnerId, CleanupStage stage = CleanupStage.WORKER_START) {
            request = null
            arrived = new CountDownLatch(1)
            release = new CountDownLatch(1)
            attempts.set(0)
            this.stage = stage
            userId = learnerId
        }

        // Outside transaction advice so the retake can acquire the destination reporting lock.
        @Around('execution(* skills.tasks.executors.RemoveSkillEventsForAUserExecutor.execute(..))')
        Object pauseCleanup(ProceedingJoinPoint joinPoint) {
            TaskInstance<RemoveSkillEventsForUserRequest> task = (TaskInstance<RemoveSkillEventsForUserRequest>) joinPoint.args[0]
            if (task.data.userId != userId || task.data.projectId != 'TestProject2') {
                return joinPoint.proceed()
            }
            request = task.data
            attempts.incrementAndGet()
            inCleanup.set(true)
            try {
                pauseAt(CleanupStage.WORKER_START)
                return joinPoint.proceed()
            } finally {
                inCleanup.remove()
            }
        }

        @Before('execution(* skills.services.LockingService.lockEventCompaction(..))')
        void beforeCompactionLock() {
            pauseAt(CleanupStage.NATIVE_COMPACTION)
        }

        @Before('execution(* skills.services.LockingService.lockForSkillReporting(..))')
        void beforeReportingLock() {
            pauseAt(CleanupStage.IMPORT_REPORTING)
        }

        @AfterReturning('execution(* skills.storage.repos.SkillDefRepo.findSkillDefMinById(..))')
        void afterReadingSkillDefinition() {
            if (isArmedFor(CleanupStage.AFTER_DEFINITION_TRANSACTION)) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    void afterCommit() {
                        pauseAt(CleanupStage.AFTER_DEFINITION_TRANSACTION)
                    }
                })
            }
        }

        private boolean isArmedFor(CleanupStage checkpoint) {
            inCleanup.get() && stage == checkpoint && arrived.count > 0
        }

        private void pauseAt(CleanupStage checkpoint) {
            if (isArmedFor(checkpoint)) {
                arrived.countDown()
                assert release.await(60, TimeUnit.SECONDS): 'Shared quiz cleanup gate was not released'
            }
        }
    }
}
