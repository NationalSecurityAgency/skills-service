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
package skills.intTests.badges

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.QuizDefFactory
import skills.intTests.utils.SkillsClientException
import skills.intTests.utils.SkillsService
import skills.storage.model.SkillDef
import skills.storage.model.UserAchievement
import skills.storage.model.auth.RoleName
import skills.storage.repos.UserRoleRepo

import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

import static skills.intTests.utils.SkillsFactory.*

class GlobalBadgeAccessSpecs extends DefaultIntSpec {

    @Autowired
    UserRoleRepo userRoleRepo

    def 'a case-only badge ID change preserves admins, attachments and earned credit'() {
        List<SkillsService> users = getRandomUserServices(3)
        SkillsService owner = users[0]
        SkillsService secondAdmin = users[1]
        SkillsService learner = users[2]
        Map project = createProject()
        Map skill = createSkill() + [pointIncrement: 100]
        owner.createProjectAndSubjectAndSkills(project, createSubject(), [skill])

        Map badge = [badgeId: 'CourseBadge', name: 'Course badge']
        String renamedId = 'coursebadge'
        String fileContent = 'Course badge attachment'
        owner.createGlobalBadge(badge)
        owner.grantGlobalBadgeAdminRole(badge.badgeId, secondAdmin.userName)
        Map attachment = owner.uploadAttachment('badge.pdf', fileContent, null, badge.badgeId)
        String attachmentUrl = attachment.href
        String description = "[Badge attachment](${attachmentUrl})"
        owner.assignSkillToGlobalBadge(projectId: project.projectId, badgeId: badge.badgeId, skillId: skill.skillId)
        owner.updateGlobalBadge(badge + [enabled: true, description: description])
        assert learner.addSkill(skill).body.skillApplied
        Map earned = learner.getBadgeSummary(null, project.projectId, badge.badgeId, -1, true)
        assert earned.badgeAchieved
        assert earned.dateAchieved
        UserAchievement credit = userAchievedRepo.findAllByUserIdAndProjectIdAndSkillId(learner.userName, null, badge.badgeId).first()

        when:
        owner.updateGlobalBadge(badge + [badgeId: renamedId, enabled: true, description: description], badge.badgeId)

        then:
        owner.getAllGlobalBadges()*.badgeId == [renamedId]
        secondAdmin.getAllGlobalBadges()*.badgeId == [renamedId]
        secondAdmin.getGlobalBadge(renamedId).description == description
        owner.downloadAttachmentAsText(attachmentUrl) == fileContent
        secondAdmin.downloadAttachmentAsText(attachmentUrl) == fileContent
        learner.downloadAttachmentAsText(attachmentUrl) == fileContent
        attachmentRepo.findByUuid(attachment.uuid).skillId == renamedId
        Map renamedBadge = learner.getBadgeSummary(null, project.projectId, renamedId, -1, true)
        renamedBadge.badgeAchieved
        renamedBadge.dateAchieved == earned.dateAchieved
        userAchievedRepo.findAllByUserIdAndProjectIdAndSkillId(learner.userName, null, renamedId)*.id == [credit.id]
        userAchievedRepo.findAllByUserIdAndProjectIdAndSkillId(learner.userName, null, badge.badgeId).isEmpty()
    }

