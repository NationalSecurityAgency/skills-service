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

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import skills.intTests.utils.SkillsClientException
import skills.intTests.utils.SkillsService
import skills.storage.model.SkillApproval
import skills.storage.model.SkillDef
import skills.storage.repos.SkillApprovalRepo
import skills.storage.repos.SkillDefRepo
import skills.storage.repos.UserPerformedSkillRepo
import spock.lang.IgnoreIf

import java.time.Instant

import static skills.intTests.utils.SkillsFactory.*

class CatalogSkillSelfReportingSpecs extends CatalogIntSpec {

    @Autowired
    SkillApprovalRepo skillApprovalRepo

    @Autowired
    SkillDefRepo skillDefRepo

    @Autowired
    UserPerformedSkillRepo performedSkillRepo

    def "report skill event on imported skill not allowed if not self-report"() {
        def project1 = createProject(1)
        def project2 = createProject(2)
        def project3 = createProject(3)

        def p1subj1 = createSubject(1, 1)
        def p2subj1 = createSubject(2, 1)
        def p3subj1 = createSubject(3, 1)
        def skill = createSkill(1, 1, 1, 0, 1, 0, 250)
        def skill2 = createSkill(1, 1, 2, 0, 1, 0, 250)
        def skill3 = createSkill(1, 1, 3, 0, 1, 0, 250)

        skillsService.createProject(project1)
        skillsService.createProject(project2)
        skillsService.createProject(project3)
        skillsService.createSubject(p1subj1)
        skillsService.createSubject(p2subj1)
        skillsService.createSubject(p3subj1)

        skillsService.createSkill(skill)
        skillsService.createSkill(skill2)
        skillsService.createSkill(skill3)
        skillsService.exportSkillToCatalog(project1.projectId, skill.skillId)
        skillsService.exportSkillToCatalog(project1.projectId, skill2.skillId)
        skillsService.exportSkillToCatalog(project1.projectId, skill3.skillId)

        skillsService.importSkillFromCatalogAndFinalize(project2.projectId, p2subj1.subjectId, project1.projectId, skill.skillId)
        skillsService.importSkillFromCatalogAndFinalize(project3.projectId, p3subj1.subjectId, project1.projectId, skill.skillId)

        when:
        def user = getRandomUsers(1)[0]
        skillsService.addSkill([projectId: project3.projectId, skillId: skill.skillId], user)

        then:
        def e = thrown(Exception)
        e.getMessage().contains("explanation:Skills imported from the catalog can only be reported if the original skill is configured for Self Reporting")
    }


    def "report skill event on original exported skill when original project has insufficient points"() {
        def project1 = createProject(1)
        def project2 = createProject(2)
        def project3 = createProject(3)

        def p1subj1 = createSubject(1, 1)
        def p2subj1 = createSubject(2, 1)
        def p3subj1 = createSubject(3, 1)
        def skill = createSkill(1, 1, 1, 0, 1, 0, 100)
        def skill2 = createSkill(1, 1, 2, 0, 1, 0, 100)
        def skill3 = createSkill(1, 1, 3, 0, 1, 0, 100)

        def p2native = createSkill(2, 1, 3, 0, 1, 0, 100)

        skillsService.createProject(project1)
        skillsService.createProject(project2)
        skillsService.createProject(project3)
        skillsService.createSubject(p1subj1)
        skillsService.createSubject(p2subj1)
        skillsService.createSubject(p3subj1)

        skillsService.createSkill(skill)
        skillsService.createSkill(skill2)
        skillsService.createSkill(skill3)
        skillsService.createSkill(p2native)
        skillsService.exportSkillToCatalog(project1.projectId, skill.skillId)
        skillsService.exportSkillToCatalog(project1.projectId, skill2.skillId)
        skillsService.exportSkillToCatalog(project1.projectId, skill3.skillId)

        skill.pointIncrement = 10
        skill2.pointIncrement = 10
        skill3.pointIncrement = 10
        skillsService.createSkill(skill)
        skillsService.createSkill(skill2)
        skillsService.createSkill(skill3)

        skillsService.importSkillFromCatalogAndFinalize(project2.projectId, p2subj1.subjectId, project1.projectId, skill.skillId)

        when:
        def user = getRandomUsers(1)[0]
        def res = skillsService.addSkill([projectId: project1.projectId, skillId: skill.skillId], user)

        then:
        def exc = thrown(Exception)
        exc.getMessage().contains("explanation:Insufficient project points, skill achievement is disallowed")
        exc.getMessage().contains("errorCode:InsufficientProjectPoints")
        skillsService.getUserStats(project2.projectId, user).userTotalPoints == 0
    }


    @IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
    def "a project token can claim imported Honor System credit without an invitation to the source project"() {
        List<SkillsService> users = getRandomUserServices(3)
        SkillsService sourceAdmin = users[0]
        SkillsService importingAdmin = users[1]
        SkillsService learner = users[2]
        Map sourceProject = createProject(1)
        Map importingProject = createProject(2)
        Map importingSubject = createSubject(2, 1)
        Map sourceSkill = createSkill(1, 1, 1, 0, 1, 0, 200) + [selfReportingType: SkillDef.SelfReportingType.HonorSystem]
        sourceAdmin.createProjectAndSubjectAndSkills(sourceProject, createSubject(1, 1), [sourceSkill])
        importingAdmin.createProjectAndSubjectAndSkills(importingProject, importingSubject, [createSkill(2, 1, 2, 0, 1, 0, 100)])
        sourceAdmin.exportSkillToCatalog(sourceProject.projectId, sourceSkill.skillId)
        importingAdmin.importSkillFromCatalogAndFinalize(importingProject.projectId, importingSubject.subjectId, sourceProject.projectId, sourceSkill.skillId)
        sourceAdmin.configuredProjectAsInviteOnly(sourceProject.projectId)
        assert sourceAdmin.canAccessProject(sourceProject.projectId, learner.userName) == false
        participateInProject(importingProject.projectId, [learner.userName])
        importingAdmin.setProxyCredentials(importingProject.projectId, importingAdmin.getClientSecret(importingProject.projectId))

        when:
        Map claim = importingAdmin.addSkillAsProxy([projectId: importingProject.projectId, skillId: sourceSkill.skillId], learner.userName).body
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        then:
        claim.skillApplied
        claim.pointsEarned == 200
        sourceAdmin.getUserStats(sourceProject.projectId, learner.userName).userTotalPoints == 200
        learner.getSingleSkillSummaryForCurrentUser(importingProject.projectId, sourceSkill.skillId).points == 200
        sourceAdmin.canAccessProject(sourceProject.projectId, learner.userName) == false
    }

