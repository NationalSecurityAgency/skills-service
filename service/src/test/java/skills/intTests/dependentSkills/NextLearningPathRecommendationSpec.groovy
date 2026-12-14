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
package skills.intTests.dependentSkills

import org.springframework.beans.factory.annotation.Autowired
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.SkillsFactory
import skills.intTests.utils.SkillsService
import skills.storage.model.auth.RoleName
import skills.storage.model.auth.UserRole
import skills.storage.model.SkillDef
import skills.storage.model.SkillRelDef
import skills.storage.repos.SkillDefRepo
import skills.storage.repos.SkillRelDefRepo
import skills.storage.repos.UserRepo
import skills.storage.repos.UserRoleRepo

class NextLearningPathRecommendationSpec extends DefaultIntSpec {

    @Autowired
    UserRepo userRepo

    @Autowired
    UserRoleRepo userRoleRepo

    @Autowired
    SkillDefRepo skillDefRepo

    @Autowired
    SkillRelDefRepo skillRelDefRepo

    def "a legacy skills group cannot replace a supported successor recommendation"() {
        Map fixture = createFixture(1)
        String projectId = fixture.project.projectId
        Map current = fixture.skills.first()
        Map group = SkillsFactory.createSkillsGroup(1, 1, 10)
        skillsService.createSkill(group)
        skillsService.assignSkillToSkillsGroup(group.skillId, SkillsFactory.createSkill(1, 1, 3))
        group.enabled = true
        skillsService.createSkill(group)
        // Insert the kind of relationship older deployments could create through the admin API.
        SkillDef groupDef = skillDefRepo.findByProjectIdAndSkillIdIgnoreCaseAndType(projectId, group.skillId, SkillDef.ContainerType.SkillsGroup)
        SkillDef currentDef = skillDefRepo.findByProjectIdAndSkillIdIgnoreCaseAndType(projectId, current.skillId, SkillDef.ContainerType.Skill)
        skillRelDefRepo.save(new SkillRelDef(parent: groupDef, child: currentDef, type: SkillRelDef.RelationshipType.Dependence))
        Map successor = SkillsFactory.createSkill(1, 1, 2)
        skillsService.createSkill(successor)
        skillsService.addLearningPathPrerequisite(projectId, successor.skillId, current.skillId)
        complete(fixture, current)

        expect:
        path(fixture).nextItems*.skillId == [successor.skillId]
        path(fixture).nextAvailableItem.skillId == successor.skillId
    }

    def "recommend the next available prerequisite and advance through the chain"() {
        Map fixture = createFixture(5)
        List<Map> skills = fixture.skills
        skillsService.addLearningPathPrerequisite(fixture.project.projectId, skills[1].skillId, skills[0].skillId)
        skillsService.addLearningPathPrerequisite(fixture.project.projectId, skills[1].skillId, skills[2].skillId)
        skillsService.addLearningPathPrerequisite(fixture.project.projectId, skills[2].skillId, skills[3].skillId)
        skillsService.addLearningPathPrerequisite(fixture.project.projectId, skills[3].skillId, skills[4].skillId)
        complete(fixture, skills[0])

        expect:
        path(fixture).nextItems*.skillId == [skills[1].skillId]
        path(fixture).nextAvailableItem.skillId == skills[4].skillId
        path(fixture).nextAvailableItem.name == skills[4].name
        path(fixture).nextAvailableItem.subjectId == skills[4].subjectId

        when:
        complete(fixture, skills[4])

        then:
        path(fixture).nextAvailableItem.skillId == skills[3].skillId

        when:
        complete(fixture, skills[3])

        then:
        path(fixture).nextAvailableItem.skillId == skills[2].skillId

        when:
        complete(fixture, skills[2])

        then:
        path(fixture).nextAvailableItem.skillId == skills[1].skillId

        when:
        complete(fixture, skills[1])

        then:
        !path(fixture).nextAvailableItem
    }