    def 'separately owned legacy global badges remain isolated and can be renamed to ASCII'() {
        List<SkillsService> owners = getRandomUserServices(2)
        List<String> badgeIds = ['Caf\u00e9Badge', 'Caf\u00e8Badge']
        owners.eachWithIndex { SkillsService owner, int index ->
            String originalId = "Badge${index}"
            String name = "Badge ${index}"
            owner.createGlobalBadge([badgeId: originalId, name: name])
            runInTransaction {
                SkillDef badge = skillDefRepo.findByProjectIdAndSkillIdIgnoreCaseAndType(null, originalId, SkillDef.ContainerType.GlobalBadge)
                badge.skillId = badgeIds[index]
                skillDefRepo.save(badge)
                userRoleRepo.updateGlobalBadgeIdForBadgeAdmins(originalId, badgeIds[index])
            }
        }

        expect:
        owners[0].getGlobalBadge(badgeIds[0]).name == 'Badge 0'
        owners[1].getGlobalBadge(badgeIds[1]).name == 'Badge 1'
        badgeIds.eachWithIndex { String badgeId, int index ->
            SkillsService otherOwner = owners[1 - index]
            assert otherOwner.wsHelper.rawGet("admin/badges/${badgeId}", [:]).statusCode == HttpStatus.FORBIDDEN
            assert otherOwner.wsHelper.rawRequest(HttpMethod.PUT, "admin/badges/${badgeId}",
                    [badgeId: badgeId, name: 'Different badge']).statusCode == HttpStatus.FORBIDDEN
        }

        when:
        owners[0].updateGlobalBadge([badgeId: badgeIds[0], name: 'Edited legacy badge'])

        then:
        owners[0].getGlobalBadge(badgeIds[0]).name == 'Edited legacy badge'

        when:
        owners[0].updateGlobalBadge([badgeId: 'RenamedBadge', name: 'Edited legacy badge'], badgeIds[0])

        then:
        owners[0].getAllGlobalBadges()*.badgeId == ['RenamedBadge']
        owners[0].getGlobalBadge('RenamedBadge').name == 'Edited legacy badge'
        owners[1].getGlobalBadge(badgeIds[1]).name == 'Badge 1'
    }

    def 'global badge creation with a different path ID cannot change an existing badge'() {
        List<SkillsService> users = getRandomUsers(2).collect { String user -> createService(user) }
        SkillsService owner = users[0]
        SkillsService requester = users[1]
        Map badge = [badgeId: 'OwnedBadge', name: 'Original badge', description: 'Original description']
        owner.createGlobalBadge(badge)

        when:
        requester.createGlobalBadge(badge + [name: 'Different badge', description: 'Different description'], 'UnusedBadge')

        then:
        SkillsClientException error = thrown()
        error.res.body.errorCode == 'ConstraintViolation'
        Map storedBadge = owner.getGlobalBadge(badge.badgeId)
        storedBadge.name == 'Original badge'
        storedBadge.description == 'Original description'
        owner.getAllGlobalBadges()*.badgeId == ['OwnedBadge']
        requester.getAllGlobalBadges().isEmpty()
    }

    def 'concurrent global badge creates with different paths agree on one destination owner'() {
        List<SkillsService> users = getRandomUsers(2).collect { String user -> createService(user) }
        ExecutorService executor = Executors.newFixedThreadPool(users.size())
        CyclicBarrier start = new CyclicBarrier(users.size())
        String badgeId = 'CommonBadge'

        when:
        List<Future<Boolean>> requests = users.indices.collect { int index ->
            executor.submit({
                start.await(30, TimeUnit.SECONDS)
                String badgeName = "Badge authored by ${index}"
                String pathId = "NewBadge${index}"
                try {
                    users[index].createGlobalBadge([badgeId: badgeId, name: badgeName], pathId)
                    return true
                } catch (SkillsClientException error) {
                    assert error.res.body.errorCode == 'ConstraintViolation'
                    return false
                }
            } as Callable<Boolean>)
        }
        List<Boolean> created = requests.collect { Future<Boolean> request -> request.get(60, TimeUnit.SECONDS) }

        then:
        created.count(true) == 1
        int winner = created.indexOf(true)
        users[winner].getAllGlobalBadges()*.badgeId == ['CommonBadge']
        users[winner].getGlobalBadge(badgeId).name == "Badge authored by ${winner}"
        users[1 - winner].getAllGlobalBadges().isEmpty()

        cleanup:
        executor?.shutdownNow()
    }