    def "#reportType reporting an imported Honor System skill for another learner requires native project admin access (invite only: #inviteOnly)"() {
        List<String> users = getRandomUsers(3)
        SkillsService sourceAdmin = createService(users[0])
        SkillsService importingAdmin = createService(users[1])
        SkillsService learner = createService(users[2])

        Map sourceProject = createProject(1)
        Map importingProject = createProject(2)
        Map importingSubject = createSubject(2, 1)
        Map sourceSkill = createSkill(1, 1, 1, 0, 1, 0, 200) + [selfReportingType: SkillDef.SelfReportingType.HonorSystem]
        sourceAdmin.createProjectAndSubjectAndSkills(sourceProject, createSubject(1, 1), [sourceSkill])
        importingAdmin.createProjectAndSubjectAndSkills(importingProject, importingSubject, [createSkill(2, 1, 2, 0, 1, 0, 100)])
        sourceAdmin.exportSkillToCatalog(sourceProject.projectId, sourceSkill.skillId)
        importingAdmin.importSkillFromCatalogAndFinalize(importingProject.projectId, importingSubject.subjectId, sourceProject.projectId, sourceSkill.skillId)
        if (inviteOnly) {
            sourceAdmin.configuredProjectAsInviteOnly(sourceProject.projectId)
        }

        Map importedSkill = [projectId: importingProject.projectId, skillId: sourceSkill.skillId]
        boolean bulk = reportType == 'bulk'

        when:
        if (bulk) {
            importingAdmin.bulkAddSkill(importedSkill, [importingAdmin.userName, learner.userName], new Date())
        } else {
            importingAdmin.addSkill(importedSkill, learner.userName)
        }

        then:
        SkillsClientException denied = thrown()
        denied.httpStatus == HttpStatus.FORBIDDEN
        sourceAdmin.getUserStats(sourceProject.projectId, learner.userName).userTotalPoints == 0
        sourceAdmin.getUserStats(sourceProject.projectId, importingAdmin.userName).userTotalPoints == 0
        inviteOnly || learner.getSingleSkillSummaryForCurrentUser(sourceProject.projectId, sourceSkill.skillId).points == 0

        when:
        sourceAdmin.addProjectAdmin(sourceProject.projectId, importingAdmin.userName)
        Map result = bulk ? importingAdmin.bulkAddSkill(importedSkill, [learner.userName], new Date()).body :
                importingAdmin.addSkill(importedSkill, learner.userName).body

        then:
        bulk ? (result.userIdsAppliedCount == 1 && result.userIdsErrored == []) : result.skillApplied
        sourceAdmin.getUserStats(sourceProject.projectId, learner.userName).userTotalPoints == 200
        inviteOnly || learner.getSingleSkillSummaryForCurrentUser(sourceProject.projectId, sourceSkill.skillId).points == 200

        where:
        [reportType, inviteOnly] << [['bulk', 'single'], [false, true]].combinations()
    }

    def "updating my performance date on an imported Honor System skill requires native project admin access (reused: #reused)"() {
        List<String> users = getRandomUsers(2)
        SkillsService sourceAdmin = createService(users[0])
        SkillsService importingAdmin = createService(users[1])

        Map sourceProject = createProject(1)
        Map importingProject = createProject(2)
        Map importingSubject = createSubject(2, 1)
        Map sourceSkill = createSkill(1, 1, 1, 0, 1, 0, 200) + [selfReportingType: SkillDef.SelfReportingType.HonorSystem]
        sourceAdmin.createProjectAndSubjectAndSkills(sourceProject, createSubject(1, 1), [sourceSkill])
        importingAdmin.createProjectAndSubjectAndSkills(importingProject, importingSubject, [createSkill(2, 1, 2, 0, 1, 0, 100)])
        sourceAdmin.exportSkillToCatalog(sourceProject.projectId, sourceSkill.skillId)
        importingAdmin.importSkillFromCatalogAndFinalize(importingProject.projectId, importingSubject.subjectId, sourceProject.projectId, sourceSkill.skillId)

        String reportingSkillId = sourceSkill.skillId
        String reportingSubjectId = importingSubject.subjectId
        if (reused) {
            Map reuseSubject = createSubject(2, 2)
            importingAdmin.createSubject(reuseSubject)
            importingAdmin.reuseSkillInAnotherSubject(importingProject.projectId, sourceSkill.skillId, reuseSubject.subjectId)
            reportingSkillId = importingAdmin.getReusedSkills(importingProject.projectId, reuseSubject.subjectId).first().skillId
            reportingSubjectId = reuseSubject.subjectId
        }
        participateInProject(importingProject.projectId, [importingAdmin.userName])

        Map requestedSkill = [projectId: importingProject.projectId, skillId: reportingSkillId]
        List<String> self = [importingAdmin.userName]
        Date initialDate = new Date() - 2
        Date updatedDate = initialDate + 1
        assert importingAdmin.bulkAddSkill(requestedSkill, self, initialDate).body.userIdsAppliedCount == 1

        when:
        importingAdmin.bulkAddSkill(requestedSkill, self, updatedDate, true)

        then:
        SkillsClientException denied = thrown()
        denied.httpStatus == HttpStatus.FORBIDDEN
        Map unchanged = sourceAdmin.getPerformedSkills(importingAdmin.userName, sourceProject.projectId)
        unchanged.totalCount == 1
        Instant.parse(unchanged.data.first().performedOn) == initialDate.toInstant()

        when:
        sourceAdmin.addProjectAdmin(sourceProject.projectId, importingAdmin.userName)
        Map result = importingAdmin.bulkAddSkill(requestedSkill, self, updatedDate, true).body
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        Map summary = importingAdmin.getSingleSkillSummaryForCurrentUser(importingProject.projectId, reportingSkillId)
        Map subjectSkill = importingAdmin.getSubjectSummaryForCurrentUser(importingProject.projectId, reportingSubjectId).skills.find {
            it.skillId == reportingSkillId
        }

        then:
        result.userIdsAppliedCount == 1
        result.userIdsErrored == []
        Map updated = sourceAdmin.getPerformedSkills(importingAdmin.userName, sourceProject.projectId)
        updated.totalCount == 1
        Instant.parse(updated.data.first().performedOn) == updatedDate.toInstant()
        importingAdmin.getSingleSkillSummaryForCurrentUser(sourceProject.projectId, sourceSkill.skillId).points == 200
        Instant.parse(summary.achievedOn) == initialDate.toInstant()
        Instant.parse(summary.mostRecentlyPerformedOn) == updatedDate.toInstant()
        Instant.parse(subjectSkill.achievedOn) == initialDate.toInstant()
        Instant.parse(subjectSkill.mostRecentlyPerformedOn) == updatedDate.toInstant()

        where:
        reused << [false, true]
    }

