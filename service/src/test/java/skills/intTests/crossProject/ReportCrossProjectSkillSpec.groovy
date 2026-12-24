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
package skills.intTests.crossProject

import groovy.json.JsonSlurper
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.SkillsClientException
import skills.intTests.utils.SkillsFactory
import skills.intTests.utils.SkillsService
import skills.storage.model.SkillDef
import skills.storage.model.auth.RoleName
import spock.lang.IgnoreIf

import static skills.intTests.utils.SkillsFactory.createBadge

class ReportCrossProjectSkillSpec extends DefaultIntSpec {

    def "report cross-project Learning Path skill"() {
        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj = SkillsFactory.createSubject(1, 1)
        List<Map> proj1_skills = SkillsFactory.createSelfReportSkills(2, 1, 1, SkillDef.SelfReportingType.HonorSystem, 100, 1)
        skillsService.createProjectAndSubjectAndSkills(proj1, proj1_subj, proj1_skills)

        def proj2 = SkillsFactory.createProject(2)
        def proj2_subj = SkillsFactory.createSubject(2, 2)
        List<Map> proj2_skills = SkillsFactory.createSkills(2, 2, 2, 100)
        skillsService.createProjectAndSubjectAndSkills(proj2, proj2_subj, proj2_skills)

        skillsService.shareSkill(proj1.projectId, proj1_skills.get(1).skillId, proj2.projectId)
        skillsService.addLearningPathPrerequisite(proj2.projectId, proj2_skills.get(0).skillId, proj1.projectId, proj1_skills.get(1).skillId)

        when:
        SkillsService otherUser = createService(getRandomUsers(1)[0])
        def res = otherUser.reportCrossProjectSkill(proj2.projectId, proj1.projectId, proj1_skills.get(1).skillId).body
        then:
        res.projectId == proj1.projectId
        res.skillId == proj1_skills.get(1).skillId
        res.skillApplied == true
        res.pointsEarned == proj1_skills.get(1).pointIncrement
        res.totalPointsEarned == proj1_skills.get(1).pointIncrement
        res.numOccurrencesToCompletion == 1
        res.explanation == "Skill event was applied"
        res.completed.find { it.type == "Skill" }
        res.completed.find { it.type == "Subject" }
        res.completed.find { it.type == "Overall" }
    }

