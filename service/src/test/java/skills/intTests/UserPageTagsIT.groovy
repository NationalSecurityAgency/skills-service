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
package skills.intTests

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.HttpStatus
import skills.SpringBootApp
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.SkillsClientException
import skills.intTests.utils.SkillsFactory
import skills.intTests.utils.SkillsService
import skills.storage.model.ArchivedUser
import skills.storage.model.SkillDef.SelfReportingType
import skills.storage.model.auth.RoleName
import skills.storage.repos.ArchivedUsersRepo
import skills.storage.repos.ProjectParticipationRepo
import spock.lang.IgnoreIf

@SpringBootTest(properties = ['skills.config.ui.userPageTagsToDisplay=organization/Org|department/Department|organization/Org|missingLabel|emptyLabel/|/emptyKey|extra/label/part| |'],
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, classes = SpringBootApp)
class UserPageTagsIT extends DefaultIntSpec {

    @Autowired
    ProjectParticipationRepo projectParticipationRepo

    @Autowired
    ArchivedUsersRepo archivedUsersRepo

    Map project
    Map skill
    SkillsService learner
    SkillsService rootUser

    def setup() {
        learner = createService(getRandomUsers(1).first())
        rootUser = createRootSkillService()
        project = SkillsFactory.createProject(1)
        skillsService.createProject(project)
        skillsService.createSubject(SkillsFactory.createSubject(1, 1))
        List<Map> projectSkills = SkillsFactory.createSkills(3, 1, 1, 40)
        skillsService.createSkills(projectSkills)
        skill = projectSkills.first()
        rootUser.saveUserTag(learner.userName, 'organization', ['Org A', 'Org B'])
        rootUser.saveUserTag(learner.userName, 'department', ['Department A'])
        rootUser.saveUserTag(learner.userName, 'filteredTag', ['Filtered value'])
        rootUser.saveUserTag(learner.userName, 'Organization', ['wrong case'])
        ['missingLabel', 'emptyLabel', 'extra'].each { String key ->
            rootUser.saveUserTag(learner.userName, key, ['malformed entry'])
        }
    }

    @IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
    def 'project admins can manage a learner whose login ID contains a slash'() {
        String userId = getRandomUsers(1, false).first().concat('/learner@skills.org')
        SkillsService slashLearner = createService(userId)
        skillsService.addSkill(skill, userId)
        String endpoint = "/projects/${project.projectId}/learner"
        String query = "?userId=${userId}"

        expect:
        skillsService.wsHelper.adminGet(endpoint + query).userId == userId
        skillsService.wsHelper.adminGet(endpoint + '/stats' + query).userTotalPoints == 40
        skillsService.wsHelper.adminGet(endpoint + '/tags' + query) == []
        skillsService.wsHelper.adminGet(endpoint + '/access' + query) == true
        skillsService.wsHelper.adminGet(endpoint + '/performedSkills' + query + '&query=&limit=10&page=1&orderBy=performedOn&ascending=true').data*.skillId == [skill.skillId]
        skillsService.wsHelper.appGet('/learner-progress-metrics' + query).projectsProgress*.projectId == [project.projectId]

        when:
        slashLearner.wsHelper.adminDelete(endpoint + query)

        then:
        SkillsClientException denied = thrown()
        denied.httpStatus == HttpStatus.FORBIDDEN

        when:
        skillsService.archiveUsers([userId], project.projectId)

        then:
        skillsService.wsHelper.adminGet(endpoint + '/isArchived' + query).success

        when:
        skillsService.wsHelper.adminPost(endpoint + '/restore' + query, null)

        then:
        !skillsService.wsHelper.adminGet(endpoint + '/isArchived' + query).success

        when:
        Map removed = skillsService.wsHelper.adminDelete(endpoint + query)

        then:
        removed.body.success
        skillsService.wsHelper.appGet('/learner-progress-metrics' + query).projectsProgress.empty
    }