    def "skip achieved successors and never recommend the current incomplete skill"() {
        Map fixture = createFixture(4)
        skillsService.addLearningPathPrerequisite(fixture.project.projectId, fixture.skills[1].skillId, fixture.skills[0].skillId)
        skillsService.addLearningPathPrerequisite(fixture.project.projectId, fixture.skills[2].skillId, fixture.skills[0].skillId)
        skillsService.addLearningPathPrerequisite(fixture.project.projectId, fixture.skills[1].skillId, fixture.skills[3].skillId)

        expect:
        Map incomplete = path(fixture)
        incomplete.nextItems*.skillId == [fixture.skills[1].skillId, fixture.skills[2].skillId]
        !incomplete.nextAvailableItem

        when:
        complete(fixture, fixture.skills[0])
        complete(fixture, fixture.skills[3])
        complete(fixture, fixture.skills[1])

        then:
        path(fixture).nextAvailableItem.skillId == fixture.skills[2].skillId
    }

    def "an inaccessible prerequisite blocks recommendations regardless of achievement"() {
        Map fixture = createFixture(2)
        Map sourceProject = SkillsFactory.createProject(2)
        List<Map> sourceSkills = SkillsFactory.createSkillsStartingAt(2, 9, 2, 1, 100)
        skillsService.createProjectAndSubjectAndSkills(sourceProject, SkillsFactory.createSubject(2, 1), sourceSkills)
        skillsService.shareSkill(sourceProject.projectId, sourceSkills[0].skillId, fixture.project.projectId)
        skillsService.addLearningPathPrerequisite(fixture.project.projectId, fixture.skills[1].skillId, fixture.skills[0].skillId)
        skillsService.addLearningPathPrerequisite(fixture.project.projectId, fixture.skills[1].skillId, sourceProject.projectId, sourceSkills[0].skillId)
        complete(fixture, fixture.skills[0])
        skillsService.changeSetting(sourceProject.projectId, 'invite_only',
                [projectId: sourceProject.projectId, setting: 'invite_only', value: 'true'])
        SkillsService learner = fixture.learner

        expect:
        !path(fixture).nextAvailableItem
        !path(fixture).toString().contains(sourceProject.name)

        when:
        String userId = learner.getUsername(learner.userName).toLowerCase()
        userRoleRepo.save(new UserRole(userId: userId, userRefId: userRepo.findByUserId(userId).id,
                projectId: sourceProject.projectId, roleName: RoleName.ROLE_PRIVATE_PROJECT_USER))
        Map available = path(fixture).nextAvailableItem

        then:
        available.projectId == sourceProject.projectId
        available.skillId == sourceSkills[0].skillId
        available.name == sourceSkills[0].name
        available.subjectId == sourceSkills[0].subjectId

        when:
        complete(fixture, sourceSkills[0])
        skillsService.deleteUserRole(userId, sourceProject.projectId, RoleName.ROLE_PRIVATE_PROJECT_USER.toString())

        then:
        !path(fixture).nextAvailableItem
    }

    def "recommend an unfinished prerequisite of a locked badge before the badge"() {
        Map fixture = createFixture(3)
        Map badge = SkillsFactory.createBadge()
        skillsService.createBadge(badge)
        skillsService.assignSkillToBadge([projectId: fixture.project.projectId, badgeId: badge.badgeId, skillId: fixture.skills[2].skillId])
        badge.enabled = true
        skillsService.createBadge(badge)
        skillsService.addLearningPathPrerequisite(fixture.project.projectId, badge.badgeId, fixture.skills[0].skillId)
        skillsService.addLearningPathPrerequisite(fixture.project.projectId, badge.badgeId, fixture.skills[1].skillId)
        complete(fixture, fixture.skills[0])

        expect:
        path(fixture).nextAvailableItem.skillId == fixture.skills[1].skillId

        when:
        complete(fixture, fixture.skills[1])

        then:
        path(fixture).nextAvailableItem.skillId == badge.badgeId
        path(fixture).nextAvailableItem.type == 'Badge'
    }