    @IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
    def "cross-project reporting with a project-secret token requires a Learning Path or a published Global Badge"() {
        List<String> users = getRandomUsers(4)
        SkillsService contextAdmin = createService(users[0])
        SkillsService destinationAdmin = createService(users[1])
        SkillsService learner = createService(users[2])
        SkillsService otherLearner = createService(users[3])

        Map contextProject = SkillsFactory.createProject(1)
        Map contextSkill = SkillsFactory.createSkills(1, 1, 1, 100)[0]
        contextAdmin.createProjectAndSubjectAndSkills(contextProject, SkillsFactory.createSubject(1, 1), [contextSkill])

        Map destinationProject = SkillsFactory.createProject(2)
        List<Map> destinationSkills = SkillsFactory.createSkills(4, 2, 2, 100)
        Map sharedSkill = destinationSkills[0]
        Map badgeSkill = destinationSkills[1]
        Map eventOnlySkill = destinationSkills[2]
        Map unrelatedSkill = destinationSkills[3]
        sharedSkill.selfReportingType = SkillDef.SelfReportingType.HonorSystem
        badgeSkill.selfReportingType = SkillDef.SelfReportingType.HonorSystem
        unrelatedSkill.selfReportingType = SkillDef.SelfReportingType.HonorSystem
        destinationAdmin.createProjectAndSubjectAndSkills(destinationProject, SkillsFactory.createSubject(2, 2), destinationSkills)
        destinationAdmin.shareSkill(destinationProject.projectId, sharedSkill.skillId, contextProject.projectId)
        contextAdmin.addLearningPathPrerequisite(contextProject.projectId, contextSkill.skillId, destinationProject.projectId, sharedSkill.skillId)
        destinationAdmin.shareSkill(destinationProject.projectId, eventOnlySkill.skillId, contextProject.projectId)
        contextAdmin.addLearningPathPrerequisite(contextProject.projectId, contextSkill.skillId, destinationProject.projectId, eventOnlySkill.skillId)

        // The Global Badge is the only relationship between the context project and the badge skill.
        SkillsService root = createRootSkillService()
        Map badge = createBadge()
        root.createGlobalBadge(badge)
        root.assignSkillToGlobalBadge(contextProject.projectId, badge.badgeId, contextSkill.skillId)
        root.assignSkillToGlobalBadge(destinationProject.projectId, badge.badgeId, badgeSkill.skillId)

        contextAdmin.setProxyCredentials(contextProject.projectId, contextAdmin.getClientSecret(contextProject.projectId))
        String token = contextAdmin.wsHelper.getTokenForUser(learner.userName)
        String reportPath = "api/projects/${contextProject.projectId}/crossProject/${destinationProject.projectId}/skills"
        String badgeSkillPath = "${reportPath}/${badgeSkill.skillId}"

        when:
        List<ResponseEntity<String>> draftBadgeClaims
        learner.wsHelper.restTemplateWrapper.authenticationToken = "Bearer ${token}"
        try {
            draftBadgeClaims = [HttpMethod.POST, HttpMethod.PUT].collect { HttpMethod method ->
                learner.wsHelper.rawRequest(method, badgeSkillPath, [:])
            }
        } finally {
            learner.wsHelper.restTemplateWrapper.authenticationToken = null
        }

        then:
        draftBadgeClaims*.statusCode == [HttpStatus.BAD_REQUEST, HttpStatus.BAD_REQUEST]
        draftBadgeClaims.every { ResponseEntity<String> claim -> new JsonSlurper().parseText(claim.body).errorCode == 'BadParam' }
        learner.getSingleSkillSummaryForCurrentUser(destinationProject.projectId, badgeSkill.skillId).points == 0

        when:
        root.updateGlobalBadge(badge + [enabled: true])
        String eventOnlyPath = "${reportPath}/${eventOnlySkill.skillId}"
        ResponseEntity<String> nativeEventOnlyReport = learner.wsHelper.rawRequest(HttpMethod.POST, eventOnlyPath, [:])
        ResponseEntity<String> deniedOtherLearner
        ResponseEntity<String> deniedUnrelatedSkill
        ResponseEntity<String> embeddedEventOnlyReport
        ResponseEntity<String> prerequisiteClaim
        ResponseEntity<String> badgeClaim
        learner.wsHelper.restTemplateWrapper.authenticationToken = "Bearer ${token}"
        try {
            deniedOtherLearner = learner.wsHelper.rawRequest(HttpMethod.POST, "${reportPath}/${sharedSkill.skillId}", [userId: otherLearner.userName])
            deniedUnrelatedSkill = learner.wsHelper.rawRequest(HttpMethod.POST, "${reportPath}/${unrelatedSkill.skillId}", [:])
            embeddedEventOnlyReport = learner.wsHelper.rawRequest(HttpMethod.POST, eventOnlyPath, [:])
            prerequisiteClaim = learner.wsHelper.rawRequest(HttpMethod.POST, "${reportPath}/${sharedSkill.skillId}", [:])
            badgeClaim = learner.wsHelper.rawRequest(HttpMethod.POST, badgeSkillPath, [:])
        } finally {
            learner.wsHelper.restTemplateWrapper.authenticationToken = null
        }

        then:
        deniedOtherLearner.statusCode == HttpStatus.FORBIDDEN
        deniedUnrelatedSkill.statusCode == HttpStatus.BAD_REQUEST
        new JsonSlurper().parseText(deniedUnrelatedSkill.body).errorCode == 'BadParam'
        nativeEventOnlyReport.statusCode == HttpStatus.BAD_REQUEST
        embeddedEventOnlyReport.statusCode == HttpStatus.BAD_REQUEST
        new JsonSlurper().parseText(nativeEventOnlyReport.body).errorCode == 'ReadOnlySkill'
        new JsonSlurper().parseText(embeddedEventOnlyReport.body).errorCode == 'ReadOnlySkill'
        prerequisiteClaim.statusCode == HttpStatus.OK
        badgeClaim.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(prerequisiteClaim.body).pointsEarned == 100
        new JsonSlurper().parseText(badgeClaim.body).pointsEarned == 100
        learner.getSingleSkillSummaryForCurrentUser(destinationProject.projectId, sharedSkill.skillId).points == 100
        learner.getSingleSkillSummaryForCurrentUser(destinationProject.projectId, badgeSkill.skillId).points == 100
        learner.getSingleSkillSummaryForCurrentUser(destinationProject.projectId, unrelatedSkill.skillId).points == 0
        learner.getSingleSkillSummaryForCurrentUser(destinationProject.projectId, eventOnlySkill.skillId).points == 0
        otherLearner.getSingleSkillSummaryForCurrentUser(destinationProject.projectId, sharedSkill.skillId).points == 0
    }