    def "getAllGlobalBadges should only returns badges the current user is an admin for"() {
        // Create first user and a global badge
        def user1Service = createService("user1")
        def badge1 = createBadge(1, 1)
        user1Service.createGlobalBadge(badge1)

        // Create second user and global badge
        def user2Service = createService("user2")
        def badge2 = createBadge(1, 2)
        user2Service.createGlobalBadge(badge2)

        when:
        def user1Badges = user1Service.getAllGlobalBadges()
        def user2Badges = user2Service.getAllGlobalBadges()

        then:
        user1Badges.size() == 1
        user1Badges[0].badgeId == badge1.badgeId

        user2Badges.size() == 1
        user2Badges[0].badgeId == badge2.badgeId
    }

    def "getAvailableProjectsForGlobalBadge should only return projects the current user is an admin for"() {
        // Create first user and project
        def user1Service = createService("user1")
        def proj1 = createProject(1)
        user1Service.createProject(proj1)

        def badge1 = createBadge(1, 1)
        user1Service.createGlobalBadge(badge1)
        
        // Create second user and project
        def user2Service = createService("user2")
        def proj2 = createProject(2)
        user2Service.createProject(proj2)

        def badge2 = createBadge(1, 2)
        user2Service.createGlobalBadge(badge2)
        
        when:
        def availableProjectsBadge1 = user1Service.getAvailableProjectsForGlobalBadge(badge1.badgeId)
        def availableProjectsBadge2 = user2Service.getAvailableProjectsForGlobalBadge(badge2.badgeId)
        
        then:
        availableProjectsBadge1.projects.size() == 1
        availableProjectsBadge1.projects[0].projectId == proj1.projectId

        availableProjectsBadge2.projects.size() == 1
        availableProjectsBadge2.projects[0].projectId == proj2.projectId

        // Verify users don't see each other's projects
        !availableProjectsBadge1.projects.any { it.projectId == proj2.projectId }
        !availableProjectsBadge2.projects.any { it.projectId == proj1.projectId }

        // Verify users don't see each other's badges
        !availableProjectsBadge1.badges.any { it.badgeId == badge2.badgeId }
        !availableProjectsBadge2.badges.any { it.badgeId == badge1.badgeId }
    }

    def "getAvailableProjectsForGlobalBadge should not return private invite-only projects"() {
        // Create first user and project
        def proj1 = createProject(1)
        skillsService.createProject(proj1)

        def badge1 = createBadge(1, 1)
        skillsService.createGlobalBadge(badge1)

        // Create second user and project
        def proj2 = createProject(2)
        skillsService.createProject(proj2)
        skillsService.changeSetting(proj2.projectId, "invite_only", [projectId: proj2.projectId, setting: "invite_only", value: "true"])

        when:
        def availableProjectsBadge1 = skillsService.getAvailableProjectsForGlobalBadge(badge1.badgeId)

        then:
        availableProjectsBadge1.projects.size() == 1
        availableProjectsBadge1.projects[0].projectId == proj1.projectId

        // Verify the private project is not returned
        !availableProjectsBadge1.projects.any { it.projectId == proj2.projectId }
    }

    def "getAvailableProjectsForGlobalBadge should return projects root pinned or project where they are an admin of"() {
        // Create first user and project
        def user1Service = createService("user1")
        def proj1 = createProject(1)
        user1Service.createProject(proj1)

        def badge1 = createBadge(1, 1)
        user1Service.createGlobalBadge(badge1)

        // Create second user and projects
        def user2Service = createService("user2")
        def proj2 = createProject(2)
        user2Service.createProject(proj2)

        def proj3 = createProject(3)
        user2Service.createProject(proj3)

        SkillsService rootUser = createRootSkillService()
        rootUser.pinProject(proj1.projectId)
        rootUser.pinProject(proj3.projectId)

        when:
        def availableProjectsForRootUser = rootUser.getAvailableProjectsForGlobalBadge(badge1.badgeId)

        then:
        availableProjectsForRootUser.projects.size() == 2
        availableProjectsForRootUser.projects.find { it.projectId == proj1.projectId }
        availableProjectsForRootUser.projects.find { it.projectId == proj3.projectId }
    }