    def "project admin reporting for a target establishes participation but only exact allowlisted keys are disclosed"() {
        when:
        skillsService.getUserTags(project.projectId, learner.userName)

        then:
        SkillsClientException exception = thrown(SkillsClientException)
        exception.httpStatus == HttpStatus.BAD_REQUEST
        exception.resBody.contains('"errorCode":"BadParam"')
        exception.resBody.contains("User [${learner.userName.toLowerCase()}] is not an existing user of project [${project.projectId}]")

        when:
        skillsService.addSkill(skill, learner.userName)
        List<Map> tags = skillsService.getUserTags(project.projectId, learner.userName.toUpperCase())

        then:
        tags.sort { Map tag -> "${tag.key}:${tag.value}" } == [
                [key: 'department', value: 'Department A'],
                [key: 'organization', value: 'Org A'],
                [key: 'organization', value: 'Org B'],
        ]

        and: 'root access uses the same disclosure allowlist'
        rootUser.getUserTags(project.projectId, learner.userName).sort { Map tag -> "${tag.key}:${tag.value}" } == tags
    }

    def "a legacy archive-only account has a display identity for removal but no project user tags"() {
        String userId = learner.userName.toLowerCase(Locale.ROOT)
        String displayId = "${userId} for display"
        Map otherProject = SkillsFactory.createProject(2)
        skillsService.createProject(otherProject)
        archivedUsersRepo.save(new ArchivedUser(projectId: project.projectId, userId: userId))

        expect:
        !userPointsRepo.existsByProjectIdAndUserId(project.projectId, userId)
        !projectParticipationRepo.existsByProjectIdAndUserId(project.projectId, userId)
        skillsService.getArchivedUsers(project.projectId).data*.userIdForDisplay == [displayId]

        when:
        Map identity = skillsService.getUserInfoForProject(project.projectId, userId)

        then:
        identity.userId == userId
        identity.userIdForDisplay == displayId
        skillsService.getUserTags(project.projectId, userId) == []

        when:
        skillsService.getUserInfoForProject(otherProject.projectId, userId)

        then:
        SkillsClientException noIdentity = thrown()
        noIdentity.httpStatus == HttpStatus.OK
        !noIdentity.resBody

        when:
        Map removal = skillsService.removeUserFromProject(project.projectId, userId)

        then:
        removal.success
        skillsService.getArchivedUsers(project.projectId).totalCount == 0
    }

    def "an approval-only learner has a project-local removal identity and no user tags"() {
        String userId = learner.userName.toLowerCase(Locale.ROOT)
        Map otherProject = SkillsFactory.createProject(2)
        skillsService.createProject(otherProject)
        skillsService.updateSkill(skill + [selfReportingType: SelfReportingType.Approval])
        learner.addSkill(skill)

        when:
        Map identity = skillsService.getUserInfoForProject(project.projectId, userId)

        then:
        identity.findAll { String key, Object value -> value != null } == [
                userId: userId,
                userIdForDisplay: "${userId} for display".toString(),
        ]
        skillsService.getUserTags(project.projectId, userId) == []
        !projectParticipationRepo.existsByProjectIdAndUserId(project.projectId, userId)

        when:
        skillsService.getUserInfoForProject(otherProject.projectId, userId)

        then:
        SkillsClientException otherProjectIdentity = thrown()
        otherProjectIdentity.httpStatus == HttpStatus.OK
        !otherProjectIdentity.resBody

        when:
        skillsService.getUserTags(otherProject.projectId, userId)

        then:
        SkillsClientException otherProjectTags = thrown()
        otherProjectTags.httpStatus == HttpStatus.BAD_REQUEST

        when:
        skillsService.removeUserFromProject(project.projectId, userId)
        skillsService.getUserInfoForProject(project.projectId, userId)

        then:
        SkillsClientException removedIdentity = thrown()
        removedIdentity.httpStatus == HttpStatus.OK
        !removedIdentity.resBody
    }

    def "an admin of another project cannot retrieve tags for this project's user"() {
        SkillsService otherAdmin = createService(getRandomUsers(1).first())
        otherAdmin.createProject(SkillsFactory.createProject(2))
        skillsService.addSkill(skill, learner.userName)

        when:
        otherAdmin.getUserTags(project.projectId, learner.userName)

        then:
        SkillsClientException exception = thrown(SkillsClientException)
        exception.httpStatus == HttpStatus.FORBIDDEN
    }

