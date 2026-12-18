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
package skills.intTests.clientDisplay

import groovy.json.JsonOutput
import groovy.util.logging.Slf4j
import org.springframework.http.HttpStatus
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.QuizDefFactory
import skills.intTests.utils.SkillsClientException
import skills.intTests.utils.SkillsFactory
import skills.intTests.utils.SkillsService
import skills.storage.model.QuizDefParent
import skills.storage.model.SkillDef
import spock.lang.IgnoreIf

import java.time.Instant

@Slf4j
class ClientDisplayGlobalBadgesSpec extends DefaultIntSpec {
    String projId = SkillsFactory.defaultProjId
    String globalBadgeId = 'GlobalBadge1'

    def "badge summaries only include achievement and performance dates from projects the caller can read learner progress in"() {
        List<String> users = getRandomUsers(2)
        SkillsService reviewer = createService(users[0])
        SkillsService learner = createService(users[1])
        Map viewingProject = SkillsFactory.createProject(1)
        Map otherProject = SkillsFactory.createProject(2)
        Map localSkill = SkillsFactory.createSkill(1, 1, 1)
        Map otherSkill = SkillsFactory.createSkill(2, 1, 1)
        localSkill.pointIncrement = 100
        otherSkill.pointIncrement = 100
        skillsService.createProjectAndSubjectAndSkills(viewingProject, SkillsFactory.createSubject(1, 1), [localSkill])
        skillsService.createProjectAndSubjectAndSkills(otherProject, SkillsFactory.createSubject(2, 1), [otherSkill])
        skillsService.addProjectAdmin(viewingProject.projectId, reviewer.userName)

        Map badge = [badgeId: globalBadgeId, name: 'Badge 1']
        skillsService.createGlobalBadge(badge)
        skillsService.assignSkillToGlobalBadge(projectId: viewingProject.projectId, badgeId: globalBadgeId, skillId: localSkill.skillId)
        skillsService.assignSkillToGlobalBadge(projectId: otherProject.projectId, badgeId: globalBadgeId, skillId: otherSkill.skillId)
        badge.enabled = true
        skillsService.updateGlobalBadge(badge)

        Date localPerformance = Date.from(Instant.now().minusSeconds(10_800))
        Date otherAchievement = new Date() - 1
        Date otherPerformance = Date.from(Instant.now().minusSeconds(3_600))
        skillsService.addSkill(localSkill, learner.userName, localPerformance)
        skillsService.addSkill(otherSkill, learner.userName, otherAchievement)
        assert skillsService.bulkAddSkill(otherSkill, [learner.userName], otherPerformance, true).body.userIdsAppliedCount == 1

        when:
        Map preview = reviewer.getBadgeSummary(learner.userName, viewingProject.projectId, globalBadgeId, null, true)
        Map own = learner.getBadgeSummary(null, viewingProject.projectId, globalBadgeId, null, true)

        then:
        Map localSkillPreview = preview.skills.find { it.projectId == viewingProject.projectId }
        Instant.parse(localSkillPreview.achievedOn) == localPerformance.toInstant()
        Instant.parse(localSkillPreview.mostRecentlyPerformedOn) == localPerformance.toInstant()
        Map otherSkillPreview = preview.skills.find { it.projectId == otherProject.projectId }
        otherSkillPreview.points == otherSkill.pointIncrement
        otherSkillPreview.achievedOn == null
        otherSkillPreview.mostRecentlyPerformedOn == null
        Map otherSkillOwn = own.skills.find { it.projectId == otherProject.projectId }
        Instant.parse(otherSkillOwn.achievedOn) == otherAchievement.toInstant()
        Instant.parse(otherSkillOwn.mostRecentlyPerformedOn) == otherPerformance.toInstant()
    }

    @IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
    def "project-scoped learners receive retained dates for cross-project global badge requirements"() {
        SkillsService learner = createService(getRandomUsers(1).first())
        Map viewingProject = SkillsFactory.createProject(1)
        Map skillProject = SkillsFactory.createProject(2)
        Map skill = SkillsFactory.createSkill(2, 1, 1)
        skill.pointIncrement = 100
        skillsService.createProject(viewingProject)
        skillsService.createProjectAndSubjectAndSkills(skillProject, SkillsFactory.createSubject(2, 1), [skill])

        Map badge = [badgeId: globalBadgeId, name: 'Global Badge']
        skillsService.createGlobalBadge(badge)
        skillsService.assignProjectLevelToGlobalBadge(projectId: viewingProject.projectId, badgeId: globalBadgeId, level: '1')
        skillsService.assignSkillToGlobalBadge(skillProject.projectId, globalBadgeId, skill.skillId)
        badge.enabled = true
        skillsService.updateGlobalBadge(badge)

        Date achievedOn = new Date() - 1
        Date performedOn = new Date()
        skillsService.addSkill(skill, learner.userName, achievedOn)
        assert skillsService.bulkAddSkill(skill, [learner.userName], performedOn, true).body.userIdsAppliedCount == 1
        String projectPath = "/projects/${viewingProject.projectId}"
        skillsService.setProxyCredentials(viewingProject.projectId, skillsService.getClientSecret(viewingProject.projectId))
        String token = skillsService.wsHelper.getTokenForUser(learner.userName)

        when:
        Map summary = skillsService.wsHelper.proxyApiGet(token, "${projectPath}/badges/${globalBadgeId}/summary", 'api', [global: true])
        List<Map> badges = skillsService.wsHelper.proxyApiGet(token, "${projectPath}/badges/summary")
        Map detail = skillsService.wsHelper.proxyApiGet(token, "${projectPath}/projects/${skillProject.projectId}/skills/${skill.skillId}/summary")

        then:
        [summary.skills.first(), badges.find { it.badgeId == globalBadgeId }.skills.first(), detail].each { Map row ->
            assert row.skillId == skill.skillId
            assert Instant.parse(row.achievedOn) == achievedOn.toInstant()
            assert Instant.parse(row.mostRecentlyPerformedOn) == performedOn.toInstant()
        }
    }