    def "cross-project #method reporting for another learner requires destination project admin authority"() {
        List<String> users = getRandomUsers(4)
        SkillsService contextAdmin = createService(users[0])
        SkillsService destinationAdmin = createService(users[1])
        SkillsService destinationApprover = createService(users[2])
        SkillsService learner = createService(users[3])

        Map contextProject = SkillsFactory.createProject(1)
        Map contextSkill = SkillsFactory.createSkills(1, 1, 1, 100)[0]
        contextAdmin.createProjectAndSubjectAndSkills(contextProject, SkillsFactory.createSubject(1, 1), [contextSkill])

        Map destinationProject = SkillsFactory.createProject(2)
        Map destinationSkill = SkillsFactory.createSkills(1, 2, 2, 100)[0]
        destinationSkill.selfReportingType = SkillDef.SelfReportingType.HonorSystem
        destinationAdmin.createProjectAndSubjectAndSkills(destinationProject, SkillsFactory.createSubject(2, 2), [destinationSkill])

        destinationAdmin.shareSkill(destinationProject.projectId, destinationSkill.skillId, contextProject.projectId)
        contextAdmin.addLearningPathPrerequisite(contextProject.projectId, contextSkill.skillId, destinationProject.projectId, destinationSkill.skillId)
        destinationAdmin.addUserRole(destinationApprover.userName, destinationProject.projectId, RoleName.ROLE_PROJECT_APPROVER.name())

        String path = "api/projects/${contextProject.projectId}/crossProject/${destinationProject.projectId}/skills/${destinationSkill.skillId}"
        Map report = [userId: learner.getUserId(learner.userName)]

        when:
        ResponseEntity<String> contextAdminResponse = contextAdmin.wsHelper.rawRequest(method, path, report)
        ResponseEntity<String> destinationApproverResponse = destinationApprover.wsHelper.rawRequest(method, path, report)

        then:
        contextAdminResponse.statusCode.value() == 403
        destinationApproverResponse.statusCode.value() == 403
        learner.getSingleSkillSummaryForCurrentUser(destinationProject.projectId, destinationSkill.skillId).points == 0

        when:
        ResponseEntity<String> destinationAdminResponse = destinationAdmin.wsHelper.rawRequest(method, path, report)

        then:
        destinationAdminResponse.statusCode.value() == 200
        new JsonSlurper().parseText(destinationAdminResponse.body).skillApplied
        learner.getSingleSkillSummaryForCurrentUser(destinationProject.projectId, destinationSkill.skillId).points == destinationSkill.pointIncrement

        where:
        method << [HttpMethod.POST, HttpMethod.PUT]
    }

    def "destination project admins and root users can skip approval for a cross-project skill"() {
        List<String> users = getRandomUsers(2)
        SkillsService contextAdmin = createService(users[0])
        SkillsService destinationAdmin = createService(users[1])
        SkillsService rootUser = createRootSkillService()

        Map contextProject = SkillsFactory.createProject(1)
        Map contextSkill = SkillsFactory.createSkills(1, 1, 1, 100)[0]
        contextAdmin.createProjectAndSubjectAndSkills(contextProject, SkillsFactory.createSubject(1, 1), [contextSkill])

        Map destinationProject = SkillsFactory.createProject(2)
        Map destinationSkill = SkillsFactory.createSkills(1, 2, 2, 100)[0]
        destinationSkill.selfReportingType = SkillDef.SelfReportingType.Approval
        destinationAdmin.createProjectAndSubjectAndSkills(destinationProject, SkillsFactory.createSubject(2, 2), [destinationSkill])

        destinationAdmin.shareSkill(destinationProject.projectId, destinationSkill.skillId, contextProject.projectId)
        contextAdmin.addLearningPathPrerequisite(contextProject.projectId, contextSkill.skillId, destinationProject.projectId, destinationSkill.skillId)

        when:
        contextAdmin.reportCrossProjectSkill(contextProject.projectId, destinationProject.projectId, destinationSkill.skillId, null, null, null, true)

        then:
        SkillsClientException ex = thrown(SkillsClientException)
        ex.message.contains('Only project admins and root users can apply approval-based skills without approval')
        contextAdmin.getSingleSkillSummaryForCurrentUser(destinationProject.projectId, destinationSkill.skillId).points == 0

        when:
        def result = destinationAdmin.reportCrossProjectSkill(contextProject.projectId, destinationProject.projectId, destinationSkill.skillId, null, null, null, true).body

        then:
        result.skillApplied
        result.pointsEarned == destinationSkill.pointIncrement
        destinationAdmin.getSingleSkillSummaryForCurrentUser(destinationProject.projectId, destinationSkill.skillId).points == destinationSkill.pointIncrement

        when:
        def rootResult = rootUser.reportCrossProjectSkill(contextProject.projectId, destinationProject.projectId, destinationSkill.skillId, null, null, null, true).body

        then:
        rootResult.skillApplied
        rootResult.pointsEarned == destinationSkill.pointIncrement
        rootUser.getSingleSkillSummaryForCurrentUser(destinationProject.projectId, destinationSkill.skillId).points == destinationSkill.pointIncrement
    }