    def "skip a #window badge and recommend another available successor"() {
        Map fixture = createFixture(3)
        String projectId = fixture.project.projectId
        Date now = new Date()
        Map badge = SkillsFactory.createBadge() + [startDate: now + startOffset, endDate: now + endOffset]
        skillsService.createBadge(badge)
        skillsService.assignSkillToBadge([projectId: projectId, badgeId: badge.badgeId, skillId: fixture.skills[2].skillId])
        badge.enabled = true
        skillsService.createBadge(badge)
        skillsService.addLearningPathPrerequisite(projectId, badge.badgeId, fixture.skills[0].skillId)
        complete(fixture, fixture.skills[0])

        expect:
        Map onlyInactiveBadge = path(fixture)
        onlyInactiveBadge.nextItems*.skillId == [badge.badgeId]
        onlyInactiveBadge.nextAvailableItem == null

        when:
        skillsService.addLearningPathPrerequisite(projectId, fixture.skills[1].skillId, fixture.skills[0].skillId)
        Map withFallback = path(fixture)

        then:
        withFallback.nextItems*.skillId.toSet() == [badge.badgeId, fixture.skills[1].skillId].toSet()
        withFallback.nextAvailableItem.skillId == fixture.skills[1].skillId

        where:
        window     | startOffset | endOffset
        'expired'  | -14         | -7
        'upcoming' | 7           | 14
    }

    def "honor prerequisites inherited from a successor's containing badge"() {
        Map fixture = createFixture(3)
        Map badge = SkillsFactory.createBadge()
        skillsService.createBadge(badge)
        skillsService.assignSkillToBadge([projectId: fixture.project.projectId, badgeId: badge.badgeId, skillId: fixture.skills[1].skillId])
        badge.enabled = true
        skillsService.createBadge(badge)
        skillsService.addLearningPathPrerequisite(fixture.project.projectId, badge.badgeId, fixture.skills[2].skillId)
        skillsService.addLearningPathPrerequisite(fixture.project.projectId, fixture.skills[1].skillId, fixture.skills[0].skillId)
        complete(fixture, fixture.skills[0])

        expect:
        path(fixture).nextAvailableItem.skillId == fixture.skills[2].skillId

        when:
        complete(fixture, fixture.skills[2])

        then:
        path(fixture).nextAvailableItem.skillId == fixture.skills[1].skillId
    }

    def "do not expose a shared skill's native prerequisite graph as navigation destinations"() {
        Map fixture = createFixture(2)
        Map sourceProject = SkillsFactory.createProject(2)
        List<Map> sourceSkills = SkillsFactory.createSkillsStartingAt(2, 9, 2, 1, 100)
        skillsService.createProjectAndSubjectAndSkills(sourceProject, SkillsFactory.createSubject(2, 1), sourceSkills)
        skillsService.addLearningPathPrerequisite(sourceProject.projectId, sourceSkills[0].skillId, sourceSkills[1].skillId)
        skillsService.shareSkill(sourceProject.projectId, sourceSkills[0].skillId, fixture.project.projectId)
        skillsService.addLearningPathPrerequisite(fixture.project.projectId, fixture.skills[1].skillId, fixture.skills[0].skillId)
        skillsService.addLearningPathPrerequisite(fixture.project.projectId, fixture.skills[1].skillId, sourceProject.projectId, sourceSkills[0].skillId)
        complete(fixture, fixture.skills[0])

        expect:
        !path(fixture).nextAvailableItem
        !path(fixture).toString().contains(sourceSkills[1].skillId)

        when:
        complete(fixture, sourceSkills[1])

        then:
        !path(fixture).nextAvailableItem
    }

    def "recommendations respect the version limit and all-versions sentinel"() {
        Map fixture = createFixture(2, [0, 1])
        skillsService.addLearningPathPrerequisite(fixture.project.projectId, fixture.skills[1].skillId, fixture.skills[0].skillId)
        complete(fixture, fixture.skills[0])

        expect:
        !path(fixture, 0).nextAvailableItem
        path(fixture, -1).nextAvailableItem.skillId == fixture.skills[1].skillId
    }

    def "achieved prerequisites do not reopen their own unfinished prerequisite branches"() {
        Map fixture = createFixture(4)
        skillsService.addLearningPathPrerequisite(fixture.project.projectId, fixture.skills[1].skillId, fixture.skills[0].skillId)
        skillsService.addLearningPathPrerequisite(fixture.project.projectId, fixture.skills[1].skillId, fixture.skills[2].skillId)
        complete(fixture, fixture.skills[0])
        complete(fixture, fixture.skills[2])
        skillsService.addLearningPathPrerequisite(fixture.project.projectId, fixture.skills[2].skillId, fixture.skills[3].skillId)

        expect:
        path(fixture).nextAvailableItem.skillId == fixture.skills[1].skillId
    }