    def "badges summary for a project - one badge"() {
        String userId = "user1"

        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj = SkillsFactory.createSubject(1, 1)
        List<Map> proj1_skills = SkillsFactory.createSkills(3, 1, 1)

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj)
        skillsService.createSkills(proj1_skills)

        Map badge = [badgeId: globalBadgeId, name: 'Badge 1', description: 'This is a first badge', iconClass: "fa fa-seleted-icon"]
        badge.helpUrl = "http://foo.org"
        skillsService.createGlobalBadge(badge)
        skillsService.assignProjectLevelToGlobalBadge(projectId: projId, badgeId: badge.badgeId, level: "3")
        skillsService.assignSkillToGlobalBadge(projectId: projId, badgeId: badge.badgeId, skillId: proj1_skills.get(0).skillId)
        badge.enabled  = 'true'
        skillsService.updateGlobalBadge(badge, badge.badgeId)

        when:
        def summaries = skillsService.getBadgesSummary(userId, projId)
        then:
        summaries.size() == 1
        def summary = summaries.first()
        summary.badge == "Badge 1"
        summary.badgeId == globalBadgeId
        summary.global
        !summary.gem
        !summary.startDate
        !summary.endDate
        summary.numTotalSkills == 2
        summary.numSkillsAchieved == 0
        summary.iconClass == "fa fa-seleted-icon"
        summary.helpUrl == "http://foo.org"
    }

    def "badges summary for a project - one badge - achieved"() {
        String userId = "user1"

        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj = SkillsFactory.createSubject(1, 1)
        List<Map> proj1_skills = SkillsFactory.createSkills(3, 1, 1)
        proj1_skills.each{
            it.pointIncrement = 40
        }

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj)
        skillsService.createSkills(proj1_skills)

        Map badge = [badgeId: globalBadgeId, name: 'Badge 1', description: 'This is a first badge', iconClass: "fa fa-seleted-icon",]
        skillsService.createGlobalBadge(badge)
        skillsService.assignSkillToGlobalBadge(projectId: projId, badgeId: badge.badgeId, skillId: proj1_skills.get(0).skillId)
        badge.enabled  = 'true'
        skillsService.updateGlobalBadge(badge, badge.badgeId)

        skillsService.addSkill([projectId: proj1.projectId, skillId: proj1_skills.get(0).skillId], userId, new Date())

        when:
        def summaries = skillsService.getBadgesSummary(userId, proj1.projectId)
        then:
        summaries.size() == 1
        def summary = summaries.first()
        summary.badge == "Badge 1"
        summary.badgeId == globalBadgeId
        summary.global
        !summary.gem
        !summary.startDate
        !summary.endDate
        summary.numTotalSkills == 1
        summary.numSkillsAchieved == 1
        summary.iconClass == "fa fa-seleted-icon"
    }

    def "badges summary for a project level - one badge - achieved"() {
        String userId = "user1"

        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj = SkillsFactory.createSubject(1, 1)
        List<Map> proj1_skills = SkillsFactory.createSkills(3, 1, 1)
        proj1_skills.each{
            it.pointIncrement = 40
        }

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj)
        skillsService.createSkills(proj1_skills)

        Map badge = [badgeId: globalBadgeId, name: 'Badge 1', description: 'This is a first badge', iconClass: "fa fa-seleted-icon",]
        skillsService.createGlobalBadge(badge)