    @IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
    def "cross-project approval requests for an invite-only destination require a learner session and access"() {
        List<String> users = getRandomUsers(3)
        SkillsService contextAdmin = createService(users[0])
        SkillsService destinationAdmin = createService(users[1])
        SkillsService learner = createService(users[2])

        Map contextProject = SkillsFactory.createProject(1)
        Map contextSkill = SkillsFactory.createSkills(1, 1, 1, 100)[0]
        contextAdmin.createProjectAndSubjectAndSkills(contextProject, SkillsFactory.createSubject(1, 1), [contextSkill])
        Map destinationProject = SkillsFactory.createProject(2)
        Map destinationSkill = SkillsFactory.createSkills(1, 2, 2, 100)[0]
        destinationSkill.selfReportingType = SkillDef.SelfReportingType.Approval
        destinationAdmin.createProjectAndSubjectAndSkills(destinationProject, SkillsFactory.createSubject(2, 2), [destinationSkill])
        destinationAdmin.shareSkill(destinationProject.projectId, destinationSkill.skillId, contextProject.projectId)
        contextAdmin.addLearningPathPrerequisite(contextProject.projectId, contextSkill.skillId, destinationProject.projectId, destinationSkill.skillId)
        destinationAdmin.configuredProjectAsInviteOnly(destinationProject.projectId)

        contextAdmin.setProxyCredentials(contextProject.projectId, contextAdmin.getClientSecret(contextProject.projectId))
        String projectToken = contextAdmin.wsHelper.getTokenForUser(learner.userName)
        String path = "api/projects/${contextProject.projectId}/crossProject/${destinationProject.projectId}/skills/${destinationSkill.skillId}"
        String validationPath = "${path}/validation/description"
        Map justification = [value: 'Training completed']
        ResponseEntity<String> tokenResponse = learner.wsHelper.rawGet("api/projects/${contextProject.projectId}/token", [:])
        assert tokenResponse.statusCode == HttpStatus.OK
        String learnerToken = new JsonSlurper().parseText(tokenResponse.body).access_token

        when:
        ResponseEntity<String> deniedProjectRequest
        ResponseEntity<String> deniedLearnerRequest
        ResponseEntity<String> deniedLearnerValidation
        learner.wsHelper.restTemplateWrapper.authenticationToken = "Bearer ${projectToken}"
        try {
            deniedProjectRequest = learner.wsHelper.rawRequest(HttpMethod.PUT, path, [:])
            learner.wsHelper.restTemplateWrapper.authenticationToken = "Bearer ${learnerToken}"
            deniedLearnerRequest = learner.wsHelper.rawRequest(HttpMethod.PUT, path, [:])
            deniedLearnerValidation = learner.wsHelper.rawRequest(HttpMethod.POST, validationPath, justification)
        } finally {
            learner.wsHelper.restTemplateWrapper.authenticationToken = null
        }

        then:
        deniedProjectRequest.statusCode == HttpStatus.FORBIDDEN
        deniedLearnerRequest.statusCode == HttpStatus.FORBIDDEN
        deniedLearnerValidation.statusCode == HttpStatus.FORBIDDEN
        !destinationAdmin.getApprovals(destinationProject.projectId, 5, 1, 'requestedOn', false).data

        when:
        destinationAdmin.addProjectAdmin(destinationProject.projectId, learner.userName)
        ResponseEntity<String> projectRequestAfterAccess
        ResponseEntity<String> projectValidationAfterAccess
        ResponseEntity<String> learnerValidationAfterAccess
        ResponseEntity<String> overrideResponse
        ResponseEntity<String> approvalResponse
        learner.wsHelper.restTemplateWrapper.authenticationToken = "Bearer ${projectToken}"
        try {
            projectRequestAfterAccess = learner.wsHelper.rawRequest(HttpMethod.PUT, path, [:])
            projectValidationAfterAccess = learner.wsHelper.rawRequest(HttpMethod.POST, validationPath, justification)
            assert !destinationAdmin.getApprovals(destinationProject.projectId, 5, 1, 'requestedOn', false).data
            learner.wsHelper.restTemplateWrapper.authenticationToken = "Bearer ${learnerToken}"
            learnerValidationAfterAccess = learner.wsHelper.rawRequest(HttpMethod.POST, validationPath, justification)
            overrideResponse = learner.wsHelper.rawRequest(HttpMethod.PUT, path, [doNotRequireApproval: true])
            approvalResponse = learner.wsHelper.rawRequest(HttpMethod.PUT, path, [:])
        } finally {
            learner.wsHelper.restTemplateWrapper.authenticationToken = null
        }

        then:
        projectRequestAfterAccess.statusCode == HttpStatus.FORBIDDEN
        projectValidationAfterAccess.statusCode == HttpStatus.FORBIDDEN
        learnerValidationAfterAccess.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(learnerValidationAfterAccess.body).valid
        overrideResponse.statusCode == HttpStatus.BAD_REQUEST
        new JsonSlurper().parseText(overrideResponse.body).errorCode == 'AccessDenied'
        approvalResponse.statusCode == HttpStatus.OK
        new JsonSlurper().parseText(approvalResponse.body).explanation == 'Skill was submitted for approval'
        List<Map> approvals = destinationAdmin.getApprovals(destinationProject.projectId, 5, 1, 'requestedOn', false).data
        approvals*.userId == [learner.userName]
        approvals*.skillId == [destinationSkill.skillId]
        learner.getSingleSkillSummaryForCurrentUser(destinationProject.projectId, destinationSkill.skillId).points == 0
    }

