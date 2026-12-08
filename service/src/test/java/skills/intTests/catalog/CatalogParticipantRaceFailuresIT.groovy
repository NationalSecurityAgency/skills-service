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
package skills.intTests.catalog

import com.github.kagkarlsson.scheduler.task.TaskInstance
import org.aspectj.lang.ProceedingJoinPoint
import org.aspectj.lang.annotation.Around
import org.aspectj.lang.annotation.Aspect
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.core.annotation.Order
import org.springframework.http.HttpStatus
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.TestPropertySource
import skills.intTests.utils.SkillsClientException
import skills.intTests.utils.SkillsService
import skills.intTests.utils.QuizDefFactory
import skills.services.admin.skillReuse.SkillReuseIdUtil
import skills.services.attributes.ExpirationAttrs
import skills.storage.model.ProjectParticipation.BackfillStatus
import skills.storage.model.SkillDef
import skills.storage.model.UserAchievement
import skills.storage.repos.ProjectParticipationRepo
import skills.storage.repos.QuizToSkillDefRepo.ProjectIdAndSkillId
import skills.storage.repos.UserPointsRepo.ImportedCreditDiscrepancy
import skills.tasks.data.CatalogFinalizeReplayRequest
import skills.tasks.data.CatalogFinalizeRequest
import skills.tasks.data.CatalogParticipantBackfillRequest
import skills.tasks.data.ImportedSkillAchievement
import spock.lang.IgnoreRest
import spock.util.concurrent.PollingConditions

import javax.sql.DataSource
import java.sql.Connection
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.stream.Stream

import static skills.intTests.utils.SkillsFactory.*

/**
 * Regression cases for catalog participation races, asserting required outcomes before and after fixes.
 * Test-only advice pauses real calls or injects an interrupted-run/acknowledgment failure; it does
 * not manufacture credit or replace the production copy, propagation, or scheduler logic.
 * Final assertions state the required outcome, rather than asserting the known defect.
 */
@TestPropertySource(properties = [
        'db-scheduler.threads=3',
        'skills.config.taskMaxRetries=2',
        'skills.config.exponentialBackOffSeconds=1',
        'skills.config.exponentialBackOffRate=1',
])
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import(BoundaryConfiguration)
class CatalogParticipantRaceFailuresIT extends CatalogIntSpec {
    @Autowired RaceBoundaries boundaries
    @Autowired ProjectParticipationRepo participationRepo
    @Autowired DataSource dataSource

    private List<String> users
    private List<Gate> gates = []
    private Map<String, String> triggers = [:]
    private List<Connection> lockConnections = []
    private ExecutorService callers
    private final Date historicalDate = new Date(System.currentTimeMillis() - 3 * 86400000L)

    def setup() {
        boundaries.hooks.clear()
        users = getRandomUsers(5)
        callers = Executors.newFixedThreadPool(3)
    }

    def cleanup() {
        // Always release barriers so failed race assertions do not strand requests or workers.
        gates.each { Gate gate -> gate.open() }
        lockConnections.each { Connection connection ->
            connection.createStatement().execute('select pg_advisory_unlock_all()')
            connection.close()
        }
        callers.shutdown()
        assert callers.awaitTermination(30, TimeUnit.SECONDS)
        triggers.each { String name, String table -> removeTrigger(name, table) }
        jdbcTemplate.update("update scheduled_tasks set execution_time = now() where task_name in ('catalog-participant-backfill', 'imported-skill-achievement', 'finalize-catalog-imports', 'catalog-finalize-replay', 'remove-skill-events-for-user')")
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        boundaries.hooks.clear()
    }

    def "a visit qualified using old import state must receive the concurrently finalized batch"() {
        Map fixture = fixture()
        SkillsService learner = createService(users[0])
        skillsService.addSkill(fixture.next, users[0], historicalDate)
        importNext(fixture)
        Gate beforeActivation = gate()
        intercept('BatchOperationsTransactionalAccessor.completeCatalogFinalization', [fixture.projectId]) { BoundaryInvocation invocation ->
            beforeActivation.pause()
            invocation.callRealMethod()
        }
        long qualificationLock = 4073101L
        holdAdvisoryLock(qualificationLock)
        trigger('race_qualification', 'project_participation', "if NEW.project_id = '${fixture.projectId}' and NEW.user_id = '${users[0]}' then perform pg_advisory_xact_lock(${qualificationLock}); end if; return NEW;")

        when: 'qualification has chosen COMPLETED against the old, empty enabled import'
        Future<Map> qualification = submit { learner.initializeProjectProgress(fixture.projectId) }
        awaitAdvisoryWait(qualificationLock)
        Future<Map> finalizationRequest = submit { skillsService.finalizeSkillsImportFromCatalog(fixture.projectId, false) }
        // A fixed start boundary waits for qualification. Without that protection, let
        // bulk processing reach its old pre-activation boundary before releasing the visit.
        new PollingConditions(timeout: 15).eventually {
            assert beforeActivation.hasArrived() || jdbcTemplate.queryForObject('''
                select count(*) from pg_stat_activity finalization
                where finalization.datname = current_database()
                  and finalization.wait_event_type = 'Lock'
                  and lower(finalization.query) like '%f_select_lock_and_insert%'
                  and exists(select 1 from pg_locks qualification
                      where qualification.locktype = 'advisory'
                        and qualification.objid = ? and not qualification.granted
                        and qualification.pid = any(pg_blocking_pids(finalization.pid)))
                ''', Integer, qualificationLock) > 0
        }
        releaseAdvisoryLock(qualificationLock)
        Map initialized = qualification.get(20, TimeUnit.SECONDS)
        Map finalized = finalizationRequest.get(20, TimeUnit.SECONDS)
        beforeActivation.awaitArrival()
        beforeActivation.open()
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map summary = learner.getSkillsSummaryForCurrentUser(fixture.projectId)

        then: 'bulk or catch-up must own the new participant without another visit'
        initialized.backfillStatus == 'COMPLETED'
        finalized.body.success
        summary.points == 100
    }

    def "concurrent finalization requests must admit only one run"() {
        Map fixture = fixture()
        importNext(fixture)
        queueTasks('finalize-catalog-imports')
        Gate firstRequestBeforeStateWrite = gate()
        AtomicInteger firstRequestPid = new AtomicInteger()
        AtomicBoolean pauseFirstAdmission = new AtomicBoolean(true)
        intercept('SettingsService.saveSetting', [{ Object request ->
            request.projectId == fixture.projectId && request.setting == 'catalog.finalize.state' && request.value == 'RUNNING'
        }]) { BoundaryInvocation invocation ->
            if (pauseFirstAdmission.compareAndSet(true, false)) {
                firstRequestPid.set(jdbcTemplate.queryForObject('select pg_backend_pid()', Integer))
                firstRequestBeforeStateWrite.pause()
            }
            invocation.callRealMethod()
        }
        SkillsService otherAdmin = createService(skillsService.userName)

        when:
        Future<Map> first = submit { requestOutcome { skillsService.finalizeSkillsImportFromCatalog(fixture.projectId, false) } }
        firstRequestBeforeStateWrite.awaitArrival()
        Future<Map> second = submit { requestOutcome { otherAdmin.finalizeSkillsImportFromCatalog(fixture.projectId, false) } }
        // Without serialization, let the second request finish so the regression fails
        // on the outcome assertions rather than timing out at a lock-wait barrier.
        new PollingConditions(timeout: 15).eventually {
            assert second.isDone() || hasLockWaitBlockedBy(firstRequestPid.get())
        }
        firstRequestBeforeStateWrite.open()
        List<Map> outcomes = [first.get(25, TimeUnit.SECONDS), second.get(25, TimeUnit.SECONDS)]
        Map rejected = outcomes.find { Map outcome -> !outcome.success }
        int admittedTasks = taskCount('finalize-catalog-imports')

        then: 'the losing request is rejected specifically because finalization is already running'
        outcomes.count { Map outcome -> outcome.success } == 1
        outcomes.count { Map outcome -> !outcome.success } == 1
        rejected.status == HttpStatus.BAD_REQUEST
        rejected.response.body.success == false
        rejected.response.body.projectId == fixture.projectId
        rejected.response.body.explanation == "Catalog import finalize is already running for [${fixture.projectId}]"
        admittedTasks == 1
    }

    def "bulk aggregate replacement must retain a local award committed while it waits for the row"() {
        Map fixture = fixture()
        SkillsService learner = createService(users[0])
        learner.initializeProjectProgress(fixture.projectId)
        skillsService.addSkill(fixture.local, users[0], historicalDate)
        skillsService.addSkill(fixture.next, users[0], historicalDate)
        importNext(fixture)
        Gate localAwardBeforeCommit = gate()
        Gate bulkBeforeAggregates = gate()
        intercept('CatalogParticipantBackfillService.qualify', [fixture.projectId, users[0]]) { BoundaryInvocation invocation ->
            localAwardBeforeCommit.pause()
            invocation.callRealMethod()
        }
        intercept('BatchOperationsTransactionalAccessor.handleCatalogPointsAndAchievementsForSubject', []) { BoundaryInvocation invocation ->
            bulkBeforeAggregates.pause()
            invocation.callRealMethod()
        }

        when: 'definition updates finish before the local transaction takes foreign-key row locks'
        skillsService.finalizeSkillsImportFromCatalog(fixture.projectId, false)
        bulkBeforeAggregates.awaitArrival()
        Future<Map> localAward = submit { skillsService.addSkill(fixture.otherLocal, users[0]).body }
        localAwardBeforeCommit.awaitArrival()
        // Sum before the local award commits, then verify the bulk UPDATE waits on its aggregate row.
        bulkBeforeAggregates.open()
        awaitSqlLockWait('%pointstoupdate%')
        localAwardBeforeCommit.open()
        localAward.get(20, TimeUnit.SECONDS)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map summary = learner.getSkillsSummaryForCurrentUser(fixture.projectId)

        then: 'two native 100-point awards plus the new imported 100 points'
        summary.subjects[0].points == 300
        summary.points == 300
    }

    def "an older enabled-only backfill must not replace totals for the new pre-activation batch"() {
        Map fixture = fixture()
        SkillsService learner = createService(users[0])
        skillsService.addSkill(fixture.source, users[0], historicalDate)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        skillsService.addSkill(fixture.next, users[0], historicalDate)
        importNext(fixture)
        Gate oldWorkerBeforeAggregates = gate()
        Gate newRunBeforeActivation = gate()
        AtomicReference<Integer> firstCopiedPointId = new AtomicReference<>()
        intercept('BatchOperationsTransactionalAccessor.createSubjectUserPointsForSingleNewUser', [users[0], fixture.projectId, fixture.subjectId]) { BoundaryInvocation invocation ->
            Integer copiedPointId = userPointsRepo.findByProjectIdAndUserIdAndSkillId(fixture.projectId, users[0], fixture.source.skillId).id
            firstCopiedPointId.compareAndSet(null, copiedPointId)
            oldWorkerBeforeAggregates.pause()
            invocation.callRealMethod()
        }
        intercept('BatchOperationsTransactionalAccessor.completeCatalogFinalization', [fixture.projectId]) { BoundaryInvocation invocation ->
            newRunBeforeActivation.pause()
            invocation.callRealMethod()
        }

        when:
        learner.initializeProjectProgress(fixture.projectId)
        oldWorkerBeforeAggregates.awaitArrival()
        skillsService.finalizeSkillsImportFromCatalog(fixture.projectId, false)
        newRunBeforeActivation.awaitArrival()
        if (finalizationCompletesBeforeWorker) {
            newRunBeforeActivation.open()
            awaitFinalization(fixture.projectId, 'COMPLETED')
        }
        oldWorkerBeforeAggregates.open()
        BackfillStatus statusBeforeActivation = null
        Integer oldPointsBeforeActivation = null
        if (!finalizationCompletesBeforeWorker) {
            // Also allow the broken worker to complete so the regression fails on an
            // outcome assertion instead of waiting forever for a retry that never occurs.
            new PollingConditions(timeout: 20).eventually {
                assert participationRepo.readStatus(fixture.projectId, users[0]) == BackfillStatus.COMPLETED ||
                        backfillTasks().any { Map task -> task.consecutive_failures > 0 }
            }
            statusBeforeActivation = participationRepo.readStatus(fixture.projectId, users[0])
            oldPointsBeforeActivation = userPointsRepo.findByProjectIdAndUserIdAndSkillId(
                    fixture.projectId, users[0], fixture.source.skillId)?.points ?: 0
        }
        newRunBeforeActivation.open()
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map summary = learner.getSkillsSummaryForCurrentUser(fixture.projectId)

        then: 'both imported skills have 100 earned points'
        summary.subjects[0].points == 200
        summary.points == 200
        participationRepo.readStatus(fixture.projectId, users[0]) == BackfillStatus.COMPLETED
        // The overtaken attempt must roll back its copied row, including when A has
        // already completed and only the changed enabled-import set exposes the overlap.
        userPointsRepo.findByProjectIdAndUserIdAndSkillId(fixture.projectId, users[0], fixture.source.skillId).id != firstCopiedPointId.get()
        finalizationCompletesBeforeWorker || statusBeforeActivation == BackfillStatus.PENDING
        finalizationCompletesBeforeWorker || oldPointsBeforeActivation == 0

        where:
        finalizationCompletesBeforeWorker << [false, true]
    }

    def "a queued source event already copied by #entry backfill must not add its points again"() {
        Map fixture = fixture()
        SkillsService learner = createService(users[0])
        queueTasks('imported-skill-achievement')
        skillsService.addSkill(fixture.source, users[0], historicalDate)

        when:
        qualify(fixture, learner, entry)
        awaitStatus(fixture.projectId, users[0], BackfillStatus.COMPLETED)
        releaseTasks('imported-skill-achievement')
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map summary = learner.getSkillsSummaryForCurrentUser(fixture.projectId)

        then:
        summary.points == (entry == 'award' ? 200 : 100)

        where:
        entry << ['visit', 'award']
    }