    def "#reportType reporting a reused catalog Honor System skill for another learner requires native project admin access"() {
        List<String> users = getRandomUsers(3)
        SkillsService sourceAdmin = createService(users[0])
        SkillsService importingAdmin = createService(users[1])
        SkillsService learner = createService(users[2])

        Map sourceProject = createProject(1)
        Map importingProject = createProject(2)
        Map importingSubject = createSubject(2, 1)
        Map reuseSubject = createSubject(2, 2)
        Map sourceSkill = createSkill(1, 1, 1, 0, 1, 0, 200) + [selfReportingType: SkillDef.SelfReportingType.HonorSystem]
        sourceAdmin.createProjectAndSubjectAndSkills(sourceProject, createSubject(1, 1), [sourceSkill])
        importingAdmin.createProjectAndSubjectAndSkills(importingProject, importingSubject, [createSkill(2, 1, 2, 0, 1, 0, 100)])
        sourceAdmin.exportSkillToCatalog(sourceProject.projectId, sourceSkill.skillId)
        importingAdmin.importSkillFromCatalogAndFinalize(importingProject.projectId, importingSubject.subjectId, sourceProject.projectId, sourceSkill.skillId)
        importingAdmin.createSubject(reuseSubject)
        importingAdmin.reuseSkillInAnotherSubject(importingProject.projectId, sourceSkill.skillId, reuseSubject.subjectId)
        participateInProject(importingProject.projectId, [importingAdmin.userName, learner.userName])

        String reusedSkillId = importingAdmin.getReusedSkills(importingProject.projectId, reuseSubject.subjectId).first().skillId
        Map reusedSkill = [projectId: importingProject.projectId, skillId: reusedSkillId]
        Integer importedSkillRefId = skillDefRepo.findByProjectIdAndSkillId(importingProject.projectId, sourceSkill.skillId).id
        boolean bulk = reportType == 'bulk'

        when:
        if (bulk) {
            importingAdmin.bulkAddSkill(reusedSkill, [importingAdmin.userName, learner.userName], new Date())
        } else {
            importingAdmin.addSkill(reusedSkill, learner.userName)
        }

        then:
        SkillsClientException denied = thrown()
        denied.httpStatus == HttpStatus.FORBIDDEN
        sourceAdmin.getUserStats(sourceProject.projectId, importingAdmin.userName).userTotalPoints == 0
        sourceAdmin.getUserStats(sourceProject.projectId, learner.userName).userTotalPoints == 0
        importingAdmin.getSkillsSummaryForCurrentUser(importingProject.projectId).points == 0
        learner.getSkillsSummaryForCurrentUser(importingProject.projectId).points == 0

        when:
        Map selfReport = bulk ? importingAdmin.bulkAddSkill(reusedSkill, [importingAdmin.userName], new Date()).body :
                importingAdmin.addSkill(reusedSkill).body

        then:
        bulk ? (selfReport.userIdsAppliedCount == 1 && selfReport.userIdsErrored == []) : selfReport.skillApplied
        importingAdmin.getSingleSkillSummaryForCurrentUser(sourceProject.projectId, sourceSkill.skillId).points == 200
        performedSkillRepo.findAllBySkillRefIdAndUserId(importedSkillRefId, importingAdmin.userName).isEmpty()

        when:
        sourceAdmin.addProjectAdmin(sourceProject.projectId, importingAdmin.userName)
        Map result = bulk ? importingAdmin.bulkAddSkill(reusedSkill, [learner.userName], new Date()).body :
                importingAdmin.addSkill(reusedSkill, learner.userName).body
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        then:
        bulk ? (result.userIdsAppliedCount == 1 && result.userIdsErrored == []) : result.skillApplied
        learner.getSingleSkillSummaryForCurrentUser(sourceProject.projectId, sourceSkill.skillId).points == 200
        Map summary = learner.getSkillsSummaryForCurrentUser(importingProject.projectId)
        summary.subjects.find { Map subject -> subject.subjectId == importingSubject.subjectId }.points == 200
        summary.subjects.find { Map subject -> subject.subjectId == reuseSubject.subjectId }.points == 200
        performedSkillRepo.findAllBySkillRefIdAndUserId(importedSkillRefId, learner.userName).isEmpty()

        where:
        reportType << ['single', 'bulk']
    }

    def "#reportType reporting a reused catalog Approval skill for another learner requires native project admin access"() {
        List<String> users = getRandomUsers(3)
        SkillsService sourceAdmin = createService(users[0])
        SkillsService importingAdmin = createService(users[1])
        SkillsService learner = createService(users[2])

        Map sourceProject = createProject(1)
        Map importingProject = createProject(2)
        Map importingSubject = createSubject(2, 1)
        Map reuseSubject = createSubject(2, 2)
        Map sourceSkill = createSkill(1, 1, 1, 0, 1, 0, 200) + [selfReportingType: SkillDef.SelfReportingType.Approval]
        sourceAdmin.createProjectAndSubjectAndSkills(sourceProject, createSubject(1, 1), [sourceSkill])
        importingAdmin.createProjectAndSubjectAndSkills(importingProject, importingSubject, [createSkill(2, 1, 2, 0, 1, 0, 100)])
        sourceAdmin.exportSkillToCatalog(sourceProject.projectId, sourceSkill.skillId)
        importingAdmin.importSkillFromCatalogAndFinalize(importingProject.projectId, importingSubject.subjectId, sourceProject.projectId, sourceSkill.skillId)
        importingAdmin.createSubject(reuseSubject)
        importingAdmin.reuseSkillInAnotherSubject(importingProject.projectId, sourceSkill.skillId, reuseSubject.subjectId)

        String reusedSkillId = importingAdmin.getReusedSkills(importingProject.projectId, reuseSubject.subjectId).first().skillId
        Map reusedSkill = [projectId: importingProject.projectId, skillId: reusedSkillId]
        boolean bulk = reportType == 'bulk'

        when:
        if (bulk) {
            importingAdmin.bulkAddSkill(reusedSkill, [importingAdmin.userName, learner.userName], new Date())
        } else {
            importingAdmin.addSkill(reusedSkill, learner.userName)
        }

        then:
        SkillsClientException denied = thrown()
        denied.httpStatus == HttpStatus.FORBIDDEN
        sourceAdmin.getApprovals(sourceProject.projectId, 5, 1, 'requestedOn', false).totalCount == 0

        when:
        if (bulk) {
            importingAdmin.bulkAddSkill(reusedSkill, [importingAdmin.userName], new Date())
        } else {
            importingAdmin.addSkill(reusedSkill)
        }

        then:
        Map selfApprovals = sourceAdmin.getApprovals(sourceProject.projectId, 5, 1, 'requestedOn', false)
        selfApprovals.data*.userId == [importingAdmin.userName]
        selfApprovals.data*.skillId == [sourceSkill.skillId]

        when:
        sourceAdmin.addProjectAdmin(sourceProject.projectId, importingAdmin.userName)
        if (bulk) {
            importingAdmin.bulkAddSkill(reusedSkill, [learner.userName], new Date())
        } else {
            importingAdmin.addSkill(reusedSkill, learner.userName)
        }

        then:
        Map approvals = sourceAdmin.getApprovals(sourceProject.projectId, 5, 1, 'requestedOn', false)
        approvals.totalCount == 2
        (approvals.data*.userId as Set) == ([importingAdmin.userName, learner.userName] as Set)
        approvals.data*.skillId == [sourceSkill.skillId, sourceSkill.skillId]
        importingAdmin.getApprovals(importingProject.projectId, 5, 1, 'requestedOn', false).totalCount == 0

        where:
        reportType << ['single', 'bulk']
    }


