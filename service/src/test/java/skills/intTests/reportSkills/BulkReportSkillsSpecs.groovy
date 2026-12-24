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
package skills.intTests.reportSkills

import groovy.util.logging.Slf4j
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.QuizDefFactory
import skills.intTests.utils.SkillsClientException
import skills.intTests.utils.SkillsFactory
import skills.intTests.utils.SkillsService
import skills.storage.model.UserAttrs
import spock.lang.Requires

import java.time.Instant

@Slf4j
class BulkReportSkillsSpecs extends DefaultIntSpec {

    String projId = SkillsFactory.defaultProjId

    List<String> sampleUserIds // loaded from system props

    def setup() {
        skillsService.deleteProjectIfExist(projId)
        sampleUserIds = System.getProperty("sampleUserIds", "tom|||dick|||harry")?.split("\\|\\|\\|").sort()
    }

    def "bulk report skill for multiple users"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(10,)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        when:
        def res = skillsService.bulkAddSkill([projectId: projId, skillId: skills[0].skillId], sampleUserIds, new Date())

        then:
        res.body.userIdsAppliedCount
        res.body.userIdsAppliedCount == sampleUserIds.size()
        res.body.userIdsNotAppliedCount == 0
        res.body.userIdsErrored.size() == 0
    }

    def "bulk reporting returns committed awards and only the learner whose retry failed"() {
        Map skill = SkillsFactory.createSkill(1, 1, 1, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(SkillsFactory.createProject(), SkillsFactory.createSubject(), [skill])
        List<String> users = getRandomUsers(3)
        SkillsService first = createService(users[0])
        SkillsService failed = createService(users[1])
        SkillsService last = createService(users[2])
        String failedStoredUserId = userAttrsRepo.findByUserIdIgnoreCase(users[1]).userId
        String failedRequestId = skillsService.getUserId(users[1], false)
        Date reportDate = new Date()
        jdbcTemplate.execute("""create function bulk_award_test_failure() returns trigger language plpgsql as \$\$
            begin
                if new.user_id = '${failedStoredUserId}' and new.project_id = '${skill.projectId}' then
                    raise exception 'injected bulk award deadlock' using errcode = '40P01';
                end if;
                return new;
            end;
            \$\$""")
        jdbcTemplate.execute('''create trigger bulk_award_test_failure before insert on user_performed_skill
            for each row execute function bulk_award_test_failure()''')

        when:
        Map result = skillsService.bulkAddSkill(skill, users + users[1], reportDate).body

        then:
        result.userIdsAppliedCount == 2
        result.userIdsNotAppliedCount == 0
        result.userIdsErrored == [failedRequestId]
        first.getSkillsSummaryForCurrentUser(skill.projectId).points == 100
        failed.getSkillsSummaryForCurrentUser(skill.projectId).points == 0
        last.getSkillsSummaryForCurrentUser(skill.projectId).points == 100

        when:
        jdbcTemplate.execute('drop trigger bulk_award_test_failure on user_performed_skill')
        Map retry = skillsService.bulkAddSkill(skill, result.userIdsErrored, reportDate).body

        then:
        retry.userIdsAppliedCount == 1
        retry.userIdsErrored == []
        failed.getSkillsSummaryForCurrentUser(skill.projectId).points == 100

        cleanup:
        jdbcTemplate.execute('drop trigger if exists bulk_award_test_failure on user_performed_skill')
        jdbcTemplate.execute('drop function if exists bulk_award_test_failure()')
    }

    def "bulk reporting retries a deadlock during points insertion"() {
        Map skill = SkillsFactory.createSkill(1, 1, 1, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(SkillsFactory.createProject(), SkillsFactory.createSubject(), [skill])
        String userId = getRandomUsers(1)[0]
        SkillsService learner = createService(userId)
        String storedUserId = userAttrsRepo.findByUserIdIgnoreCase(userId).userId
        jdbcTemplate.execute('create sequence bulk_points_test_attempts')
        jdbcTemplate.execute("""create function bulk_points_test_failure() returns trigger language plpgsql as \$\$
            begin
                if new.user_id = '${storedUserId}' and new.project_id = '${skill.projectId}' and new.skill_id is null then
                    if nextval('bulk_points_test_attempts') = 1 then
                        raise exception 'injected points insertion deadlock' using errcode = '40P01';
                    end if;
                end if;
                return new;
            end;
            \$\$""")
        jdbcTemplate.execute('''create trigger bulk_points_test_failure before insert on user_points
            for each row execute function bulk_points_test_failure()''')

        when:
        Map result = skillsService.bulkAddSkill(skill, [userId], new Date()).body

        then:
        result.userIdsAppliedCount == 1
        result.userIdsErrored == []
        learner.getSkillsSummaryForCurrentUser(skill.projectId).points == 100
        jdbcTemplate.queryForObject('select last_value from bulk_points_test_attempts', Long) == 2L

        cleanup:
        jdbcTemplate.execute('drop trigger if exists bulk_points_test_failure on user_points')
        jdbcTemplate.execute('drop function if exists bulk_points_test_failure()')
        jdbcTemplate.execute('drop sequence if exists bulk_points_test_attempts')
    }

    def "bulk reporting awards a repeated learner only once on a multi-occurrence skill"() {
        Map skill = SkillsFactory.createSkill(1, 1, 1, 0, 3, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(SkillsFactory.createProject(), SkillsFactory.createSubject(), [skill])
        String userId = getRandomUsers(1)[0]
        SkillsService learner = createService(userId)

        when:
        Map result = skillsService.bulkAddSkill(skill, [userId, userId], new Date()).body

        then:
        result.userIdsAppliedCount == 1
        result.userIdsNotAppliedCount == 0
        result.userIdsErrored == []
        learner.getSkillsSummaryForCurrentUser(skill.projectId).points == 100
    }

    def "bulk reporting can update a completed #occurrences-occurrence skill without awarding more points"() {
        Map skill = SkillsFactory.createSkill(1, 1, 1, 0, occurrences, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(SkillsFactory.createProject(), SkillsFactory.createSubject(), [skill])
        List<String> users = getRandomUsers(2)
        String userId = users[0]
        SkillsService learner = createService(userId)
        Date firstDate = new Date() - 4
        List<Date> originalDates = (0..<occurrences).collect { int offset -> firstDate + offset }
        Date repeatDate = firstDate + 2
        originalDates.each { Date date ->
            assert skillsService.bulkAddSkill(skill, [userId], date).body.userIdsAppliedCount == 1
        }

        when:
        Map omitted = skillsService.bulkAddSkill(skill, [userId], repeatDate + 1).body
        Map disabled = skillsService.bulkAddSkill(skill, [userId], repeatDate + 1, false).body

        then:
        omitted.userIdsNotAppliedCount == 1
        disabled.userIdsNotAppliedCount == 1
        Instant.parse(learner.getSingleSkillSummaryForCurrentUser(projId, skill.skillId).mostRecentlyPerformedOn) == originalDates.last().toInstant()
        skillsService.getPerformedSkills(userId, projId).data.collect { Instant.parse(it.performedOn) }.sort() == originalDates*.toInstant()

        when:
        Map applied = skillsService.bulkAddSkill(skill, users, repeatDate, true).body
        Map duplicate = skillsService.bulkAddSkill(skill, [userId], repeatDate, true).body
        Map older = skillsService.bulkAddSkill(skill, [userId], firstDate + 1, true).body
        Map summary = learner.getSingleSkillSummaryForCurrentUser(projId, skill.skillId)
        Map subjectSkill = learner.getSubjectSummaryForCurrentUser(projId, skill.subjectId).skills[0]
        Map performed = skillsService.getPerformedSkills(userId, projId)

        then:
        applied.userIdsAppliedCount == 2
        applied.userIdsNotAppliedCount == 0
        applied.userIdsErrored == []
        duplicate.userIdsNotAppliedCount == 1
        older.userIdsNotAppliedCount == 1
        summary.points == occurrences * 100
        Instant.parse(summary.achievedOn) == originalDates.last().toInstant()
        Instant.parse(summary.mostRecentlyPerformedOn) == repeatDate.toInstant()
        Instant.parse(subjectSkill.achievedOn) == originalDates.last().toInstant()
        Instant.parse(subjectSkill.mostRecentlyPerformedOn) == repeatDate.toInstant()
        performed.totalCount == occurrences
        performed.data.collect { Instant.parse(it.performedOn) }.sort() == (originalDates.drop(1) + repeatDate)*.toInstant()
        createService(users[1]).getSingleSkillSummaryForCurrentUser(projId, skill.skillId).points == 100
        skillsService.getExpiredSkills(projId, '', '').totalCount == 0

        where:
        occurrences << [1, 2]
    }

    def "bulk reporting an update to a completed approval skill still requires approval"() {
        Map skill = SkillsFactory.createSkill(1, 1, 1, 0, 1, 0, 100) + [selfReportingType: 'Approval']
        skillsService.createProjectAndSubjectAndSkills(SkillsFactory.createProject(), SkillsFactory.createSubject(), [skill])
        String userId = getRandomUsers(1)[0]
        SkillsService learner = createService(userId)
        Date initialDate = new Date() - 2
        Date repeatDate = initialDate + 1
        skillsService.bulkAddSkill(skill, [userId], initialDate)
        skillsService.approve(projId, skillsService.getApprovals(projId, 10, 1, 'requestedOn', false).data*.id)

        when:
        Map result = skillsService.bulkAddSkill(skill, [userId], repeatDate, true).body
        List<Integer> pending = skillsService.getApprovals(projId, 10, 1, 'requestedOn', false).data*.id

        then:
        result.userIdsNotAppliedCount == 1
        pending.size() == 1
        Instant.parse(learner.getSingleSkillSummaryForCurrentUser(projId, skill.skillId).mostRecentlyPerformedOn) == initialDate.toInstant()
        Instant.parse(skillsService.getPerformedSkills(userId, projId).data[0].performedOn) == initialDate.toInstant()

        when:
        skillsService.approve(projId, pending)
        Map summary = learner.getSingleSkillSummaryForCurrentUser(projId, skill.skillId)
        Map performed = skillsService.getPerformedSkills(userId, projId)

        then:
        summary.points == 100
        Instant.parse(summary.achievedOn) == initialDate.toInstant()
        Instant.parse(summary.mostRecentlyPerformedOn) == repeatDate.toInstant()
        performed.totalCount == 1
        Instant.parse(performed.data[0].performedOn) == repeatDate.toInstant()
    }

    def "bulk reporting a quiz skill returns a structured validation error"() {
        Map quiz = QuizDefFactory.createQuiz(1)
        skillsService.createQuizDef(quiz)
        Map skill = SkillsFactory.createSkill(1, 1, 1, 0, 1, 0, 100) + [selfReportingType: 'Quiz', quizId: quiz.quizId]
        skillsService.createProjectAndSubjectAndSkills(SkillsFactory.createProject(), SkillsFactory.createSubject(), [skill])
        List<String> users = getRandomUsers(2)

        when:
        skillsService.bulkAddSkill(skill, users, new Date())

        then:
        SkillsClientException exception = thrown(SkillsClientException)
        exception.message.contains('errorCode:SkillEventForQuizSkillIsNotAllowed')
        exception.message.contains('success:false')
    }

    def "bulk reporting with insufficient subject points returns the subject validation error"() {
        Map project = SkillsFactory.createProject(1)
        Map firstSubject = SkillsFactory.createSubject(1, 1)
        Map secondSubject = SkillsFactory.createSubject(1, 2)
        Map skill = SkillsFactory.createSkill(1, 2, 26, 0, 1, 0, 10)
        skillsService.createProjectAndSubjectAndSkills(project, firstSubject, SkillsFactory.createSkills(25, 1, 1))
        skillsService.createSubject(secondSubject)
        skillsService.createSkill(skill)
        List<String> users = getRandomUsers(2)

        when:
        skillsService.bulkAddSkill(skill, users, new Date())

        then:
        SkillsClientException exception = thrown(SkillsClientException)
        exception.message.contains('errorCode:InsufficientSubjectPoints')
        exception.message.contains("skillId:${secondSubject.subjectId}")
        exception.message.contains('success:false')
    }

    def "a dependent quiz subject validation failure affects only the learner with a saved pass"() {
        Map quiz = QuizDefFactory.createQuiz(1)
        skillsService.createQuizDef(quiz)
        skillsService.createQuizQuestionDefs(QuizDefFactory.createChoiceQuestions(1, 1, 2))
        Map project = SkillsFactory.createProject(1)
        Map firstSubject = SkillsFactory.createSubject(1, 1)
        Map secondSubject = SkillsFactory.createSubject(1, 2)
        Map prerequisite = SkillsFactory.createSkill(1, 1, 1, 0, 1, 0, 100)
        Map dependent = SkillsFactory.createSkill(1, 2, 2, 0, 1, 0, 10) + [selfReportingType: 'Quiz', quizId: quiz.quizId]
        Map filler = SkillsFactory.createSkill(1, 2, 3, 0, 1, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(project, firstSubject, [prerequisite])
        skillsService.createSubject(secondSubject)
        skillsService.createSkills([dependent, filler])
        skillsService.addLearningPathPrerequisite(project.projectId, dependent.skillId, prerequisite.skillId)
        List<String> users = getRandomUsers(2)
        SkillsService withPass = createService(users[0])
        SkillsService withoutPass = createService(users[1])
        Map attempt = withPass.startQuizAttempt(quiz.quizId).body
        withPass.reportQuizAnswer(quiz.quizId, attempt.id, attempt.questions[0].answerOptions[0].id)
        assert withPass.completeQuizAttempt(quiz.quizId, attempt.id).body.passed
        assert withPass.getSkillsSummaryForCurrentUser(project.projectId).points == 0
        skillsService.deleteSkill(filler)

        when:
        Map result = skillsService.bulkAddSkill(prerequisite, users, new Date()).body

        then:
        result.userIdsAppliedCount == 1
        result.userIdsNotAppliedCount == 0
        result.userIdsErrored == [skillsService.getUserId(users[0], false)]
        withPass.getSkillsSummaryForCurrentUser(project.projectId).points == 0
        withoutPass.getSkillsSummaryForCurrentUser(project.projectId).points == 100
    }

    @Requires({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "bulk report uses the stored user ID for a case-insensitive DN match"() {
        def project = SkillsFactory.createProject()
        def subject = SkillsFactory.createSubject()
        List<Map> skills = SkillsFactory.createSkills(10)
        skills[0].pointIncrement = 100
        skillsService.createProject(project)
        skillsService.createSubject(subject)
        skillsService.createSkills(skills)

        List<String> users = getRandomUsers(2)
        SkillsService learner = createService(users[0])
        UserAttrs learnerAttrs = userAttrsRepo.findByUserIdIgnoreCase(users[0])
        // The mock user-info service rejects DNs containing 'doesNotExist'.
        learnerAttrs.dn = 'CN=doesNotExistInUserInfoService, OU=integration tests, O=Skilltree Test, C=US'
        userAttrsRepo.save(learnerAttrs)
        String storedDnWithDifferentCase = learnerAttrs.dn.toLowerCase(Locale.ROOT)
        String fallbackDn = certificateRegistry.loadDNFromCert(certificateRegistry.getCertificate(users[1]))
        String skillId = skills[0].skillId

        when:
        def result = skillsService.bulkAddSkill([projectId: projId, skillId: skillId], [storedDnWithDifferentCase, fallbackDn], new Date()).body

        then:
        result.userIdsAppliedCount == 2
        result.userIdsNotAppliedCount == 0
        result.userIdsErrored.isEmpty()
        learner.getSingleSkillSummaryForCurrentUser(projId, skillId).points == 100
        createService(users[1]).getSingleSkillSummaryForCurrentUser(projId, skillId).points == 100
    }

    @Requires({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "bulk report skill for multiple users, one invalid user "() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(10,)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        when:
        List<String> userIds = []
        userIds.addAll(sampleUserIds)
        userIds.add('doesNotExist')
        def res = skillsService.bulkAddSkill([projectId: projId, skillId: skills[0].skillId], userIds, new Date())

        then:
        res.body.userIdsAppliedCount
        res.body.userIdsAppliedCount == sampleUserIds.size()
        res.body.userIdsNotAppliedCount == 0
        res.body.userIdsErrored.size() == 1
        res.body.userIdsErrored[0] == 'doesNotExist'
    }

    @Requires({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "bulk report skill for multiple users, all invalid users "() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(10,)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        when:
        List<String> userIds = []
        userIds.add('doesNotExist1')
        userIds.add('doesNotExist2')
        def res = skillsService.bulkAddSkill([projectId: projId, skillId: skills[0].skillId], userIds, new Date())

        then:
        res.body.userIdsAppliedCount == 0
        res.body.userIdsNotAppliedCount == 0
        res.body.userIdsErrored.size() == 2
        res.body.userIdsErrored.find { it == 'doesNotExist1' }
        res.body.userIdsErrored.find { it == 'doesNotExist2' }
    }

    def "bulk report skill for multiple users, one skill not applied"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(10,)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        when:
        def res1 = skillsService.bulkAddSkill([projectId: projId, skillId: skills[0].skillId], sampleUserIds.take(1), new Date())
        def res = skillsService.bulkAddSkill([projectId: projId, skillId: skills[0].skillId], sampleUserIds, new Date())

        then:

        res1.body.userIdsAppliedCount
        res1.body.userIdsAppliedCount == 1
        res1.body.userIdsNotAppliedCount == 0
        res1.body.userIdsErrored.size() == 0

        res.body.userIdsAppliedCount
        res.body.userIdsAppliedCount == sampleUserIds.size() - 1
        res.body.userIdsNotAppliedCount == 1
        res.body.userIdsErrored.size() == 0
    }

    def "attempt to bulk report skill events without specifying a timestamp"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(10,)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        when:
        skillsService.bulkAddSkill([projectId: projId, skillId: skills[0].skillId], sampleUserIds, (Long) null)
        then:
        SkillsClientException exception = thrown(SkillsClientException)
        exception.message.contains("timestamp was not provided.")
        exception.message.contains("errorCode:BadParam")
        exception.message.contains("success:false")
        exception.message.contains("projectId:TestProject1")
        exception.message.contains("skillId:skill1")
    }

    def "attempt to bulk report skill events without specifying a negative timestamp"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(10,)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        when:
        skillsService.bulkAddSkill([projectId: projId, skillId: skills[0].skillId], sampleUserIds, -1L)
        then:
        SkillsClientException exception = thrown(SkillsClientException)
        exception.message.contains("timestamp must be greater than 0")
        exception.message.contains("errorCode:BadParam")
        exception.message.contains("success:false")
        exception.message.contains("projectId:TestProject1")
        exception.message.contains("skillId:skill1")
    }

    def "attempt to bulk report skill events without specifying a future timestamp"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(10,)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        when:
        skillsService.bulkAddSkill([projectId: projId, skillId: skills[0].skillId], sampleUserIds, System.currentTimeMillis() + 40000)
        then:
        SkillsClientException exception = thrown(SkillsClientException)
        exception.message.contains("Skill Events may not be in the future")
        exception.message.contains("errorCode:BadParam")
        exception.message.contains("success:false")
        exception.message.contains("projectId:TestProject1")
        exception.message.contains("skillId:skill1")
    }

    def "attempt to bulk report skill events without specifying any userIds"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(10,)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        when:
        skillsService.bulkAddSkill([projectId: projId, skillId: skills[0].skillId], [], System.currentTimeMillis())
        then:
        SkillsClientException exception = thrown(SkillsClientException)
        exception.message.contains("userIds must contain at least 1 item.")
        exception.message.contains("errorCode:BadParam")
        exception.message.contains("success:false")
        exception.message.contains("projectId:TestProject1")
        exception.message.contains("skillId:skill1")
    }

    def "attempt to bulk report skill events specifying blank userIds"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(10,)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        when:
        skillsService.bulkAddSkill([projectId: projId, skillId: skills[0].skillId], [' '], System.currentTimeMillis())
        then:
        SkillsClientException exception = thrown(SkillsClientException)
        exception.message.contains("userIds must contain at least 1 item")
        exception.message.contains("errorCode:BadParam")
        exception.message.contains("success:false")
        exception.message.contains("projectId:TestProject1")
        exception.message.contains("skillId:skill1")
    }

    def "attempt to bulk report skill events for more than the max allowable userIds"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(10,)
        List<String> userIds = (0..1000).collect { "user${it}" }

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        when:
        skillsService.bulkAddSkill([projectId: projId, skillId: skills[0].skillId], userIds, System.currentTimeMillis())
        then:
        SkillsClientException exception = thrown(SkillsClientException)
        exception.message.contains("number of userIds cannot exceed 1000")
        exception.message.contains("errorCode:BadParam")
        exception.message.contains("success:false")
        exception.message.contains("projectId:TestProject1")
        exception.message.contains("skillId:skill1")
    }

    def "attempt to bulk report skill events when project has insufficient points"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(1,)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        when:
        skillsService.bulkAddSkill([projectId: projId, skillId: skills[0].skillId], sampleUserIds, System.currentTimeMillis())
        then:
        SkillsClientException exception = thrown(SkillsClientException)
        exception.message.contains("Insufficient project points, skill achievement is disallowed")
        exception.message.contains("errorCode:InsufficientProjectPoints")
        exception.message.contains("success:false")
        exception.message.contains("projectId:TestProject1")
    }
}