    def "an older queued source request must reconcile the latest completion without adding credit again"() {
        Map fixture = fixture()
        SkillsService learner = createService(users[0])
        learner.initializeProjectProgress(fixture.projectId)
        Gate oldRequest = gate()
        AtomicBoolean pauseFirst = new AtomicBoolean(true)
        intercept('ImportedSkillAchievementTaskExecutor.execute', []) { BoundaryInvocation invocation ->
            if (pauseFirst.compareAndSet(true, false)) {
                oldRequest.pause()
            }
            invocation.callRealMethod()
        }

        when:
        skillsService.addSkill(fixture.source, users[0], historicalDate)
        oldRequest.awaitArrival()
        skillsService.addSkill(fixture.source, users[0], new Date(historicalDate.time + 1000))
        skillsService.addSkill(fixture.source, users[0], new Date(historicalDate.time + 2000))
        new PollingConditions(timeout: 20).eventually {
            assert learner.getSkillsSummaryForCurrentUser(fixture.projectId).points == 300
        }
        oldRequest.open()
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map summary = learner.getSkillsSummaryForCurrentUser(fixture.projectId)

        then:
        summary.points == 300
        summary.subjects[0].points == 300
        summary.skillsAchieved == 1
        userAchievedRepo.findAllByUserIdAndProjectIdAndSkillId(users[0], fixture.projectId, fixture.source.skillId).size() == 1
    }

    def "a queued source award deleted before propagation must not restore deleted credit"() {
        Map fixture = fixture(true, 1)
        SkillsService learner = createService(users[0])
        learner.initializeProjectProgress(fixture.projectId)
        queueTasks('imported-skill-achievement')
        skillsService.addSkill(fixture.source, users[0], historicalDate)

        when:
        skillsService.deleteSkillEvent(fixture.source + [userId: users[0], timestamp: historicalDate.time])
        releaseTasks('imported-skill-achievement')
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map summary = learner.getSkillsSummaryForCurrentUser(fixture.projectId)

        then:
        summary.points == 0
        summary.subjects[0].points == 0
        summary.skillsAchieved == 0
    }

    def "native event deletion immediately reconciles same-project reuse under #placement while imported tasks are held"() {
        Map fixture = fixture()
        Map reusedSubject = createSubject(1, 2)
        Map reusedGroup = createSkillsGroup(1, 2, 30)
        skillsService.createSubject(reusedSubject)
        if (placement == 'group') {
            skillsService.createSkill(reusedGroup)
        }
        skillsService.reuseSkills(fixture.source.projectId, [fixture.source.skillId], reusedSubject.subjectId,
                placement == 'group' ? reusedGroup.skillId : null)
        String reusedSkillId = SkillReuseIdUtil.addTag(fixture.source.skillId, 0)
        SkillsService learner = createService(users[0])
        learner.initializeProjectProgress(fixture.projectId)
        List<Date> dates = (0..2).collect { int occurrence -> new Date(historicalDate.time + occurrence * 1000) }
        dates.each { Date date -> skillsService.addSkill(fixture.source, users[0], date) }
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        assert learner.getSkillsSummaryForCurrentUser(fixture.source.projectId).points == 600
        assert learner.getSkillsSummaryForCurrentUser(fixture.projectId).points == 300
        assert learner.getSingleSkillSummaryForCurrentUser(fixture.source.projectId, reusedSkillId).achievedOn
        if (placement == 'group') {
            assert learner.getSubjectDescriptions(fixture.source.projectId, reusedSubject.subjectId)
                    .find { Map description -> description.skillId == reusedGroup.skillId }.achievedOn
        }
        queueTasks('imported-skill-achievement')

        when:
        skillsService.deleteSkillEvent(fixture.source + [userId: users[0], timestamp: dates.last().time])
        Map summary = learner.getSkillsSummaryForCurrentUser(fixture.source.projectId)
        Map reusedSkill = learner.getSingleSkillSummaryForCurrentUser(fixture.source.projectId, reusedSkillId)

        then: 'same-project credit and achievements change before any queued worker can run'
        summary.points == 400
        summary.subjects.find { Map subject -> subject.subjectId == reusedSubject.subjectId }.points == 200
        summary.subjects.find { Map subject -> subject.subjectId == 'TestSubject1' }.points == 200
        summary.skillsAchieved == 0
        reusedSkill.points == 200
        !reusedSkill.achievedOn
        placement != 'group' || !learner.getSubjectDescriptions(fixture.source.projectId, reusedSubject.subjectId)
                .find { Map description -> description.skillId == reusedGroup.skillId }.achievedOn
        learner.getSkillsSummaryForCurrentUser(fixture.projectId).points == 300
        taskCount('imported-skill-achievement') > 0

        when:
        releaseTasks('imported-skill-achievement')
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        then:
        learner.getSkillsSummaryForCurrentUser(fixture.projectId).points == 200
        learner.getSkillsSummaryForCurrentUser(fixture.source.projectId).points == 400

        where:
        placement << ['subject', 'group']
    }