    def "bulk reporting a catalog import preserves #errorCode from the source skill (reused: #reused)"() {
        Map sourceProject = createProject(1)
        Map sourceSubject = createSubject(1, 1)
        Map importProject = createProject(2)
        Map importSubject = createSubject(2, 1)
        Map source = createSkill(1, 1, 1, 0, 1, 0, 200) + [selfReportingType: SkillDef.SelfReportingType.HonorSystem]
        skillsService.createProjectAndSubjectAndSkills(sourceProject, sourceSubject, [source])
        skillsService.createProjectAndSubjectAndSkills(importProject, importSubject, [createSkill(2, 1, 2, 0, 1, 0, 100)])
        skillsService.exportSkillToCatalog(sourceProject.projectId, source.skillId)
        skillsService.importSkillFromCatalogAndFinalize(importProject.projectId, importSubject.subjectId, sourceProject.projectId, source.skillId)
        String reportingSkillId = source.skillId
        if (reused) {
            Map reuseSubject = createSubject(2, 2)
            skillsService.createSubject(reuseSubject)
            skillsService.reuseSkillInAnotherSubject(importProject.projectId, source.skillId, reuseSubject.subjectId)
            reportingSkillId = skillsService.getReusedSkills(importProject.projectId, reuseSubject.subjectId).first().skillId
        }
        if (hasOtherSubject) {
            skillsService.createSubject(createSubject(1, 2))
            skillsService.createSkill(createSkill(1, 2, 2, 0, 1, 0, 100))
        }
        skillsService.createSkill(source + [pointIncrement: 10])
        List<String> users = getRandomUsers(2)

        when:
        skillsService.bulkAddSkill([projectId: importProject.projectId, skillId: reportingSkillId], users, new Date())

        then:
        SkillsClientException exception = thrown(SkillsClientException)
        exception.message.contains("errorCode:${errorCode}")
        exception.message.contains("projectId:${sourceProject.projectId}")
        exception.message.contains('success:false')
        !hasOtherSubject || exception.message.contains("skillId:${sourceSubject.subjectId}")

        where:
        reused | hasOtherSubject | errorCode
        false  | false           | 'InsufficientProjectPoints'
        false  | true            | 'InsufficientSubjectPoints'
        true   | false           | 'InsufficientProjectPoints'
        true   | true            | 'InsufficientSubjectPoints'
    }

    def "validate an imported skill's justification and prefix with the source rules"() {
        List<SkillsService> users = getRandomUserServices(3)
        SkillsService sourceAdmin = users[0]
        SkillsService importingAdmin = users[1]
        SkillsService learner = users[2]
        SkillsService root = createRootSkillService()
        root.saveUserTag(importingAdmin.userName, 'dragons', ['DivineDragon'])
        root.saveUserTag(learner.userName, 'dragons', ['DivineDragon'])

        Map sourceProject = createProject(1)
        Map sourceSkill = createSkill(1, 1, 1, 0, 1, 0, 200) + [selfReportingType: SkillDef.SelfReportingType.Approval]
        sourceAdmin.createProjectAndSubjectAndSkills(sourceProject, createSubject(1, 1), [sourceSkill])
        sourceAdmin.exportSkillToCatalog(sourceProject.projectId, sourceSkill.skillId)

        Map importingProject = createProject(2) + [enableProtectedUserCommunity: true]
        Map importingSubject = createSubject(2, 1)
        Map localSkill = createSkill(2, 1, 2, 0, 1, 0, 100) + [selfReportingType: SkillDef.SelfReportingType.Approval]
        importingAdmin.createProjectAndSubjectAndSkills(importingProject, importingSubject, [localSkill])
        importingAdmin.importSkillFromCatalogAndFinalize(importingProject.projectId, importingSubject.subjectId, sourceProject.projectId, sourceSkill.skillId)
        sourceAdmin.configuredProjectAsInviteOnly(sourceProject.projectId)
        assert !sourceAdmin.canAccessProject(sourceProject.projectId, learner.userName)

        String reportPath = "api/projects/${importingProject.projectId}/skills/${sourceSkill.skillId}"
        String validationPath = "${reportPath}/validation"
        String validJustification = 'Training completed with divinedragon'
        String mixedJustification = "jabberwocky\n\n${validJustification}"
        Map protectedAttachment = importingAdmin.uploadAttachment('protected.pdf', 'Protected project content', importingProject.projectId, localSkill.skillId)
        String justificationWithProtectedLink = "${validJustification}\n\n[protected.pdf](${protectedAttachment.href})"

        when:
        Map importedSkillSummary = learner.getSingleSkillSummaryForCurrentUser(importingProject.projectId, sourceSkill.skillId)
        List<Map> subjectSkills = learner.getSkillSummary(null, importingProject.projectId, importingSubject.subjectId).skills

        then:
        importedSkillSummary.selfReporting.approvalProjectId == sourceProject.projectId
        importedSkillSummary.selfReporting.justificationCommunityDescriptor == 'All Dragons'
        subjectSkills.find { it.skillId == sourceSkill.skillId }.selfReporting.approvalProjectId == sourceProject.projectId
        subjectSkills.find { it.skillId == localSkill.skillId }.selfReporting.approvalProjectId == importingProject.projectId
        subjectSkills.find { it.skillId == sourceSkill.skillId }.selfReporting.justificationCommunityDescriptor == 'All Dragons'
        subjectSkills.find { it.skillId == localSkill.skillId }.selfReporting.justificationCommunityDescriptor == 'Divine Dragon'

        when:
        ResponseEntity<String> invalid = learner.wsHelper.rawRequest(HttpMethod.POST, "${validationPath}/description", [value: 'jabberwocky'])
        ResponseEntity<String> valid = learner.wsHelper.rawRequest(HttpMethod.POST, "${validationPath}/description", [value: validJustification])
        ResponseEntity<String> protectedLink = learner.wsHelper.rawRequest(HttpMethod.POST, "${validationPath}/description",
                [value: justificationWithProtectedLink])
        ResponseEntity<String> prefixed = learner.wsHelper.rawRequest(HttpMethod.POST, "${validationPath}/addPrefixToInvalidParagraphs",
                [value: mixedJustification, prefix: '(A) '])

        then:
        invalid.statusCode == HttpStatus.OK
        !new JsonSlurper().parseText(invalid.body).valid
        valid.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(valid.body).valid
        protectedLink.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(protectedLink.body).msg == 'Attachment [protected.pdf] is not allowed to be copied'
        prefixed.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(prefixed.body).newDescription.trim() == "(A) jabberwocky\n\n${validJustification}"
        sourceAdmin.getApprovals(sourceProject.projectId, 5, 1, 'requestedOn', false).totalCount == 0

        when:
        ResponseEntity<String> submitted = learner.wsHelper.rawRequest(HttpMethod.POST, reportPath, [approvalRequestedMsg: validJustification])

        then:
        submitted.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(submitted.body).explanation == 'Skill was submitted for approval'
        sourceAdmin.getApprovals(sourceProject.projectId, 5, 1, 'requestedOn', false).data*.requestMsg == [validJustification]
    }

