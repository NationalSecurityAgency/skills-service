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
package skills.intTests

import groovy.json.JsonOutput
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpStatus
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.QuizDefFactory
import skills.intTests.utils.SkillsClientException
import skills.intTests.utils.SkillsFactory
import skills.intTests.utils.SkillsService
import skills.storage.model.SkillApproval
import skills.storage.model.SkillDef
import skills.storage.model.UserPerformedSkill
import skills.storage.repos.SkillApprovalRepo
import skills.storage.repos.UserAttrsRepo
import skills.storage.repos.UserPerformedSkillRepo
import spock.lang.IgnoreIf

class SkillApprovalSpecs extends DefaultIntSpec {

    @Autowired
    SkillApprovalRepo skillApprovalRepo

    @Autowired
    UserPerformedSkillRepo userPerformedSkillRepo

    @Autowired
    UserAttrsRepo userAttrsRepo

    private getUserIdForDisplay(String userId) {
        userAttrsRepo.findByUserIdIgnoreCase(userId).userIdForDisplay
    }

    void "batch approval retries a deadlock on the second award and credits each learner once"() {
        Map skill = SkillsFactory.createSkill(1, 1, 1, 0, 3, 0, 100) + [selfReportingType: SkillDef.SelfReportingType.Approval]
        skillsService.createProjectAndSubjectAndSkills(SkillsFactory.createProject(), SkillsFactory.createSubject(), [skill])
        List<String> users = getRandomUsers(2)
        SkillsService firstLearner = createService(users[0])
        SkillsService secondLearner = createService(users[1])
        users.each { String userId ->
            assert skillsService.addSkill(skill, userId, new Date()).body.explanation == 'Skill was submitted for approval'
        }
        List<Integer> approvalIds = skillsService.getApprovals(skill.projectId, 5, 1, 'requestedOn', false).data*.id
        assert approvalIds.size() == 2

        // Sequence increments survive rollback, so only the second insert attempt fails.
        jdbcTemplate.execute('create sequence approval_award_test_attempts')
        jdbcTemplate.execute("""create function approval_award_test_deadlock() returns trigger language plpgsql as \$\$
            begin
                if new.project_id = '${skill.projectId}' then
                    if nextval('approval_award_test_attempts') = 2 then
                        raise exception 'injected approval award deadlock' using errcode = '40P01';
                    end if;
                end if;
                return new;
            end;
            \$\$""")
        jdbcTemplate.execute('''create trigger approval_award_test_deadlock before insert on user_performed_skill
            for each row execute function approval_award_test_deadlock()''')

        when:
        skillsService.approve(skill.projectId, approvalIds)

        then:
        skillsService.getApprovals(skill.projectId, 5, 1, 'requestedOn', false).data.isEmpty()
        firstLearner.getSkillsSummaryForCurrentUser(skill.projectId).points == 100
        secondLearner.getSkillsSummaryForCurrentUser(skill.projectId).points == 100
        jdbcTemplate.queryForObject('select last_value from approval_award_test_attempts', Long) == 3L

        cleanup:
        jdbcTemplate.execute('drop trigger if exists approval_award_test_deadlock on user_performed_skill')
        jdbcTemplate.execute('drop function if exists approval_award_test_deadlock()')
        jdbcTemplate.execute('drop sequence if exists approval_award_test_attempts')
    }