    def "cross-project #method reporting requires invite-only access to the #protectedProject project"() {
        SkillsService learner = createService(getRandomUsers(1)[0])
        Map contextProject = SkillsFactory.createProject(1)
        Map contextSkill = SkillsFactory.createSkills(1, 1, 1, 100)[0]
        skillsService.createProjectAndSubjectAndSkills(contextProject, SkillsFactory.createSubject(1, 1), [contextSkill])
        Map destinationProject = SkillsFactory.createProject(2)
        Map destinationSkill = SkillsFactory.createSkills(1, 2, 2, 100)[0]
        destinationSkill.selfReportingType = SkillDef.SelfReportingType.HonorSystem
        skillsService.createProjectAndSubjectAndSkills(destinationProject, SkillsFactory.createSubject(2, 2), [destinationSkill])
        skillsService.shareSkill(destinationProject.projectId, destinationSkill.skillId, contextProject.projectId)
        skillsService.addLearningPathPrerequisite(contextProject.projectId, contextSkill.skillId, destinationProject.projectId, destinationSkill.skillId)

        String protectedProjectId = protectedProject == 'context' ? contextProject.projectId : destinationProject.projectId
        skillsService.configuredProjectAsInviteOnly(protectedProjectId)
        String path = "api/projects/${contextProject.projectId}/crossProject/${destinationProject.projectId}/skills/${destinationSkill.skillId}"

        expect:
        learner.wsHelper.rawRequest(method, path, [:]).statusCode.value() == 403

        when:
        skillsService.addProjectAdmin(protectedProjectId, learner.userName)

        then:
        learner.getSingleSkillSummaryForCurrentUser(destinationProject.projectId, destinationSkill.skillId).points == 0

        when:
        ResponseEntity<String> allowed = learner.wsHelper.rawRequest(method, path, [:])

        then:
        allowed.statusCode.value() == 200
        new JsonSlurper().parseText(allowed.body).skillApplied
        learner.getSingleSkillSummaryForCurrentUser(destinationProject.projectId, destinationSkill.skillId).points == destinationSkill.pointIncrement

        where:
        method          | protectedProject
        HttpMethod.POST | 'context'
        HttpMethod.PUT  | 'context'
        HttpMethod.POST | 'destination'
        HttpMethod.PUT  | 'destination'
    }

    def "cross-project #method reporting checks the destination community before checking the link"() {
        List<String> users = getRandomUsers(2)
        SkillsService owner = createService(users[0])
        SkillsService learner = createService(users[1])
        createRootSkillService().saveUserTag(owner.userName, 'dragons', ['DivineDragon'])
        Map contextProject = SkillsFactory.createProject(1)
        owner.createProject(contextProject)
        Map destinationProject = SkillsFactory.createProject(2) + [enableProtectedUserCommunity: true]
        Map destinationSkill = SkillsFactory.createSkills(1, 2, 2, 100)[0]
        owner.createProjectAndSubjectAndSkills(destinationProject, SkillsFactory.createSubject(2, 2), [destinationSkill])
        String path = "api/projects/${contextProject.projectId}/crossProject/${destinationProject.projectId}/skills/${destinationSkill.skillId}"

        when:
        ResponseEntity<String> denied = learner.wsHelper.rawRequest(method, path, [:])
        ResponseEntity<String> unlinked = owner.wsHelper.rawRequest(method, path, [:])

        then:
        denied.statusCode.value() == 403
        unlinked.statusCode.value() == 400
        new JsonSlurper().parseText(unlinked.body).errorCode == 'BadParam'

        where:
        method << [HttpMethod.POST, HttpMethod.PUT]
    }

    def "cross-project justification #operation requires destination community access and a linked skill"() {
        List<SkillsService> users = getRandomUsers(2).collect { String user -> createService(user) }
        SkillsService owner = users[0]
        SkillsService learner = users[1]
        createRootSkillService().saveUserTag(owner.userName, 'dragons', ['DivineDragon'])
        Map contextProject = SkillsFactory.createProject(1)
        owner.createProject(contextProject)
        Map destinationProject = SkillsFactory.createProject(2) + [enableProtectedUserCommunity: true]
        Map destinationSkill = SkillsFactory.createSkills(1, 2, 2, 100)[0] + [selfReportingType: SkillDef.SelfReportingType.Approval]
        owner.createProjectAndSubjectAndSkills(destinationProject, SkillsFactory.createSubject(2, 2), [destinationSkill])
        String path = "api/projects/${contextProject.projectId}/crossProject/${destinationProject.projectId}/skills/${destinationSkill.skillId}/validation/${operation}"
        Map body = [value: 'Training completed', prefix: '(A) ']

        when:
        ResponseEntity<String> denied = learner.wsHelper.rawRequest(HttpMethod.POST, path, body)
        ResponseEntity<String> unlinked = owner.wsHelper.rawRequest(HttpMethod.POST, path, body)

        then:
        denied.statusCode == HttpStatus.FORBIDDEN
        unlinked.statusCode == HttpStatus.BAD_REQUEST
        new JsonSlurper().parseText(unlinked.body).explanation.contains('must be associated with this project')

        where:
        operation << ['description', 'addPrefixToInvalidParagraphs']
    }