    def "getAvailableSkillsForGlobalBadge should only return skills the current user is an admin for"() {
        // Create first user and skills
        def user1Service = createService("user1")
        def proj1 = createProject(1)
        def p1subj1 = createSubject(1, 1)
        def p1Skills = createSkills(10, 1, 1, 100)
        user1Service.createProjectAndSubjectAndSkills(proj1, p1subj1, p1Skills)

        def badge1 = createBadge(1, 1)
        user1Service.createGlobalBadge(badge1)

        // Create second user and skills
        def user2Service = createService("user2")
        def proj2 = createProject(2)
        def p2subj1 = createSubject(2, 1)
        def p2Skills = createSkills(10, 2, 1, 100)
        user2Service.createProjectAndSubjectAndSkills(proj2, p2subj1, p2Skills)

        def badge2 = createBadge(1, 2)
        user2Service.createGlobalBadge(badge2)

        when:
        def availableSkillsBadge1 = user1Service.getAvailableSkillsForGlobalBadge(badge1.badgeId, "")
        def availableSkillsBadge2 = user2Service.getAvailableSkillsForGlobalBadge(badge2.badgeId, "")

        then:
        availableSkillsBadge1.suggestedSkills.size() == 10
        availableSkillsBadge1.suggestedSkills.findAll { it.projectId == proj1.projectId }.size() == 10

        availableSkillsBadge2.suggestedSkills.size() == 10
        availableSkillsBadge2.suggestedSkills.findAll { it.projectId == proj2.projectId }.size() == 10
    }

    def "getAvailableSkillsForGlobalBadge should not return skills of private invite-only projects"() {
        // Create first user and skills
        def proj1 = createProject(1)
        def p1subj1 = createSubject(1, 1)
        def p1Skills = createSkills(10, 1, 1, 100)
        skillsService.createProjectAndSubjectAndSkills(proj1, p1subj1, p1Skills)

        def badge1 = createBadge(1, 1)
        skillsService.createGlobalBadge(badge1)

        // Create second project and skills, and make it invite-only
        def proj2 = createProject(2)
        def p2subj1 = createSubject(2, 1)
        def p2Skills = createSkills(10, 2, 1, 100)
        skillsService.createProjectAndSubjectAndSkills(proj2, p2subj1, p2Skills)
        skillsService.changeSetting(proj2.projectId, "invite_only", [projectId: proj2.projectId, setting: "invite_only", value: "true"])

        when:
        def availableSkillsBadge1 = skillsService.getAvailableSkillsForGlobalBadge(badge1.badgeId, "")

        then:
        availableSkillsBadge1.suggestedSkills.size() == 10
        availableSkillsBadge1.suggestedSkills.findAll { it.projectId == proj1.projectId }.size() == 10
    }

    def "user cannot update a global badge that they do not own"() {
        // Create first user and badge
        def user1Service = createService("user1")
        def badge1 = createBadge(1, 1)
        user1Service.createGlobalBadge(badge1)

        // Create second user
        def user2Service = createService("user2")

        when:
        def badge2 = createBadge(2, 2)
        user2Service.createGlobalBadge(badge2)
        user2Service.updateGlobalBadge(badge1)

        then:
        SkillsClientException e = thrown(SkillsClientException)
        e.message.contains("code=403 FORBIDDEN")
    }

    def "user cannot getAvailableProjectsForGlobalBadge for a global badge that they do not own"() {
        // Create first user and badge
        def user1Service = createService("user1")
        def badge1 = createBadge(1, 1)
        user1Service.createGlobalBadge(badge1)

        // Create second user
        def user2Service = createService("user2")

        when:
        user2Service.getAvailableProjectsForGlobalBadge(badge1.badgeId)

        then:
        SkillsClientException e = thrown(SkillsClientException)
        e.message.contains("code=403 FORBIDDEN")
    }