    void "getApprovals paging"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(1,)
        skills[0].pointIncrement = 200
        skills[0].numPerformToCompletion = 200
        skills[0].selfReportingType = SkillDef.SelfReportingType.Approval

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        List<Date> dates = []
        List<String> users = getRandomUsers(7)
        7.times {
            Date date = new Date() - it
            dates << date
            def res = skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], users[it], date, "Please approve this ${it}!")
            assert res.body.explanation == "Skill was submitted for approval"
        }

        when:
        def tableResultPg1 = skillsService.getApprovals(proj.projectId, 5, 1, 'requestedOn', false)
        def tableResultPg2 = skillsService.getApprovals(proj.projectId, 5, 2, 'requestedOn', false)

        then:
        tableResultPg1.totalCount == 7
        tableResultPg1.count == 7
        tableResultPg1.data.size() == 5
        (0..4).each {Integer index ->
            assert tableResultPg1.data[index].id
            assert tableResultPg1.data[index].userId == users[index]
            assert tableResultPg1.data[index].userIdForDisplay == getUserIdForDisplay(users[index])
            assert tableResultPg1.data[index].skillId == "skill1"
            assert tableResultPg1.data[index].subjectId == subj.subjectId
            assert tableResultPg1.data[index].projectId == proj.projectId
            assert tableResultPg1.data[index].skillName == "Test Skill 1"
            assert tableResultPg1.data[index].requestedOn == dates[index].time
            assert tableResultPg1.data[index].requestMsg == "Please approve this ${index}!"
        }

        tableResultPg2.totalCount == 7
        tableResultPg2.count == 7
        tableResultPg2.data.size() == 2
        (0..1).each {Integer index ->
            assert tableResultPg2.data[index].id
            assert tableResultPg2.data[index].userId == users[index+5]
            assert tableResultPg2.data[index].userIdForDisplay == getUserIdForDisplay(users[index+5])
            assert tableResultPg2.data[index].skillId == "skill1"
            assert tableResultPg2.data[index].subjectId == subj.subjectId
            assert tableResultPg2.data[index].projectId == proj.projectId
            assert tableResultPg2.data[index].skillName == "Test Skill 1"
            assert tableResultPg2.data[index].requestedOn == dates[index+5].time
            assert tableResultPg2.data[index].requestMsg == "Please approve this ${index+5}!"
        }
    }

    void "getApprovals - validate subject id"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(1,)
        skills[0].pointIncrement = 200
        skills[0].numPerformToCompletion = 200
        skills[0].selfReportingType = SkillDef.SelfReportingType.Approval

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        def subj1 = SkillsFactory.createSubject(1, 2)
        def skills1 = SkillsFactory.createSkills(1, 1, 2)
        skills1[0].pointIncrement = 200
        skills1[0].numPerformToCompletion = 200
        skills1[0].selfReportingType = SkillDef.SelfReportingType.Approval

        skillsService.createSubject(subj1)
        skillsService.createSkills(skills1)

        List<String> users = getRandomUsers(7)
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], users.first(), new Date(), "Please approve this 1!")
        skillsService.addSkill([projectId: proj.projectId, skillId: skills1[0].skillId], users.first(), new Date(), "Please approve this 2!")

        when:
        def res = skillsService.getApprovals(proj.projectId, 5, 1, 'requestedOn', false)

        then:
        res.data.size() == 2
        res.data.find { it.skillId  == skills[0].skillId}.subjectId == subj.subjectId
        res.data.find { it.skillId  == skills1[0].skillId}.subjectId == subj1.subjectId
    }

    void "getApprovals - results include group id for group skills"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(1,)
        def skillsGroup = SkillsFactory.createSkillsGroup(1, 1, 5)
        skills[0].pointIncrement = 200
        skills[0].numPerformToCompletion = 200
        skills[0].selfReportingType = SkillDef.SelfReportingType.Approval

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkill(skillsGroup)
        String skillsGroupId = skillsGroup.skillId
        skillsService.assignSkillToSkillsGroup(skillsGroupId, skills[0])

        List<String> users = getRandomUsers(7)
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], users.first(), new Date(), "Please approve this 1!")

        when:
        def res = skillsService.getApprovals(proj.projectId, 5, 1, 'requestedOn', false)

        then:
        res.data.size() == 1
        res.data.find { it.skillId  == skills[0].skillId}.groupId == skillsGroupId
    }

    @IgnoreIf({env["SPRING_PROFILES_ACTIVE"] == "pki" })
    void "getApprovals sorting"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(1,)
        skills[0].pointIncrement = 200
        skills[0].numPerformToCompletion = 200
        skills[0].selfReportingType = SkillDef.SelfReportingType.Approval

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        List<Date> dates = []
        7.times {
            Date date = new Date() - it
            dates << date
            def res = skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], "user${10 - it}", date, "Please approve this ${it}!")
            assert res.body.explanation == "Skill was submitted for approval"
        }

        when:
        def requestedOnDescPg1 = skillsService.getApprovals(proj.projectId, 5, 1, 'requestedOn', false)
        def requestedOnDescPg2 = skillsService.getApprovals(proj.projectId, 5, 2, 'requestedOn', false)

        def requestedOnAscPg1 = skillsService.getApprovals(proj.projectId, 5, 1, 'requestedOn', true)
        def requestedOnAscPg2 = skillsService.getApprovals(proj.projectId, 5, 2, 'requestedOn', true)

        def userIdDescPg1 = skillsService.getApprovals(proj.projectId, 5, 1, 'userId', false)
        def userIdDescPg2 = skillsService.getApprovals(proj.projectId, 5, 2, 'userId', false)

        def userIdAscPg1 = skillsService.getApprovals(proj.projectId, 5, 1, 'userId', true)
        def userIdAscPg2 = skillsService.getApprovals(proj.projectId, 5, 2, 'userId', true)

        then:
        requestedOnDescPg1.data.collect { it.userId } == ["user10", "user9", "user8", "user7", "user6"]
        requestedOnDescPg2.data.collect { it.userId } == ["user5", "user4"]

        requestedOnAscPg1.data.collect { it.userId } == ["user4", "user5", "user6", "user7", "user8"]
        requestedOnAscPg2.data.collect { it.userId } == ["user9", "user10"]

        userIdAscPg1.data.collect { it.userId } == ["user10", "user4", "user5", "user6", "user7"]
        userIdAscPg2.data.collect { it.userId } == ["user8", "user9" ]

        userIdDescPg1.data.collect { it.userId } == ["user9", "user8", "user7", "user6", "user5"]
        userIdDescPg2.data.collect { it.userId } == ["user4", "user10"]
    }

    void "reject approval requests"() {
        String user = "user0"

        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(1,)
        skills[0].pointIncrement = 200
        skills[0].selfReportingType = SkillDef.SelfReportingType.Approval

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        Date date = new Date() - 60
        when:
        def res = skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], user, date, "Please approve this!")
        def approvalsEndpointRes = skillsService.getApprovals(proj.projectId, 5, 1, 'requestedOn', false)
        List<Integer> ids = approvalsEndpointRes.data.collect { it.id }
        skillsService.rejectSkillApprovals(proj.projectId, ids, 'Just felt like it')

        List<SkillApproval> approvalsAfterRejection = skillApprovalRepo.findAll()

        def approvalsEndpointResAfter = skillsService.getApprovals(proj.projectId, 5, 1, 'requestedOn', false)
        def skillEvents = skillsService.getPerformedSkills(user, proj.projectId)

        then:
        !res.body.skillApplied
        approvalsEndpointRes.data.size() == 1
        !skillEvents.data
        approvalsEndpointResAfter.data.size() == 0

        approvalsAfterRejection.size() == 1
        approvalsAfterRejection.get(0).requestMsg == "Please approve this!"
        approvalsAfterRejection.get(0).rejectedOn.format("yyyy-MM-dd") == new Date().format("yyyy-MM-dd")
        approvalsAfterRejection.get(0).message == "Just felt like it"

        approvalsAfterRejection.get(0).projectId == proj.projectId
        approvalsAfterRejection.get(0).skillRefId == skillDefRepo.findAll().find({it.skillId == skills[0].skillId}).id
        approvalsAfterRejection.get(0).userId == "user0"
        approvalsAfterRejection.get(0).requestedOn == date
    }

    void "getApprovals paging for different projects"() {

        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(1,)
        skills[0].pointIncrement = 200
        skills[0].numPerformToCompletion = 200
        skills[0].selfReportingType = SkillDef.SelfReportingType.Approval

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        def proj1 = SkillsFactory.createProject(2)
        def subj1 = SkillsFactory.createSubject(2)
        def skills1 = SkillsFactory.createSkills(2,2)
        skills1[1].pointIncrement = 200
        skills1[1].numPerformToCompletion = 200
        skills1[1].selfReportingType = SkillDef.SelfReportingType.Approval

        skillsService.createProject(proj1)
        skillsService.createSubject(subj1)
        skillsService.createSkills(skills1)

        List<String> users = getRandomUsers(7)
        7.times {
            Date date = new Date() - it
            def res = skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], users[it], date, "Please approve this ${it}!")
            assert res.body.explanation == "Skill was submitted for approval"
        }

        3.times {
            Date date = new Date() - it
            def res = skillsService.addSkill([projectId: proj1.projectId, skillId: skills1[1].skillId], users[it], date, "Other reason ${it}!")
            assert res.body.explanation == "Skill was submitted for approval"
        }

        when:
        def proj1Res = skillsService.getApprovals(proj.projectId, 10, 1, 'requestedOn', false)
        def proj2Res = skillsService.getApprovals(proj1.projectId, 10, 1, 'requestedOn', false)

        then:
        proj1Res.totalCount == 7
        proj1Res.count == 7

        proj2Res.totalCount == 3
        proj2Res.count == 3

        proj1Res.data.size() == 7
        (0..6).each {Integer index ->
            assert proj1Res.data[index].id
            assert proj1Res.data[index].userId == users[index]
            assert proj1Res.data[index].userIdForDisplay == getUserIdForDisplay(users[index])
            assert proj1Res.data[index].skillId == "skill1"
            assert proj1Res.data[index].skillName == "Test Skill 1"
            assert proj1Res.data[index].requestMsg == "Please approve this ${index}!"
        }

        proj2Res.data.size() == 3
        (0..2).each {Integer index ->
            assert proj2Res.data[index].id
            assert proj2Res.data[index].userId == users[index]
            assert proj2Res.data[index].userIdForDisplay == getUserIdForDisplay(users[index])
            assert proj2Res.data[index].skillId == "skill2"
            assert proj2Res.data[index].skillName == "Test Skill 2"
            assert proj2Res.data[index].requestMsg == "Other reason ${index}!"
        }
    }

    void "request message is optional"() {
        String user = "user0"
        String user1 = "user1"

        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(1,)
        skills[0].pointIncrement = 200
        skills[0].selfReportingType = SkillDef.SelfReportingType.Approval

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        Date date = new Date() - 60
        when:
        def res = skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], user, date, "Please approve this!")
        def res1 = skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], user1, date)
        def approvalsEndpointRes = skillsService.getApprovals(proj.projectId, 5, 1, 'requestedOn', false)

        List approvals = approvalsEndpointRes.data.sort({ it.userId })
        then:
        !res.body.skillApplied
        !res1.body.skillApplied

        approvals.size() == 2
        approvals[0].userId == "user0"
        approvals[0].requestMsg == "Please approve this!"

        approvals[1].userId == "user1"
        !approvals[1].requestMsg
    }

    void "rejection message is optional"() {
        String user = "user0"
        String user1 = "user1"

        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(1,)
        skills[0].pointIncrement = 200
        skills[0].selfReportingType = SkillDef.SelfReportingType.Approval

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        Date date = new Date() - 60

        def res = skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], user, date, "Please approve this!")
        def res1 = skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], user1, date)
        def approvalsEndpointRes = skillsService.getApprovals(proj.projectId, 5, 1, 'requestedOn', false)

        List approvals = approvalsEndpointRes.data.sort({ it.userId })

        when:
        skillsService.rejectSkillApprovals(proj.projectId, [approvals[0].id], 'Just felt like it')
        skillsService.rejectSkillApprovals(proj.projectId, [approvals[1].id])

        List<SkillApproval> approvalsAfterRejection = skillApprovalRepo.findAll().sort { it.userId}
        then:
        approvalsAfterRejection.get(0).message == "Just felt like it"
        !approvalsAfterRejection.get(1).message
    }

    void "approval message is optional"() {
        String user = "user0"
        String user1 = "user1"

        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(1,)
        skills[0].pointIncrement = 200
        skills[0].selfReportingType = SkillDef.SelfReportingType.Approval

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        Date date = new Date() - 60

        def res = skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], user, date, "Please approve this!")
        def res1 = skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], user1, date)
        def approvalsEndpointRes = skillsService.getApprovals(proj.projectId, 5, 1, 'requestedOn', false)

        List approvals = approvalsEndpointRes.data.sort({ it.userId })

        when:
        skillsService.approve(proj.projectId, [approvals[0].id], 'Just felt like approving it')
        skillsService.rejectSkillApprovals(proj.projectId, [approvals[1].id])

        List<SkillApproval> approvalsAfterRejection = skillApprovalRepo.findAll().sort { it.userId}
        then:
        approvalsAfterRejection.get(0).message == "Just felt like approving it"
        !approvalsAfterRejection.get(1).message
    }

    void "ignore ids that do not exist during approval or rejection"() {
        String user = "user0"
        String user1 = "user1"

        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(1,)
        skills[0].pointIncrement = 200
        skills[0].selfReportingType = SkillDef.SelfReportingType.Approval

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        Date date = new Date() - 60

        when:
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], user, date, "Please approve this!")
        skillsService.approve(proj.projectId, [-2])
        skillsService.rejectSkillApprovals(proj.projectId, [-3])
        then:
        // no error
        true
    }

    void "validate rejection message if 'paragraphValidationRegex' property is configured"() {
        String user = "user0"
        String user1 = "user1"

        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(1,)
        skills[0].pointIncrement = 200
        skills[0].selfReportingType = SkillDef.SelfReportingType.Approval

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        Date date = new Date() - 60

        when:
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], user, date, "Please approve this!")
        def approvalsEndpointRes = skillsService.getApprovals(proj.projectId, 5, 1, 'requestedOn', false)

        List approvals = approvalsEndpointRes.data.sort({ it.userId })

        skillsService.rejectSkillApprovals(proj.projectId, [approvals[0].id], 'Just jabberwocky felt like it')
        then:
        SkillsClientException e = thrown()
        e.httpStatus == HttpStatus.BAD_REQUEST
        e.message.contains("Custom validation failed: msg=[paragraphs may not contain jabberwocky], type=[skillApprovalRejection], rejectionMsg=[Just jabberwocky felt like it]")
    }

    void "validate approval message if 'paragraphValidationRegex' property is configured"() {
        String user = "user0"
        String user1 = "user1"

        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(1,)
        skills[0].pointIncrement = 200
        skills[0].selfReportingType = SkillDef.SelfReportingType.Approval

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        Date date = new Date() - 60

        when:
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], user, date, "Please approve this!")
        def approvalsEndpointRes = skillsService.getApprovals(proj.projectId, 5, 1, 'requestedOn', false)

        List approvals = approvalsEndpointRes.data.sort({ it.userId })

        skillsService.approve(proj.projectId, [approvals[0].id], 'Just jabberwocky felt like it')
        then:
        SkillsClientException e = thrown()
        e.httpStatus == HttpStatus.BAD_REQUEST
        e.message.contains("Custom validation failed: msg=[paragraphs may not contain jabberwocky], type=[skillApprovalApprove], approvalMsg=[Just jabberwocky felt like it]")
    }

    void "get self reporting stats - all skills disabled"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(4,)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        when:
        def res = skillsService.getSelfReportStats(proj.projectId)
        then:
        res.size() == 2
        res.find { it.value == "Disabled" }.count == 4
        res.find { it.value == "WorkloadConfig" }.count == 0
    }

    void "get self reporting stats"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(10,)
        skills[0].selfReportingType = SkillDef.SelfReportingType.Approval
        skills[1].selfReportingType = SkillDef.SelfReportingType.Approval
        skills[2].selfReportingType = SkillDef.SelfReportingType.HonorSystem
        skills[3].selfReportingType = SkillDef.SelfReportingType.HonorSystem
        skills[4].selfReportingType = SkillDef.SelfReportingType.HonorSystem

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        when:
        def res = skillsService.getSelfReportStats(proj.projectId)
        then:
        res.size() == 4
        res.find { it.value == "Disabled"}.count == 5
        res.find { it.value == "HonorSystem"}.count == 3
        res.find { it.value == "Approval"}.count == 2
        res.find { it.value == "WorkloadConfig"}.count == 0
    }

    void "get self reporting stats - with working config"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(10,)
        skills[0].selfReportingType = SkillDef.SelfReportingType.Approval
        skills[1].selfReportingType = SkillDef.SelfReportingType.Approval
        skills[2].selfReportingType = SkillDef.SelfReportingType.HonorSystem
        skills[3].selfReportingType = SkillDef.SelfReportingType.HonorSystem
        skills[4].selfReportingType = SkillDef.SelfReportingType.HonorSystem

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        List<SkillsService> otherAdmins = getRandomUsers(4).collect { createService(it)}
        skillsService.addProjectAdmin(proj.projectId, otherAdmins[0].userName)
        skillsService.addProjectAdmin(proj.projectId, otherAdmins[1].userName)
        skillsService.addProjectAdmin(proj.projectId, otherAdmins[2].userName)
        skillsService.addProjectAdmin(proj.projectId, otherAdmins[3].userName)

        // explicit fallback counts
        skillsService.configureFallbackApprover(proj.projectId, otherAdmins[0].userName)

        when:
        def res = skillsService.getSelfReportStats(proj.projectId)
        skillsService.configureApproverForSkillId(proj.projectId, otherAdmins[1].userName, skills[1].skillId.toString())
        def res1 = skillsService.getSelfReportStats(proj.projectId)
        skillsService.configureApproverForUserTag(proj.projectId, otherAdmins[2].userName, "tag", "val")
        def res2 = skillsService.getSelfReportStats(proj.projectId)
        skillsService.configureApproverForUser(proj.projectId, otherAdmins[3].userName, otherAdmins[0].userName)
        def res3 = skillsService.getSelfReportStats(proj.projectId)
        then:
        res.size() == 4
        res.find { it.value == "Disabled"}.count == 5
        res.find { it.value == "HonorSystem"}.count == 3
        res.find { it.value == "Approval"}.count == 2
        res.find { it.value == "WorkloadConfig"}.count == 1

        res1.find { it.value == "WorkloadConfig"}.count == 2
        res2.find { it.value == "WorkloadConfig"}.count == 3
        res3.find { it.value == "WorkloadConfig"}.count == 4
    }

    void "remove existing approval requests if the skill's self approval type to be 'disabled'"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(5,)
        skills.each {
            it.pointIncrement = 200
            it.selfReportingType = SkillDef.SelfReportingType.Approval
        }

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        def proj1 = SkillsFactory.createProject(2)
        def subj1 = SkillsFactory.createSubject(2)
        def skills1 = SkillsFactory.createSkills(3,2)
        skills1.each {
            it.pointIncrement = 200
            it.selfReportingType = SkillDef.SelfReportingType.Approval
        }

        skillsService.createProject(proj1)
        skillsService.createSubject(subj1)
        skillsService.createSkills(skills1)

        5.times {
            Date date = new Date() - it
            def res = skillsService.addSkill([projectId: proj.projectId, skillId: skills[it].skillId], "user${it}", date, "Please approve this ${it}!")
            assert res.body.explanation == "Skill was submitted for approval"
            def res1 = skillsService.addSkill([projectId: proj.projectId, skillId: skills[it].skillId], "user${it+1}", date, "Please approve this ${it}!")
            assert res1.body.explanation == "Skill was submitted for approval"
        }

        3.times {
            Date date = new Date() - it
            def res = skillsService.addSkill([projectId: proj1.projectId, skillId: skills1[it].skillId], "user${it}", date, "Other reason ${it}!")
            assert res.body.explanation == "Skill was submitted for approval"
        }

        Closure<List<String>> getIds = { approvals->
            return approvals.collect {
                SkillDef skillDef = skillDefRepo.findById(it.skillRefId).get()
                assert skillDef
                return "${skillDef.projectId}-${skillDef.skillId}_${it.userId}"
            }.sort()
        }

        when:
        List<String> approvalBefore = getIds(skillApprovalRepo.findAll())
        List<String> performedBefore = userPerformedSkillRepo.findAll().collect { it.id }

        skills[1].selfReportingType = null
        skillsService.createSkills([skills[1]])
        List<String> approvalAfter1Delete = getIds(skillApprovalRepo.findAll())
        List<String> performedAfter = userPerformedSkillRepo.findAll().collect { it.id }

        then:
        approvalBefore == [
                "TestProject1-skill1_user0",
                "TestProject1-skill1_user1",
                "TestProject1-skill2_user1",
                "TestProject1-skill2_user2",
                "TestProject1-skill3_user2",
                "TestProject1-skill3_user3",
                "TestProject1-skill4_user3",
                "TestProject1-skill4_user4",
                "TestProject1-skill5_user4",
                "TestProject1-skill5_user5",

                "TestProject2-skill1_user0",
                "TestProject2-skill2_user1",
                "TestProject2-skill3_user2"]

        approvalAfter1Delete == [
                "TestProject1-skill1_user0",
                "TestProject1-skill1_user1",
                "TestProject1-skill3_user2",
                "TestProject1-skill3_user3",
                "TestProject1-skill4_user3",
                "TestProject1-skill4_user4",
                "TestProject1-skill5_user4",
                "TestProject1-skill5_user5",

                "TestProject2-skill1_user0",
                "TestProject2-skill2_user1",
                "TestProject2-skill3_user2"]

        !performedBefore
        !performedAfter
    }

    void "remove existing approval requests if the skill is removed"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(5,)
        skills.each {
            it.pointIncrement = 200
            it.selfReportingType = SkillDef.SelfReportingType.Approval
        }

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        def proj1 = SkillsFactory.createProject(2)
        def subj1 = SkillsFactory.createSubject(2)
        def skills1 = SkillsFactory.createSkills(3,2)
        skills1.each {
            it.pointIncrement = 200
            it.selfReportingType = SkillDef.SelfReportingType.Approval
        }

        skillsService.createProject(proj1)
        skillsService.createSubject(subj1)
        skillsService.createSkills(skills1)

        5.times {
            Date date = new Date() - it
            def res = skillsService.addSkill([projectId: proj.projectId, skillId: skills[it].skillId], "user${it}", date, "Please approve this ${it}!")
            assert res.body.explanation == "Skill was submitted for approval"
            def res1 = skillsService.addSkill([projectId: proj.projectId, skillId: skills[it].skillId], "user${it+1}", date, "Please approve this ${it}!")
            assert res1.body.explanation == "Skill was submitted for approval"
        }

        3.times {
            Date date = new Date() - it
            def res = skillsService.addSkill([projectId: proj1.projectId, skillId: skills1[it].skillId], "user${it}", date, "Other reason ${it}!")
            assert res.body.explanation == "Skill was submitted for approval"
        }

        Closure<List<String>> getIds = { approvals->
            return approvals.collect {
                SkillDef skillDef = skillDefRepo.findById(it.skillRefId).get()
                assert skillDef
                return "${skillDef.projectId}-${skillDef.skillId}_${it.userId}"
            }.sort()
        }

        when:
        List<String> approvalBefore = getIds.call(skillApprovalRepo.findAll())
        List<Integer> performedBefore = userPerformedSkillRepo.findAll().collect { it.id }

        skillsService.deleteSkill([skills[1]])
        List<String> approvalAfter1Delete = getIds.call(skillApprovalRepo.findAll())
        List<Integer> performedAfter = userPerformedSkillRepo.findAll().collect { it.id }

        then:
        approvalBefore == [
                "TestProject1-skill1_user0",
                "TestProject1-skill1_user1",
                "TestProject1-skill2_user1",
                "TestProject1-skill2_user2",
                "TestProject1-skill3_user2",
                "TestProject1-skill3_user3",
                "TestProject1-skill4_user3",
                "TestProject1-skill4_user4",
                "TestProject1-skill5_user4",
                "TestProject1-skill5_user5",

                "TestProject2-skill1_user0",
                "TestProject2-skill2_user1",
                "TestProject2-skill3_user2"]

        approvalAfter1Delete == [
                "TestProject1-skill1_user0",
                "TestProject1-skill1_user1",
                "TestProject1-skill3_user2",
                "TestProject1-skill3_user3",
                "TestProject1-skill4_user3",
                "TestProject1-skill4_user4",
                "TestProject1-skill5_user4",
                "TestProject1-skill5_user5",

                "TestProject2-skill1_user0",
                "TestProject2-skill2_user1",
                "TestProject2-skill3_user2"]

        !performedBefore
        !performedAfter
    }

    void "apply existing approval requests if the skill's self approval type to be 'HonorSystem'"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(5,)
        skills.each {
            it.pointIncrement = 200
            it.selfReportingType = SkillDef.SelfReportingType.Approval
        }

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        def proj1 = SkillsFactory.createProject(2)
        def subj1 = SkillsFactory.createSubject(2)
        def skills1 = SkillsFactory.createSkills(3,2)
        skills1.each {
            it.pointIncrement = 200
            it.selfReportingType = SkillDef.SelfReportingType.Approval
        }

        skillsService.createProject(proj1)
        skillsService.createSubject(subj1)
        skillsService.createSkills(skills1)

        5.times {
            Date date = new Date() - it
            def res = skillsService.addSkill([projectId: proj.projectId, skillId: skills[it].skillId], "user${it}", date, "Please approve this ${it}!")
            assert res.body.explanation == "Skill was submitted for approval"
            def res1 = skillsService.addSkill([projectId: proj.projectId, skillId: skills[it].skillId], "user${it+1}", date, "Please approve this ${it}!")
            assert res1.body.explanation == "Skill was submitted for approval"
        }

        3.times {
            Date date = new Date() - it
            def res = skillsService.addSkill([projectId: proj1.projectId, skillId: skills1[it].skillId], "user${it}", date, "Other reason ${it}!")
            assert res.body.explanation == "Skill was submitted for approval"
        }
        Closure<List<String>> getIds = { approvals->
            return approvals.collect {
                SkillDef skillDef = skillDefRepo.findById(it.skillRefId).get()
                assert skillDef
                return "${skillDef.projectId}-${skillDef.skillId}_${it.userId}"
            }.sort()
        }

        when:
        List<String> approvalBefore = getIds(skillApprovalRepo.findAll())
        List<String> performedBefore = userPerformedSkillRepo.findAll().collect { "${it.projectId}-${it.skillId}_${it.userId}" }

        skills[1].selfReportingType = SkillDef.SelfReportingType.HonorSystem
        skillsService.createSkills([skills[1]])
        List<String> approvalAfter1Delete = getIds(skillApprovalRepo.findAll())
        List<UserPerformedSkill> performedAfter = userPerformedSkillRepo.findAll().collect { "${it.projectId}-${it.skillId}_${it.userId}" }

        then:
        approvalBefore == [
                "TestProject1-skill1_user0",
                "TestProject1-skill1_user1",
                "TestProject1-skill2_user1",
                "TestProject1-skill2_user2",
                "TestProject1-skill3_user2",
                "TestProject1-skill3_user3",
                "TestProject1-skill4_user3",
                "TestProject1-skill4_user4",
                "TestProject1-skill5_user4",
                "TestProject1-skill5_user5",

                "TestProject2-skill1_user0",
                "TestProject2-skill2_user1",
                "TestProject2-skill3_user2"]

        approvalAfter1Delete == [
                "TestProject1-skill1_user0",
                "TestProject1-skill1_user1",
                "TestProject1-skill3_user2",
                "TestProject1-skill3_user3",
                "TestProject1-skill4_user3",
                "TestProject1-skill4_user4",
                "TestProject1-skill5_user4",
                "TestProject1-skill5_user5",

                "TestProject2-skill1_user0",
                "TestProject2-skill2_user1",
                "TestProject2-skill3_user2"]

        !performedBefore
        performedAfter.sort() == [
                "TestProject1-skill2_user1",
                "TestProject1-skill2_user2",
        ]
    }

    void "apply existing approval requests if the skill's self approval type to be 'HonorSystem' - only apply if request was NOT rejected"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(5,)
        skills.each {
            it.pointIncrement = 200
            it.selfReportingType = SkillDef.SelfReportingType.Approval
        }

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        List<String> users = getRandomUsers(10)

        Date date = new Date()
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], users[0], date, "Please approve this")
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], users[1], date, "Please approve this")
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], users[2], date, "Please approve this")
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], users[3], date, "Please approve this")
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], users[4], date, "Please approve this")
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], users[5], date, "Please approve this")

        def approvalsEndpointRes = skillsService.getApprovals(proj.projectId, 50, 1, 'requestedOn', false)
        List approvalItems = approvalsEndpointRes.data.sort({ it.userId })
        skillsService.rejectSkillApprovals(proj.projectId, [approvalItems[1].id], 'Just felt like it')
        skillsService.rejectSkillApprovals(proj.projectId, [approvalItems[2].id], 'Just felt like it')

        Closure<List<String>> getIds = { approvals->
            return approvals.collect {
                SkillDef skillDef = skillDefRepo.findById(it.skillRefId).get()
                assert skillDef
                return "${skillDef.projectId}-${skillDef.skillId}_${it.userId}"
            }.sort()
        }

        when:
        List<String> approvalBefore = getIds(skillApprovalRepo.findAll())
        List<String> performedBefore = userPerformedSkillRepo.findAll().collect { "${it.projectId}-${it.skillId}_${it.userId}" }

        skills[0].selfReportingType = SkillDef.SelfReportingType.HonorSystem
        skillsService.createSkills([skills[0]])
        List<String> approvalAfter1Delete = getIds(skillApprovalRepo.findAll())
        List<String> performedAfter = userPerformedSkillRepo.findAll().collect { "${it.projectId}-${it.skillId}_${it.userId}" }


        List<String> expectedIds = (0..5).collect {
            "TestProject1-skill1_${users[it]}"
        }.sort()

        then:
        approvalBefore.sort() == expectedIds

        !approvalAfter1Delete

        !performedBefore
        performedAfter.sort() == [
                expectedIds[0],
                expectedIds[3],
                expectedIds[4],
                expectedIds[5],
        ]
    }

    void "remove existing approval requests if the skill's self approval type is disabled"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(5,)
        skills.each {
            it.pointIncrement = 200
            it.selfReportingType = SkillDef.SelfReportingType.Approval
        }

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        List<String> users = getRandomUsers(10)

        Date date = new Date()
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], users[0], date, "Please approve this")
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], users[1], date, "Please approve this")
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], users[2], date, "Please approve this")
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], users[3], date, "Please approve this")
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], users[4], date, "Please approve this")
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], users[5], date, "Please approve this")

        when:
        List<SkillApproval> approvalBefore = skillApprovalRepo.findAll()

        skills[0].selfReportingType = null
        skillsService.createSkills([skills[0]])

        List<SkillApproval> approvalAfter = skillApprovalRepo.findAll()
        then:
        approvalBefore.size() == 6
        !approvalAfter
    }

    def "get approval stats for a skill"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(2,)
        skills[0].pointIncrement = 200
        skills[0].numPerformToCompletion = 200
        skills[0].selfReportingType = SkillDef.SelfReportingType.Approval
        skills[1].pointIncrement = 200
        skills[1].numPerformToCompletion = 200
        skills[1].selfReportingType = SkillDef.SelfReportingType.Approval

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        def proj1 = SkillsFactory.createProject(2)
        def subj1 = SkillsFactory.createSubject(2)
        def skills1 = SkillsFactory.createSkills(2,2)
        skills1[1].pointIncrement = 200
        skills1[1].numPerformToCompletion = 200
        skills1[1].selfReportingType = SkillDef.SelfReportingType.Approval

        skillsService.createProject(proj1)
        skillsService.createSubject(subj1)
        skillsService.createSkills(skills1)

        List<String> users = getRandomUsers(10)
        7.times {
            Date date = new Date() - (10 + it)
            def res = skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], users[it], date, "Please approve this ${it}!")
            assert res.body.explanation == "Skill was submitted for approval"
        }

        3.times {
            Date date = new Date() - it

            def res = skillsService.addSkill([projectId: proj.projectId, skillId: skills[1].skillId], users[it], date, "Please approve this ${it}!")
            assert res.body.explanation == "Skill was submitted for approval"

            def res1 = skillsService.addSkill([projectId: proj1.projectId, skillId: skills1[1].skillId], users[it], date, "Other reason ${it}!")
            assert res1.body.explanation == "Skill was submitted for approval"
        }

        def approvalsEndpointRes = skillsService.getApprovals(proj.projectId, 50, 1, 'requestedOn', false)
        def approvalsForSkill1 = approvalsEndpointRes.data.findAll { it.skillId == skills[0].skillId }
        List<Integer> ids = approvalsForSkill1.collect { it.id }
        skillsService.rejectSkillApprovals(proj.projectId, [ids[1], ids[2]], 'Just felt like it')

        when:
        def res1 = skillsService.getSkillApprovalsStats(proj.projectId, [skills[0].skillId]).body
        def res2 = skillsService.getSkillApprovalsStats(proj.projectId, [skills[1].skillId]).body
        def res3 = skillsService.getSkillApprovalsStats(proj.projectId, [skills[0].skillId, skills[1].skillId]).body

        then:
        res1.find { it.value == 'SkillApprovalsRequests' }.count == 5
        res1.find { it.value == 'SkillApprovalsRejected' }.count == 2

        res2.find { it.value == 'SkillApprovalsRequests' }.count == 3
        res2.find { it.value == 'SkillApprovalsRejected' }.count == 0

        res3.find { it.value == 'SkillApprovalsRequests' }.count == 8
        res3.find { it.value == 'SkillApprovalsRejected' }.count == 2
    }

    def "skill approval stats should not include approval history as pending approvals"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(2,)
        skills[0].pointIncrement = 200
        skills[0].numPerformToCompletion = 200
        skills[0].selfReportingType = SkillDef.SelfReportingType.Approval
        skills[1].pointIncrement = 200
        skills[1].numPerformToCompletion = 200
        skills[1].selfReportingType = SkillDef.SelfReportingType.Approval

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        def proj1 = SkillsFactory.createProject(2)
        def subj1 = SkillsFactory.createSubject(2)
        def skills1 = SkillsFactory.createSkills(2,2)
        skills1[1].pointIncrement = 200
        skills1[1].numPerformToCompletion = 200
        skills1[1].selfReportingType = SkillDef.SelfReportingType.Approval

        skillsService.createProject(proj1)
        skillsService.createSubject(subj1)
        skillsService.createSkills(skills1)

        List<String> users = getRandomUsers(10)
        7.times {
            Date date = new Date() - (10 + it)
            def res = skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], users[it], date, "Please approve this ${it}!")
            assert res.body.explanation == "Skill was submitted for approval"
        }

        3.times {
            Date date = new Date() - it

            def res = skillsService.addSkill([projectId: proj.projectId, skillId: skills[1].skillId], users[it], date, "Please approve this ${it}!")
            assert res.body.explanation == "Skill was submitted for approval"

            def res1 = skillsService.addSkill([projectId: proj1.projectId, skillId: skills1[1].skillId], users[it], date, "Other reason ${it}!")
            assert res1.body.explanation == "Skill was submitted for approval"
        }

        def approvalsEndpointRes = skillsService.getApprovals(proj.projectId, 50, 1, 'requestedOn', false)
        def approvalsForSkill1 = approvalsEndpointRes.data.findAll { it.skillId == skills[0].skillId }
        List<Integer> ids = approvalsForSkill1.collect { it.id }
        skillsService.rejectSkillApprovals(proj.projectId, [ids[1], ids[2]], 'Just felt like it')
        skillsService.approve(proj.projectId, [ids[3], ids[4]])

        when:
        def res1 = skillsService.getSkillApprovalsStats(proj.projectId, [skills[0].skillId]).body
        def res2 = skillsService.getSkillApprovalsStats(proj.projectId, [skills[1].skillId]).body
        def res3 = skillsService.getSkillApprovalsStats(proj.projectId, [skills[0].skillId, skills[1].skillId]).body

        then:
        res1.find { it.value == 'SkillApprovalsRequests' }.count == 3
        res1.find { it.value == 'SkillApprovalsApproved' }.count == 2
        res1.find { it.value == 'SkillApprovalsRejected' }.count == 2

        res2.find { it.value == 'SkillApprovalsRequests' }.count == 3
        res2.find { it.value == 'SkillApprovalsRejected' }.count == 0

        res3.find { it.value == 'SkillApprovalsRequests' }.count == 6
        res3.find { it.value == 'SkillApprovalsApproved' }.count == 2
        res3.find { it.value == 'SkillApprovalsRejected' }.count == 2
    }

    void "requesting same skill over and over again will only add 1 approval"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(5,)
        skills.each {
            it.pointIncrement = 200
            it.selfReportingType = SkillDef.SelfReportingType.Approval
        }

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        List<String> users = getRandomUsers(10)

        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], users[0], new Date(), "Please approve this 1 ")
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], users[0], new Date() - 10, "Please approve this 2")
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], users[0], new Date() - 20, "Please approve this 3")
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], users[0], new Date() - 30, "Please approve this 4")
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], users[0], new Date() - 40, "Please approve this 5")

        when:


        def requestedOnDescPg1 = skillsService.getApprovals(proj.projectId, 20, 1, 'requestedOn', false)
        then:
        requestedOnDescPg1.data.collect { it.userId } == [ users[0] ]
        requestedOnDescPg1.data.collect { it.requestMsg } == [ "Please approve this 1 " ]
    }

    void "remove existing approval requests if the skill's self approval type to be 'quiz'"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(5,)
        skills.each {
            it.pointIncrement = 200
            it.selfReportingType = SkillDef.SelfReportingType.Approval
        }

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        def quiz1 = QuizDefFactory.createQuiz(1)
        skillsService.createQuizDef(quiz1)
        def questions = QuizDefFactory.createChoiceQuestions(1, 2, 2)
        skillsService.createQuizQuestionDefs(questions)

        def proj1 = SkillsFactory.createProject(2)
        def subj1 = SkillsFactory.createSubject(2)
        def skills1 = SkillsFactory.createSkills(3,2)
        skills1.each {
            it.pointIncrement = 200
            it.selfReportingType = SkillDef.SelfReportingType.Approval
        }

        skillsService.createProject(proj1)
        skillsService.createSubject(subj1)
        skillsService.createSkills(skills1)

        5.times {
            Date date = new Date() - it
            def res = skillsService.addSkill([projectId: proj.projectId, skillId: skills[it].skillId], "user${it}", date, "Please approve this ${it}!")
            assert res.body.explanation == "Skill was submitted for approval"
            def res1 = skillsService.addSkill([projectId: proj.projectId, skillId: skills[it].skillId], "user${it+1}", date, "Please approve this ${it}!")
            assert res1.body.explanation == "Skill was submitted for approval"
        }

        3.times {
            Date date = new Date() - it
            def res = skillsService.addSkill([projectId: proj1.projectId, skillId: skills1[it].skillId], "user${it}", date, "Other reason ${it}!")
            assert res.body.explanation == "Skill was submitted for approval"
        }

        Closure<List<String>> getIds = { approvals->
            return approvals.collect {
                SkillDef skillDef = skillDefRepo.findById(it.skillRefId).get()
                assert skillDef
                return "${skillDef.projectId}-${skillDef.skillId}_${it.userId}"
            }.sort()
        }

        when:
        List<String> approvalBefore = getIds(skillApprovalRepo.findAll())
        List<String> performedBefore = userPerformedSkillRepo.findAll().collect { it.id }

        skills[1].selfReportingType = SkillDef.SelfReportingType.Quiz
        skills[1].quizId = quiz1.quizId
        skillsService.createSkills([skills[1]])
        List<String> approvalAfter1Delete = getIds(skillApprovalRepo.findAll())
        List<String> performedAfter = userPerformedSkillRepo.findAll().collect { it.id }

        then:
        approvalBefore == [
                "TestProject1-skill1_user0",
                "TestProject1-skill1_user1",
                "TestProject1-skill2_user1",
                "TestProject1-skill2_user2",
                "TestProject1-skill3_user2",
                "TestProject1-skill3_user3",
                "TestProject1-skill4_user3",
                "TestProject1-skill4_user4",
                "TestProject1-skill5_user4",
                "TestProject1-skill5_user5",

                "TestProject2-skill1_user0",
                "TestProject2-skill2_user1",
                "TestProject2-skill3_user2"]

        approvalAfter1Delete == [
                "TestProject1-skill1_user0",
                "TestProject1-skill1_user1",
                "TestProject1-skill3_user2",
                "TestProject1-skill3_user3",
                "TestProject1-skill4_user3",
                "TestProject1-skill4_user4",
                "TestProject1-skill5_user4",
                "TestProject1-skill5_user5",

                "TestProject2-skill1_user0",
                "TestProject2-skill2_user1",
                "TestProject2-skill3_user2"]

        !performedBefore
        !performedAfter
    }

    void "remove existing approval requests if the skill's self approval type to be 'video'"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(5,)
        skills.each {
            it.pointIncrement = 200
            it.selfReportingType = SkillDef.SelfReportingType.Approval
        }

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        def proj1 = SkillsFactory.createProject(2)
        def subj1 = SkillsFactory.createSubject(2)
        def skills1 = SkillsFactory.createSkills(3,2)
        skills1.each {
            it.pointIncrement = 200
            it.selfReportingType = SkillDef.SelfReportingType.Approval
        }

        skillsService.createProject(proj1)
        skillsService.createSubject(subj1)
        skillsService.createSkills(skills1)

        5.times {
            Date date = new Date() - it
            def res = skillsService.addSkill([projectId: proj.projectId, skillId: skills[it].skillId], "user${it}", date, "Please approve this ${it}!")
            assert res.body.explanation == "Skill was submitted for approval"
            def res1 = skillsService.addSkill([projectId: proj.projectId, skillId: skills[it].skillId], "user${it+1}", date, "Please approve this ${it}!")
            assert res1.body.explanation == "Skill was submitted for approval"
        }

        3.times {
            Date date = new Date() - it
            def res = skillsService.addSkill([projectId: proj1.projectId, skillId: skills1[it].skillId], "user${it}", date, "Other reason ${it}!")
            assert res.body.explanation == "Skill was submitted for approval"
        }

        Closure<List<String>> getIds = { approvals->
            return approvals.collect {
                SkillDef skillDef = skillDefRepo.findById(it.skillRefId).get()
                assert skillDef
                return "${skillDef.projectId}-${skillDef.skillId}_${it.userId}"
            }.sort()
        }

        when:
        List<String> approvalBefore = getIds(skillApprovalRepo.findAll())
        List<String> performedBefore = userPerformedSkillRepo.findAll().collect { it.id }

        skillsService.saveSkillVideoAttributes(proj.projectId, skills[1].skillId, [
                videoUrl: "http://some.url",
                transcript: "transcript",
                captions: "captions",
        ])

        skills[1].selfReportingType = SkillDef.SelfReportingType.Video
        skillsService.createSkills([skills[1]])
        List<String> approvalAfter1Delete = getIds(skillApprovalRepo.findAll())
        List<String> performedAfter = userPerformedSkillRepo.findAll().collect { it.id }

        then:
        approvalBefore == [
                "TestProject1-skill1_user0",
                "TestProject1-skill1_user1",
                "TestProject1-skill2_user1",
                "TestProject1-skill2_user2",
                "TestProject1-skill3_user2",
                "TestProject1-skill3_user3",
                "TestProject1-skill4_user3",
                "TestProject1-skill4_user4",
                "TestProject1-skill5_user4",
                "TestProject1-skill5_user5",

                "TestProject2-skill1_user0",
                "TestProject2-skill2_user1",
                "TestProject2-skill3_user2"]

        approvalAfter1Delete == [
                "TestProject1-skill1_user0",
                "TestProject1-skill1_user1",
                "TestProject1-skill3_user2",
                "TestProject1-skill3_user3",
                "TestProject1-skill4_user3",
                "TestProject1-skill4_user4",
                "TestProject1-skill5_user4",
                "TestProject1-skill5_user5",

                "TestProject2-skill1_user0",
                "TestProject2-skill2_user1",
                "TestProject2-skill3_user2"]

        !performedBefore
        !performedAfter
    }

    void "approver information included on approvals"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(1,)
        skills.each {
            it.pointIncrement = 200
            it.selfReportingType = SkillDef.SelfReportingType.Approval
        }

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        List<String> users = getRandomUsers(1)

        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], users[0], new Date(), "Please approve this 1 ")
        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], users[0], new Date() - 10, "Please approve this 2")

        when:
        def summaries = skillsService.getSubjectSummaryForUser(users[0], proj.projectId, subj.subjectId)
        def approvalsEndpointRes = skillsService.getApprovals(proj.projectId, 20, 1, 'requestedOn', false)
        List<Integer> ids = approvalsEndpointRes.data.collect { it.id }
        skillsService.approve(proj.projectId, ids)

        def approvedSummaries = skillsService.getSubjectSummaryForUser(users[0], proj.projectId, subj.subjectId)

        then:
        summaries.skills[0].selfReporting.approvedBy == ''
        summaries.skills[0].selfReporting.approved == false
        approvedSummaries.skills[0].selfReporting.approved == true
        approvedSummaries.skills[0].selfReporting.approvedBy == 'skills@skills.org for display'
    }

    void "approver information not included on rejections"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(1,)
        skills.each {
            it.pointIncrement = 200
            it.selfReportingType = SkillDef.SelfReportingType.Approval
        }

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        List<String> users = getRandomUsers(1)

        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], users[0], new Date(), "Please approve this 1 ")

        when:
        def summaries = skillsService.getSubjectSummaryForUser(users[0], proj.projectId, subj.subjectId)
        def approvalsEndpointRes = skillsService.getApprovals(proj.projectId, 20, 1, 'requestedOn', false)
        List<Integer> ids = approvalsEndpointRes.data.collect { it.id }
        skillsService.rejectSkillApprovals(proj.projectId, ids)

        def approvedSummaries = skillsService.getSubjectSummaryForUser(users[0], proj.projectId, subj.subjectId)

        then:
        summaries.skills[0].selfReporting.approvedBy == ''
        summaries.skills[0].selfReporting.approved == false
        approvedSummaries.skills[0].selfReporting.approved == false
        approvedSummaries.skills[0].selfReporting.approvedBy == ''
    }

    void "approver information not included if skill is not complete"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(1,)
        skills.each {
            it.pointIncrement = 200
            it.numPerformToCompletion = 2
            it.selfReportingType = SkillDef.SelfReportingType.Approval
        }

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        List<String> users = getRandomUsers(1)

        skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], users[0], new Date(), "Please approve this 1 ")

        when:
        def approvalsEndpointRes = skillsService.getApprovals(proj.projectId, 20, 1, 'requestedOn', false)
        List<Integer> ids = approvalsEndpointRes.data.collect { it.id }
        skillsService.approve(proj.projectId, ids)

        def approvedSummaries = skillsService.getSubjectSummaryForUser(users[0], proj.projectId, subj.subjectId)

        then:
        approvedSummaries.skills[0].selfReporting.approved == true
        approvedSummaries.skills[0].selfReporting.approvedBy == ''
    }

    void "getApprovals filtering by user"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(1,)
        skills[0].pointIncrement = 200
        skills[0].numPerformToCompletion = 200
        skills[0].selfReportingType = SkillDef.SelfReportingType.Approval

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        List<Date> dates = []
        List<String> users = getRandomUsers(30)
        List<String> userIds = []
        30.times {
            Date date = new Date() - it
            dates << date
            def res = skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], users[it], date, "Please approve this ${it}!")
            assert res.body.explanation == "Skill was submitted for approval"
            userIds.push(getUserIdForDisplay(users[it]))
        }

        def userIdForDisplay = getUserIdForDisplay(users[1])

        when:
        def tableResult = skillsService.getApprovals(proj.projectId, 5, 1, 'requestedOn', false)
        def tableResultFiltered = skillsService.getApprovals(proj.projectId, 5, 1, 'requestedOn', false, userIdForDisplay)
        def filteredUsers = userIds.findAll{ it.contains(userIdForDisplay) }

        then:
        tableResult.count == 30
        tableResult.data.collect{ it.userId } == users[0..4]

        tableResultFiltered.count == filteredUsers.size()
        tableResultFiltered.data.collect{ it.userIdForDisplay } == filteredUsers.sort()

    }

    @IgnoreIf({env["SPRING_PROFILES_ACTIVE"] == "pki" })
    void "getApprovals filters by userIdForDisplay"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(1,)
        skills[0].pointIncrement = 200
        skills[0].numPerformToCompletion = 200
        skills[0].selfReportingType = SkillDef.SelfReportingType.Approval

        SkillsService createAcctService = createService()
        createAcctService.createUser([firstName: "Steve", lastName: "Johnson", email: "jdoe@email.foo", password: "password"])
        createAcctService.createUser([firstName: "Jeff", lastName: "Roberts", email: "jadoe@email.foo", password: "password"])
        createAcctService.createUser([firstName: "Larry", lastName: "Cheese", email: "fbar@email.foo", password: "password"])

        def user1 = userAttrsRepo.findByUserIdIgnoreCase("jdoe@email.foo")
        user1.userIdForDisplay = "Steve Johnson"
        userAttrsRepo.save(user1)

        def user2 = userAttrsRepo.findByUserIdIgnoreCase("jadoe@email.foo")
        user2.userIdForDisplay = "Bill Jefferson"
        userAttrsRepo.save(user2)

        def user3 = userAttrsRepo.findByUserIdIgnoreCase("fbar@email.foo")
        user3.userIdForDisplay = "Larry Hill"
        userAttrsRepo.save(user3)

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        Date date = new Date()
        def res = skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], "jdoe@email.foo", date, "Please approve this!")
        assert res.body.explanation == "Skill was submitted for approval"
        def res2 = skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], "jadoe@email.foo", date, "Please approve this!")
        assert res2.body.explanation == "Skill was submitted for approval"
        def res3 = skillsService.addSkill([projectId: proj.projectId, skillId: skills[0].skillId], "fbar@email.foo", date, "Please approve this!")
        assert res3.body.explanation == "Skill was submitted for approval"

        when:
        def tableResult = skillsService.getApprovals(proj.projectId, 5, 1, 'requestedOn', false)
        def tableResultFiltered = skillsService.getApprovals(proj.projectId, 5, 1, 'requestedOn', false, user1.userIdForDisplay)

        then:
        tableResult.count == 3
        tableResult.data.collect{ it.userId }.sort() == [ "fbar@email.foo", "jadoe@email.foo", "jdoe@email.foo" ]
        tableResult.data.collect{ it.userIdForDisplay }.sort() == [ "Bill Jefferson", "Larry Hill", "Steve Johnson" ]

        tableResultFiltered.count == 1
        tableResultFiltered.data.collect{ it.userId } == [ "jdoe@email.foo" ]
        tableResultFiltered.data.collect{ it.userIdForDisplay } == [ "Steve Johnson" ]

    }


    void "getApprovals filtering by skill name"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        def skills = SkillsFactory.createSkills(5,)
        skills.each { skill ->
            skill.pointIncrement = 200
            skill.numPerformToCompletion = 200
            skill.selfReportingType = SkillDef.SelfReportingType.Approval
        }

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        List<Date> dates = []
        List<String> users = getRandomUsers(10)
        5.times {
            Date date = new Date() - it
            dates << date
            def res = skillsService.addSkill([projectId: proj.projectId, skillId: skills[it].skillId], users[it], date, "Please approve this ${it}!")
            assert res.body.explanation == "Skill was submitted for approval"
        }

        def skillToFilter = skills[0].name

        when:
        def tableResult = skillsService.getApprovals(proj.projectId, 5, 1, 'requestedOn', false)
        def tableResultFiltered = skillsService.getApprovals(proj.projectId, 5, 1, 'requestedOn', false, '', skillToFilter)

        then:
        tableResult.count == 5
        tableResult.data.collect{ it.userId } == users[0..4]

        tableResultFiltered.count == 1
        tableResultFiltered.data.collect{ it.skillName } == [ skillToFilter ]

    }

    def "approvals endpoints: not allowed to request 0 page"() {
        def proj = SkillsFactory.createProject()
        skillsService.createProject(proj)

        when:
        skillsService.getApprovals(proj.projectId, 10, 0, 'requestedOn', false)

        then:
        SkillsClientException ske = thrown(SkillsClientException)
        ske.httpStatus == HttpStatus.BAD_REQUEST
        ske.resBody.contains('"errorCode":"BadParam"')
        ske.resBody.contains('Page must be 1 or greater (pages are 1-based), provided=[0]')

        when:
        skillsService.getApprovalsHistory(proj.projectId, 10, 0, 'requestedOn', false)

        then:
        SkillsClientException historyEx = thrown(SkillsClientException)
        historyEx.httpStatus == HttpStatus.BAD_REQUEST
        historyEx.resBody.contains('"errorCode":"BadParam"')
        historyEx.resBody.contains('Page must be 1 or greater (pages are 1-based), provided=[0]')
    }

    def "approvals endpoints: limit must be between 1 and 200 - limit: #limit"() {
        def proj = SkillsFactory.createProject()
        skillsService.createProject(proj)

        when:
        skillsService.getApprovals(proj.projectId, limit, 1, 'requestedOn', false)

        then:
        SkillsClientException ske = thrown(SkillsClientException)
        ske.httpStatus == HttpStatus.BAD_REQUEST
        ske.resBody.contains('"errorCode":"BadParam"')
        ske.resBody.contains(expectedMsg)

        when:
        skillsService.getApprovalsHistory(proj.projectId, limit, 1, 'requestedOn', false)

        then:
        SkillsClientException historyEx = thrown(SkillsClientException)
        historyEx.httpStatus == HttpStatus.BAD_REQUEST
        historyEx.resBody.contains('"errorCode":"BadParam"')
        historyEx.resBody.contains(expectedMsg)

        where:
        limit | expectedMsg
        0     | "Limit must be greater than 0, provided=[0]"
        201   | "Cannot ask for more than 200 items, provided=[201]"
    }
}