    def "a linked skill approval leaves attachment links pointing at the original files"() {
        SkillsService learner = createService(getRandomUsers(1)[0])
        Map contextProject = SkillsFactory.createProject(1)
        Map contextSkill = SkillsFactory.createSkills(1, 1, 1, 100)[0]
        skillsService.createProjectAndSubjectAndSkills(contextProject, SkillsFactory.createSubject(1, 1), [contextSkill])
        Map destinationProject = SkillsFactory.createProject(2)
        Map destinationSkill = SkillsFactory.createSkills(1, 2, 2, 100)[0] + [selfReportingType: SkillDef.SelfReportingType.Approval]
        skillsService.createProjectAndSubjectAndSkills(destinationProject, SkillsFactory.createSubject(2, 2), [destinationSkill])
        skillsService.shareSkill(destinationProject.projectId, destinationSkill.skillId, contextProject.projectId)
        skillsService.addLearningPathPrerequisite(contextProject.projectId, contextSkill.skillId, destinationProject.projectId, destinationSkill.skillId)

        Map attachment = skillsService.uploadAttachment('evidence.pdf', 'Training completion evidence', contextProject.projectId)
        String justification = "Training completed\n\n[evidence.pdf](${attachment.href})"
        String path = "api/projects/${contextProject.projectId}/crossProject/${destinationProject.projectId}/skills/${destinationSkill.skillId}"

        when:
        ResponseEntity<String> submitted = learner.wsHelper.rawRequest(HttpMethod.POST, path, [approvalRequestedMsg: justification])

        then:
        submitted.statusCode == HttpStatus.OK
        skillsService.getApprovals(destinationProject.projectId, 5, 1, 'requestedOn', false).data*.requestMsg == [justification]
    }

    @IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
    def "a linked skill approval rejects an attachment outside the project token scope"() {
        SkillsService learner = createService(getRandomUsers(1)[0])
        Map contextProject = SkillsFactory.createProject(1)
        Map contextSkill = SkillsFactory.createSkills(1, 1, 1, 100)[0]
        skillsService.createProjectAndSubjectAndSkills(contextProject, SkillsFactory.createSubject(1, 1), [contextSkill])
        Map destinationProject = SkillsFactory.createProject(2)
        Map destinationSkill = SkillsFactory.createSkills(1, 2, 2, 100)[0] + [selfReportingType: SkillDef.SelfReportingType.Approval]
        skillsService.createProjectAndSubjectAndSkills(destinationProject, SkillsFactory.createSubject(2, 2), [destinationSkill])
        skillsService.shareSkill(destinationProject.projectId, destinationSkill.skillId, contextProject.projectId)
        skillsService.addLearningPathPrerequisite(contextProject.projectId, contextSkill.skillId, destinationProject.projectId, destinationSkill.skillId)
        Map attachmentProject = SkillsFactory.createProject(3)
        skillsService.createProject(attachmentProject)
        Map outOfScopeAttachment = skillsService.uploadAttachment('out-of-scope.pdf', 'Out-of-scope evidence', attachmentProject.projectId)
        Map allowedAttachment = skillsService.uploadAttachment('evidence.pdf', 'Training evidence', contextProject.projectId)
        String allowedJustification = "Training completed: [evidence](${allowedAttachment.href})"
        String mixedJustification = "Training completed: [other evidence](${outOfScopeAttachment.href}) and [evidence](${allowedAttachment.href})"
        String path = "api/projects/${contextProject.projectId}/crossProject/${destinationProject.projectId}/skills/${destinationSkill.skillId}"

        SkillsService projectTokenClient = createService(skillsService.userName)
        projectTokenClient.setProxyCredentials(contextProject.projectId, skillsService.getClientSecret(contextProject.projectId))
        String token = projectTokenClient.wsHelper.getTokenForUser(learner.userName)

        when:
        ResponseEntity<String> denied
        learner.wsHelper.restTemplateWrapper.authenticationToken = "Bearer ${token}"
        try {
            denied = learner.wsHelper.rawRequest(HttpMethod.POST, path, [approvalRequestedMsg: mixedJustification])
        } finally {
            learner.wsHelper.restTemplateWrapper.authenticationToken = null
        }

        then:
        denied.statusCode == HttpStatus.FORBIDDEN
        new JsonSlurper().parseText(denied.body).errorCode == 'AccessDenied'
        !skillsService.getApprovals(destinationProject.projectId, 5, 1, 'requestedOn', false).data

        when:
        ResponseEntity<String> accepted
        learner.wsHelper.restTemplateWrapper.authenticationToken = "Bearer ${token}"
        try {
            accepted = learner.wsHelper.rawRequest(HttpMethod.POST, path, [approvalRequestedMsg: allowedJustification])
        } finally {
            learner.wsHelper.restTemplateWrapper.authenticationToken = null
        }

        then:
        accepted.statusCode == HttpStatus.OK
        skillsService.getApprovals(destinationProject.projectId, 5, 1, 'requestedOn', false).data*.requestMsg == [allowedJustification]
    }