    def "#report fails cleanly when #target deletion has started locking definitions"() {
        Map subject = createSubject(1, 1)
        Map skill = createSkill(1, 1, 1, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(createProject(1), subject, [skill])
        String userId = users[0]
        SkillsService learner = createService(userId)
        SkillsService reporter = createService(skillsService.userName)
        if (renewal) {
            skillsService.saveSkillExpirationAttributes(skill.projectId, skill.skillId,
                    [expirationType: ExpirationAttrs.DAILY, every: 7])
            assert skillsService.addSkill(skill, userId, historicalDate - 1).body.skillApplied
            assert learner.getSkillsSummaryForCurrentUser(skill.projectId).points == 100
        }

        Gate definitionsLocked = gate()
        AtomicInteger deletionPid = new AtomicInteger()
        intercept('SkillDefRepo.lockSkillDefinitionsForDeletion', []) { BoundaryInvocation invocation ->
            Object result = invocation.callRealMethod()
            deletionPid.set(jdbcTemplate.queryForObject('select pg_backend_pid()', Integer))
            definitionsLocked.pause()
            result
        }

        when:
        Future<Map> deletion = submit { requestOutcome {
            renewal ? skillsService.deleteSkill(skill) : skillsService.deleteSubject(subject)
        } }
        definitionsLocked.awaitArrival()
        Future<Map> reporting = submit { requestOutcome { reporter.addSkill(skill, userId, historicalDate) } }
        new PollingConditions(timeout: 15).eventually { assert hasLockWaitBlockedBy(deletionPid.get()) }
        definitionsLocked.open()
        Map deleted = deletion.get(25, TimeUnit.SECONDS)
        Map reported = reporting.get(25, TimeUnit.SECONDS)

        then:
        deleted.success
        !reported.success
        reported.error.contains('SkillNotFound')
        learner.getSkillsSummaryForCurrentUser(skill.projectId).points == 0
        renewal ? !skillsService.getSkillsForSubject(skill.projectId, subject.subjectId) : !skillsService.getSubjects(skill.projectId)

        where:
        target    | report                     | renewal
        'skill'   | 'a daily-expiring renewal' | true
        'subject' | 'a first award'            | false
    }

    def "subject deletion waits for a first award before locking its subject"() {
        Map subject = createSubject(1, 1)
        Map skill = createSkill(1, 1, 1, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(createProject(1), subject, [skill])
        String userId = users[0]
        SkillsService learner = createService(userId)
        SkillsService deletingAdmin = createService(skillsService.userName)
        Gate creditInserted = gate()
        AtomicInteger reportingPid = new AtomicInteger()
        intercept('PointsAndAchievementsHandler.updatePointsAndAchievements', [userId]) { BoundaryInvocation invocation ->
            reportingPid.set(jdbcTemplate.queryForObject('select pg_backend_pid()', Integer))
            creditInserted.pause()
            invocation.callRealMethod()
        }

        when:
        Future<Map> reporting = submit { requestOutcome { skillsService.addSkill(skill, userId, historicalDate) } }
        creditInserted.awaitArrival()
        Future<Map> deletion = submit { requestOutcome { deletingAdmin.deleteSubject(subject) } }
        new PollingConditions(timeout: 15).eventually { assert hasLockWaitBlockedBy(reportingPid.get()) }
        creditInserted.open()
        Map reported = reporting.get(25, TimeUnit.SECONDS)
        Map deleted = deletion.get(25, TimeUnit.SECONDS)

        then:
        reported.success && reported.response.body.skillApplied
        deleted.success
        !skillsService.getSubjects(skill.projectId)
        learner.getSkillsSummaryForCurrentUser(skill.projectId).points == 0
    }

    def "an activity-only bulk report for a #target returns SkillNotFound when deletion wins"() {
        Map subject = createSubject(1, 1)
        Map skill = createSkill(1, 1, 1, 0, 1, 0, 100)
        if (catalogImport) {
            skill.selfReportingType = SkillDef.SelfReportingType.Approval
        }
        skillsService.createProjectAndSubjectAndSkills(createProject(1), subject, [skill])
        String userId = users[0]
        assert skillsService.addSkill(skill, userId, historicalDate - 1, null, catalogImport ? true : null).body.skillApplied
        Map requestedSkill = skill
        if (catalogImport) {
            Map destination = createProject(2)
            Map destinationSubject = createSubject(2, 1)
            skillsService.createProject(destination)
            skillsService.createSubject(destinationSubject)
            skillsService.exportSkillToCatalog(skill.projectId, skill.skillId)
            skillsService.importSkillFromCatalogAndFinalize(destination.projectId, destinationSubject.subjectId, skill.projectId, skill.skillId)
            requestedSkill = skill + [projectId: destination.projectId]
        }
        SkillsService deletingAdmin = createService(skillsService.userName)
        Gate beforeActivity = gate()
        intercept('UserEventService.recordEvent', [skill.projectId]) { BoundaryInvocation invocation ->
            beforeActivity.pause()
            invocation.callRealMethod()
        }

        when:
        Future<Map> reporting = submit { requestOutcome { skillsService.bulkAddSkill(requestedSkill, [userId], historicalDate) } }
        beforeActivity.awaitArrival()
        deletingAdmin.deleteSkill(skill)
        beforeActivity.open()
        Map reported = reporting.get(25, TimeUnit.SECONDS)

        then:
        !reported.success
        reported.error.contains('SkillNotFound')
        !skillsService.getSkillsForSubject(skill.projectId, subject.subjectId)

        where:
        target           | catalogImport
        'native skill'   | false
        'catalog import' | true
    }

    def "a report inserts credit before updating an existing activity bucket"() {
        Map skill = createSkill(1, 1, 1, 0, 2, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [skill])
        SkillsService learner = createService(users[0])
        Date firstReport = new Date(historicalDate.time).clearTime()
        Date secondReport = new Date(firstReport.time + 1000)
        skillsService.addSkill(skill, users[0], firstReport)
        assert learner.getSkillsSummaryForCurrentUser(skill.projectId).points == 100

        // The existing bucket must still be untouched when the report reaches the insert
        // whose foreign-key check can block behind deletion's skill definition lock.
        trigger('race_report_activity_order', 'user_performed_skill', """
            if NEW.project_id = '${skill.projectId}' and NEW.user_id = '${users[0]}' then
                if (select sum(count) from user_events
                    where skill_ref_id = NEW.skill_ref_id and user_id = NEW.user_id) is distinct from 1 then
                    raise exception 'activity bucket changed before credit insert';
                end if;
            end if;
            return NEW;
        """)

        when:
        skillsService.addSkill(skill, users[0], secondReport)

        then:
        learner.getSkillsSummaryForCurrentUser(skill.projectId).points == 200
    }

    def "concurrent source deletions with reciprocal imports commit without inverted reporting locks"() {
        List<Map> sources = [createSkill(1, 1, 11, 0, 1, 0, 100), createSkill(2, 1, 22, 0, 1, 0, 100)]
        sources.eachWithIndex { Map source, int index ->
            skillsService.createProjectAndSubjectAndSkills(createProject(index + 1), createSubject(index + 1, 1), [source])
            skillsService.exportSkillToCatalog(source.projectId, source.skillId)
        }
        sources.eachWithIndex { Map source, int index ->
            String destination = sources[1 - index].projectId
            skillsService.bulkImportSkillsFromCatalogAndFinalize(destination, 'TestSubject1', [source])
        }
        SkillsService learner = createService(users[0])
        sources.each { Map source -> learner.initializeProjectProgress(source.projectId) }
        sources.each { Map source -> skillsService.addSkill(source, users[0], historicalDate) }
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        sources.each { Map source ->
            assert learner.getSkillsSummaryForCurrentUser(source.projectId).points == 200
            assert learner.getSkillsSummaryForCurrentUser(source.projectId).skillsAchieved == 2
        }
        queueTasks('imported-skill-achievement')
        Gate holdingFirstSource = gate()
        AtomicInteger firstPid = new AtomicInteger()
        intercept('LockingService.lockForSkillReporting', [users[0], sources[0].projectId]) { BoundaryInvocation invocation ->
            Object result = invocation.callRealMethod()
            firstPid.set(jdbcTemplate.queryForObject('select pg_backend_pid()', Integer))
            holdingFirstSource.pause()
            result
        }
        SkillsService otherAdmin = createService(skillsService.userName)

        when: 'the second HTTP deletion waits for the first on the shared learner lock'
        Future<Map> first = submit { requestOutcome { skillsService.deleteSkillEvent(sources[0] + [userId: users[0], timestamp: historicalDate.time]) } }
        holdingFirstSource.awaitArrival()
        Future<Map> second = submit { requestOutcome { otherAdmin.deleteSkillEvent(sources[1] + [userId: users[0], timestamp: historicalDate.time]) } }
        new PollingConditions(timeout: 15).eventually { assert hasLockWaitBlockedBy(firstPid.get()) }
        holdingFirstSource.open()
        Map firstOutcome = first.get(25, TimeUnit.SECONDS)
        Map secondOutcome = second.get(25, TimeUnit.SECONDS)

        then: 'a database deadlock cannot be hidden by a retry'
        firstOutcome.success
        secondOutcome.success
        firstOutcome.response.body.success
        secondOutcome.response.body.success

        when:
        releaseTasks('imported-skill-achievement')
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        then:
        sources.each { Map source ->
            Map summary = learner.getSkillsSummaryForCurrentUser(source.projectId)
            assert summary.points == 0
            assert summary.subjects[0].points == 0
            assert summary.skillsAchieved == 0
            sources.each { Map skill ->
                Map credit = learner.getSingleSkillSummaryForCurrentUser(source.projectId, skill.skillId)
                assert credit.points == 0
                assert !credit.achievedOn
            }
        }
    }

    def "a delayed source reset request must retain credit earned after the reset"() {
        Map fixture = fixture(true, 1)
        SkillsService learner = createService(users[0])
        learner.initializeProjectProgress(fixture.projectId)
        skillsService.addSkill(fixture.source, users[0], historicalDate)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        queueTasks('remove-skill-events-for-user')

        when:
        skillsService.deleteAllSkillEvents([projectId: fixture.source.projectId, userId: users[0]])
        Date newDate = new Date(historicalDate.time + 1000)
        skillsService.addSkill(fixture.source, users[0], newDate)
        releaseTasks('remove-skill-events-for-user')
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map summary = learner.getSkillsSummaryForCurrentUser(fixture.projectId)

        then:
        summary.points == 100
        summary.subjects[0].points == 100
        summary.skillsAchieved == 1
        List<UserAchievement> awards = userAchievedRepo.findAllByUserIdAndProjectIdAndSkillId(users[0], fixture.projectId, fixture.source.skillId)
        awards.size() == 1
        awards.first().achievedOn == newDate
    }

    def "reconciliation updates same-project reuse when its imported source credit changes"() {
        Map fixture = fixture()
        SkillsService learner = createService(users[0])
        Map secondSubject = createSubject(2, 2)
        skillsService.createSubject(secondSubject)
        skillsService.reuseSkillInAnotherSubject(fixture.projectId, fixture.source.skillId, secondSubject.subjectId)
        skillsService.addSkill(fixture.source, users[0], historicalDate)
        learner.initializeProjectProgress(fixture.projectId)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        assert learner.getSkillsSummaryForCurrentUser(fixture.projectId).points == 200

        when:
        skillsService.addSkill(fixture.source, users[0], new Date(historicalDate.time + 1000))
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map summary = learner.getSkillsSummaryForCurrentUser(fixture.projectId)

        then:
        summary.points == 400
        summary.subjects.find { Map subject -> subject.subjectId == fixture.subjectId }.points == 200
        summary.subjects.find { Map subject -> subject.subjectId == secondSubject.subjectId }.points == 200
        summary.skillsAchieved == 0
    }

    def "finalization replay must not increment an event already included in bulk copy"() {
        Map fixture = fixture(false)
        SkillsService learner = createService(users[0])
        learner.initializeProjectProgress(fixture.projectId)
        Gate beforePointsCopy = gate()
        intercept('BatchOperationsTransactionalAccessor.copySkillUserPointsToTheImportedProjects', [fixture.projectId]) { BoundaryInvocation invocation ->
            beforePointsCopy.pause()
            invocation.callRealMethod()
        }

        when:
        skillsService.finalizeSkillsImportFromCatalog(fixture.projectId, false)
        beforePointsCopy.awaitArrival()
        skillsService.addSkill(fixture.source, users[0], historicalDate)
        beforePointsCopy.open()
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map summary = learner.getSkillsSummaryForCurrentUser(fixture.projectId)

        then:
        summary.points == 100
    }

    def "a source event after activation must not be delivered by both ordinary scheduling and replay"() {
        Map fixture = fixture(false)
        SkillsService learner = createService(users[0])
        learner.initializeProjectProgress(fixture.projectId)
        Gate committedActivationBeforeReturn = gate()
        intercept('BatchOperationsTransactionalAccessor.completeCatalogFinalization', [fixture.projectId]) { BoundaryInvocation invocation ->
            invocation.callRealMethod()
            committedActivationBeforeReturn.pause()
            null
        }

        when: 'activation is committed but the finalization end/replay window has not closed'
        skillsService.finalizeSkillsImportFromCatalog(fixture.projectId, false)
        committedActivationBeforeReturn.awaitArrival()
        skillsService.addSkill(fixture.source, users[0], historicalDate)
        committedActivationBeforeReturn.open()
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map summary = learner.getSkillsSummaryForCurrentUser(fixture.projectId)

        then:
        summary.points == 100
    }

    def "a disabled import must not receive source credit until activation"() {
        Map fixture = fixture(false, 1)
        SkillsService learner = createService(users[0])
        learner.initializeProjectProgress(fixture.projectId)

        when: 'the source completes while its destination copy is disabled'
        skillsService.addSkill(fixture.source, users[0], historicalDate)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map disabledSummary = learner.getSkillsSummaryForCurrentUser(fixture.projectId)

        then:
        learner.getSingleSkillSummaryForCurrentUser(fixture.source.projectId, fixture.source.skillId).points == 100
        disabledSummary.points == 0
        disabledSummary.subjects[0].points == 0
        disabledSummary.skillsAchieved == 0
        // Disabled credit is not exposed in learner summaries; verify no hidden rows were awarded.
        userPointsRepo.findByProjectIdAndUserIdAndSkillId(fixture.projectId, users[0], fixture.source.skillId) == null
        userAchievedRepo.findAllByUserIdAndProjectIdAndSkillId(users[0], fixture.projectId, fixture.source.skillId).isEmpty()

        when: 'activation makes that source credit applicable'
        skillsService.finalizeSkillsImportFromCatalog(fixture.projectId, false)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map activatedSummary = learner.getSkillsSummaryForCurrentUser(fixture.projectId)

        then:
        activatedSummary.points == 100
        activatedSummary.subjects[0].points == 100
        activatedSummary.skillsAchieved == 1
    }

    def "a source award uncommitted during activation catch-up must schedule synchronization after activation"() {
        Map fixture = fixture(false)
        SkillsService learner = createService(users[0])
        learner.initializeProjectProgress(fixture.projectId)
        Gate sourceBeforeCommit = gate()
        intercept('CatalogParticipantBackfillService.qualify', [fixture.source.projectId, users[0]]) { BoundaryInvocation invocation ->
            sourceBeforeCommit.pause()
            invocation.callRealMethod()
        }

        when: 'the source has evaluated ordinary scheduling, but its credit/tasks remain uncommitted'
        Future<Map> sourceAward = submit { skillsService.addSkill(fixture.source, users[0], historicalDate).body }
        sourceBeforeCommit.awaitArrival()
        skillsService.finalizeSkillsImportFromCatalog(fixture.projectId, false)
        awaitFinalization(fixture.projectId, 'COMPLETED')
        sourceBeforeCommit.open()
        assert sourceAward.get(20, TimeUnit.SECONDS).skillApplied
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map summary = learner.getSkillsSummaryForCurrentUser(fixture.projectId)

        then:
        summary.points == 100
        summary.subjects[0].points == 100
    }

    def "source completion between points and achievement copy must create only one destination skill award"() {
        Map fixture = fixture(false, 2)
        SkillsService learner = createService(users[0])
        learner.initializeProjectProgress(fixture.projectId)
        skillsService.addSkill(fixture.source, users[0], historicalDate)
        Gate beforeAchievementCopy = gate()
        intercept('BatchOperationsTransactionalAccessor.copySkillAchievementsToTheImportedProjects', [fixture.projectId]) { BoundaryInvocation invocation ->
            beforeAchievementCopy.pause()
            invocation.callRealMethod()
        }

        when:
        skillsService.finalizeSkillsImportFromCatalog(fixture.projectId, false)
        beforeAchievementCopy.awaitArrival()
        skillsService.addSkill(fixture.source, users[0], new Date(historicalDate.time + 1000))
        beforeAchievementCopy.open()
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map summary = learner.getSkillsSummaryForCurrentUser(fixture.projectId)
        List<UserAchievement> skillAwards = userAchievedRepo.findAllByUserIdAndProjectIdAndSkillId(users[0], fixture.projectId, fixture.source.skillId)

        then:
        summary.points == 200
        // The API does not expose duplicate persistence rows for a single skill completion.
        skillAwards.size() == 1
    }

    def "retrying a bulk run interrupted after committed #stage must recover its earlier source window"() {
        Map fixture = fixture(false)
        SkillsService learner = createService(users[0])
        SkillsService alreadyAchieved = createService(users[1])
        learner.initializeProjectProgress(fixture.projectId)
        alreadyAchieved.initializeProjectProgress(fixture.projectId)
        skillsService.addSkill(fixture.source, users[0], historicalDate)
        skillsService.addSkill(fixture.source, users[0], new Date(historicalDate.time + 1000))
        (0..2).each { int occurrence ->
            skillsService.addSkill(fixture.source, users[1], new Date(historicalDate.time + occurrence * 1000))
        }
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Gate afterCommittedPoints = gate()
        AtomicBoolean failFirstRun = new AtomicBoolean(true)
        intercept("BatchOperationsTransactionalAccessor.${nextStage}", [fixture.projectId]) { BoundaryInvocation invocation ->
            if (failFirstRun.compareAndSet(true, false)) {
                afterCommittedPoints.pause()
                throw new IllegalStateException("Injected interruption after independently committed ${stage}")
            }
            invocation.callRealMethod()
        }

        when:
        skillsService.finalizeSkillsImportFromCatalog(fixture.projectId, false)
        afterCommittedPoints.awaitArrival()
        // Independent stage commits are visible while the executor is still held.
        assert userPointsRepo.findByProjectIdAndUserIdAndSkillId(fixture.projectId, users[0], fixture.source.skillId).points == 200
        assert userAchievedRepo.findAllByUserIdAndProjectIdAndSkillId(users[1], fixture.projectId, fixture.source.skillId).size() == (stage == 'points' ? 0 : 1)
        assert skillsService.addSkill(fixture.source, users[0], new Date(historicalDate.time + 2000)).body.skillApplied
        afterCommittedPoints.open()
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        assert skillsService.getSetting(fixture.projectId, 'catalog.finalize.state').value == 'FAILED'
        skillsService.finalizeSkillsImportFromCatalog(fixture.projectId)
        Map summary = learner.getSkillsSummaryForCurrentUser(fixture.projectId)

        then:
        summary.points == 300
        summary.skillsAchieved == 1
        alreadyAchieved.getSkillsSummaryForCurrentUser(fixture.projectId).points == 300
        alreadyAchieved.getSkillsSummaryForCurrentUser(fixture.projectId).skillsAchieved == 1
        participationRepo.readStatus(fixture.projectId, users[0]) == BackfillStatus.NOT_NEEDED
        skillsService.getSetting(fixture.projectId, 'catalog.finalize.state').value == 'COMPLETED'
        userPointsRepo.findByProjectIdAndUserIdAndSkillId(fixture.projectId, users[0], fixture.source.skillId).points == 300
        users.take(2).every { String userId ->
            userAchievedRepo.findAllByUserIdAndProjectIdAndSkillId(userId, fixture.projectId, fixture.source.skillId).size() == 1
        }

        where:
        stage          | nextStage
        'points'       | 'copySkillAchievementsToTheImportedProjects'
        'achievements' | 'handleCatalogPointsAndAchievementsForSubject'
        'subject'      | 'handleCatalogPointsAndAchievementsForProject'
    }

    def "replay task retry must retain the original finalization window and recover uncopied events"() {
        Map fixture = fixture(false)
        SkillsService learner = createService(users[0])
        learner.initializeProjectProgress(fixture.projectId)
        skillsService.addSkill(fixture.source, users[0], historicalDate)
        Gate afterCommittedPoints = gate()
        intercept('BatchOperationsTransactionalAccessor.copySkillAchievementsToTheImportedProjects', [fixture.projectId]) { BoundaryInvocation invocation ->
            afterCommittedPoints.pause()
            invocation.callRealMethod()
        }
        AtomicBoolean interruptBeforeReplay = new AtomicBoolean(true)
        List<Map> replayWindows = Collections.synchronizedList([])
        AtomicInteger finalizationExecutions = new AtomicInteger()
        intercept('FinalizeCatalogSkillsImportExecutor.execute', []) { BoundaryInvocation invocation ->
            finalizationExecutions.incrementAndGet()
            invocation.callRealMethod()
        }
        intercept('SkillCatalogFinalizationService.applyEventsThatWereReportedDuringTheFinalizationRun', []) { BoundaryInvocation invocation ->
            replayWindows.add([skillRefIds: invocation.getArgument(0).collect(),
                               start: invocation.getArgument(1), end: invocation.getArgument(2)])
            if (interruptBeforeReplay.compareAndSet(true, false)) {
                throw new IllegalStateException('Injected interruption after activation commit, before replay')
            }
            invocation.callRealMethod()
        }

        when:
        skillsService.finalizeSkillsImportFromCatalog(fixture.projectId, false)
        afterCommittedPoints.awaitArrival()
        skillsService.addSkill(fixture.source, users[0], new Date(historicalDate.time + 1000))
        afterCommittedPoints.open()
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map summary = learner.getSkillsSummaryForCurrentUser(fixture.projectId)

        then:
        summary.points == 200
        finalizationExecutions.get() == 1
        replayWindows.size() == 2
        replayWindows[0] == replayWindows[1]
        replayWindows[0].skillRefIds == [skillDefRepo.findByProjectIdAndSkillId(fixture.projectId, fixture.source.skillId).id]
        replayWindows[0].start < replayWindows[0].end
    }

    def "activation failure must roll back the follow-on replay task"() {
        Map fixture = fixture(false)
        SkillsService learner = createService(users[0])
        queueTasks('catalog-finalize-replay')
        AtomicInteger scheduledReplays = new AtomicInteger()
        intercept('TaskSchedulerService.scheduleCatalogFinalizationReplay', [fixture.projectId]) { BoundaryInvocation invocation ->
            Object result = invocation.callRealMethod()
            scheduledReplays.incrementAndGet()
            result
        }
        intercept('UserPointsRepo.findCatalogCreditDiscrepancies', [fixture.projectId]) { BoundaryInvocation invocation ->
            throw new IllegalStateException('Injected activation failure after durable replay scheduling')
        }

        when:
        skillsService.finalizeSkillsImportFromCatalog(fixture.projectId, false)
        awaitFinalization(fixture.projectId, 'FAILED')
        awaitTaskCount('finalize-catalog-imports', 0)
        Map refreshed = learner.initializeProjectProgress(fixture.projectId)

        then:
        scheduledReplays.get() == 1
        taskCount('catalog-finalize-replay') == 0
        !Boolean.valueOf(skillDefRepo.findByProjectIdAndSkillId(fixture.projectId, fixture.source.skillId).enabled)
        refreshed.backfillStatus == 'PENDING'
        refreshed.ready == false
    }

    def "a later finalization must not lose pending catch-up when the old project sweep is awaiting acknowledgment"() {
        Map fixture = fixture(false)
        SkillsService firstLearner = createService(users[0])
        SkillsService lateLearner = createService(users[1])
        [users[0], users[1]].each { String userId -> skillsService.addSkill(fixture.source, userId, historicalDate) }
        Gate firstCopy = gate()
        Gate secondCopy = gate()
        Gate oldSweepBeforeAcknowledgment = gate()
        AtomicInteger copies = new AtomicInteger()
        intercept('BatchOperationsTransactionalAccessor.copySkillUserPointsToTheImportedProjects', [fixture.projectId]) { BoundaryInvocation invocation ->
            (copies.incrementAndGet() == 1 ? firstCopy : secondCopy).pause()
            invocation.callRealMethod()
        }
        AtomicBoolean stopOldSweep = new AtomicBoolean(true)
        intercept('CatalogParticipantBackfillExecutor.execute', []) { BoundaryInvocation invocation ->
            TaskInstance<CatalogParticipantBackfillRequest> task = invocation.getArgument(0)
            invocation.callRealMethod()
            if (!task.data.userId && stopOldSweep.compareAndSet(true, false)) {
                oldSweepBeforeAcknowledgment.pause()
            }
            null
        }

        when:
        skillsService.finalizeSkillsImportFromCatalog(fixture.projectId, false)
        firstCopy.awaitArrival()
        firstLearner.initializeProjectProgress(fixture.projectId)
        firstCopy.open()
        oldSweepBeforeAcknowledgment.awaitArrival()
        skillsService.addSkill(fixture.next, users[1], historicalDate)
        importNext(fixture)
        skillsService.finalizeSkillsImportFromCatalog(fixture.projectId, false)
        secondCopy.awaitArrival()
        lateLearner.initializeProjectProgress(fixture.projectId)
        secondCopy.open()
        awaitFinalization(fixture.projectId, 'COMPLETED')
        oldSweepBeforeAcknowledgment.open()
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map summary = lateLearner.getSkillsSummaryForCurrentUser(fixture.projectId)

        then: 'the late learner needs both the old and new imported skill'
        summary.points == 200
        participationRepo.readStatus(fixture.projectId, users[1]) == BackfillStatus.COMPLETED
    }

    def "expected waiting during finalization must not exhaust incremental work for a previously enabled import"() {
        Map fixture = fixture()
        SkillsService learner = createService(users[0])
        learner.initializeProjectProgress(fixture.projectId)
        importNext(fixture)
        Gate lengthyFinalization = gate()
        intercept('BatchOperationsTransactionalAccessor.copySkillUserPointsToTheImportedProjects', [fixture.projectId]) { BoundaryInvocation invocation ->
            lengthyFinalization.pause()
            invocation.callRealMethod()
        }

        when:
        skillsService.finalizeSkillsImportFromCatalog(fixture.projectId, false)
        lengthyFinalization.awaitArrival()
        skillsService.addSkill(fixture.source, users[0], historicalDate)
        awaitTaskCount('imported-skill-achievement', 0)
        lengthyFinalization.open()
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map summary = learner.getSkillsSummaryForCurrentUser(fixture.projectId)

        then: 'finalizing the other skill does not copy or replay this enabled skill'
        summary.points == 100
    }

    def "incremental redelivery after credit commit but before acknowledgment must not add credit twice"() {
        Map fixture = fixture()
        SkillsService learner = createService(users[0])
        learner.initializeProjectProgress(fixture.projectId)
        AtomicBoolean interruptAcknowledgment = new AtomicBoolean(true)
        intercept('ImportedSkillAchievementTaskExecutor.execute', []) { BoundaryInvocation invocation ->
            invocation.callRealMethod()
            if (interruptAcknowledgment.compareAndSet(true, false)) {
                throw new IllegalStateException('Injected interruption after credit commit, before task acknowledgment')
            }
            null
        }

        when:
        skillsService.addSkill(fixture.source, users[0], historicalDate)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map summary = learner.getSkillsSummaryForCurrentUser(fixture.projectId)

        then:
        summary.points == 100
    }

    def "historical quiz awards and a concurrent visit must both commit despite opposite lock order"() {
        Map fixture = fixture()
        List<SkillsService> learners = users.take(2).collect { String userId -> createService(userId) }
        Map quiz = QuizDefFactory.createQuiz(1)
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs(QuizDefFactory.createChoiceQuestions(1, 1, 2))
        learners.each { SkillsService learner -> passQuiz(learner, quiz) }
        Gate batchAfterFirstQualification = gate()
        AtomicBoolean pauseFirstQualification = new AtomicBoolean(true)
        AtomicReference<String> firstUser = new AtomicReference<>()
        intercept('CatalogParticipantBackfillService.qualify', [fixture.projectId]) { BoundaryInvocation invocation ->
            BackfillStatus status = invocation.callRealMethod()
            if (pauseFirstQualification.compareAndSet(true, false)) {
                firstUser.set(invocation.getArgument(1) as String)
                batchAfterFirstQualification.pause()
            }
            status
        }

        when:
        // Historical assignment retains one skill-save transaction, but prelocks its users.
        // The ordinary bulk-report transaction has separate coverage below.
        Future<Map> batch = submit { requestOutcome {
            skillsService.createSkill(fixture.local + [selfReportingType: 'Quiz', quizId: quiz.quizId, numPerformToCompletion: 1])
        } }
        batchAfterFirstQualification.awaitArrival()
        SkillsService visitor = learners.find { SkillsService learner -> learner.userName != firstUser.get() }
        Future<Map> visit = submit { requestOutcome { visitor.initializeProjectProgress(fixture.projectId) } }
        awaitSqlLockWait('%f_select_lock_and_insert%')
        batchAfterFirstQualification.open()
        List<Map> outcomes = [batch.get(25, TimeUnit.SECONDS), visit.get(25, TimeUnit.SECONDS)]
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        then: 'an HTTP database/deadlock error is an outcome assertion, not an uncaught test error'
        outcomes.every { Map outcome -> outcome.success }
        visitor.getSkillsSummaryForCurrentUser(fixture.projectId).points == 100
    }

    def "#editType Approval-to-Honor conversion and a pending learner's first visit both commit"() {
        Map fixture = fixture()
        String projectId = fixture.projectId
        Map approvalSkill = fixture.local + [selfReportingType: 'Approval', numPerformToCompletion: 1]
        Map otherApprovalSkill = fixture.otherLocal + [selfReportingType: 'Approval', numPerformToCompletion: 1]
        skillsService.createSkill(approvalSkill)
        if (editType == 'batch') {
            skillsService.createSkill(otherApprovalSkill)
        }
        List<SkillsService> learners = users.take(2).collect { String userId -> createService(userId) }
        assert learners[0].addSkill(approvalSkill).body.explanation == 'Skill was submitted for approval'
        assert learners[1].addSkill(editType == 'batch' ? otherApprovalSkill : approvalSkill).body.explanation == 'Skill was submitted for approval'

        Gate firstLearnerQualified = gate()
        AtomicBoolean pauseFirstQualification = new AtomicBoolean(true)
        AtomicReference<String> firstUser = new AtomicReference<>()
        AtomicInteger conversionPid = new AtomicInteger()
        intercept('CatalogParticipantBackfillService.qualify', [projectId]) { BoundaryInvocation invocation ->
            BackfillStatus status = invocation.callRealMethod()
            if (pauseFirstQualification.compareAndSet(true, false)) {
                firstUser.set(invocation.getArgument(1) as String)
                conversionPid.set(jdbcTemplate.queryForObject('select pg_backend_pid()', Integer))
                firstLearnerQualified.pause()
            }
            status
        }

        when: 'the conversion holds the catalog finalization lock and still needs to report credit for the visitor'
        Future<Map> conversion = submit { requestOutcome {
            if (editType == 'batch') {
                return skillsService.batchUpdateSkills(projectId, [selfReportingType: 'HonorSystem',
                        skills: [approvalSkill.skillId, otherApprovalSkill.skillId]])
            }
            skillsService.createSkill(approvalSkill + [selfReportingType: 'HonorSystem'])
        } }
        firstLearnerQualified.awaitArrival()
        SkillsService visitor = learners.find { SkillsService learner -> learner.userName != firstUser.get() }
        Future<Map> visit = submit { requestOutcome { visitor.initializeProjectProgress(projectId) } }
        new PollingConditions(timeout: 15).eventually { assert hasLockWaitBlockedBy(conversionPid.get()) }
        firstLearnerQualified.open()
        Map conversionOutcome = conversion.get(25, TimeUnit.SECONDS)
        Map visitOutcome = visit.get(25, TimeUnit.SECONDS)

        then:
        conversionOutcome.success
        visitOutcome.success
        visitOutcome.response.ready
        visitOutcome.response.backfillStatus == 'COMPLETED'
        learners.every { SkillsService learner ->
            learner.getSkillsSummaryForCurrentUser(projectId).points == 100 &&
                    skillsService.getPerformedSkills(learner.userName, projectId).totalCount == 1
        }
        skillsService.getApprovals(projectId, 20, 1, 'requestedOn', false, '', '').data.isEmpty()

        where:
        editType << ['single-skill', 'batch']
    }

    def "#editType Honor System save retries the whole conversion after a deadlock on the second award"() {
        Map fixture = fixture()
        String projectId = fixture.projectId
        Map approvalSkill = fixture.local + [selfReportingType: 'Approval', numPerformToCompletion: 1]
        skillsService.createSkill(approvalSkill)
        List<SkillsService> learners = users.take(2).collect { String userId -> createService(userId) }
        learners.each { SkillsService learner ->
            assert learner.addSkill(approvalSkill).body.explanation == 'Skill was submitted for approval'
        }
        // A PostgreSQL sequence is not rolled back, so only the second insert fails.
        jdbcTemplate.execute('create sequence race_conversion_award_attempts')
        trigger('race_conversion_deadlock', 'user_performed_skill', """
            if NEW.project_id = '${projectId}' and NEW.skill_id = '${approvalSkill.skillId}' then
                if nextval('race_conversion_award_attempts') = 2 then
                    raise exception 'injected conversion deadlock' using errcode = '40P01';
                end if;
            end if;
            return NEW;
        """)

        when:
        if (editType == 'batch') {
            skillsService.batchUpdateSkills(projectId, [selfReportingType: 'HonorSystem', skills: [approvalSkill.skillId]])
        } else {
            skillsService.createSkill(approvalSkill + [selfReportingType: 'HonorSystem'])
        }

        then:
        skillsService.getSkill(approvalSkill).selfReportingType == 'HonorSystem'
        skillsService.getApprovals(projectId, 20, 1, 'requestedOn', false, '', '').data.isEmpty()
        learners.every { SkillsService learner ->
            learner.getSkillsSummaryForCurrentUser(projectId).points == 100 &&
                    skillsService.getPerformedSkills(learner.userName, projectId).totalCount == 1
        }
        jdbcTemplate.queryForObject('select last_value from race_conversion_award_attempts', Long) == 4L

        cleanup:
        removeTrigger('race_conversion_deadlock', 'user_performed_skill')
        triggers.remove('race_conversion_deadlock')
        jdbcTemplate.execute('drop sequence if exists race_conversion_award_attempts')

        where:
        editType << ['single-skill', 'batch']
    }

    def "#editType skill edit without a self-reporting type retries after a deadlock"() {
        Map project = createProject(1)
        Map skill = createSkill(1, 1, 1, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(project, createSubject(1, 1), [skill])
        jdbcTemplate.execute('create sequence race_skill_edit_attempts')
        trigger('race_skill_edit_deadlock', 'user_actions_history', """
            if NEW.project_id = '${project.projectId}' and NEW.item_id = '${skill.skillId}' then
                if nextval('race_skill_edit_attempts') = 1 then
                    raise exception 'injected skill edit deadlock' using errcode = '40P01';
                end if;
            end if;
            return NEW;
        """)

        when:
        if (editType == 'batch') {
            skillsService.batchUpdateSkills(project.projectId, [pointIncrement: 200, skills: [skill.skillId]])
        } else {
            skillsService.createSkill(skill + [pointIncrement: 200])
        }

        then:
        skillsService.getSkill(skill).pointIncrement == 200
        jdbcTemplate.queryForObject('select last_value from race_skill_edit_attempts', Long) == 2L

        cleanup:
        removeTrigger('race_skill_edit_deadlock', 'user_actions_history')
        triggers.remove('race_skill_edit_deadlock')
        jdbcTemplate.execute('drop sequence if exists race_skill_edit_attempts')

        where:
        editType << ['single-skill', 'batch']
    }

    def "first project visit retries qualification after a deadlock creating participation"() {
        Map fixture = fixture()
        String projectId = fixture.projectId
        SkillsService learner = createService(users[0])
        jdbcTemplate.execute('create sequence race_visit_participation_attempts')
        trigger('race_visit_deadlock', 'project_participation', """
            if NEW.project_id = '${projectId}' and NEW.user_id = '${learner.userName}' then
                if nextval('race_visit_participation_attempts') = 1 then
                    raise exception 'injected qualification deadlock' using errcode = '40P01';
                end if;
            end if;
            return NEW;
        """)

        when:
        Map initialized = learner.initializeProjectProgress(projectId)

        then:
        initialized.ready
        initialized.backfillStatus == 'COMPLETED'
        learner.initializeProjectProgress(projectId) == initialized
        participationRepo.readStatus(projectId, learner.userName) == BackfillStatus.COMPLETED
        jdbcTemplate.queryForObject('select last_value from race_visit_participation_attempts', Long) == 2L

        cleanup:
        removeTrigger('race_visit_deadlock', 'project_participation')
        triggers.remove('race_visit_deadlock')
        jdbcTemplate.execute('drop sequence if exists race_visit_participation_attempts')
    }

    def "bulk reporting and #competitor must both commit without retaining inverted user locks"() {
        Map fixture = fixture(true, 1)
        List<String> reportedUsers = users.take(2)
        List<SkillsService> learners = reportedUsers.collect { String userId -> createService(userId) }
        [fixture.local, fixture.otherLocal].each { Map skill ->
            skill.numPerformToCompletion = 1
            skillsService.createSkill(skill)
        }
        reportedUsers.each { String userId -> skillsService.addSkill(fixture.source, userId, historicalDate) }
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        queueBackfill()
        Gate firstUserQualified = gate()
        AtomicBoolean pauseFirst = new AtomicBoolean(true)
        AtomicReference<String> firstUser = new AtomicReference<>()
        AtomicInteger bulkPid = new AtomicInteger()
        intercept('CatalogParticipantBackfillService.qualify', [fixture.projectId]) { BoundaryInvocation invocation ->
            BackfillStatus status = invocation.callRealMethod()
            if (pauseFirst.compareAndSet(true, false)) {
                firstUser.set(invocation.getArgument(1) as String)
                bulkPid.set(jdbcTemplate.queryForObject('select pg_backend_pid()', Integer))
                firstUserQualified.pause()
            }
            status
        }
        SkillsService otherAdmin = createService(skillsService.userName)

        when: 'the first bulk iteration retains its reporting lock and the destination init lock'
        Future<Map> bulk = submit { requestOutcome {
            skillsService.bulkAddSkill(fixture.local, reportedUsers, historicalDate)
        } }
        firstUserQualified.awaitArrival()
        String secondUser = reportedUsers.find { String userId -> userId != firstUser.get() }
        SkillsService visitor = learners.find { SkillsService learner -> learner.userName == secondUser }
        Future<Map> competingRequest = submit { requestOutcome {
            competitor == 'a learner visit' ? visitor.initializeProjectProgress(fixture.projectId) :
                    otherAdmin.bulkAddSkill(fixture.otherLocal, [secondUser, firstUser.get()], historicalDate)
        } }
        // The competitor owns the second user's reporting lock while waiting for bulk's init lock.
        new PollingConditions(timeout: 15).eventually { assert hasLockWaitBlockedBy(bulkPid.get()) }
        firstUserQualified.open()
        List<Map> outcomes = [bulk.get(25, TimeUnit.SECONDS), competingRequest.get(25, TimeUnit.SECONDS)]
        releaseBackfill()
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        then: 'database/deadlock errors fail acceptance rather than being hidden by a client retry'
        outcomes.every { Map outcome -> outcome.success }
        outcomes[0].response.body.userIdsAppliedCount == 2
        outcomes[0].response.body.userIdsNotAppliedCount == 0
        outcomes[0].response.body.userIdsErrored == []
        learners.every { SkillsService learner ->
            Map summary = learner.getSkillsSummaryForCurrentUser(fixture.projectId)
            Map subject = learner.getSkillSummary(null, fixture.projectId, fixture.subjectId)
            summary.points == (competitor == 'a learner visit' ? 200 : 300) &&
                    summary.skillsAchieved == (competitor == 'a learner visit' ? 2 : 3) &&
                    subject.skills.find { it.skillId == fixture.local.skillId }.points == 100 &&
                    subject.skills.find { it.skillId == fixture.source.skillId }.points == 100 &&
                    subject.skills.find { it.skillId == fixture.otherLocal.skillId }.points == (competitor == 'a learner visit' ? 0 : 100)
        }
        reportedUsers.every { String userId ->
            participationRepo.readStatus(fixture.projectId, userId) == BackfillStatus.COMPLETED &&
                    userAchievedRepo.findAllByUserIdAndProjectIdAndSkillId(userId, fixture.projectId, fixture.source.skillId).size() == 1 &&
                    userAchievedRepo.findAllByUserIdAndProjectIdAndSkillId(userId, fixture.projectId, fixture.local.skillId).size() == 1
        }
        !backfillTasks()
        competitor == 'a learner visit' || (outcomes[1].response.body.userIdsAppliedCount == 2 &&
                outcomes[1].response.body.userIdsNotAppliedCount == 0 && outcomes[1].response.body.userIdsErrored == [])

        cleanup:
        firstUserQualified.open()
        releaseBackfill()

        where:
        competitor << ['a learner visit', 'a reversed-user bulk report']
    }

    def "simultaneous visit and first local award share one durable initial backfill when #entry owns qualification"() {
        Map fixture = fixture(true, 1)
        SkillsService learner = createService(users[0])
        skillsService.addSkill(fixture.source, users[0], historicalDate)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        queueBackfill()
        Gate qualifying = gate()
        AtomicBoolean pauseFirst = new AtomicBoolean(true)
        AtomicInteger qualificationPid = new AtomicInteger()
        intercept('LockingService.lockForSkillsCatalogFinalizationInit', [fixture.projectId]) { BoundaryInvocation invocation ->
            Object result = invocation.callRealMethod()
            if (pauseFirst.compareAndSet(true, false)) {
                qualificationPid.set(jdbcTemplate.queryForObject('select pg_backend_pid()', Integer))
                qualifying.pause()
            }
            result
        }

        when:
        Future<Map> first = submit { requestOutcome { qualify(fixture, learner, entry) } }
        qualifying.awaitArrival()
        Future<Map> second = submit { requestOutcome { qualify(fixture, learner, entry == 'visit' ? 'award' : 'visit') } }
        new PollingConditions(timeout: 15).eventually { assert hasLockWaitBlockedBy(qualificationPid.get()) }
        qualifying.open()
        List<Map> outcomes = [first.get(25, TimeUnit.SECONDS), second.get(25, TimeUnit.SECONDS)]

        then:
        outcomes.every { Map outcome -> outcome.success }
        participationRepo.readStatus(fixture.projectId, users[0]) == BackfillStatus.PENDING
        backfillTasks().size() == 1
        learner.getSkillsSummaryForCurrentUser(fixture.projectId).points == 100

        when:
        releaseBackfill()
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        then:
        participationRepo.readStatus(fixture.projectId, users[0]) == BackfillStatus.COMPLETED
        learner.getSkillsSummaryForCurrentUser(fixture.projectId).points == 200
        learner.getSkillsSummaryForCurrentUser(fixture.projectId).skillsAchieved == 1
        userAchievedRepo.findAllByUserIdAndProjectIdAndSkillId(users[0], fixture.projectId, fixture.source.skillId).size() == 1
        !backfillTasks()

        cleanup:
        qualifying.open()
        releaseBackfill()

        where:
        entry << ['visit', 'award']
    }

    def "an empty-source qualification committing before blocked source delivery must retain exact eventual credit"() {
        Map fixture = fixture(true, 1)
        SkillsService learner = createService(users[0])
        Gate emptySourceObserved = gate()
        AtomicInteger qualificationPid = new AtomicInteger()
        intercept('SkillDefRepo.existsSourceCreditForEnabledCatalogImports', [fixture.projectId, users[0]]) { BoundaryInvocation invocation ->
            boolean credit = invocation.callRealMethod()
            assert !credit
            qualificationPid.set(jdbcTemplate.queryForObject('select pg_backend_pid()', Integer))
            emptySourceObserved.pause()
            credit
        }

        when:
        Future<Map> visit = submit { learner.initializeProjectProgress(fixture.projectId) }
        emptySourceObserved.awaitArrival()
        assert skillsService.addSkill(fixture.source, users[0], historicalDate).body.skillApplied
        new PollingConditions(timeout: 15).eventually { assert hasLockWaitBlockedBy(qualificationPid.get()) }
        emptySourceObserved.open()
        Map initialized = visit.get(25, TimeUnit.SECONDS)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        then:
        initialized.ready
        initialized.backfillStatus == 'COMPLETED'
        participationRepo.readStatus(fixture.projectId, users[0]) == BackfillStatus.COMPLETED
        learner.getSkillsSummaryForCurrentUser(fixture.projectId).points == 100
        learner.getSkillsSummaryForCurrentUser(fixture.projectId).skillsAchieved == 1
        userAchievedRepo.findAllByUserIdAndProjectIdAndSkillId(users[0], fixture.projectId, fixture.source.skillId).size() == 1
        !backfillTasks()
    }

    def "source delivery committed before qualification cannot lose the later participant's initial backfill"() {
        Map fixture = fixture(true, 1)
        SkillsService learner = createService(users[0])
        Gate deliveryBeforeAcknowledgment = gate()
        AtomicBoolean pauseFirst = new AtomicBoolean(true)
        intercept('ImportedSkillAchievementTaskExecutor.execute', []) { BoundaryInvocation invocation ->
            invocation.callRealMethod()
            if (pauseFirst.compareAndSet(true, false)) {
                deliveryBeforeAcknowledgment.pause()
            }
            null
        }
        queueBackfill()

        when: 'delivery has excluded the nonparticipant, but its task is still in flight'
        skillsService.addSkill(fixture.source, users[0], historicalDate)
        deliveryBeforeAcknowledgment.awaitArrival()
        assert learner.getSkillsSummaryForCurrentUser(fixture.projectId).points == 0
        Map initialized = learner.initializeProjectProgress(fixture.projectId)

        then:
        !initialized.ready
        initialized.backfillStatus == 'PENDING'
        backfillTasks().size() == 1

        when:
        deliveryBeforeAcknowledgment.open()
        releaseBackfill()
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        then:
        participationRepo.readStatus(fixture.projectId, users[0]) == BackfillStatus.COMPLETED
        learner.getSkillsSummaryForCurrentUser(fixture.projectId).points == 100
        learner.getSkillsSummaryForCurrentUser(fixture.projectId).skillsAchieved == 1
        userAchievedRepo.findAllByUserIdAndProjectIdAndSkillId(users[0], fixture.projectId, fixture.source.skillId).size() == 1
        !backfillTasks()

        cleanup:
        deliveryBeforeAcknowledgment.open()
        releaseBackfill()
    }

    def "reset overlapping actual finalization admission transfers pending ownership to the durable bulk handoff"() {
        Map fixture = fixture(true, 1)
        SkillsService learner = createService(users[0])
        learner.initializeProjectProgress(fixture.projectId)
        skillsService.addSkill(fixture.source, users[0], historicalDate)
        skillsService.addSkill(fixture.next, users[0], historicalDate)
        skillsService.addSkill(fixture.local, users[0], historicalDate)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map membership = participationRepo.findByProjectIdAndUserId(fixture.projectId, users[0]).with {
            [id: id, created: created]
        }
        importNext(fixture)
        queueTasks('finalize-catalog-imports')
        Gate resetHoldingActivation = gate()
        AtomicBoolean pauseReset = new AtomicBoolean(true)
        intercept('LockingService.lockCatalogActivation', [fixture.projectId]) { BoundaryInvocation invocation ->
            Object result = invocation.callRealMethod()
            if (pauseReset.compareAndSet(true, false)) {
                resetHoldingActivation.pause()
            }
            result
        }

        when: 'reset holds reporting/activation while a real admission commits RUNNING and its task'
        Future<Map> reset = submit { requestOutcome { skillsService.deleteAllSkillEvents([projectId: fixture.projectId, userId: users[0]]) } }
        resetHoldingActivation.awaitArrival()
        Future<Map> admission = submit { createService(skillsService.userName).finalizeSkillsImportFromCatalog(fixture.projectId, false) }
        Map admitted = admission.get(20, TimeUnit.SECONDS)
        resetHoldingActivation.open()
        Map resetOutcome = reset.get(25, TimeUnit.SECONDS)

        then:
        admitted.body.success
        resetOutcome.success
        participationRepo.readStatus(fixture.projectId, users[0]) == BackfillStatus.PENDING
        taskCount('finalize-catalog-imports') == 1
        !backfillTasks()
        learner.getSkillsSummaryForCurrentUser(fixture.projectId).points == 0

        when:
        releaseTasks('finalize-catalog-imports')
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        then:
        skillsService.getSetting(fixture.projectId, 'catalog.finalize.state').value == 'COMPLETED'
        participationRepo.readStatus(fixture.projectId, users[0]) == BackfillStatus.COMPLETED
        participationRepo.findByProjectIdAndUserId(fixture.projectId, users[0]).with { [id: id, created: created] } == membership
        learner.getSkillsSummaryForCurrentUser(fixture.projectId).points == 200
        learner.getSkillsSummaryForCurrentUser(fixture.projectId).skillsAchieved == 1
        !userPointsRepo.findByProjectIdAndUserIdAndSkillId(fixture.projectId, users[0], fixture.local.skillId)
        userAchievedRepo.findAllByUserIdAndProjectIdAndSkillId(users[0], fixture.projectId, fixture.source.skillId).size() == 1
        !backfillTasks()
    }

    def "bulk executor redelivery after activation commit preserves durable pending catch-up and exact awards"() {
        Map fixture = fixture(false, 1)
        SkillsService learner = createService(users[0])
        skillsService.addSkill(fixture.source, users[0], historicalDate)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Gate beforeActivation = gate()
        intercept('BatchOperationsTransactionalAccessor.completeCatalogFinalization', [fixture.projectId]) { BoundaryInvocation invocation ->
            beforeActivation.pause()
            invocation.callRealMethod()
        }
        Gate activatedBeforeAcknowledgment = gate()
        AtomicInteger executions = new AtomicInteger()
        intercept('FinalizeCatalogSkillsImportExecutor.execute', []) { BoundaryInvocation invocation ->
            int execution = executions.incrementAndGet()
            invocation.callRealMethod()
            if (execution == 1) {
                activatedBeforeAcknowledgment.pause()
                throw new IllegalStateException('Injected interruption after activation commit, before bulk task acknowledgment')
            }
            null
        }
        queueBackfill()
        queueTasks('imported-skill-achievement')

        when:
        skillsService.finalizeSkillsImportFromCatalog(fixture.projectId, false)
        beforeActivation.awaitArrival()
        Map initialized = learner.initializeProjectProgress(fixture.projectId)
        beforeActivation.open()
        activatedBeforeAcknowledgment.awaitArrival()

        then:
        !initialized.ready
        initialized.backfillStatus == 'PENDING'
        skillsService.getSetting(fixture.projectId, 'catalog.finalize.state').value == 'COMPLETED'
        participationRepo.readStatus(fixture.projectId, users[0]) == BackfillStatus.PENDING
        backfillTasks().size() == 1
        taskCount('finalize-catalog-imports') == 1

        when:
        activatedBeforeAcknowledgment.open()
        releaseBackfill()
        releaseTasks('imported-skill-achievement')
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        then:
        executions.get() == 2
        skillsService.getSetting(fixture.projectId, 'catalog.finalize.state').value == 'COMPLETED'
        participationRepo.readStatus(fixture.projectId, users[0]) == BackfillStatus.COMPLETED
        learner.getSkillsSummaryForCurrentUser(fixture.projectId).points == 100
        learner.getSkillsSummaryForCurrentUser(fixture.projectId).skillsAchieved == 1
        userAchievedRepo.findAllByUserIdAndProjectIdAndSkillId(users[0], fixture.projectId, fixture.source.skillId).size() == 1
        !backfillTasks()

        cleanup:
        beforeActivation.open()
        activatedBeforeAcknowledgment.open()
        releaseBackfill()
    }

    def "older bulk redelivery overlapping a newer admitted worker retains pending ownership and converges to current source credit"() {
        Map fixture = fixture(false, 1)
        SkillsService learner = createService(users[0])
        SkillsService lateLearner = createService(users[1])
        learner.initializeProjectProgress(fixture.projectId)
        users.take(2).each { String userId ->
            skillsService.addSkill(fixture.source, userId, historicalDate)
            skillsService.addSkill(fixture.next, userId, historicalDate)
        }
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Gate oldBeforeAcknowledgment = gate()
        Gate newerBeforeCopy = gate()
        Gate oldRedeliveryReturned = gate()
        AtomicReference<String> olderTaskId = new AtomicReference<>()
        AtomicReference<Thread> newerWorker = new AtomicReference<>()
        AtomicInteger olderExecutions = new AtomicInteger()
        intercept('BatchOperationsTransactionalAccessor.copySkillUserPointsToTheImportedProjects', [fixture.projectId]) { BoundaryInvocation invocation ->
            if (Thread.currentThread() == newerWorker.get()) {
                newerBeforeCopy.pause()
            }
            invocation.callRealMethod()
        }
        intercept('FinalizeCatalogSkillsImportExecutor.execute', []) { BoundaryInvocation invocation ->
            TaskInstance<CatalogFinalizeRequest> task = invocation.getArgument(0) as TaskInstance<CatalogFinalizeRequest>
            olderTaskId.compareAndSet(null, task.id)
            if (task.id != olderTaskId.get()) {
                newerWorker.set(Thread.currentThread())
                return invocation.callRealMethod()
            }
            int attempt = olderExecutions.incrementAndGet()
            invocation.callRealMethod()
            if (attempt == 1) {
                oldBeforeAcknowledgment.pause()
                throw new IllegalStateException('Injected old bulk task acknowledgment interruption')
            }
            oldRedeliveryReturned.pause()
            null
        }

        when:
        skillsService.finalizeSkillsImportFromCatalog(fixture.projectId, false)
        oldBeforeAcknowledgment.awaitArrival()
        importNext(fixture)
        queueBackfill()
        queueTasks('imported-skill-achievement')
        skillsService.finalizeSkillsImportFromCatalog(fixture.projectId, false)
        newerBeforeCopy.awaitArrival()
        assert skillsService.getSetting(fixture.projectId, 'catalog.finalize.state').value == 'RUNNING'
        Map initialized = lateLearner.initializeProjectProgress(fixture.projectId)
        oldBeforeAcknowledgment.open()
        oldRedeliveryReturned.awaitArrival()

        then: 'redelivery has completed the full current batch; the other worker still owns its captured definitions'
        !initialized.ready
        initialized.backfillStatus == 'PENDING'
        skillsService.getSetting(fixture.projectId, 'catalog.finalize.state').value == 'COMPLETED'
        participationRepo.readStatus(fixture.projectId, users[1]) == BackfillStatus.PENDING
        backfillTasks().size() == 1
        taskCount('finalize-catalog-imports') == 2

        when: 'a subsequent source commit must survive the older and newer worker acknowledgments'
        users.take(2).each { String userId ->
            assert skillsService.addSkill(fixture.next, userId, new Date(historicalDate.time + 1000)).body.skillApplied
        }
        oldRedeliveryReturned.open()
        newerBeforeCopy.open()
        releaseBackfill()
        releaseTasks('imported-skill-achievement')
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        then:
        olderExecutions.get() == 2
        skillsService.getSetting(fixture.projectId, 'catalog.finalize.state').value == 'COMPLETED'
        [learner, lateLearner].every { SkillsService participant ->
            participant.getSkillsSummaryForCurrentUser(fixture.projectId).points == 300 &&
                    participant.getSkillsSummaryForCurrentUser(fixture.projectId).skillsAchieved == 1 &&
                    participationRepo.readStatus(fixture.projectId, participant.userName) == (participant.userName == users[0] ? BackfillStatus.NOT_NEEDED : BackfillStatus.COMPLETED) &&
                    userAchievedRepo.findAllByUserIdAndProjectIdAndSkillId(participant.userName, fixture.projectId, fixture.source.skillId).size() == 1 &&
                    !userAchievedRepo.findAllByUserIdAndProjectIdAndSkillId(participant.userName, fixture.projectId, fixture.next.skillId)
        }
        !backfillTasks()

        cleanup:
        oldBeforeAcknowledgment.open()
        newerBeforeCopy.open()
        oldRedeliveryReturned.open()
        releaseBackfill()
    }

    def "shared quiz completions with opposite project enumeration must not retain inverted destination locks"() {
        Map fixture = fixture(true, 1)
        Map thirdLocal = createSkill(3, 1, 31, 0, 1, 0, 100)
        Map thirdOtherLocal = createSkill(3, 1, 32, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(createProject(3), createSubject(3, 1), [thirdLocal, thirdOtherLocal])
        skillsService.bulkImportSkillsFromCatalog('TestProject3', fixture.subjectId, [fixture.source])
        skillsService.finalizeSkillsImportFromCatalog('TestProject3')
        List<Map> quizzes = [QuizDefFactory.createQuiz(1), QuizDefFactory.createQuiz(2)]
        quizzes.eachWithIndex { Map quiz, int index ->
            skillsService.createQuizDef(quiz)
            skillsService.createQuizQuestionDefs(QuizDefFactory.createChoiceQuestions(index + 1, 1, 2))
        }
        [[fixture.local, thirdLocal], [fixture.otherLocal, thirdOtherLocal]].eachWithIndex { List<Map> skills, int index ->
            skills.each { Map skill ->
                skillsService.createSkill(skill + [selfReportingType: 'Quiz', quizId: quizzes[index].quizId, numPerformToCompletion: 1])
            }
        }
        SkillsService learner = createService(users[0])
        SkillsService otherClient = createService(users[0])
        skillsService.addSkill(fixture.source, users[0], historicalDate)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        List<Map> attempts = quizzes.collect { Map quiz ->
            Map attempt = learner.startQuizAttempt(quiz.quizId).body
            learner.reportQuizAnswer(quiz.quizId, attempt.id, attempt.questions[0].answerOptions[0].id)
            attempt
        }
        Integer firstQuizRef = quizDefRepo.findByQuizIdIgnoreCase(quizzes[0].quizId).id
        // The production query has no ORDER BY. Enumerate its real, unchanged rows in
        // both valid project orders, without depending on PostgreSQL's incidental plan.
        intercept('QuizToSkillDefRepo.getSkillsForQuiz', []) { BoundaryInvocation invocation ->
            List<ProjectIdAndSkillId> skills = invocation.callRealMethod()
            List<ProjectIdAndSkillId> ordered = skills.sort(false) { ProjectIdAndSkillId left, ProjectIdAndSkillId right -> left.projectId <=> right.projectId }
            invocation.getArgument(0) == firstQuizRef ? ordered : ordered.reverse()
        }
        Map<String, Gate> firstProject = [(fixture.projectId): gate(), TestProject3: gate()]
        Set<String> seenProjects = ConcurrentHashMap.newKeySet()
        AtomicInteger firstProjectPid = new AtomicInteger()
        intercept('CatalogParticipantBackfillService.qualify', [{ String projectId -> projectId in firstProject.keySet() }, users[0]]) { BoundaryInvocation invocation ->
            BackfillStatus status = invocation.callRealMethod()
            String projectId = invocation.getArgument(0) as String
            if (seenProjects.add(projectId)) {
                if (projectId == fixture.projectId) {
                    firstProjectPid.set(jdbcTemplate.queryForObject('select pg_backend_pid()', Integer))
                }
                firstProject[projectId].pause()
            }
            status
        }
        queueBackfill()

        when: 'each complete-quiz transaction holds its first destination reporting/init locks'
        Future<Map> first = submit { requestOutcome { learner.completeQuizAttempt(quizzes[0].quizId, attempts[0].id) } }
        firstProject[fixture.projectId].awaitArrival()
        Future<Map> second = submit { requestOutcome { otherClient.completeQuizAttempt(quizzes[1].quizId, attempts[1].id) } }
        // A correct caller may canonicalize the unordered repository result and block
        // on the first project instead; release it without requiring the old inversion.
        awaitBoundaryOrLockWait(firstProject.TestProject3, firstProjectPid.get())
        firstProject[fixture.projectId].open()
        firstProject.TestProject3.awaitArrival()
        firstProject.values().each { Gate boundary -> boundary.open() }
        List<Map> outcomes = [first.get(25, TimeUnit.SECONDS), second.get(25, TimeUnit.SECONDS)]
        releaseBackfill()
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        then:
        outcomes.every { Map outcome -> outcome.success && outcome.response.body.passed }
        [fixture.projectId, 'TestProject3'].every { String projectId ->
            Map summary = learner.getSkillsSummaryForCurrentUser(projectId)
            summary.points == 300 && summary.skillsAchieved == 3 &&
                    participationRepo.readStatus(projectId, users[0]) == BackfillStatus.COMPLETED &&
                    userAchievedRepo.findAllByUserIdAndProjectIdAndSkillId(users[0], projectId, fixture.source.skillId).size() == 1
        }
        !backfillTasks()

        cleanup:
        firstProject.values().each { Gate boundary -> boundary.open() }
        releaseBackfill()
    }

    def "achievement-only source credit must not be classified as empty during #entry qualification"() {
        Map fixture = fixture()
        SkillsService learner = createService(users[0])
        SkillDef sourceDef = skillDefRepo.findByProjectIdAndSkillId(fixture.source.projectId, fixture.source.skillId)
        userAchievedRepo.save(new UserAchievement(userId: users[0], projectId: sourceDef.projectId,
                skillId: sourceDef.skillId, skillRefId: sourceDef.id, pointsWhenAchieved: sourceDef.totalPoints,
                achievedOn: historicalDate))
        queueBackfill()

        when:
        Map qualification = qualify(fixture, learner, entry)
        Map pending = entry == 'visit' ? qualification : learner.initializeProjectProgress(fixture.projectId)

        then:
        !pending.ready
        pending.backfillStatus == 'PENDING'
        backfillTasks().size() == 1
        learner.getSkillsSummaryForCurrentUser(fixture.projectId).skillsAchieved == 0
        !userPointsRepo.findByProjectIdAndUserIdAndSkillId(sourceDef.projectId, users[0], sourceDef.skillId)

        when:
        releaseBackfill()
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map completed = learner.initializeProjectProgress(fixture.projectId)
        Map summary = learner.getSkillsSummaryForCurrentUser(fixture.projectId)

        then:
        completed.ready
        completed.backfillStatus == 'COMPLETED'
        summary.skillsAchieved == 1
        summary.points == (entry == 'award' ? 100 : 0)
        !backfillTasks()

        cleanup:
        releaseBackfill()

        where:
        entry << ['visit', 'award']
    }

    def "an initialized learner's incremental worker must retain a batch finalized after its state check"() {
        Map fixture = fixture(true, 1)
        SkillsService learner = createService(users[0])
        learner.initializeProjectProgress(fixture.projectId)
        assert participationRepo.readStatus(fixture.projectId, users[0]) == BackfillStatus.COMPLETED
        skillsService.addSkill(fixture.next, users[0], historicalDate)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        importNext(fixture)
        Gate incrementalAfterStateCheck = gate()
        Gate bulkBeforeActivation = gate()
        AtomicBoolean pauseIncremental = new AtomicBoolean(true)
        AtomicReference<Integer> firstReconciledPointId = new AtomicReference<>()
        intercept('CatalogImportedCreditService.reconcile', [users[0], { Object skill ->
            skill.projectId == fixture.projectId && skill.skillId == fixture.source.skillId
        }]) { BoundaryInvocation invocation ->
            // The handler has already checked finalization and terminal participation.
            if (pauseIncremental.compareAndSet(true, false)) {
                incrementalAfterStateCheck.pause()
            }
            invocation.callRealMethod()
            firstReconciledPointId.compareAndSet(null, userPointsRepo.findByProjectIdAndUserIdAndSkillId(
                    fixture.projectId, users[0], fixture.source.skillId).id)
            null
        }
        intercept('BatchOperationsTransactionalAccessor.completeCatalogFinalization', [fixture.projectId]) { BoundaryInvocation invocation ->
            bulkBeforeActivation.pause()
            invocation.callRealMethod()
        }

        when:
        skillsService.addSkill(fixture.source, users[0], historicalDate)
        incrementalAfterStateCheck.awaitArrival()
        skillsService.finalizeSkillsImportFromCatalog(fixture.projectId, false)
        bulkBeforeActivation.awaitArrival()
        if (finalizationCompletesBeforeWorker) {
            bulkBeforeActivation.open()
            awaitFinalization(fixture.projectId, 'COMPLETED')
        }
        incrementalAfterStateCheck.open()
        // Permit either acknowledgment/handoff or a retryable rollback before activation.
        if (!finalizationCompletesBeforeWorker) {
            new PollingConditions(timeout: 20).eventually {
                assert taskCount('imported-skill-achievement') == 0 || jdbcTemplate.queryForObject('''
                    select count(*) from scheduled_tasks
                    where task_name = 'imported-skill-achievement' and consecutive_failures > 0
                    ''', Integer) > 0
            }
        }
        bulkBeforeActivation.open()
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map summary = learner.getSkillsSummaryForCurrentUser(fixture.projectId)
        Map originalImport = learner.getSingleSkillSummaryForCurrentUser(fixture.projectId, fixture.source.skillId)
        Map newImport = learner.getSingleSkillSummaryForCurrentUser(fixture.projectId, fixture.next.skillId)

        then: 'matching skill rows must also have exact committed aggregates and levels'
        originalImport.points == 100
        newImport.points == 100
        summary.subjects[0].points == 200
        summary.points == 200
        summary.skillsLevel == 1
        summary.subjects[0].skillsLevel == 1
        summary.skillsAchieved == 1
        // Even an already activated batch must invalidate and roll back the older attempt.
        userPointsRepo.findByProjectIdAndUserIdAndSkillId(fixture.projectId, users[0], fixture.source.skillId).id != firstReconciledPointId.get()

        where:
        finalizationCompletesBeforeWorker << [false, true]
    }

    def "a source commit after an empty-import finalization snapshot must retain durable delivery"() {
        Map fixture = fixture(true, 1)
        SkillsService learner = createService(users[0])
        learner.initializeProjectProgress(fixture.projectId)
        Gate completionAfterSnapshot = gate()
        Gate sourceTaskBeforeAcknowledgment = gate()
        AtomicInteger completionPid = new AtomicInteger()
        AtomicBoolean pauseSnapshot = new AtomicBoolean(true)
        intercept('UserPointsRepo.findCatalogCreditDiscrepancies', [fixture.projectId]) { BoundaryInvocation invocation ->
            // Exhaust the real query before the source commits; preserve precisely its
            // returned snapshot while pausing inside the completion transaction.
            List<ImportedCreditDiscrepancy> snapshot = invocation.callRealMethod().withCloseable { Stream<ImportedCreditDiscrepancy> stream ->
                stream.toList()
            }
            if (pauseSnapshot.compareAndSet(true, false)) {
                completionPid.set(jdbcTemplate.queryForObject('select pg_backend_pid()', Integer))
                completionAfterSnapshot.pause()
            }
            snapshot.stream()
        }
        Integer importedId = skillDefRepo.findByProjectIdAndSkillId(fixture.projectId, fixture.source.skillId).id
        AtomicBoolean pauseDelivery = new AtomicBoolean(true)
        intercept('ImportedSkillAchievementTaskExecutor.execute', []) { BoundaryInvocation invocation ->
            TaskInstance<ImportedSkillAchievement> task = invocation.getArgument(0)
            invocation.callRealMethod()
            if (task.data.rawSkillId == importedId && task.data.userId == users[0] && pauseDelivery.compareAndSet(true, false)) {
                sourceTaskBeforeAcknowledgment.pause()
            }
            null
        }

        when: 'an explicit run with no disabled imports still publishes RUNNING and a completion handoff'
        skillsService.finalizeSkillsImportFromCatalog(fixture.projectId, false)
        completionAfterSnapshot.awaitArrival()
        skillsService.addSkill(fixture.source, users[0], historicalDate)
        // A correct activation fence can block delivery; an unfenced worker can return.
        awaitBoundaryOrLockWait(sourceTaskBeforeAcknowledgment, completionPid.get())
        completionAfterSnapshot.open()
        sourceTaskBeforeAcknowledgment.open()
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map summary = learner.getSkillsSummaryForCurrentUser(fixture.projectId)
        Map sourceSummary = learner.getSingleSkillSummaryForCurrentUser(fixture.source.projectId, fixture.source.skillId)
        List<UserAchievement> awards = userAchievedRepo.findAllByUserIdAndProjectIdAndSkillId(users[0], fixture.projectId, fixture.source.skillId)

        then:
        sourceSummary.points == 100
        summary.points == 100
        summary.subjects[0].points == 100
        summary.skillsAchieved == 1
        awards.size() == 1
        awards.first().achievedOn == historicalDate
    }

    def "historical quiz assignment and finalization admission must commit without a project-init lock cycle"() {
        Map fixture = fixture()
        SkillsService learner = createService(users[0])
        SkillsService otherAdmin = createService(skillsService.userName)
        Map quiz = QuizDefFactory.createQuiz(1)
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs(QuizDefFactory.createChoiceQuestions(1, 1, 2))
        passQuiz(learner, quiz)
        skillsService.addSkill(fixture.source, users[0], historicalDate)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        importNext(fixture)
        Gate skillSaveHoldingProject = gate()
        AtomicInteger skillSavePid = new AtomicInteger()
        AtomicBoolean pauseSkillSave = new AtomicBoolean(true)
        intercept('LockingService.lockProject', [fixture.projectId]) { BoundaryInvocation invocation ->
            Object result = invocation.callRealMethod()
            if (pauseSkillSave.compareAndSet(true, false)) {
                skillSavePid.set(jdbcTemplate.queryForObject('select pg_backend_pid()', Integer))
                skillSaveHoldingProject.pause()
            }
            result
        }

        when: 'skill save holds project before qualification, while admission attempts that project lock'
        Future<Map> assignment = submit { requestOutcome {
            skillsService.createSkill(fixture.local + [selfReportingType: 'Quiz', quizId: quiz.quizId, numPerformToCompletion: 1])
        } }
        skillSaveHoldingProject.awaitArrival()
        Future<Map> admission = submit { requestOutcome { otherAdmin.finalizeSkillsImportFromCatalog(fixture.projectId, false) } }
        new PollingConditions(timeout: 15).eventually {
            assert admission.isDone() || hasLockWaitBlockedBy(skillSavePid.get())
        }
        skillSaveHoldingProject.open()
        List<Map> outcomes = [assignment.get(25, TimeUnit.SECONDS), admission.get(25, TimeUnit.SECONDS)]
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map summary = learner.getSkillsSummaryForCurrentUser(fixture.projectId)
        Map quizSkill = learner.getSingleSkillSummaryForCurrentUser(fixture.projectId, fixture.local.skillId)

        then: 'database lock errors are captured HTTP outcomes, not uncaught future failures'
        outcomes.every { Map outcome -> outcome.success }
        quizSkill.points == 100
        summary.subjects[0].points == 200
        summary.points == 200
        participationRepo.readStatus(fixture.projectId, users[0]) == BackfillStatus.COMPLETED
    }

    def "an older replay retry must not complete a newly admitted finalization run"() {
        Map fixture = fixture(false)
        SkillsService learner = createService(users[0])
        learner.initializeProjectProgress(fixture.projectId)
        skillsService.addSkill(fixture.source, users[0], historicalDate)
        skillsService.addSkill(fixture.next, users[0], historicalDate)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Gate staleRetryBeforeReplay = gate()
        Gate newRunBeforeCopy = gate()
        AtomicBoolean failOriginalReplay = new AtomicBoolean(true)
        AtomicReference<String> originalTaskId = new AtomicReference<>()
        AtomicInteger originalExecutions = new AtomicInteger()
        AtomicInteger finalizationExecutions = new AtomicInteger()
        AtomicBoolean retryReturned = new AtomicBoolean()
        intercept('FinalizeCatalogSkillsImportExecutor.execute', []) { BoundaryInvocation invocation ->
            finalizationExecutions.incrementAndGet()
            invocation.callRealMethod()
        }
        intercept('CatalogFinalizeReplayExecutor.execute', []) { BoundaryInvocation invocation ->
            TaskInstance<CatalogFinalizeReplayRequest> task = invocation.getArgument(0)
            originalTaskId.compareAndSet(null, task.id)
            boolean original = task.id == originalTaskId.get()
            int attempt = original ? originalExecutions.incrementAndGet() : 0
            invocation.callRealMethod()
            if (original && attempt > 1) {
                retryReturned.set(true)
            }
            null
        }
        Integer originalImportId = skillDefRepo.findByProjectIdAndSkillId(fixture.projectId, fixture.source.skillId).id
        intercept('SkillCatalogFinalizationService.applyEventsThatWereReportedDuringTheFinalizationRun', [[originalImportId]]) { BoundaryInvocation invocation ->
            if (failOriginalReplay.compareAndSet(true, false)) {
                throw new IllegalStateException('Injected failure of the original follow-on replay task')
            }
            staleRetryBeforeReplay.pause()
            invocation.callRealMethod()
        }
        Integer nextSourceId = skillDefRepo.findByProjectIdAndSkillId(fixture.next.projectId, fixture.next.skillId).id
        intercept('BatchOperationsTransactionalAccessor.copySkillUserPointsToTheImportedProjects', [fixture.projectId, [nextSourceId]]) { BoundaryInvocation invocation ->
            newRunBeforeCopy.pause()
            invocation.callRealMethod()
        }

        when:
        skillsService.finalizeSkillsImportFromCatalog(fixture.projectId, false)
        staleRetryBeforeReplay.awaitArrival()
        awaitTaskCount('finalize-catalog-imports', 0)
        importNext(fixture)
        skillsService.finalizeSkillsImportFromCatalog(fixture.projectId, false)
        newRunBeforeCopy.awaitArrival()
        staleRetryBeforeReplay.open()
        new PollingConditions(timeout: 20).eventually { assert retryReturned.get() }
        String stateWhileNewRunIsPaused = skillsService.getSetting(fixture.projectId, 'catalog.finalize.state').value
        newRunBeforeCopy.open()
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map summary = learner.getSkillsSummaryForCurrentUser(fixture.projectId)

        then: 'only the newly admitted run may publish its completion'
        stateWhileNewRunIsPaused == 'RUNNING'
        finalizationExecutions.get() == 2
        originalExecutions.get() == 2
        skillsService.getSetting(fixture.projectId, 'catalog.finalize.state').value == 'COMPLETED'
        summary.subjects[0].points == 200
        summary.points == 200
    }

    def "a finishing sweep must preserve later pending ownership when source credit is #credit"() {
        Map fixture = fixture(false)
        SkillsService firstLearner = createService(users[0])
        SkillsService lateLearner = createService(users[1])
        skillsService.addSkill(fixture.source, users[0], historicalDate)
        if (credit == 'already matching bulk credit') {
            // Point-only evidence qualifies this learner for both bulk runs without
            // creating participation before any enabled import or running finalization.
            skillsService.addSkill(fixture.local, users[1], historicalDate)
            skillsService.addSkill(fixture.source, users[1], historicalDate)
            skillsService.addSkill(fixture.next, users[1], historicalDate)
        }
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        assert participationRepo.readStatus(fixture.projectId, users[1]) == null
        Gate firstCopy = gate()
        Gate secondCopy = gate()
        Gate oldSweepBeforeAcknowledgment = gate()
        AtomicInteger copies = new AtomicInteger()
        intercept('BatchOperationsTransactionalAccessor.copySkillUserPointsToTheImportedProjects', [fixture.projectId]) { BoundaryInvocation invocation ->
            (copies.incrementAndGet() == 1 ? firstCopy : secondCopy).pause()
            invocation.callRealMethod()
        }
        AtomicBoolean pauseOldSweep = new AtomicBoolean(true)
        intercept('CatalogParticipantBackfillExecutor.execute', []) { BoundaryInvocation invocation ->
            TaskInstance<CatalogParticipantBackfillRequest> task = invocation.getArgument(0)
            invocation.callRealMethod()
            if (!task.data.userId && pauseOldSweep.compareAndSet(true, false)) {
                oldSweepBeforeAcknowledgment.pause()
            }
            null
        }

        when:
        skillsService.finalizeSkillsImportFromCatalog(fixture.projectId, false)
        firstCopy.awaitArrival()
        firstLearner.initializeProjectProgress(fixture.projectId)
        firstCopy.open()
        oldSweepBeforeAcknowledgment.awaitArrival()
        assert participationRepo.readStatus(fixture.projectId, users[1]) == null
        importNext(fixture)
        skillsService.finalizeSkillsImportFromCatalog(fixture.projectId, false)
        secondCopy.awaitArrival()
        Map deferred = lateLearner.initializeProjectProgress(fixture.projectId)
        secondCopy.open()
        awaitFinalization(fixture.projectId, 'COMPLETED')
        awaitTaskCount('finalize-catalog-imports', 0)
        oldSweepBeforeAcknowledgment.open()
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map summary = lateLearner.getSkillsSummaryForCurrentUser(fixture.projectId)
        Map refreshed = lateLearner.initializeProjectProgress(fixture.projectId)

        then: 'completion must not depend on a discrepancy task or another qualifying award'
        deferred.backfillStatus == 'PENDING'
        deferred.ready == false
        summary.subjects[0].points == expectedPoints
        summary.points == expectedPoints
        refreshed.backfillStatus == 'COMPLETED'
        refreshed.ready == true

        where:
        credit                         | expectedPoints
        'empty'                        | 0
        'already matching bulk credit' | 300
    }


    def "completion qualification and competing admission must not form a three-way lock cycle"() {
        Map fixture = fixture(false, 1)
        SkillsService learner = createService(users[0])
        SkillsService competingAdmin = createService(skillsService.userName)
        skillsService.addSkill(fixture.source, users[0], historicalDate)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Gate completionHoldingActivation = gate()
        Gate qualificationHoldingInit = gate()
        Gate admissionRequestingProject = gate()
        AtomicInteger completionPid = new AtomicInteger()
        AtomicInteger qualificationPid = new AtomicInteger()
        AtomicBoolean pauseCompletion = new AtomicBoolean(true)
        AtomicReference<Map> firstFinalization = new AtomicReference<>()
        AtomicReference<String> originalFinalizationId = new AtomicReference<>()
        intercept('SettingsService.saveSetting', [{ Object request ->
            request.projectId == fixture.projectId && request.setting == 'catalog.finalize.state' && request.value == 'COMPLETED'
        }]) { BoundaryInvocation invocation ->
            if (pauseCompletion.compareAndSet(true, false)) {
                completionPid.set(jdbcTemplate.queryForObject('select pg_backend_pid()', Integer))
                completionHoldingActivation.pause()
            }
            invocation.callRealMethod()
        }
        intercept('FinalizeCatalogSkillsImportExecutor.execute', []) { BoundaryInvocation invocation ->
            TaskInstance<CatalogFinalizeRequest> task = invocation.getArgument(0)
            originalFinalizationId.compareAndSet(null, task.id)
            boolean original = task.id == originalFinalizationId.get()
            try {
                Object result = invocation.callRealMethod()
                if (original) {
                    firstFinalization.compareAndSet(null, [success: true])
                }
                return result
            } catch (Exception failure) {
                if (original) {
                    firstFinalization.compareAndSet(null, [success: false, error: failure.message])
                }
                throw failure
            }
        }

        when: 'completion holds project and activation while qualification and admission contend'
        skillsService.finalizeSkillsImportFromCatalog(fixture.projectId, false)
        completionHoldingActivation.awaitArrival()
        AtomicBoolean pauseQualification = new AtomicBoolean(true)
        intercept('LockingService.lockForSkillsCatalogFinalizationInit', [fixture.projectId]) { BoundaryInvocation invocation ->
            Object result = invocation.callRealMethod()
            if (pauseQualification.compareAndSet(true, false)) {
                qualificationPid.set(jdbcTemplate.queryForObject('select pg_backend_pid()', Integer))
                qualificationHoldingInit.pause()
            }
            result
        }
        Future<Map> qualification = submit { requestOutcome { learner.initializeProjectProgress(fixture.projectId) } }
        qualificationHoldingInit.awaitArrival()
        AtomicBoolean pauseAdmission = new AtomicBoolean(true)
        intercept('LockingService.lockProject', [fixture.projectId]) { BoundaryInvocation invocation ->
            if (pauseAdmission.compareAndSet(true, false)) {
                admissionRequestingProject.pause()
            }
            invocation.callRealMethod()
        }
        Future<Map> admission = submit { requestOutcome { competingAdmin.finalizeSkillsImportFromCatalog(fixture.projectId, false) } }
        admissionRequestingProject.awaitArrival()
        admissionRequestingProject.open()
        new PollingConditions(timeout: 15).eventually { assert hasLockWaitBlockedBy(completionPid.get()) }
        qualificationHoldingInit.open()
        new PollingConditions(timeout: 15).eventually {
            assert jdbcTemplate.queryForObject('''select count(*) from pg_stat_activity
                where pid = ? and wait_event_type = 'Lock' and ? = any(pg_blocking_pids(pid))''',
                    Integer, qualificationPid.get(), completionPid.get()) == 1
        }
        completionHoldingActivation.open()
        Map qualificationOutcome = qualification.get(25, TimeUnit.SECONDS)
        Map admissionOutcome = admission.get(25, TimeUnit.SECONDS)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map originalRunOutcome = firstFinalization.get()
        // Recover a failed run only after capturing its outcome, so cleanup can drain
        // deferred PENDING work without hiding a failed original finalization attempt.
        if (skillsService.getSetting(fixture.projectId, 'catalog.finalize.state').value == 'FAILED') {
            skillsService.finalizeSkillsImportFromCatalog(fixture.projectId)
            waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        }
        Map summary = learner.getSkillsSummaryForCurrentUser(fixture.projectId)

        then: 'automatic or explicit recovery must not mask a database lock failure'
        originalRunOutcome.success
        qualificationOutcome.success
        admissionOutcome.success || admissionOutcome.error.contains('Catalog import finalize is already running')
        summary.points == 100
        summary.subjects[0].points == 100
        summary.skillsAchieved == 1
        participationRepo.readStatus(fixture.projectId, users[0]) == BackfillStatus.COMPLETED
    }


    def "source delivery resumed after activation and another learner qualification must not invert init and activation locks"() {
        Map fixture = fixture(true, 1)
        SkillsService creditedLearner = createService(users[0])
        SkillsService newLearner = createService(users[1])
        creditedLearner.initializeProjectProgress(fixture.projectId)
        Gate completionHoldingActivation = gate()
        Gate deliveryHoldingActivation = gate()
        Gate qualificationRequestingInit = gate()
        AtomicInteger completionPid = new AtomicInteger()
        AtomicInteger deliveryPid = new AtomicInteger()
        AtomicInteger qualificationPid = new AtomicInteger()
        AtomicBoolean pauseCompletion = new AtomicBoolean(true)
        AtomicReference<Map> firstDelivery = new AtomicReference<>()
        AtomicReference<String> originalDeliveryId = new AtomicReference<>()
        intercept('SettingsService.saveSetting', [{ Object request ->
            request.projectId == fixture.projectId && request.setting == 'catalog.finalize.state' && request.value == 'COMPLETED'
        }]) { BoundaryInvocation invocation ->
            if (pauseCompletion.compareAndSet(true, false)) {
                completionPid.set(jdbcTemplate.queryForObject('select pg_backend_pid()', Integer))
                completionHoldingActivation.pause()
            }
            invocation.callRealMethod()
        }
        Integer importedId = skillDefRepo.findByProjectIdAndSkillId(fixture.projectId, fixture.source.skillId).id
        intercept('ImportedSkillAchievementTaskExecutor.execute', []) { BoundaryInvocation invocation ->
            TaskInstance<ImportedSkillAchievement> task = invocation.getArgument(0)
            if (task.data.rawSkillId == importedId && task.data.userId == users[0]) {
                originalDeliveryId.compareAndSet(null, task.id)
            }
            boolean observed = task.id == originalDeliveryId.get()
            try {
                Object result = invocation.callRealMethod()
                if (observed) {
                    firstDelivery.compareAndSet(null, [success: true])
                }
                return result
            } catch (Exception failure) {
                if (observed) {
                    firstDelivery.compareAndSet(null, [success: false, error: failure.message])
                }
                throw failure
            }
        }

        when: 'real source delivery waits for the completion transaction to release activation'
        skillsService.finalizeSkillsImportFromCatalog(fixture.projectId, false)
        completionHoldingActivation.awaitArrival()
        AtomicBoolean pauseDelivery = new AtomicBoolean(true)
        intercept('LockingService.lockCatalogActivation', [fixture.projectId]) { BoundaryInvocation invocation ->
            Object result = invocation.callRealMethod()
            if (pauseDelivery.compareAndSet(true, false)) {
                deliveryPid.set(jdbcTemplate.queryForObject('select pg_backend_pid()', Integer))
                deliveryHoldingActivation.pause()
            }
            result
        }
        skillsService.addSkill(fixture.source, users[0], historicalDate)
        new PollingConditions(timeout: 15).eventually { assert hasLockWaitBlockedBy(completionPid.get()) }
        completionHoldingActivation.open()
        deliveryHoldingActivation.awaitArrival()
        AtomicBoolean pauseQualification = new AtomicBoolean(true)
        intercept('LockingService.lockForSkillsCatalogFinalizationInit', [fixture.projectId]) { BoundaryInvocation invocation ->
            if (pauseQualification.compareAndSet(true, false)) {
                qualificationPid.set(jdbcTemplate.queryForObject('select pg_backend_pid()', Integer))
                qualificationRequestingInit.pause()
            }
            invocation.callRealMethod()
        }
        Future<Map> qualification = submit { requestOutcome { newLearner.initializeProjectProgress(fixture.projectId) } }
        qualificationRequestingInit.awaitArrival()
        qualificationRequestingInit.open()
        new PollingConditions(timeout: 15).eventually {
            assert jdbcTemplate.queryForObject('''select count(*) from pg_stat_activity
                where pid = ? and wait_event_type = 'Lock' and ? = any(pg_blocking_pids(pid))''',
                    Integer, qualificationPid.get(), deliveryPid.get()) == 1
        }
        deliveryHoldingActivation.open()
        Map qualificationOutcome = qualification.get(25, TimeUnit.SECONDS)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map summary = creditedLearner.getSkillsSummaryForCurrentUser(fixture.projectId)
        Map newSummary = newLearner.getSkillsSummaryForCurrentUser(fixture.projectId)
        List<UserAchievement> awards = userAchievedRepo.findAllByUserIdAndProjectIdAndSkillId(users[0], fixture.projectId, fixture.source.skillId)

        then: 'retrying a deadlocked delivery does not satisfy first-attempt success'
        qualificationOutcome.success
        firstDelivery.get().success
        summary.points == 100
        summary.subjects[0].points == 100
        summary.skillsAchieved == 1
        awards.size() == 1
        awards.first().achievedOn == historicalDate
        newSummary.points == 0
        newSummary.skillsAchieved == 0
        participationRepo.readStatus(fixture.projectId, users[1]) == BackfillStatus.COMPLETED
    }

    private Map fixture(boolean finalize = true, int occurrences = 3) {
        Map source = createSkill(1, 1, 11, 0, occurrences, 0, 100)
        Map next = createSkill(1, 1, 12, 0, 3, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(createProject(1), createSubject(1, 1), [source, next])
        [source, next].each { Map skill -> skillsService.exportSkillToCatalog(skill.projectId, skill.skillId) }
        Map local = createSkill(2, 1, 21, 0, 5, 0, 100)
        Map otherLocal = createSkill(2, 1, 22, 0, 5, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(createProject(2), createSubject(2, 1), [local, otherLocal])
        skillsService.bulkImportSkillsFromCatalog('TestProject2', 'TestSubject1', [source])
        if (finalize) {
            skillsService.finalizeSkillsImportFromCatalog('TestProject2')
        }
        [projectId: 'TestProject2', subjectId: 'TestSubject1', source: source, next: next, local: local, otherLocal: otherLocal]
    }

    private void importNext(Map fixture) {
        skillsService.bulkImportSkillsFromCatalog(fixture.projectId, fixture.subjectId, [fixture.next])
    }

    private Map qualify(Map fixture, SkillsService learner, String entry) {
        entry == 'visit' ? learner.initializeProjectProgress(fixture.projectId) : skillsService.addSkill(fixture.local, learner.userName).body
    }

    private static void passQuiz(SkillsService learner, Map quiz) {
        Map attempt = learner.startQuizAttempt(quiz.quizId).body
        learner.reportQuizAnswer(quiz.quizId, attempt.id, attempt.questions[0].answerOptions[0].id)
        assert learner.completeQuizAttempt(quiz.quizId, attempt.id).body.passed
    }

    private Future<Map> submit(Closure<Map> action) {
        callers.submit(action as Callable<Map>)
    }

    private static Map requestOutcome(Closure action) {
        try {
            [success: true, response: action.call()]
        } catch (SkillsClientException exception) {
            [success: false, status: exception.httpStatus, response: exception.res,
             error: exception.resBody ?: exception.message]
        }
    }

    private Gate gate() {
        Gate result = new Gate()
        gates.add(result)
        result
    }

    private void trigger(String name, String table, String body) {
        triggers[name] = table
        // An interrupted IDE run may leave this spec's named barrier behind.
        removeTrigger(name, table)
        installTrigger(name, table, body)
    }

    private void queueTasks(String taskName) {
        String name = queueTriggerName(taskName)
        trigger(name, 'scheduled_tasks', "if NEW.task_name = '${taskName}' then NEW.execution_time := now() + interval '1 hour'; end if; return NEW;")
    }

    private void releaseTasks(String taskName) {
        String name = queueTriggerName(taskName)
        removeTrigger(name, triggers.remove(name))
        jdbcTemplate.update('update scheduled_tasks set execution_time = now() where task_name = ?', taskName)
    }

    private static String queueTriggerName(String taskName) {
        'race_queue_' + taskName.replace('-', '_')
    }

    private int taskCount(String taskName) {
        jdbcTemplate.queryForObject('select count(*) from scheduled_tasks where task_name = ?', Integer, taskName)
    }

    private void awaitTaskCount(String taskName, int expected) {
        new PollingConditions(timeout: 20).eventually { assert taskCount(taskName) == expected }
    }

    private void awaitStatus(String projectId, String userId, BackfillStatus expected) {
        new PollingConditions(timeout: 20).eventually { assert participationRepo.readStatus(projectId, userId) == expected }
    }

    private void awaitFinalization(String projectId, String expected) {
        new PollingConditions(timeout: 20).eventually { assert skillsService.getSetting(projectId, 'catalog.finalize.state').value == expected }
    }

    private void awaitSqlLockWait(String queryPattern) {
        new PollingConditions(timeout: 15).eventually {
            assert jdbcTemplate.queryForObject("select count(*) from pg_stat_activity where datname = current_database() and wait_event_type = 'Lock' and lower(query) like ?", Integer, queryPattern) > 0
        }
    }

    private boolean hasLockWaitBlockedBy(int blockingPid) {
        jdbcTemplate.queryForObject('''
            select count(*) from pg_stat_activity
            where datname = current_database() and wait_event_type = 'Lock'
              and ? = any(pg_blocking_pids(pid))
            ''', Integer, blockingPid) > 0
    }

    private void awaitBoundaryOrLockWait(Gate boundary, int blockingPid) {
        new PollingConditions(timeout: 15).eventually {
            assert boundary.hasArrived() || hasLockWaitBlockedBy(blockingPid)
        }
    }

    private void holdAdvisoryLock(long key) {
        Connection connection = dataSource.connection
        connection.createStatement().execute("select pg_advisory_lock(${key})")
        lockConnections.add(connection)
    }

    private void releaseAdvisoryLock(long key) {
        lockConnections.each { Connection connection -> connection.createStatement().execute("select pg_advisory_unlock(${key})") }
    }

    private void awaitAdvisoryWait(long key) {
        new PollingConditions(timeout: 15).eventually {
            assert jdbcTemplate.queryForObject("select count(*) from pg_locks where locktype = 'advisory' and objid = ? and not granted", Integer, key) > 0
        }
    }

    private void intercept(String method, List expectedArguments, Closure action) {
        boundaries.hooks[method] = { BoundaryInvocation invocation ->
            boolean matches = expectedArguments.withIndex().every { Object expected, int index ->
                Object actual = invocation.getArgument(index)
                expected instanceof Closure ? expected.call(actual) : expected == actual
            }
            matches ? action.call(invocation) : invocation.callRealMethod()
        }
    }

    @TestConfiguration
    static class BoundaryConfiguration {
        @Bean
        RaceBoundaries catalogRaceBoundaries() { new RaceBoundaries() }
    }

    // Outside Spring's transaction advice: proceed() returns after a standalone worker/stage commits.
    @Aspect
    @Order(0)
    static class RaceBoundaries {
        final Map<String, Closure> hooks = new ConcurrentHashMap<>()

        @Around('''execution(* skills.services.admin.BatchOperationsTransactionalAccessor.*(..)) ||
                execution(* skills.services.CatalogParticipantBackfillService.qualify(..)) ||
                execution(* skills.services.CatalogImportedCreditService.reconcile(..)) ||
                execution(* skills.services.LockingService.lockProject(..)) ||
                execution(* skills.services.LockingService.lockForSkillReporting(..)) ||
                execution(* skills.services.LockingService.lockCatalogActivation(..)) ||
                execution(* skills.services.LockingService.lockForSkillsCatalogFinalizationInit(..)) ||
                execution(* skills.storage.repos.UserPointsRepo.findCatalogCreditDiscrepancies(..)) ||
                execution(* skills.storage.repos.SkillDefRepo.existsSourceCreditForEnabledCatalogImports(..)) ||
                execution(* skills.storage.repos.SkillDefRepo.lockSkillDefinitionsForDeletion(..)) ||
                execution(* skills.services.UserEventService.recordEvent(..)) ||
                execution(* skills.services.events.pointsAndAchievements.PointsAndAchievementsHandler.updatePointsAndAchievements(..)) ||
                execution(* skills.storage.repos.QuizToSkillDefRepo.getSkillsForQuiz(..)) ||
                execution(* skills.services.settings.SettingsService.saveSetting(..)) ||
                execution(* skills.services.admin.SkillCatalogFinalizationService.applyEventsThatWereReportedDuringTheFinalizationRun(..)) ||
                execution(* skills.tasks.executors.FinalizeCatalogSkillsImportExecutor.execute(..)) ||
                execution(* skills.tasks.executors.CatalogFinalizeReplayExecutor.execute(..)) ||
                execution(* skills.tasks.TaskSchedulerService.scheduleCatalogFinalizationReplay(..)) ||
                execution(* skills.tasks.executors.CatalogParticipantBackfillExecutor.execute(..)) ||
                execution(* skills.tasks.executors.ImportedSkillAchievementTaskExecutor.execute(..))''')
        Object atBoundary(ProceedingJoinPoint joinPoint) {
            String method = "${joinPoint.signature.declaringType.simpleName}.${joinPoint.signature.name}"
            Closure hook = hooks[method]
            hook ? hook.call(new BoundaryInvocation(joinPoint: joinPoint)) : joinPoint.proceed()
        }
    }

    private static class BoundaryInvocation {
        ProceedingJoinPoint joinPoint

        Object callRealMethod() { joinPoint.proceed() }
        Object getArgument(int index) { joinPoint.args[index] }
    }

    private static class Gate {
        private final CountDownLatch arrived = new CountDownLatch(1)
        private final CountDownLatch released = new CountDownLatch(1)

        void pause() {
            arrived.countDown()
            assert released.await(30, TimeUnit.SECONDS): 'Test boundary was not released'
        }

        void awaitArrival() {
            assert arrived.await(20, TimeUnit.SECONDS): 'Production call did not reach the requested boundary'
        }

        boolean hasArrived() { arrived.count == 0 }

        void open() { released.countDown() }
    }
}