    def "a Progress and Ranking visit without skill events allows exact allowlisted tags for #readerRole"() {
        SkillsService approver = createService(getRandomUsers(1).first())
        skillsService.addUserRole(approver.userName, project.projectId, RoleName.ROLE_PROJECT_APPROVER.name())
        SkillsService reader = [admin: skillsService, root: rootUser, approver: approver][readerRole]

        when:
        Map initialization = learner.initializeProjectProgress(project.projectId)
        learner.getSkillsSummaryForCurrentUser(project.projectId)
        List<Map> tags = reader.getUserTags(project.projectId, learner.userName.toUpperCase())

        then:
        initialization.ready
        tags.sort { Map tag -> "${tag.key}:${tag.value}" } == [
                [key: 'department', value: 'Department A'],
                [key: 'organization', value: 'Org A'],
                [key: 'organization', value: 'Org B'],
        ]
        // Ensure the visit-only fixture exercises participation rather than the points fallback.
        userPointsRepo.findByProjectIdAndUserIdAndSkillId(project.projectId, learner.userName.toLowerCase(), null) == null

        where:
        readerRole << ['admin', 'root', 'approver']
    }

    def "a user with #participationType participation only in another project cannot have their tags retrieved"() {
        Map otherProject = SkillsFactory.createProject(2)
        skillsService.createProject(otherProject)
        skillsService.createSubject(SkillsFactory.createSubject(2, 1))
        List<Map> otherSkills = SkillsFactory.createSkills(3, 2, 1, 40)
        skillsService.createSkills(otherSkills)
        Map otherSkill = otherSkills.first()
        if (participationType == 'visit') {
            learner.initializeProjectProgress(otherProject.projectId)
        } else {
            skillsService.addSkill(otherSkill, learner.userName)
        }

        when:
        skillsService.getUserTags(project.projectId, learner.userName)

        then:
        SkillsClientException exception = thrown(SkillsClientException)
        exception.httpStatus == HttpStatus.BAD_REQUEST
        exception.resBody.contains('"errorCode":"BadParam"')
        exception.resBody.contains("User [${learner.userName.toLowerCase()}] is not an existing user of project [${project.projectId}]")

        where:
        participationType << ['visit', 'skill event']
    }

    def "approver-only user can retrieve exact allowlisted tags for a learner in their project"() {
        SkillsService approver = createService(getRandomUsers(1).first())
        skillsService.addUserRole(approver.userName, project.projectId, RoleName.ROLE_PROJECT_APPROVER.name())
        skillsService.addSkill(skill, learner.userName)

        when:
        List<Map> tags = approver.getUserTags(project.projectId, learner.userName)

        then:
        tags.sort { Map tag -> "${tag.key}:${tag.value}" } == [
                [key: 'department', value: 'Department A'],
                [key: 'organization', value: 'Org A'],
                [key: 'organization', value: 'Org B'],
        ]
    }

    def "approver-only user of another project cannot retrieve tags for this project's learner"() {
        SkillsService approver = createService(getRandomUsers(1).first())
        Map otherProject = SkillsFactory.createProject(2)
        skillsService.createProject(otherProject)
        skillsService.addUserRole(approver.userName, otherProject.projectId, RoleName.ROLE_PROJECT_APPROVER.name())
        skillsService.addSkill(skill, learner.userName)

        when:
        approver.getUserTags(project.projectId, learner.userName)

        then:
        SkillsClientException exception = thrown(SkillsClientException)
        exception.httpStatus == HttpStatus.FORBIDDEN
    }

    def "ordinary learner cannot retrieve even their own allowlisted tags with #participationType participation"() {
        if (participationType == 'visit') {
            learner.initializeProjectProgress(project.projectId)
        } else {
            skillsService.addSkill(skill, learner.userName)
        }

        when:
        learner.getUserTags(project.projectId, learner.userName)

        then:
        SkillsClientException exception = thrown(SkillsClientException)
        exception.httpStatus == HttpStatus.FORBIDDEN

        where:
        participationType << ['visit', 'skill event']
    }

}