    def "catalog imports cannot upload attachments but can submit justifications with links (reused: #reused)"() {
        List<SkillsService> users = getRandomUserServices(3)
        SkillsService sourceAdmin = users[0]
        SkillsService importingAdmin = users[1]
        SkillsService learner = users[2]
        Map sourceProject = createProject(1)
        Map importingProject = createProject(2)
        Map importingSubject = createSubject(2, 1)
        Map sourceSkill = createSkill(1, 1, 1, 0, 1, 0, 200) + [selfReportingType: SkillDef.SelfReportingType.Approval]
        Map localSkill = createSkill(2, 1, 2, 0, 1, 0, 100) + [selfReportingType: SkillDef.SelfReportingType.Approval]
        sourceAdmin.createProjectAndSubjectAndSkills(sourceProject, createSubject(1, 1), [sourceSkill])
        importingAdmin.createProjectAndSubjectAndSkills(importingProject, importingSubject, [localSkill])
        sourceAdmin.exportSkillToCatalog(sourceProject.projectId, sourceSkill.skillId)
        importingAdmin.importSkillFromCatalogAndFinalize(importingProject.projectId, importingSubject.subjectId, sourceProject.projectId, sourceSkill.skillId)

        String reportingSkillId = sourceSkill.skillId
        if (reused) {
            Map reuseSubject = createSubject(2, 2)
            importingAdmin.createSubject(reuseSubject)
            importingAdmin.reuseSkillInAnotherSubject(importingProject.projectId, sourceSkill.skillId, reuseSubject.subjectId)
            reportingSkillId = importingAdmin.getReusedSkills(importingProject.projectId, reuseSubject.subjectId).first().skillId
        }
        sourceAdmin.configuredProjectAsInviteOnly(sourceProject.projectId)
        assert !sourceAdmin.canAccessProject(sourceProject.projectId, learner.userName)

        String filename = 'evidence.pdf'
        String contents = 'Training completion evidence'
        String reportPath = "api/projects/${importingProject.projectId}/skills/${reportingSkillId}"

        when:
        Map importUpload = learner.uploadApprovalAttachment(importingProject.projectId, reportingSkillId, filename, contents)
        Map localUpload = learner.uploadApprovalAttachment(importingProject.projectId, localSkill.skillId, filename, contents)

        then:
        !importUpload.success
        importUpload.errorCode == 'BadParam'
        importUpload.explanation.contains('Attachment uploads are not available for cross-project approval requests.')
        localUpload.success
        localUpload.projectId == importingProject.projectId
        localUpload.skillId == localSkill.skillId
        learner.getSingleSkillSummaryForCurrentUser(importingProject.projectId, reportingSkillId).selfReporting.approvalProjectId == sourceProject.projectId

        when:
        String justification = "Training completed using the [course material](https://example.com/course).\n\n[${filename}](${localUpload.href})"
        ResponseEntity<String> submitted = learner.wsHelper.rawRequest(HttpMethod.POST, reportPath, [approvalRequestedMsg: justification])

        then:
        submitted.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(submitted.body).explanation == 'Skill was submitted for approval'
        sourceAdmin.getApprovals(sourceProject.projectId, 5, 1, 'requestedOn', false).data*.requestMsg == [justification]

        where:
        reused << [false, true]
    }

    def "report self-report approval request on skill imported from catalog"() {
        def project1 = createProject(1)
        def project2 = createProject(2)
        def project3 = createProject(3)

        def p1subj1 = createSubject(1, 1)
        def p2subj1 = createSubject(2, 1)
        def p3subj1 = createSubject(3, 1)
        def skill = createSkill(1, 1, 1, 0, 1, 0, 10)
        def skill2 = createSkill(1, 1, 2, 0, 1, 0, 10)
        def skill3 = createSkill(1, 1, 3, 0, 1, 0, 10)

        skill.pointIncrement = 200
        skill.numPerformToCompletion = 1
        skill.selfReportingType = SkillDef.SelfReportingType.Approval

        skillsService.createProject(project1)
        skillsService.createProject(project2)
        skillsService.createProject(project3)
        skillsService.createSubject(p1subj1)
        skillsService.createSubject(p2subj1)
        skillsService.createSubject(p3subj1)

        skillsService.createSkill(skill)
        skillsService.createSkill(skill2)
        skillsService.createSkill(skill3)
        skillsService.exportSkillToCatalog(project1.projectId, skill.skillId)
        skillsService.exportSkillToCatalog(project1.projectId, skill2.skillId)
        skillsService.exportSkillToCatalog(project1.projectId, skill3.skillId)

        skillsService.importSkillFromCatalogAndFinalize(project2.projectId, p2subj1.subjectId, project1.projectId, skill.skillId)

        when:
        def user = getRandomUsers(1)[0]
        participateInProject(project2.projectId, [user])
        def res = skillsService.addSkill([projectId: project1.projectId, skillId: skill.skillId], user)
        assert res.body.explanation == "Skill was submitted for approval"

        def p1StatsPre = skillsService.getUserStats(project1.projectId, user)
        def p2StatsPre = skillsService.getUserStats(project2.projectId, user)

        def p1Approvals = skillsService.getApprovals(project1.projectId, 7, 1, 'requestedOn', false)
        def p2Approvals = skillsService.getApprovals(project2.projectId, 7, 1, 'requestedOn', false)

        skillsService.approve(project1.projectId, [p1Approvals.data[0].id])
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        def p1Stats = skillsService.getUserStats(project1.projectId, user)
        def p2Stats = skillsService.getUserStats(project2.projectId, user)

        then:
        p1StatsPre.numSkills == 0
        p1StatsPre.userTotalPoints == 0
        p2StatsPre.numSkills == 0
        p2StatsPre.userTotalPoints == 0
        p1Approvals.totalCount == 1
        p1Approvals.data.find { it.userId == user && it.projectId == project1.projectId && it.skillId == skill.skillId }
        p2Approvals.totalCount == 0
        p1Stats.numSkills == 1
        p1Stats.userTotalPoints == 200
        p2Stats.numSkills == 1
        p2Stats.userTotalPoints == 200
    }