//        skillsService.assignSkillToGlobalBadge(projectId: projId, badgeId: badge.badgeId, skillId: proj1_skills.get(0).skillId)

        skillsService.assignProjectLevelToGlobalBadge(projectId: proj1.projectId, badgeId: badge.badgeId, level: "1")
        badge.enabled = "true"
        skillsService.updateGlobalBadge(badge)

        skillsService.addSkill([projectId: proj1.projectId, skillId: proj1_skills.get(0).skillId], userId, new Date())

        when:
        def summaries = skillsService.getBadgesSummary(userId, proj1.projectId)
        then:
        summaries.size() == 1
        def summary = summaries.first()
        summary.badge == "Badge 1"
        summary.badgeId == globalBadgeId
        summary.global
        !summary.gem
        !summary.startDate
        !summary.endDate
        summary.numTotalSkills == 1
        summary.numSkillsAchieved == 1
        summary.projectLevelsAndSkillsSummaries.projectLevel.achievedLevel[0] >= summary.projectLevelsAndSkillsSummaries.projectLevel.requiredLevel[0]
        summary.iconClass == "fa fa-seleted-icon"
    }


    def "badges summary for a project - few badges"() {
        String userId = "user1"

        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj = SkillsFactory.createSubject(1, 1)
        List<Map> proj1_skills = SkillsFactory.createSkills(5, 1, 1)
        proj1_skills.each{
            it.pointIncrement = 40
        }

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj)
        skillsService.createSkills(proj1_skills)

        List<String> badgeIds = (1..3).collect({ "${globalBadgeId}${it}".toString()})
        List badges = []
        badgeIds.each {
            Map badge = [badgeId: it, name: it, description: "This is ${it}".toString(), iconClass: "fa fa-${it}".toString(),]
            skillsService.createGlobalBadge(badge)
            badges.add(badge)
        }

        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: badgeIds.get(0), skillId: proj1_skills.get(0).skillId])
        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: badgeIds.get(0), skillId: proj1_skills.get(1).skillId])
        skillsService.addSkill([projectId: proj1.projectId, skillId: proj1_skills.get(0).skillId], userId, new Date())

        skillsService.assignProjectLevelToGlobalBadge(projectId: proj1.projectId, badgeId: badgeIds.get(1), level: "3")

        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: badgeIds.get(2), skillId: proj1_skills.get(0).skillId])
        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: badgeIds.get(2), skillId: proj1_skills.get(1).skillId])
        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: badgeIds.get(2), skillId: proj1_skills.get(2).skillId])
        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: badgeIds.get(2), skillId: proj1_skills.get(3).skillId])
        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: badgeIds.get(2), skillId: proj1_skills.get(4).skillId])

        badges.each {
            it.enabled = "true"
            skillsService.updateGlobalBadge(it)
        }


        when:
        def summaries = skillsService.getBadgesSummary(userId, proj1.projectId)
        then:
        summaries.size() == 3
        summaries.get(0).badge == badgeIds[0]
        summaries.get(0).badgeId == badgeIds[0]
        summaries.get(0).iconClass == "fa fa-${badgeIds[0]}"
        summaries.get(0).numSkillsAchieved == 1
        summaries.get(0).numTotalSkills == 2

        summaries.get(1).badge == badgeIds[1]
        summaries.get(1).badgeId == badgeIds[1]
        summaries.get(1).iconClass == "fa fa-${badgeIds[1]}"
        summaries.get(1).numSkillsAchieved == 0
        summaries.get(1).numTotalSkills == 1

        summaries.get(2).badge == badgeIds[2]
        summaries.get(2).badgeId == badgeIds[2]
        summaries.get(2).iconClass == "fa fa-${badgeIds[2]}"
        summaries.get(2).numSkillsAchieved == 1
        summaries.get(2).numTotalSkills == 5

        cleanup:
        badgeIds.each {
            deleteGlobalBadgeIfExists(it)
        }
    }

    def "single badge summary"() {
        String userId = "user1"

        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj = SkillsFactory.createSubject(1, 1)
        List<Map> proj1_skills = SkillsFactory.createSkills(3, 1, 1)

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj)
        skillsService.createSkills(proj1_skills)

        Map badge = [badgeId: globalBadgeId, name: 'Badge 1', description: 'This is a first badge', iconClass: "fa fa-seleted-icon",]
        skillsService.createGlobalBadge(badge)
        skillsService.assignSkillToGlobalBadge(projectId: projId, badgeId: badge.badgeId, skillId: proj1_skills.get(0).skillId)
        badge.enabled = "true"
        skillsService.updateGlobalBadge(badge)

        when:
        def summary = skillsService.getBadgeSummary(userId, proj1.projectId, globalBadgeId, -1, true)
        then:
        summary.badge == "Badge 1"
        summary.badgeId == globalBadgeId
        summary.global
        !summary.gem
        !summary.startDate
        !summary.endDate
        summary.numTotalSkills == 1
        summary.numSkillsAchieved == 0
        summary.iconClass == "fa fa-seleted-icon"
        summary.skills.size() == 1
        summary.skills.get(0).skillId == proj1_skills.get(0).skillId
        summary.skills.get(0).skill == proj1_skills.get(0).name
        summary.skills.get(0).pointIncrement == proj1_skills.get(0).pointIncrement
        summary.skills.get(0).pointIncrementInterval == proj1_skills.get(0).pointIncrementInterval
        summary.skills.get(0).totalPoints == proj1_skills.get(0).numPerformToCompletion * proj1_skills.get(0).pointIncrement
        summary.skills.get(0).points == 0
        summary.skills.get(0).todaysPoints == 0
        !summary.skills.get(0).crossProject
        !summary.skills.get(0).description
        !summary.dependencyInfo
    }

    def "single badge summary - achieved skill"() {
        String userId = "user1"

        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj = SkillsFactory.createSubject(1, 1)
        List<Map> proj1_skills = SkillsFactory.createSkills(3, 1, 1)
        proj1_skills.each{
            it.pointIncrement = 40
        }

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj)
        skillsService.createSkills(proj1_skills)

        Map badge = [badgeId: globalBadgeId, name: 'Badge 1', description: 'This is a first badge', iconClass: "fa fa-seleted-icon",]
        skillsService.createGlobalBadge(badge)

        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: globalBadgeId, skillId: proj1_skills.get(0).skillId])
        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: globalBadgeId, skillId: proj1_skills.get(1).skillId])
        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: globalBadgeId, skillId: proj1_skills.get(2).skillId])
        badge.enabled = "true"
        skillsService.updateGlobalBadge(badge)

        skillsService.addSkill([projectId: proj1.projectId, skillId: proj1_skills.get(0).skillId], userId, new Date())

        when:
        def summary = skillsService.getBadgeSummary(userId, proj1.projectId, globalBadgeId, -1, true)
        then:
        summary.badge == "Badge 1"
        summary.badgeId == globalBadgeId
        summary.global
        !summary.gem
        !summary.startDate
        !summary.endDate
        summary.numTotalSkills == 3
        summary.numSkillsAchieved == 1
        summary.iconClass == "fa fa-seleted-icon"
        summary.skills.size() == 3
        def skill1 = summary.skills.find { it.skillId == proj1_skills.get(0).skillId }
        skill1.totalPoints == 40
        skill1.todaysPoints == 40
        skill1.points == 40
        !summary.dependencyInfo

        def skill2 = summary.skills.find { it.skillId == proj1_skills.get(1).skillId }
        skill2.todaysPoints == 0
        skill2.points == 0

        def skill3 = summary.skills.find { it.skillId == proj1_skills.get(2).skillId }
        skill3.todaysPoints == 0
        skill3.points == 0
    }

    def "single badge summary - with dependency info"() {
        String userId = "user1"

        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj = SkillsFactory.createSubject(1, 1)
        List<Map> proj1_skills = SkillsFactory.createSkills(4, 1, 1)
        proj1_skills.each{
            it.pointIncrement = 40
        }

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj)
        skillsService.createSkills(proj1_skills)