    def "a linked skill approval requires access to the invite-only attachment project"() {
        SkillsService learner = createService(getRandomUsers(1)[0])
        Map contextProject = SkillsFactory.createProject(1)
        Map contextSkill = SkillsFactory.createSkills(1, 1, 1, 100)[0]
        skillsService.createProjectAndSubjectAndSkills(contextProject, SkillsFactory.createSubject(1, 1), [contextSkill])
        Map destinationProject = SkillsFactory.createProject(2)
        Map destinationSkill = SkillsFactory.createSkills(1, 2, 2, 100)[0] + [selfReportingType: SkillDef.SelfReportingType.Approval]
        skillsService.createProjectAndSubjectAndSkills(destinationProject, SkillsFactory.createSubject(2, 2), [destinationSkill])
        skillsService.shareSkill(destinationProject.projectId, destinationSkill.skillId, contextProject.projectId)
        skillsService.addLearningPathPrerequisite(contextProject.projectId, contextSkill.skillId, destinationProject.projectId, destinationSkill.skillId)
        Map attachmentProject = SkillsFactory.createProject(3)
        skillsService.createProject(attachmentProject)
        Map attachment = skillsService.uploadAttachment('private-evidence.pdf', 'Private evidence', attachmentProject.projectId)
        skillsService.configuredProjectAsInviteOnly(attachmentProject.projectId)
        String justification = "Training completed: [evidence](${attachment.href})"
        String path = "api/projects/${contextProject.projectId}/crossProject/${destinationProject.projectId}/skills/${destinationSkill.skillId}"

        when:
        ResponseEntity<String> denied = learner.wsHelper.rawRequest(HttpMethod.POST, path, [approvalRequestedMsg: justification])

        then:
        denied.statusCode == HttpStatus.BAD_REQUEST
        new JsonSlurper().parseText(denied.body).errorCode == 'AccessDenied'
        !skillsService.getApprovals(destinationProject.projectId, 5, 1, 'requestedOn', false).data

        when:
        skillsService.addProjectAdmin(attachmentProject.projectId, learner.userName)
        ResponseEntity<String> accepted = learner.wsHelper.rawRequest(HttpMethod.POST, path, [approvalRequestedMsg: justification])

        then:
        accepted.statusCode == HttpStatus.OK
        skillsService.getApprovals(destinationProject.projectId, 5, 1, 'requestedOn', false).data*.requestMsg == [justification]
    }

    def "not allowed to report cross-project skill unless it's part of the Learning Path for that project"() {
        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj = SkillsFactory.createSubject(1, 1)
        List<Map> proj1_skills = SkillsFactory.createSelfReportSkills(2, 1, 1, SkillDef.SelfReportingType.HonorSystem, 100, 1)
        skillsService.createProjectAndSubjectAndSkills(proj1, proj1_subj, proj1_skills)

        def proj2 = SkillsFactory.createProject(2)
        def proj2_subj = SkillsFactory.createSubject(2, 2)
        List<Map> proj2_skills = SkillsFactory.createSkills(2, 2, 2, 100)
        skillsService.createProjectAndSubjectAndSkills(proj2, proj2_subj, proj2_skills)

        def proj3 = SkillsFactory.createProject(3)
        def proj3_subj = SkillsFactory.createSubject(3, 3)
        List<Map> proj3_skills = SkillsFactory.createSkills(2, 3, 3, 100)
        skillsService.createProjectAndSubjectAndSkills(proj3, proj3_subj, proj3_skills)

        skillsService.shareSkill(proj1.projectId, proj1_skills.get(1).skillId, proj2.projectId)
        skillsService.addLearningPathPrerequisite(proj2.projectId, proj2_skills.get(0).skillId, proj1.projectId, proj1_skills.get(1).skillId)

        skillsService.shareSkill(proj1.projectId, proj1_skills.get(0).skillId, proj3.projectId)
        skillsService.addLearningPathPrerequisite(proj3.projectId, proj3_skills.get(0).skillId, proj1.projectId, proj1_skills.get(0).skillId)

        List<SkillsService> otherUsers = getRandomUsers(2).collect { createService(it) }

        // this is ok because the learning path is for project 3
        otherUsers[0].reportCrossProjectSkill(proj3.projectId, proj1.projectId, proj1_skills.get(0).skillId).body

        when:
        otherUsers[1].reportCrossProjectSkill(proj2.projectId, proj1.projectId, proj1_skills.get(0).skillId).body
        then:
        SkillsClientException ex = thrown(SkillsClientException)
        ex.message.contains("The provided crossProjectId and skillId must be associated with this project either through a Learning Path chain or via a Global Badge")
    }