    def "report self-report approval request on skill imported from catalog - skill already has pending approval request and then approved"() {
        def project1 = createProject(1)
        def p1subj1 = createSubject(1, 1)

        def project2 = createProject(2)
        def p2subj1 = createSubject(2, 1)

        def skill = createSkill(1, 1, 1, 0, 2, 0, 10)
        def skill2 = createSkill(1, 1, 2, 0, 2, 0, 10)
        def skill3 = createSkill(1, 1, 3, 0, 2, 0, 10)

        skill.pointIncrement = 200
        skill.selfReportingType = SkillDef.SelfReportingType.Approval
        skill2.selfReportingType = SkillDef.SelfReportingType.Approval
        skill3.selfReportingType = SkillDef.SelfReportingType.Approval

        skillsService.createProject(project1)
        skillsService.createProject(project2)
        skillsService.createSubject(p1subj1)
        skillsService.createSubject(p2subj1)

        skillsService.createSkill(skill)
        skillsService.createSkill(skill2)
        skillsService.createSkill(skill3)
        skillsService.exportSkillToCatalog(project1.projectId, skill.skillId)
        skillsService.exportSkillToCatalog(project1.projectId, skill2.skillId)
        skillsService.exportSkillToCatalog(project1.projectId, skill3.skillId)

        skillsService.importSkillFromCatalogAndFinalize(project2.projectId, p2subj1.subjectId, project1.projectId, skill.skillId)
        skillsService.importSkillFromCatalogAndFinalize(project2.projectId, p2subj1.subjectId, project1.projectId, skill2.skillId)
        skillsService.importSkillFromCatalogAndFinalize(project2.projectId, p2subj1.subjectId, project1.projectId, skill3.skillId)

        def user = getRandomUsers(1)[0]
        when:
        def res1 = skillsService.addSkill([projectId: project2.projectId, skillId: skill.skillId], user)
        List<SkillApproval> approvals1 = skillApprovalRepo.findAll()

        def res2 = skillsService.addSkill([projectId: project2.projectId, skillId: skill.skillId], user)

        List<SkillApproval> approvals2 = skillApprovalRepo.findAll()
        skillsService.approve(project1.projectId, approvals2.collect { it.id })

        def res3 = skillsService.addSkill([projectId: project2.projectId, skillId: skill.skillId], user)
        println JsonOutput.prettyPrint(JsonOutput.toJson(res3))

        List<SkillApproval> approvals3 = skillApprovalRepo.findAll()
        skillsService.approve(project1.projectId, approvals3.find { it.approverActionTakenOn == null }.collect { it.id })

        def res4 = skillsService.addSkill([projectId: project2.projectId, skillId: skill.skillId], user)
        List<SkillApproval> approvals4 = skillApprovalRepo.findAll()
        then:
        !res1.body.skillApplied
        res1.body.explanation == "Skill was submitted for approval"
        res1.body.pointsEarned == 0
        approvals1.size() == 1
        approvals1[0].projectId == project1.projectId
        skillDefRepo.findById(approvals1[0].skillRefId).get().skillId == skill.skillId
        !approvals1[0].approverActionTakenOn

        !res2.body.skillApplied
        res2.body.pointsEarned == 0
        res2.body.explanation == "This skill was already submitted for approval and is still pending approval"
        approvals2.size() == 1
        approvals2[0].projectId == project1.projectId
        skillDefRepo.findById(approvals2[0].skillRefId).get().skillId == skill.skillId
        !approvals2[0].approverActionTakenOn

        !res3.body.skillApplied
        res3.body.explanation == "Skill was submitted for approval"
        res3.body.pointsEarned == 0
        approvals3.size() == 2
        def approved1 = approvals3.find { it.approverActionTakenOn != null }
        approved1.projectId == project1.projectId
        skillDefRepo.findById(approved1.skillRefId).get().skillId == skill.skillId

        def pending = approvals3.find { it.approverActionTakenOn == null }
        pending.projectId == project1.projectId
        skillDefRepo.findById(pending.skillRefId).get().skillId == skill.skillId

        !res4.body.skillApplied
        res4.body.pointsEarned == 0
        res4.body.explanation == "This skill reached its maximum points"
        approvals4.size() == 2
        approvals4.each { assert it.getApproverActionTakenOn() != null }
    }


    @IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
    def "a project token sees only its learner's approval history for a finalized catalog import"() {
        List<SkillsService> users = getRandomUserServices(4)
        SkillsService sourceAdmin = users[0]
        SkillsService importingAdmin = users[1]
        SkillsService learner = users[2]
        SkillsService otherLearner = users[3]
        Map sourceProject = createProject(1)
        Map importingProject = createProject(2)
        Map importingSubject = createSubject(2, 1)
        Map sourceSkill = createSkill(1, 1, 1, 0, 1, 0, 200) + [selfReportingType: SkillDef.SelfReportingType.Approval]
        sourceAdmin.createProjectAndSubjectAndSkills(sourceProject, createSubject(1, 1), [sourceSkill])
        importingAdmin.createProjectAndSubjectAndSkills(importingProject, importingSubject, [createSkill(2, 1, 2, 0, 1, 0, 100)])
        sourceAdmin.exportSkillToCatalog(sourceProject.projectId, sourceSkill.skillId)
        importingAdmin.importSkillFromCatalogAndFinalize(importingProject.projectId, importingSubject.subjectId, sourceProject.projectId, sourceSkill.skillId)

        String learnerRequest = 'Learner training completed'
        String learnerFeedback = 'Please include the completion date'
        String otherRequest = 'Other learner training completed'
        String otherFeedback = 'Please attach the certificate'
        sourceAdmin.addSkill(sourceSkill, learner.userName, new Date(), learnerRequest)
        sourceAdmin.addSkill(sourceSkill, otherLearner.userName, new Date(), otherRequest)
        List<Map> approvals = sourceAdmin.getApprovals(sourceProject.projectId, 5, 1, 'requestedOn', false).data
        Integer learnerApprovalId = approvals.find { it.userId == learner.userName }.id
        Integer otherApprovalId = approvals.find { it.userId == otherLearner.userName }.id
        sourceAdmin.rejectSkillApprovals(sourceProject.projectId, [learnerApprovalId], learnerFeedback)
        sourceAdmin.rejectSkillApprovals(sourceProject.projectId, [otherApprovalId], otherFeedback)
        sourceAdmin.configuredProjectAsInviteOnly(sourceProject.projectId)
        assert sourceAdmin.canAccessProject(sourceProject.projectId, learner.userName) == false
        importingAdmin.setProxyCredentials(importingProject.projectId, importingAdmin.getClientSecret(importingProject.projectId))
        String token = importingAdmin.wsHelper.getTokenForUser(learner.userName)

        when:
        Map subject = importingAdmin.wsHelper.proxyApiGet(token, "/projects/${importingProject.projectId}/subjects/${importingSubject.subjectId}/summary")
        Map skill = importingAdmin.wsHelper.proxyApiGet(token, "/projects/${importingProject.projectId}/skills/${sourceSkill.skillId}/summary")

        then:
        Map status = subject.skills.find { it.skillId == sourceSkill.skillId }.selfReporting
        status.type == 'Approval'
        status.approvalId == learnerApprovalId
        status.rejectedOn
        status.message == learnerFeedback
        skill.selfReporting.approvalId == learnerApprovalId
        skill.approvalHistory*.eventStatus == ['Rejected', 'Approval Requested']
        skill.approvalHistory*.userId == [learner.userName, learner.userName]
        skill.approvalHistory*.description == [learnerFeedback, learnerRequest]
    }