//        String badge1 = "badge1"
//        skillsService.addBadge([projectId: proj1.projectId, badgeId: badge1, name: 'Badge 1', description: 'This is a first badge', iconClass: "fa fa-seleted-icon",])
//        skillsService.assignSkillToBadge([projectId: proj1.projectId, badgeId: badge1, skillId: proj1_skills.get(0).skillId])
//        skillsService.assignSkillToBadge([projectId: proj1.projectId, badgeId: badge1, skillId: proj1_skills.get(1).skillId])


        Map badge = [badgeId: globalBadgeId, name: 'Badge 1', description: 'This is a first badge', iconClass: "fa fa-seleted-icon",]
        skillsService.createGlobalBadge(badge)

        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: globalBadgeId, skillId: proj1_skills.get(0).skillId])
        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: globalBadgeId, skillId: proj1_skills.get(1).skillId])
        badge.enabled = "true"
        skillsService.updateGlobalBadge(badge)

        skillsService.addLearningPathPrerequisite(proj1.projectId, proj1_skills.get(1).skillId, proj1_skills.get(2).skillId)
        skillsService.addLearningPathPrerequisite(proj1.projectId, proj1_skills.get(1).skillId, proj1_skills.get(3).skillId)

        skillsService.addSkill([projectId: proj1.projectId, skillId: proj1_skills.get(0).skillId], userId, new Date())

        when:
        def summary = skillsService.getBadgeSummary(userId, proj1.projectId, globalBadgeId, -1, true)
        then:
        summary.badge == "Badge 1"
        summary.badgeId == globalBadgeId
        summary.global

        !summary.skills.find { it.skillId == proj1_skills.get(0).skillId }.dependencyInfo

        def skill1 = summary.skills.find { it.skillId == proj1_skills.get(1).skillId }
        skill1.dependencyInfo.numDirectDependents == 2
        !skill1.dependencyInfo.achieved
    }

    def "single badge summary - with achieved dependency info"() {
        String userId = "user1"

        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj = SkillsFactory.createSubject(1, 1)
        List<Map> proj1_skills = SkillsFactory.createSkills(4, 1, 1)
        proj1_skills.each{
            it.pointIncrement=25
        }

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj)
        skillsService.createSkills(proj1_skills)

        String badge1Id = "badge1"
        def badge = [projectId: proj1.projectId, badgeId: badge1Id, name: 'Badge 1', description: 'This is a first badge', iconClass: "fa fa-seleted-icon",]
        skillsService.addBadge(badge)
        skillsService.assignSkillToBadge([projectId: proj1.projectId, badgeId: badge1Id, skillId: proj1_skills.get(0).skillId])
        skillsService.assignSkillToBadge([projectId: proj1.projectId, badgeId: badge1Id, skillId: proj1_skills.get(1).skillId])

        badge.enabled = "true"
        skillsService.addBadge(badge)

        skillsService.addLearningPathPrerequisite(proj1.projectId, proj1_skills.get(1).skillId, proj1_skills.get(2).skillId)
        skillsService.addLearningPathPrerequisite(proj1.projectId, proj1_skills.get(1).skillId, proj1_skills.get(3).skillId)

        skillsService.addSkill([projectId: proj1.projectId, skillId: proj1_skills.get(2).skillId], userId, new Date())
        skillsService.addSkill([projectId: proj1.projectId, skillId: proj1_skills.get(3).skillId], userId, new Date())

        when:
        def summary = skillsService.getBadgeSummary(userId, proj1.projectId, badge1Id)
        then:
        summary.badge == "Badge 1"
        summary.badgeId == "badge1"

        !summary.skills.find { it.skillId == proj1_skills.get(0).skillId }.dependencyInfo

        def skill1 = summary.skills.find { it.skillId == proj1_skills.get(1).skillId }
        skill1.dependencyInfo.numDirectDependents == 2
        skill1.dependencyInfo.achieved
    }

    def "single badge summary with only level dependencies should not appear completed due to subject level achievements" () {
        //steps
        //create 2 projects
        //create 2 subjects in one project
        //make sure user has achieved level 1 in project 1 and level 2 in project 1 subject 1
        //make sure user has achieved level 2 in project 2
        //create global badge which requires project 1 level 2 and project 2 level 2

        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj = SkillsFactory.createSubject(1, 1)
        List<Map> proj1_skills = SkillsFactory.createSkills(4, 1, 1)
        proj1_skills.each{
            it.pointIncrement=25
        }

        def proj1_subj2 = SkillsFactory.createSubject(1, 2)
        def proj1_subj2_skills = SkillsFactory.createSkills(4, 1, 2)
        proj1_subj2_skills.each {
            it.pointIncrement = 100
        }


        def proj2 = SkillsFactory.createProject(2)
        def proj2_subj1 = SkillsFactory.createSubject(2, 1)
        List<Map> proj2_skills = SkillsFactory.createSkills(5, 2)
        proj2_skills.each {
            it.pointIncrement = 25
        }

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj)
        skillsService.createSkills(proj1_skills)
        skillsService.createSubject(proj1_subj2)
        skillsService.createSkills(proj1_subj2_skills)
        skillsService.createProject(proj2)
        skillsService.createSubject(proj2_subj1)
        skillsService.createSkills(proj2_skills)

        Map badge = [badgeId: globalBadgeId, name: 'Badge 1', description: 'This is a first badge', iconClass: "fa fa-seleted-icon",]
        skillsService.createGlobalBadge(badge)
        skillsService.assignProjectLevelToGlobalBadge(projectId: proj1.projectId, badgeId: globalBadgeId, level: "2")
        skillsService.assignProjectLevelToGlobalBadge(projectId: proj2.projectId, badgeId: globalBadgeId, level: "2")
        badge.enabled = true
        skillsService.updateGlobalBadge(badge)

        String user = getRandomUsers(1)[0]
        skillsService.addSkill([projectId: proj1.projectId, skillId: proj1_skills.get(0).skillId], user, new Date())
        skillsService.addSkill([projectId: proj1.projectId, skillId: proj1_skills.get(1).skillId], user, new Date())
        skillsService.addSkill([projectId: proj2.projectId, skillId: proj2_skills.get(0).skillId], user, new Date())
        skillsService.addSkill([projectId: proj2.projectId, skillId: proj2_skills.get(1).skillId], user, new Date())

        when:
        def proj1level = skillsService.getUserLevel(proj1.projectId, user)
        def proj2level = skillsService.getUserLevel(proj2.projectId, user)

        def summary = skillsService.getBadgeSummary(user, proj1.projectId, globalBadgeId, -1, true)

        then:
        proj1level == 1
        proj2level == 2
        summary.projectLevelsAndSkillsSummaries.find {it.projectId == proj1.projectId}.projectLevel.requiredLevel == 2
        summary.projectLevelsAndSkillsSummaries.find {it.projectId == proj1.projectId}.projectLevel.achievedLevel == proj1level
        summary.projectLevelsAndSkillsSummaries.find {it.projectId == proj2.projectId}.projectLevel.requiredLevel == 2
        summary.projectLevelsAndSkillsSummaries.find {it.projectId == proj2.projectId}.projectLevel.achievedLevel == proj2level
    }

    def "project summary should return achieved badges summary"(){
        String userId = "user1"

        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj = SkillsFactory.createSubject(1, 1)
        List<Map> proj1_skills = SkillsFactory.createSkills(4, 1, 1)

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj)
        skillsService.createSkills(proj1_skills)

        Map badge = [badgeId: globalBadgeId, name: 'Badge 1', description: 'This is a first badge', iconClass: "fa fa-seleted-icon",]
        skillsService.createGlobalBadge(badge)

        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: globalBadgeId, skillId: proj1_skills.get(0).skillId])
        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: globalBadgeId, skillId: proj1_skills.get(1).skillId])

        badge.enabled  = 'true'
        skillsService.updateGlobalBadge(badge, badge.badgeId)

        when:
        def summary = skillsService.getSkillSummary(userId, proj1.projectId)
        then:
        summary.badges.numBadgesCompleted == 0
        summary.badges.enabled
    }

    def "project summary should return achieved badges summary - badges completed"(){
        String userId = "user1"

        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj = SkillsFactory.createSubject(1, 1)
        List<Map> proj1_skills = SkillsFactory.createSkills(4, 1, 1)
        proj1_skills.each{
            it.pointIncrement = 25
        }

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj)
        skillsService.createSkills(proj1_skills)

        Map badge = [badgeId: globalBadgeId, name: 'Badge 1', description: 'This is a first badge', iconClass: "fa fa-seleted-icon",]
        skillsService.createGlobalBadge(badge)

        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: globalBadgeId, skillId: proj1_skills.get(0).skillId])
        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: globalBadgeId, skillId: proj1_skills.get(1).skillId])
        badge.enabled  = 'true'
        skillsService.updateGlobalBadge(badge, badge.badgeId)

        skillsService.addSkill([projectId: proj1.projectId, skillId: proj1_skills.get(0).skillId], userId, new Date())
        def res = skillsService.addSkill([projectId: proj1.projectId, skillId: proj1_skills.get(1).skillId], userId, new Date())

        when:
        def summary = skillsService.getSkillSummary(userId, proj1.projectId)
        then:
        summary.badges.numBadgesCompleted == 1
        summary.badges.enabled
    }

    def "badges summaries are returned sorted by displayOrder"() {
        String userId = "user1"

        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj = SkillsFactory.createSubject(1, 1)
        List<Map> proj1_skills = SkillsFactory.createSkills(5, 1, 1, 20)

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj)
        skillsService.createSkills(proj1_skills)

        List<String> badgeIds = (1..3).collect({ "${globalBadgeId}${it}".toString()})
        List badges = []
        badgeIds.each {
            Map badge = [badgeId: it, name: it, description: "This is ${it}".toString(), iconClass: "fa fa-${it}".toString(),]
            skillsService.createGlobalBadge(badge)
            badges.add(badge)
        }

        skillsService.changeGlobalBadgeDisplayOrder([badgeId: badgeIds[0]], 1)
        skillsService.changeGlobalBadgeDisplayOrder([badgeId: badgeIds[0]], 2)
        skillsService.changeGlobalBadgeDisplayOrder([badgeId: badgeIds[2]], 0)

        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: badgeIds.get(0), skillId: proj1_skills.get(0).skillId])
        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: badgeIds.get(0), skillId: proj1_skills.get(1).skillId])
        skillsService.addSkill([projectId: proj1.projectId, skillId: proj1_skills.get(0).skillId], userId, new Date())

        skillsService.assignProjectLevelToGlobalBadge(projectId: proj1.projectId, badgeId: badgeIds.get(1), level: "3")

        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: badgeIds.get(2), skillId: proj1_skills.get(0).skillId])
        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: badgeIds.get(2), skillId: proj1_skills.get(1).skillId])
        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: badgeIds.get(2), skillId: proj1_skills.get(2).skillId])
        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: badgeIds.get(2), skillId: proj1_skills.get(3).skillId])
        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: badgeIds.get(2), skillId: proj1_skills.get(4).skillId])

        badges.each {
            it.enabled = "true"
            skillsService.updateGlobalBadge(it)
        }

        when:
        def summaries = skillsService.getBadgesSummary(userId, proj1.projectId)
        then:
        summaries.size() == 3
        summaries.get(2).badge == badgeIds[0]
        summaries.get(2).badgeId == badgeIds[0]
        summaries.get(2).iconClass == "fa fa-${badgeIds[0]}"
        summaries.get(2).numSkillsAchieved == 1
        summaries.get(2).numTotalSkills == 2

        summaries.get(1).badge == badgeIds[1]
        summaries.get(1).badgeId == badgeIds[1]
        summaries.get(1).iconClass == "fa fa-${badgeIds[1]}"
        summaries.get(1).numSkillsAchieved == 0
        summaries.get(1).numTotalSkills == 1

        summaries.get(0).badge == badgeIds[2]
        summaries.get(0).badgeId == badgeIds[2]
        summaries.get(0).iconClass == "fa fa-${badgeIds[2]}"
        summaries.get(0).numSkillsAchieved == 1
        summaries.get(0).numTotalSkills == 5

        cleanup:
        badgeIds.each {
            deleteGlobalBadgeIfExists(it)
        }
    }

    def "badge skill summaries from within a different project"() {

        String userId = "user1"

        def proj1 = SkillsFactory.createProject(1)
        def proj2 = SkillsFactory.createProject(2)
        def proj1_subj = SkillsFactory.createSubject(1, 1)
        def proj2_subj = SkillsFactory.createSubject(2, 2)
        List<Map> proj1_skills = SkillsFactory.createSkills(2, 1, 1, 50)
        List<Map> proj2_skills = SkillsFactory.createSkills(2, 2, 2, 50)

        skillsService.createProject(proj1)
        skillsService.createProject(proj2)
        skillsService.createSubject(proj1_subj)
        skillsService.createSubject(proj2_subj)
        skillsService.createSkills(proj1_skills)
        skillsService.createSkills(proj2_skills)

        Map badge = [badgeId: "bid1", name: "global badge", description: "gbadge".toString(), iconClass: "fa fa-foo".toString(),]
        skillsService.createGlobalBadge(badge)

        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: "bid1", skillId: proj1_skills.get(0).skillId])
        skillsService.assignSkillToGlobalBadge([projectId: proj2.projectId, badgeId: "bid1", skillId: proj2_skills.get(0).skillId])
        skillsService.addSkill([projectId: proj1.projectId, skillId: proj1_skills.get(0).skillId], userId, new Date())
        badge.enabled = "true"
        skillsService.updateGlobalBadge(badge)

        when:
        def summaries = skillsService.getBadgesSummary(userId, proj1.projectId)
        def skillSummary = skillsService.getCrossProjectSkillSummary(userId, proj1.projectId, proj2.projectId, proj2_skills.get(0).skillId)
        def globalBadge = skillsService.getBadgeSummary(userId, proj1.projectId, badge.badgeId, -1, true)

        then:
        summaries
        skillSummary
        List proj1Skills = globalBadge.skills.findAll { it.projectId == proj1.projectId }
        proj1Skills.size() == 1
        !proj1Skills.get(0).crossProject

        List proj2Skills = globalBadge.skills.findAll { it.projectId == proj2.projectId }
        proj2Skills.size() == 1
        proj2Skills.get(0).crossProject
    }

    def "badge skill summaries from within a different project, skill in multiple global badges"() {

        String userId = "user1"

        def proj1 = SkillsFactory.createProject(1)
        def proj2 = SkillsFactory.createProject(2)
        def proj1_subj = SkillsFactory.createSubject(1, 1)
        def proj2_subj = SkillsFactory.createSubject(2, 2)
        List<Map> proj1_skills = SkillsFactory.createSkills(2, 1, 1, 50)
        List<Map> proj2_skills = SkillsFactory.createSkills(2, 2, 2, 50)

        skillsService.createProject(proj1)
        skillsService.createProject(proj2)
        skillsService.createSubject(proj1_subj)
        skillsService.createSubject(proj2_subj)
        skillsService.createSkills(proj1_skills)
        skillsService.createSkills(proj2_skills)

        Map badge = [badgeId: "bid1", name: "global badge", description: "gbadge".toString(), iconClass: "fa fa-foo".toString(),]
        skillsService.createGlobalBadge(badge)

        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: "bid1", skillId: proj1_skills.get(0).skillId])
        skillsService.assignSkillToGlobalBadge([projectId: proj2.projectId, badgeId: "bid1", skillId: proj2_skills.get(0).skillId])
        skillsService.addSkill([projectId: proj1.projectId, skillId: proj1_skills.get(0).skillId], userId, new Date())
        badge.enabled = "true"
        skillsService.updateGlobalBadge(badge)

        Map badge2 = [badgeId: "bid2", name: "global badge 2", description: "gbadge".toString(), iconClass: "fa fa-foo".toString(),]
        skillsService.createGlobalBadge(badge2)
        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: "bid2", skillId: proj1_skills.get(0).skillId])
        skillsService.assignSkillToGlobalBadge([projectId: proj2.projectId, badgeId: "bid2", skillId: proj2_skills.get(0).skillId])
        badge.enabled = "true"
        skillsService.updateGlobalBadge(badge)

        when:
        def summaries = skillsService.getBadgesSummary(userId, proj1.projectId)
        def skillSummary = skillsService.getCrossProjectSkillSummary(userId, proj1.projectId, proj2.projectId, proj2_skills.get(0).skillId)
        def globalBadge = skillsService.getBadgeSummary(userId, proj1.projectId, badge.badgeId, -1, true)

        then:
        summaries
        skillSummary
        List proj1Skills = globalBadge.skills.findAll { it.projectId == proj1.projectId }
        proj1Skills.size() == 1
        !proj1Skills.get(0).crossProject

        List proj2Skills = globalBadge.skills.findAll { it.projectId == proj2.projectId }
        proj2Skills.size() == 1
        proj2Skills.get(0).crossProject
    }

    def "quiz info is returned for global badge skills"() {
        String userId = getRandomUsers(1).first()

        def quiz = QuizDefFactory.createQuiz(1)
        skillsService.createQuizDef(quiz)
        def questions = QuizDefFactory.createChoiceQuestions(1, 5, 2)
        skillsService.createQuizQuestionDefs(questions)

        def survey = QuizDefFactory.createQuizSurvey(2)
        skillsService.createQuizDef(survey)
        def survey_questions = [
                QuizDefFactory.createMultipleChoiceSurveyQuestion(2, 1, 3, QuizDefParent.QuizType.Survey),
                QuizDefFactory.createSingleChoiceSurveyQuestion(2, 2, 4, QuizDefParent.QuizType.Survey),
                QuizDefFactory.createTextInputQuestion(2, 3),
        ]
        skillsService.createQuizQuestionDefs(survey_questions)

        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj = SkillsFactory.createSubject(1, 1)
        List<Map> proj1_skills = SkillsFactory.createSkills(2, 1, 1, 50)
        proj1_skills[0].selfReportingType = SkillDef.SelfReportingType.Quiz
        proj1_skills[0].quizId = quiz.quizId
        skillsService.createProjectAndSubjectAndSkills(proj1, proj1_subj, proj1_skills)

        def proj2 = SkillsFactory.createProject(2)
        def proj2_subj = SkillsFactory.createSubject(2, 2)
        List<Map> proj2_skills = SkillsFactory.createSkills(2, 2, 2, 50)
        proj2_skills[0].selfReportingType = SkillDef.SelfReportingType.Quiz
        proj2_skills[0].quizId = survey.quizId
        skillsService.createProjectAndSubjectAndSkills(proj2, proj2_subj, proj2_skills)

        Map badge = [badgeId: "bid1", name: "global badge", description: "gbadge".toString(), iconClass: "fa fa-foo".toString(),]
        skillsService.createGlobalBadge(badge)

        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: badge.badgeId, skillId: proj1_skills.get(0).skillId])
        skillsService.assignSkillToGlobalBadge([projectId: proj2.projectId, badgeId: badge.badgeId, skillId: proj2_skills.get(0).skillId])
        badge.enabled = "true"
        skillsService.updateGlobalBadge(badge)

        when:
        def globalBadge = skillsService.getBadgeSummary(userId, proj1.projectId, badge.badgeId, -1, true)

        then:
        globalBadge.skills.size() == 2
        List proj1Skills = globalBadge.skills.findAll { it.projectId == proj1.projectId }
        proj1Skills.size() == 1
        def proj1Skill = proj1Skills[0]
        proj1Skill.selfReporting.type == SkillDef.SelfReportingType.Quiz.toString()
        proj1Skill.selfReporting.quizId == quiz.quizId
        proj1Skill.selfReporting.quizName == quiz.name
        proj1Skill.selfReporting.numQuizQuestions == 5

        List proj2Skills = globalBadge.skills.findAll { it.projectId == proj2.projectId }
        proj2Skills.size() == 1
        def proj2Skill = proj2Skills[0]
        proj2Skill.selfReporting.type == "Survey"
        proj2Skill.selfReporting.quizId == survey.quizId
        proj2Skill.selfReporting.quizName == survey.name
        proj2Skill.selfReporting.numQuizQuestions == 3
    }

    def "sort skills alphabetically"() {
        String userId = "user1"

        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj = SkillsFactory.createSubject(1, 1)
        List<Map> proj1_skills = SkillsFactory.createSkills(5, 1, 1)
        proj1_skills[0].name = "Dsome"
        proj1_skills[1].name = "Zsome"
        proj1_skills[2].name = "ksome"
        proj1_skills[3].name = "asome"
        proj1_skills[4].name = "lsome"

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj)
        skillsService.createSkills(proj1_skills)

        Map badge = [badgeId: globalBadgeId, name: 'Badge 1', description: 'This is a first badge', iconClass: "fa fa-seleted-icon",]
        skillsService.createGlobalBadge(badge)
        proj1_skills.each {
            skillsService.assignSkillToGlobalBadge(projectId: projId, badgeId: badge.badgeId, skillId: it.skillId)
        }
        badge.enabled = "true"
        skillsService.updateGlobalBadge(badge)

        when:
        def summary = skillsService.getBadgeSummary(userId, proj1.projectId, globalBadgeId, -1, true)
        then:
        summary.skills.collect { it.skill } == ["asome", "Dsome", "ksome", "lsome", "Zsome"]
    }

    def "disabled global badge must not show up on the badges summary"() {

        String userId = "user1"

        def proj1 = SkillsFactory.createProject(1)
        def proj2 = SkillsFactory.createProject(2)
        def proj1_subj = SkillsFactory.createSubject(1, 1)
        def proj2_subj = SkillsFactory.createSubject(2, 2)
        List<Map> proj1_skills = SkillsFactory.createSkills(2, 1, 1, 50)
        List<Map> proj2_skills = SkillsFactory.createSkills(2, 2, 2, 50)

        skillsService.createProject(proj1)
        skillsService.createProject(proj2)
        skillsService.createSubject(proj1_subj)
        skillsService.createSubject(proj2_subj)
        skillsService.createSkills(proj1_skills)
        skillsService.createSkills(proj2_skills)

        Map badge = [badgeId: "bid1", name: "global badge", description: "gbadge".toString(), iconClass: "fa fa-foo".toString(),]
        skillsService.createGlobalBadge(badge)

        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: "bid1", skillId: proj1_skills.get(0).skillId])
        skillsService.assignSkillToGlobalBadge([projectId: proj2.projectId, badgeId: "bid1", skillId: proj2_skills.get(0).skillId])

        when:
        def summaries = skillsService.getBadgesSummary(userId, proj1.projectId)
        println JsonOutput.prettyPrint(JsonOutput.toJson(summaries))

        skillsService.addSkill([projectId: proj1.projectId, skillId: proj1_skills.get(0).skillId], userId, new Date())
        badge.enabled = "true"
        skillsService.updateGlobalBadge(badge)

        def summariesAfterEnable = skillsService.getBadgesSummary(userId, proj1.projectId)

        then:
        !summaries.find { it.badgeId == badge.badgeId }
        summariesAfterEnable.find { it.badgeId == badge.badgeId }
    }

    private deleteGlobalBadgeIfExists(String badgeId) {
        try {
            if (skillsService?.getGlobalBadge(badgeId)) {
                skillsService.deleteGlobalBadge(badgeId)
            }
        } catch (SkillsClientException e) {
            log.error("Unabled to delete global badge with id [$badgeId]: ${e.message}")
        }
    }

    def "load global badge with approvals"(){
        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj = SkillsFactory.createSubject(1, 1)
        List<Map> allSkills = SkillsFactory.createSkills(2, 1, 1)
        allSkills[0].pointIncrement = 200
        allSkills[0].numPerformToCompletion = 200
        allSkills[0].selfReportingType = SkillDef.SelfReportingType.Approval

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj)
        skillsService.createSkills(allSkills)

        Map badge = [badgeId: "bid1", name: "global badge", description: "gbadge".toString(), iconClass: "fa fa-foo".toString(),]
        skillsService.createGlobalBadge(badge)
        skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: "bid1", skillId: allSkills.get(0).skillId])
        badge.enabled  = 'true'
        skillsService.updateGlobalBadge(badge)

        List<String> users = getRandomUsers(1)
        def requestedDate = new Date()
        skillsService.addSkill([projectId: proj1.projectId, skillId: allSkills[0].skillId], users.first(), requestedDate, "Please approve this 1!")

        when:
        def summary = skillsService.getBadgeSummary(users[0], proj1.projectId, badge.badgeId, -1, true)
        then:
        summary.skills.size() == 1
        summary.skills[0].selfReporting.requestedOn == requestedDate.time
    }

    def "global badge learner details are available through skill and level requirements"() {
        Map skillProject = SkillsFactory.createProject(1)
        Map levelProject = SkillsFactory.createProject(2)
        Map requiredSkill = SkillsFactory.createSkill(1, 1, 1)
        requiredSkill.description = 'Learn about the first project'
        skillsService.createProjectAndSubjectAndSkills(skillProject, SkillsFactory.createSubject(1, 1), [requiredSkill])
        skillsService.createProject(levelProject)
        Map badge = [badgeId: globalBadgeId, name: 'Global Badge']
        skillsService.createGlobalBadge(badge)
        skillsService.assignSkillToGlobalBadge(skillProject.projectId, globalBadgeId, requiredSkill.skillId)
        skillsService.assignProjectLevelToGlobalBadge(projectId: levelProject.projectId, badgeId: globalBadgeId, level: '1')
        badge.enabled = 'true'
        skillsService.updateGlobalBadge(badge)
        SkillsService learner = createService(getRandomUsers(1).first())

        expect:
        [skillProject, levelProject].each { Map project ->
            Map summary = learner.getBadgeSummary(null, project.projectId, globalBadgeId, -1, true)
            assert summary.badgeId == globalBadgeId
            assert summary.numTotalSkills == 2
            assert summary.skills*.skillId == [requiredSkill.skillId]
            List<Map> descriptions = learner.getBadgeDescriptions(project.projectId, globalBadgeId, true)
            assert descriptions*.description == [requiredSkill.description]
        }
    }

    def "cannot load global badge summary for non participating or otherwise bogus project id"() {
        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj = SkillsFactory.createSubject(1, 1)
        List<Map> proj1_skills = SkillsFactory.createSkills(3, 1, 1)

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj)
        skillsService.createSkills(proj1_skills)

        Map badge = [badgeId: globalBadgeId, name: 'Badge 1', description: 'This is a first badge', iconClass: "fa fa-seleted-icon"]
        badge.helpUrl = "http://foo.org"
        skillsService.createGlobalBadge(badge)
        skillsService.assignProjectLevelToGlobalBadge(projectId: projId, badgeId: badge.badgeId, level: "3")
        skillsService.assignSkillToGlobalBadge(projectId: projId, badgeId: badge.badgeId, skillId: proj1_skills.get(0).skillId)
        badge.enabled  = 'true'
        skillsService.updateGlobalBadge(badge, badge.badgeId)

        when:
        skillsService.getBadgeSummary(null, "InvalidProjectId",  badge.badgeId,-1, true)

        then:
        SkillsClientException e = thrown(SkillsClientException)
        e.httpStatus == HttpStatus.BAD_REQUEST
        e.resBody.contains("Project ID [InvalidProjectId] does not participate in this global badge [${badge.badgeId}]")
    }

    def "cannot load global badge descriptions for non participating or otherwise bogus project id"() {
        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj = SkillsFactory.createSubject(1, 1)
        List<Map> proj1_skills = SkillsFactory.createSkills(3, 1, 1)

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj)
        skillsService.createSkills(proj1_skills)

        Map badge = [badgeId: globalBadgeId, name: 'Badge 1', description: 'This is a first badge', iconClass: "fa fa-seleted-icon"]
        badge.helpUrl = "http://foo.org"
        skillsService.createGlobalBadge(badge)
        skillsService.assignProjectLevelToGlobalBadge(projectId: projId, badgeId: badge.badgeId, level: "3")
        skillsService.assignSkillToGlobalBadge(projectId: projId, badgeId: badge.badgeId, skillId: proj1_skills.get(0).skillId)
        badge.enabled  = 'true'
        skillsService.updateGlobalBadge(badge, badge.badgeId)

        when:
        skillsService.getBadgeDescriptions("InvalidProjectId", badge.badgeId, true)

        then:
        SkillsClientException e = thrown(SkillsClientException)
        e.httpStatus == HttpStatus.BAD_REQUEST
        e.resBody.contains("Project ID [InvalidProjectId] does not participate in this global badge [${badge.badgeId}]")
    }

    def "increasing skill's numPerformToCompletion should retain achieved badge"() {
        String userId = "user1"

        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj = SkillsFactory.createSubject(1, 1)
        List<Map> proj1_skills = SkillsFactory.createSkills(3, 1, 1)
        proj1_skills.each{
            it.pointIncrement = 40
        }

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj)
        skillsService.createSkills(proj1_skills)

        Map badge = [badgeId: globalBadgeId, name: 'Badge 1', description: 'This is a first badge', iconClass: "fa fa-seleted-icon",]
        skillsService.createGlobalBadge(badge)
        skillsService.assignSkillToGlobalBadge(projectId: projId, badgeId: badge.badgeId, skillId: proj1_skills.get(0).skillId)
        badge.enabled  = 'true'
        skillsService.updateGlobalBadge(badge, badge.badgeId)

        skillsService.addSkill([projectId: proj1.projectId, skillId: proj1_skills.get(0).skillId], userId, new Date())

        proj1_skills.get(0).numPerformToCompletion = 5
        skillsService.updateSkill(proj1_skills.get(0), proj1_skills.get(0).skillId)

        when:
        def summaries = skillsService.getBadgesSummary(userId, proj1.projectId)
        then:
        summaries.size() == 1
        def summary = summaries.first()
        summary.badge == "Badge 1"
        summary.badgeId == globalBadgeId
        summary.badgeAchieved == true
        summary.numTotalSkills == 1
        summary.numSkillsAchieved == 0
    }
}