    def "report cross-project Global Badge skill"() {
        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj = SkillsFactory.createSubject(1, 1)
        List<Map> proj1_skills = SkillsFactory.createSkills(2, 1, 1, 100)
        proj1_skills[1].selfReportingType = SkillDef.SelfReportingType.HonorSystem
        skillsService.createProjectAndSubjectAndSkills(proj1, proj1_subj, proj1_skills)

        def proj2 = SkillsFactory.createProject(2)
        def proj2_subj = SkillsFactory.createSubject(2, 2)
        List<Map> proj2_skills = SkillsFactory.createSkills(2, 2, 2, 100)
        skillsService.createProjectAndSubjectAndSkills(proj2, proj2_subj, proj2_skills)

        def badge = createBadge()
        skillsService.createGlobalBadge(badge)
        skillsService.assignSkillToGlobalBadge([projectId: proj2.projectId, badgeId: badge.badgeId, skillId: proj2_skills.get(0).skillId])
        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: badge.badgeId, skillId: proj1_skills.get(1).skillId])
        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: badge.badgeId, skillId: proj1_skills.get(0).skillId])

        when:
        SkillsService otherUser = createService(getRandomUsers(1)[0])
        def res = otherUser.reportCrossProjectSkill(proj2.projectId, proj1.projectId, proj1_skills.get(1).skillId).body
        then:
        res.projectId == proj1.projectId
        res.skillId == proj1_skills.get(1).skillId
        res.skillApplied == true
        res.pointsEarned == proj1_skills.get(1).pointIncrement
        res.totalPointsEarned == proj1_skills.get(1).pointIncrement
        res.numOccurrencesToCompletion == 1
        res.explanation == "Skill event was applied"
        res.completed.find { it.type == "Skill" }
        res.completed.find { it.type == "Subject" }
        res.completed.find { it.type == "Overall" }

        when:
        ResponseEntity<String> eventOnlyReport = otherUser.wsHelper.rawRequest(HttpMethod.POST,
                "api/projects/${proj2.projectId}/crossProject/${proj1.projectId}/skills/${proj1_skills[0].skillId}", [:])

        then:
        eventOnlyReport.statusCode == HttpStatus.BAD_REQUEST
        new JsonSlurper().parseText(eventOnlyReport.body).errorCode == 'ReadOnlySkill'
        otherUser.getSingleSkillSummaryForCurrentUser(proj1.projectId, proj1_skills[0].skillId).points == 0
    }

    def "not allowed to report cross-project skill unless it's part of the Global Badge and the project belongs to the same badge"() {
        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj = SkillsFactory.createSubject(1, 1)
        List<Map> proj1_skills = SkillsFactory.createSelfReportSkills(2, 1, 1, SkillDef.SelfReportingType.HonorSystem, 100, 1)
        skillsService.createProjectAndSubjectAndSkills(proj1, proj1_subj, proj1_skills)

        def proj2 = SkillsFactory.createProject(2)
        def proj2_subj = SkillsFactory.createSubject(2, 2)
        List<Map> proj2_skills = SkillsFactory.createSkills(2, 2, 2, 100)
        skillsService.createProjectAndSubjectAndSkills(proj2, proj2_subj, proj2_skills)

        def proj3 = SkillsFactory.createProject(3)
        def proj3_subj = SkillsFactory.createSubject(3, 3)
        List<Map> proj3_skills = SkillsFactory.createSkills(2, 3, 3, 100)
        skillsService.createProjectAndSubjectAndSkills(proj3, proj3_subj, proj3_skills)

        def proj4 = SkillsFactory.createProject(4)
        skillsService.createProject(proj4)

        def badge = createBadge(20, 1)
        skillsService.createGlobalBadge(badge)
        skillsService.assignSkillToGlobalBadge([projectId: proj2.projectId, badgeId: badge.badgeId, skillId: proj2_skills.get(0).skillId])
        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: badge.badgeId, skillId: proj1_skills.get(1).skillId])

        def badge2 = createBadge(21, 2)
        skillsService.createGlobalBadge(badge2)
        skillsService.assignSkillToGlobalBadge([projectId: proj3.projectId, badgeId: badge2.badgeId, skillId: proj3_skills.get(0).skillId])
        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: badge2.badgeId, skillId: proj1_skills.get(0).skillId])

        def badge3 = createBadge(22, 3)
        skillsService.createGlobalBadge(badge3)
        skillsService.assignProjectLevelToGlobalBadge([projectId: proj4.projectId, badgeId: badge3.badgeId, level: "1"])
        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: badge3.badgeId, skillId: proj1_skills.get(0).skillId])

        List<SkillsService> otherUsers = getRandomUsers(3).collect { createService(it) }
        // proj 3 associated by skill
        otherUsers[0].reportCrossProjectSkill(proj3.projectId, proj1.projectId, proj1_skills.get(0).skillId).body
        // proj 4 associated by level
        otherUsers[1].reportCrossProjectSkill(proj4.projectId, proj1.projectId, proj1_skills.get(0).skillId).body

        when:
        otherUsers[2].reportCrossProjectSkill(proj2.projectId, proj1.projectId, proj1_skills.get(0).skillId).body
        then:
        SkillsClientException ex = thrown(SkillsClientException)
        ex.message.contains("The provided crossProjectId and skillId must be associated with this project either through a Learning Path chain or via a Global Badge")
    }
}