    def "skills display summary endpoints must return self-report approval status for imported skills"() {
        def project1 = createProject(1)
        def project2 = createProject(2)
        def project3 = createProject(3)

        def p1subj1 = createSubject(1, 1)
        def p2subj1 = createSubject(2, 1)
        def p3subj1 = createSubject(3, 1)
        def skill = createSkill(1, 1, 1, 0, 1, 0, 10)
        def skill2 = createSkill(1, 1, 2, 0, 1, 0, 10)
        def skill3 = createSkill(1, 1, 3, 0, 1, 0, 10)

        def proj2_skill4 = createSkill(2, 1, 4)
        def proj2_skill5 = createSkill(2, 1, 5)

        skill.pointIncrement = 200
        skill.numPerformToCompletion = 1
        skill.selfReportingType = SkillDef.SelfReportingType.Approval
        skill2.selfReportingType = SkillDef.SelfReportingType.Approval
        skill3.selfReportingType = SkillDef.SelfReportingType.Approval
        proj2_skill4.selfReportingType = SkillDef.SelfReportingType.Approval
        proj2_skill5.selfReportingType = SkillDef.SelfReportingType.Approval

        skillsService.createProject(project1)
        skillsService.createProject(project2)
        skillsService.createProject(project3)
        skillsService.createSubject(p1subj1)
        skillsService.createSubject(p2subj1)
        skillsService.createSubject(p3subj1)

        skillsService.createSkill(skill)
        skillsService.createSkill(skill2)
        skillsService.createSkill(skill3)
        skillsService.exportSkillToCatalog(project1.projectId, skill.skillId)
        skillsService.exportSkillToCatalog(project1.projectId, skill2.skillId)
        skillsService.exportSkillToCatalog(project1.projectId, skill3.skillId)

        skillsService.importSkillFromCatalogAndFinalize(project2.projectId, p2subj1.subjectId, project1.projectId, skill.skillId)
        skillsService.importSkillFromCatalogAndFinalize(project2.projectId, p2subj1.subjectId, project1.projectId, skill2.skillId)
        skillsService.createSkill(proj2_skill4)
        skillsService.importSkillFromCatalogAndFinalize(project2.projectId, p2subj1.subjectId, project1.projectId, skill3.skillId)
        skillsService.createSkill(proj2_skill5)

        def user = getRandomUsers(1)[0]
        println skillsService.addSkill([projectId: project2.projectId, skillId: skill.skillId], user)
        println skillsService.addSkill([projectId: project2.projectId, skillId: proj2_skill4.skillId], user)
        println skillsService.addSkill([projectId: project2.projectId, skillId: skill3.skillId], user)
        when:
        def skillsSummary = skillsService.getSkillSummary(user, project2.projectId, p2subj1.subjectId, -1, true).skills
        println JsonOutput.prettyPrint(JsonOutput.toJson(skillsSummary))
        then:
        skillsSummary.size() == 5
        def self1 = skillsSummary.find { it.skillId == skill.skillId }.selfReporting
        self1.enabled
        self1.type == "Approval"
        self1.requestedOn

        def self2 = skillsSummary.find { it.skillId == skill2.skillId }.selfReporting
        self2.enabled
        self2.type == "Approval"
        !self2.requestedOn

        def self3 = skillsSummary.find { it.skillId == skill3.skillId }.selfReporting
        self3.enabled
        self3.type == "Approval"
        self3.requestedOn

        def self4 = skillsSummary.find { it.skillId == proj2_skill4.skillId }.selfReporting
        self4.enabled
        self4.type == "Approval"
        self4.requestedOn

        def self5 = skillsSummary.find { it.skillId == proj2_skill5.skillId }.selfReporting
        self5.enabled
        self5.type == "Approval"
        !self5.requestedOn
    }


    def "single skill endpoint must return self-report approval status for imported skills"() {
        def project1 = createProject(1)
        def project2 = createProject(2)
        def project3 = createProject(3)

        def p1subj1 = createSubject(1, 1)
        def p2subj1 = createSubject(2, 1)
        def p3subj1 = createSubject(3, 1)
        def skill = createSkill(1, 1, 1, 0, 1, 0, 10)
        def skill2 = createSkill(1, 1, 2, 0, 1, 0, 10)
        def skill3 = createSkill(1, 1, 3, 0, 1, 0, 10)

        def proj2_skill4 = createSkill(2, 1, 4)
        def proj2_skill5 = createSkill(2, 1, 5)

        skill.pointIncrement = 200
        skill.numPerformToCompletion = 1
        skill.selfReportingType = SkillDef.SelfReportingType.Approval
        skill2.selfReportingType = SkillDef.SelfReportingType.Approval
        skill3.selfReportingType = SkillDef.SelfReportingType.Approval
        proj2_skill4.selfReportingType = SkillDef.SelfReportingType.Approval
        proj2_skill5.selfReportingType = SkillDef.SelfReportingType.Approval

        skillsService.createProject(project1)
        skillsService.createProject(project2)
        skillsService.createProject(project3)
        skillsService.createSubject(p1subj1)
        skillsService.createSubject(p2subj1)
        skillsService.createSubject(p3subj1)

        skillsService.createSkill(skill)
        skillsService.createSkill(skill2)
        skillsService.createSkill(skill3)
        skillsService.exportSkillToCatalog(project1.projectId, skill.skillId)
        skillsService.exportSkillToCatalog(project1.projectId, skill2.skillId)
        skillsService.exportSkillToCatalog(project1.projectId, skill3.skillId)

        skillsService.importSkillFromCatalogAndFinalize(project2.projectId, p2subj1.subjectId, project1.projectId, skill.skillId)
        skillsService.importSkillFromCatalogAndFinalize(project2.projectId, p2subj1.subjectId, project1.projectId, skill2.skillId)
        skillsService.createSkill(proj2_skill4)
        skillsService.importSkillFromCatalogAndFinalize(project2.projectId, p2subj1.subjectId, project1.projectId, skill3.skillId)
        skillsService.createSkill(proj2_skill5)

        def user = getRandomUsers(1)[0]
        skillsService.addSkill([projectId: project2.projectId, skillId: skill.skillId], user)
        skillsService.addSkill([projectId: project2.projectId, skillId: proj2_skill4.skillId], user)
        skillsService.addSkill([projectId: project2.projectId, skillId: skill3.skillId], user)
        when:
        def self1 = skillsService.getSingleSkillSummary(user, project2.projectId, skill.skillId).selfReporting
        def self2 = skillsService.getSingleSkillSummary(user, project2.projectId, skill2.skillId).selfReporting
        def self3 = skillsService.getSingleSkillSummary(user, project2.projectId, skill3.skillId).selfReporting
        def self4 = skillsService.getSingleSkillSummary(user, project2.projectId, proj2_skill4.skillId).selfReporting
        def self5 = skillsService.getSingleSkillSummary(user, project2.projectId, proj2_skill5.skillId).selfReporting
        then:
        self1.enabled
        self1.type == "Approval"
        self1.requestedOn

        self2.enabled
        self2.type == "Approval"
        !self2.requestedOn

        self3.enabled
        self3.type == "Approval"
        self3.requestedOn

        self4.enabled
        self4.type == "Approval"
        self4.requestedOn

        self5.enabled
        self5.type == "Approval"
        !self5.requestedOn
    }