    def "user cannot getAvailableSkillsForGlobalBadge for a global badge that they do not own"() {
        // Create first user and badge
        def user1Service = createService("user1")
        def badge1 = createBadge(1, 1)
        user1Service.createGlobalBadge(badge1)

        // Create second user
        def user2Service = createService("user2")

        when:
        user2Service.getAvailableSkillsForGlobalBadge(badge1.badgeId, "")

        then:
        SkillsClientException e = thrown(SkillsClientException)
        e.message.contains("code=403 FORBIDDEN")
    }

    def "user cannot assignProjectLevelToGlobalBadge to a global badge that they do not own"() {
        // Create first user and badge
        def user1Service = createService("user1")
        def badge1 = createBadge(1, 1)
        user1Service.createGlobalBadge(badge1)

        // Create second user
        def user2Service = createService("user2")
        def proj2 = createProject(2)
        user2Service.createProject(proj2)

        when:
        user2Service.assignProjectLevelToGlobalBadge(projectId: proj2.projectId, badgeId: badge1.badgeId, level: "1")

        then:
        SkillsClientException e = thrown(SkillsClientException)
        e.message.contains("code=403 FORBIDDEN")
    }

    def "global badge admins cannot add a skill to a global badge for a project that they do not own"() {
        // Create first user and global badge
        def user1Service = createService("user1")
        def badge1 = createBadge(1, 1)
        user1Service.createGlobalBadge(badge1)

        // Create second user and skills
        def user2Service = createService("user2")
        def proj2 = createProject(2)
        def p2subj1 = createSubject(2, 1)
        def p2Skills = createSkills(10, 2, 1, 100)
        user2Service.createProjectAndSubjectAndSkills(proj2, p2subj1, p2Skills)

        when:
        user1Service.assignSkillToGlobalBadge(projectId: proj2.projectId, badgeId: badge1.badgeId, skillId: p2Skills[0].skillId)

        then:
        SkillsClientException e = thrown(SkillsClientException)
        e.message.contains("code=403 FORBIDDEN")
    }

    def "global badge admins cannot add a level to a global badge for a project that they do not own"() {
        // Create first user and badge
        def user1Service = createService("user1")
        def badge1 = createBadge(1, 1)
        user1Service.createGlobalBadge(badge1)

        // Create second user
        def user2Service = createService("user2")
        def proj2 = createProject(2)
        user2Service.createProject(proj2)

        when:
        user1Service.assignProjectLevelToGlobalBadge(projectId: proj2.projectId, badgeId: badge1.badgeId, level: "1")

        then:
        SkillsClientException e = thrown(SkillsClientException)
        e.message.contains("code=403 FORBIDDEN")
    }

    def "global badge admins can remove a skill to the global badge for a project that they do not own"() {
        // Create first user and global badge
        def user1Service = createService("user1")

        // Create second user and skills
        def user2Service = createService("user2")
        def proj2 = createProject(2)
        def p2subj1 = createSubject(2, 1)
        def p2Skills = createSkills(10, 2, 1, 100)
        user2Service.createProjectAndSubjectAndSkills(proj2, p2subj1, p2Skills)

        def badge1 = createBadge(1, 1)
        user2Service.createGlobalBadge(badge1)
        user2Service.assignSkillToGlobalBadge(projectId: proj2.projectId, badgeId: badge1.badgeId, skillId: p2Skills[0].skillId)
        user2Service.grantGlobalBadgeAdminRole(badge1.badgeId, user1Service.wsHelper.username)

        when:
        def result = user1Service.removeSkillFromGlobalBadge(projectId: proj2.projectId, badgeId: badge1.badgeId, skillId: p2Skills[0].skillId)

        then:
        result.success
    }