    def "skip an unavailable branch and offer another unfinished successor"() {
        Map fixture = createFixture(4)
        skillsService.addLearningPathPrerequisite(fixture.project.projectId, fixture.skills[1].skillId, fixture.skills[0].skillId)
        skillsService.addLearningPathPrerequisite(fixture.project.projectId, fixture.skills[1].skillId, fixture.skills[3].skillId)
        skillsService.addLearningPathPrerequisite(fixture.project.projectId, fixture.skills[2].skillId, fixture.skills[0].skillId)
        complete(fixture, fixture.skills[0])
        // Disabled skills cannot be added as dependencies through the admin API. Exercise an existing disabled dependency.
        SkillDef disabled = skillDefRepo.findByProjectIdAndSkillId(fixture.project.projectId, fixture.skills[3].skillId)
        disabled.enabled = 'false'
        skillDefRepo.save(disabled)

        expect:
        path(fixture).nextAvailableItem.skillId == fixture.skills[2].skillId
    }

    def "an administrator viewing another learner cannot borrow that learner's private project membership"() {
        List<String> users = getRandomUsers(2)
        SkillsService learner = createService(users[0])
        SkillsService sourceOwner = createService(users[1])
        Map fixture = createFixture(2, null, learner)
        Map sourceProject = SkillsFactory.createProject(2)
        List<Map> sourceSkills = SkillsFactory.createSkillsStartingAt(2, 9, 2, 1, 100)
        sourceOwner.createProjectAndSubjectAndSkills(sourceProject, SkillsFactory.createSubject(2, 1), sourceSkills)
        sourceOwner.shareSkill(sourceProject.projectId, sourceSkills[0].skillId, fixture.project.projectId)
        skillsService.addLearningPathPrerequisite(fixture.project.projectId, fixture.skills[1].skillId, fixture.skills[0].skillId)
        skillsService.addLearningPathPrerequisite(fixture.project.projectId, fixture.skills[1].skillId, sourceProject.projectId, sourceSkills[0].skillId)
        complete(fixture, fixture.skills[0])
        sourceOwner.changeSetting(sourceProject.projectId, 'invite_only',
                [projectId: sourceProject.projectId, setting: 'invite_only', value: 'true'])
        String userId = learner.getUsername(learner.userName).toLowerCase()
        userRoleRepo.save(new UserRole(userId: userId, userRefId: userRepo.findByUserId(userId).id,
                projectId: sourceProject.projectId, roleName: RoleName.ROLE_PRIVATE_PROJECT_USER))

        when:
        Map own = path(fixture)
        Map preview = skillsService.wsHelper.apiGet(
                "/projects/${fixture.project.projectId}/skills/${fixture.skills[0].skillId}/learningPath",
                [userId: userId, idType: 'ID', includeBadgeSkills: false])

        then:
        own.nextAvailableItem.projectId == sourceProject.projectId
        own.nextAvailableItem.skillId == sourceSkills[0].skillId
        !preview.nextAvailableItem
        !preview.toString().contains(sourceProject.name)
    }

    private Map createFixture(int numSkills, List<Integer> versions = null, SkillsService learner = null) {
        Map project = SkillsFactory.createProject()
        List<Map> skills = versions == null ? SkillsFactory.createSkills(numSkills, 1, 1, 100) : SkillsFactory.createSkillsWithDifferentVersions(versions)
        skills.each { Map skill -> skill.pointIncrement = 100 }
        skillsService.createProjectAndSubjectAndSkills(project, SkillsFactory.createSubject(), skills)
        return [project: project, skills: skills, learner: learner ?: createService(getRandomUsers(1)[0])]
    }

    private void complete(Map fixture, Map skill) {
        SkillsService learner = fixture.learner
        skillsService.addSkill(skill, learner.userName, new Date())
    }

    private static Map path(Map fixture, Integer version = null) {
        SkillsService learner = fixture.learner
        Map params = [includeBadgeSkills: false]
        if (version != null) params.version = version
        return learner.wsHelper.apiGet("/projects/${fixture.project.projectId}/skills/${fixture.skills[0].skillId}/learningPath",
                params)
    }
}