    def "delete user skill event for skill in catalog"() {
        def project1 = createProject(1)
        def project2 = createProject(2)
        def project3 = createProject(3)

        def p1subj1 = createSubject(1, 1)
        def p2subj1 = createSubject(2, 1)
        def p3subj1 = createSubject(3, 1)
        def skill = createSkill(1, 1, 1, 0, 1, 0, 10)
        def skill2 = createSkill(1, 1, 2, 0, 1, 0, 10)
        def skill3 = createSkill(1, 1, 3, 0, 1, 0, 10)

        skill.pointIncrement = 20
        skill.numPerformToCompletion = 10

        skillsService.createProject(project1)
        skillsService.createProject(project2)
        skillsService.createProject(project3)
        skillsService.createSubject(p1subj1)
        skillsService.createSubject(p2subj1)
        skillsService.createSubject(p3subj1)

        skillsService.createSkill(skill)
        skillsService.createSkill(skill2)
        skillsService.createSkill(skill3)
        skillsService.exportSkillToCatalog(project1.projectId, skill.skillId)
        skillsService.exportSkillToCatalog(project1.projectId, skill2.skillId)
        skillsService.exportSkillToCatalog(project1.projectId, skill3.skillId)

        skillsService.importSkillFromCatalogAndFinalize(project2.projectId, p2subj1.subjectId, project1.projectId, skill.skillId)
        skillsService.importSkillFromCatalogAndFinalize(project3.projectId, p3subj1.subjectId, project1.projectId, skill.skillId)

        when:

        def user = getRandomUsers(1)[0]
        participateInProject(project2.projectId, [user])
        participateInProject(project3.projectId, [user])
        Date skillDate = new Date()
        def res = skillsService.addSkill([projectId: project1.projectId, skillId: skill.skillId], user, skillDate)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        def p1Stats = skillsService.getUserStats(project1.projectId, user)
        def p2Stats = skillsService.getUserStats(project2.projectId, user)
        def p3Stats = skillsService.getUserStats(project3.projectId, user)

        assert p1Stats.userTotalPoints == 20
        assert p2Stats.userTotalPoints == 20
        assert p3Stats.userTotalPoints == 20

        skillsService.deleteSkillEvent([projectId: project1.projectId, skillId: skill.skillId, userId: user, timestamp: skillDate.time])
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        def postDeleteP1Stats = skillsService.getUserStats(project1.projectId, user)
        def postDeleteP2Stats = skillsService.getUserStats(project2.projectId, user)
        def postDeleteP3Stats = skillsService.getUserStats(project3.projectId, user)

        then:
        postDeleteP1Stats.userTotalPoints == 0
        postDeleteP2Stats.userTotalPoints == 0
        postDeleteP3Stats.userTotalPoints == 0
    }


    def "delete honor system user skill event for skill imported from catalog"() {
        def project1 = createProject(1)
        def project2 = createProject(2)
        def project3 = createProject(3)

        def p1subj1 = createSubject(1, 1)
        def p2subj1 = createSubject(2, 1)
        def p3subj1 = createSubject(3, 1)
        def skill = createSkill(1, 1, 1, 0, 1, 0, 10)
        def skill2 = createSkill(1, 1, 2, 0, 1, 0, 10)
        def skill3 = createSkill(1, 1, 3, 0, 1, 0, 10)

        skill.pointIncrement = 20
        skill.numPerformToCompletion = 5
        skill.selfReportingType = SkillDef.SelfReportingType.HonorSystem

        skillsService.createProject(project1)
        skillsService.createProject(project2)
        skillsService.createProject(project3)
        skillsService.createSubject(p1subj1)
        skillsService.createSubject(p2subj1)
        skillsService.createSubject(p3subj1)

        skillsService.createSkill(skill)
        skillsService.createSkill(skill2)
        skillsService.createSkill(skill3)
        skillsService.exportSkillToCatalog(project1.projectId, skill.skillId)
        skillsService.exportSkillToCatalog(project1.projectId, skill2.skillId)
        skillsService.exportSkillToCatalog(project1.projectId, skill3.skillId)

        skillsService.importSkillFromCatalogAndFinalize(project2.projectId, p2subj1.subjectId, project1.projectId, skill.skillId)
        skillsService.importSkillFromCatalogAndFinalize(project3.projectId, p3subj1.subjectId, project1.projectId, skill.skillId)

        when:
        def user = getRandomUsers(1)[0]
        participateInProject(project2.projectId, [user])
        participateInProject(project3.projectId, [user])
        def timestamp = new Date()
        def res = skillsService.addSkill([projectId: project2.projectId, skillId: skill.skillId], user, timestamp)
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        def p1Stats = skillsService.getUserStats(project1.projectId, user)
        def p2Stats = skillsService.getUserStats(project2.projectId, user)
        def p3Stats = skillsService.getUserStats(project3.projectId, user)
        assert p1Stats.userTotalPoints == 20
        assert p2Stats.userTotalPoints == 20
        assert p3Stats.userTotalPoints == 20

        skillsService.deleteSkillEvent([projectId: project1.projectId, skillId: skill.skillId, userId: user, timestamp: timestamp.time])
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()

        def postDeleteP1Stats = skillsService.getUserStats(project1.projectId, user)
        def postDeleteP2Stats = skillsService.getUserStats(project2.projectId, user)
        def postDeleteP3Stats = skillsService.getUserStats(project3.projectId, user)

        then:
        postDeleteP1Stats.userTotalPoints == 0
        postDeleteP2Stats.userTotalPoints == 0
        postDeleteP3Stats.userTotalPoints == 0
    }


    def "acknowledging approval request rejection on importing project should not cause error"() {
        def project1 = createProject(1)
        def project2 = createProject(2)
        def project3 = createProject(3)

        def p1subj1 = createSubject(1, 1)
        def p2subj1 = createSubject(2, 1)
        def p3subj1 = createSubject(3, 1)
        def skill = createSkill(1, 1, 1, 0, 1, 0, 10)
        def skill2 = createSkill(1, 1, 2, 0, 1, 0, 10)
        def skill3 = createSkill(1, 1, 3, 0, 1, 0, 10)

        skill.pointIncrement = 200
        skill.numPerformToCompletion = 1
        skill.selfReportingType = SkillDef.SelfReportingType.Approval

        skillsService.createProject(project1)
        skillsService.createProject(project2)
        skillsService.createProject(project3)
        skillsService.createSubject(p1subj1)
        skillsService.createSubject(p2subj1)
        skillsService.createSubject(p3subj1)

        skillsService.createSkill(skill)
        skillsService.createSkill(skill2)
        skillsService.createSkill(skill3)
        skillsService.exportSkillToCatalog(project1.projectId, skill.skillId)
        skillsService.exportSkillToCatalog(project1.projectId, skill2.skillId)
        skillsService.exportSkillToCatalog(project1.projectId, skill3.skillId)

        skillsService.importSkillFromCatalogAndFinalize(project2.projectId, p2subj1.subjectId, project1.projectId, skill.skillId)

        when:
        def user = getRandomUsers(1)[0]
        def res = skillsService.addSkill([projectId: project1.projectId, skillId: skill.skillId], user)
        assert res.body.explanation == "Skill was submitted for approval"

        def p1Approvals = skillsService.getApprovals(project1.projectId, 7, 1, 'requestedOn', false)
        skillsService.rejectSkillApprovals(project1.projectId, [p1Approvals.data[0].id])
        waitForAsyncTasksCompletion.waitForAllScheduleTasks()
        skillsService.removeRejectionFromView(project2.projectId, p1Approvals.data[0].id, user)

        def p2Approvals = skillsService.getApprovals(project2.projectId, 7, 1, 'requestedOn', false)
        p1Approvals = skillsService.getApprovals(project1.projectId, 7, 1, 'requestedOn', false)

        then:
        p1Approvals.count == 0
        p2Approvals.count == 0
    }

}