    def "global badge admins can remove a level from the global badge for a project that they do not own"() {
        // Create first user and badge
        def user1Service = createService("user1")

        // Create second user
        def user2Service = createService("user2")
        def proj2 = createProject(2)
        user2Service.createProject(proj2)
        def badge1 = createBadge(1, 1)
        user2Service.createGlobalBadge(badge1)
        user2Service.assignProjectLevelToGlobalBadge(projectId: proj2.projectId, badgeId: badge1.badgeId, level: "1")
        user2Service.grantGlobalBadgeAdminRole(badge1.badgeId, user1Service.wsHelper.username)

        when:
        def result = user1Service.removeProjectLevelFromGlobalBadge(projectId: proj2.projectId, badgeId: badge1.badgeId, level: "1")

        then:
        result.success
    }

    def "deleting a global badges also removes the user's admin role"() {
        // Create first user and global badge
        def user1Service = createService("user1")

        // Create second user and skills
        def user2Service = createService("user2")

        def badge1 = createBadge(1, 1)
        user2Service.createGlobalBadge(badge1)
        user2Service.grantGlobalBadgeAdminRole(badge1.badgeId, user1Service.wsHelper.username)


        when:
        List<UserRoleRepo.UserRoleWithAttrs> rolesBefore = userRoleRepo.findRoleWithAttrsByGlobalBadgeId(badge1.badgeId)
        def result = user1Service.deleteGlobalBadge(badge1.badgeId)
        List<UserRoleRepo.UserRoleWithAttrs> rolesAfter = userRoleRepo.findRoleWithAttrsByGlobalBadgeId(badge1.badgeId)

        then:
        result.success
        rolesBefore
        rolesBefore.role.userId.sort() == [user1Service.wsHelper.username, user2Service.wsHelper.username].sort()
        !rolesAfter
    }

    def "getAllGlobalBadges should only returns badges the current user is an admin for after updating the badge id"() {
        // Create first user and a global badge
        def user1Service = createService("user1")
        def badge1 = createBadge(1, 1)
        user1Service.createGlobalBadge(badge1)
        def badge2 = createBadge(1, 2)
        user1Service.createGlobalBadge(badge2)

        String originalBadgeId = badge1.badgeId
        String newBadgeId = 'newBadgeId'
        badge1.badgeId = newBadgeId

        when:
        user1Service.updateGlobalBadge(badge1, originalBadgeId)
        def user1Badges = user1Service.getAllGlobalBadges()
        def updatedBadge = user1Service.getGlobalBadge(newBadgeId)

        then:
        user1Badges.size() == 2
        user1Badges.badgeId.contains(newBadgeId)
        user1Badges.badgeId.sort() == [badge1.badgeId, badge2.badgeId].sort()

        updatedBadge
        updatedBadge.badgeId == newBadgeId
    }

    def "can remove myself when there are other admins"() {
        // Create first user and global badge
        def user1Service = createService("user1")

        // Create second user and skills
        def user2Service = createService("user2")

        def badge1 = createBadge(1, 1)
        user1Service.createGlobalBadge(badge1)
        user1Service.grantGlobalBadgeAdminRole(badge1.badgeId, user2Service.wsHelper.username)

        when:
        List<UserRoleRepo.UserRoleWithAttrs> rolesBefore = userRoleRepo.findRoleWithAttrsByGlobalBadgeId(badge1.badgeId)
        def result = user1Service.removeGlobalBadgeAdminRole(badge1.badgeId, "user1")
        List<UserRoleRepo.UserRoleWithAttrs> rolesAfter = userRoleRepo.findRoleWithAttrsByGlobalBadgeId(badge1.badgeId)

        then:
        result.success
        rolesBefore
        rolesBefore.role.userId.sort() == [user1Service.wsHelper.username, user2Service.wsHelper.username].sort()
        rolesAfter.role.userId == [user2Service.wsHelper.username]
    }

    def "can not remove myself when there are other admins"() {
        // Create first user and global badge
        def user1Service = createService("user1")

        def badge1 = createBadge(1, 1)
        user1Service.createGlobalBadge(badge1)

        when:
        user1Service.removeGlobalBadgeAdminRole(badge1.badgeId, "user1")

        then:
        SkillsClientException skillsClientException = thrown()
        skillsClientException.message.contains("Cannot delete roles for myself when there are no other admins")
    }
}
