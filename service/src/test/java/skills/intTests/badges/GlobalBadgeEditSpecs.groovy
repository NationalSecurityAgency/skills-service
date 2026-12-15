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

import org.springframework.core.io.ClassPathResource
import org.springframework.http.HttpStatus
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.SkillsClientException
import skills.intTests.utils.SkillsFactory
import skills.intTests.utils.SkillsService
import skills.storage.model.UserAchievement

class GlobalBadgeEditSpecs extends DefaultIntSpec {

        String projId = SkillsFactory.defaultProjId
        String badgeId = 'GlobalBadge1'

        String ultimateRoot = 'jh@dojo.com'
        SkillsService rootSkillsService

        def setup(){
            rootSkillsService = createService(ultimateRoot, 'aaaaaaaa')

            if (!rootSkillsService.isRoot()) {
                rootSkillsService.grantRoot()
            }
        }

        def cleanup() {
            rootSkillsService?.deleteGlobalIcon([badgeId:(badgeId), filename: "dot2.png"])
        }

    def 'global badge creation'() {
        String subj = "testSubj"

        Map skill1 = [projectId: projId, subjectId: subj, skillId: "skill1", name  : "Test Skill 1", type: "Skill",
                      pointIncrement: 10, numPerformToCompletion: 1, pointIncrementInterval: 8*60, numMaxOccurrencesIncrementInterval: 1]
        Map skill2 = [projectId: projId, subjectId: subj, skillId: "skill2", name  : "Test Skill 2", type: "Skill",
                      pointIncrement: 10, numPerformToCompletion: 1, pointIncrementInterval: 8*60, numMaxOccurrencesIncrementInterval: 1]
        Map skill3 = [projectId: projId, subjectId: subj, skillId: "skill3", name  : "Test Skill 3", type: "Skill",
                      pointIncrement: 10, numPerformToCompletion: 1, pointIncrementInterval: 8*60, numMaxOccurrencesIncrementInterval: 1]
        Map skill4 = [projectId: projId, subjectId: subj, skillId: "skill4", name  : "Test Skill 4", type: "Skill",
                      pointIncrement: 10, numPerformToCompletion: 1, pointIncrementInterval: 8*60, numMaxOccurrencesIncrementInterval: 1*60, numMaxOccurrencesIncrementInterval: 1, dependentSkillsIds: [skill1.skillId, skill2.skillId, skill3.skillId]]

        Map badge = [badgeId: badgeId, name: 'Test Global Badge 1']
        List<String> requiredSkillsIds = [skill1.skillId, skill2.skillId, skill3.skillId, skill4.skillId]

        when:
        skillsService.createProject([projectId: projId, name: "Test Project"])
        skillsService.createSubject([projectId: projId, subjectId: subj, name: "Test Subject"])
        skillsService.createSkill(skill1)
        skillsService.createSkill(skill2)
        skillsService.createSkill(skill3)
        skillsService.createSkill(skill4)
        skillsService.createGlobalBadge(badge)
        skillsService.assignProjectLevelToGlobalBadge(projectId: projId, badgeId: badge.badgeId, level: "3")
        requiredSkillsIds.each { skillId ->
            skillsService.assignSkillToGlobalBadge(projectId: projId, badgeId: badge.badgeId, skillId: skillId)
        }

        def res = skillsService.getGlobalBadge(badgeId)

        then:
        res
        res.badgeId == badgeId
        res.projectId == null
        res.name == 'Test Global Badge 1'
        res.numSkills == 4
        res.requiredSkills.size() == 4
        res.requiredProjectLevels.size() == 1

        cleanup:
        skillsService.deleteGlobalBadge(badgeId)
    }

    def "remove skill from a global badge"() {
        def proj = SkillsFactory.createProject()
        def subj = SkillsFactory.createSubject()
        List<Map> skills = SkillsFactory.createSkills(3,)
        def badge = SkillsFactory.createBadge()

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkills(skills)

        skillsService.createGlobalBadge(badge)

        def globalAssingment = [projectId: proj.projectId, badgeId: badge.badgeId, skillId: skills.get(1).skillId]
        when:
        skillsService.assignSkillToGlobalBadge(projectId: proj.projectId, badgeId: badge.badgeId, skillId: skills.get(0).skillId)
        skillsService.assignSkillToGlobalBadge(globalAssingment)
        def beforeBadge = skillsService.getGlobalBadge(badge.badgeId)
        def skillsBefore = skillsService.getGlobalBadgeSkills(badge.badgeId)
        skillsService.removeSkillFromGlobalBadge(globalAssingment)
        def afterBadge = skillsService.getGlobalBadge(badge.badgeId)
        def skillsAfter = skillsService.getGlobalBadgeSkills(badge.badgeId)
        then:
        beforeBadge.requiredSkills.collect { it.skillId }.sort() == ["skill1", "skill2"]
        afterBadge.requiredSkills.collect { it.skillId }.sort() == ["skill1"]

        skillsBefore.collect { it.skillId }.sort() == ["skill1", "skill2"]
        skillsAfter.collect { it.skillId }.sort() == ["skill1"]
    }

    def "remove level from a global badge"() {
        def proj = SkillsFactory.createProject()
        def proj2 = SkillsFactory.createProject(2)
        def badge = SkillsFactory.createBadge()

        skillsService.createProject(proj)
        skillsService.createProject(proj2)

        skillsService.createGlobalBadge(badge)

        def globalAssingment = [projectId: proj2.projectId, badgeId: badge.badgeId, level: "3"]

        when:
        skillsService.assignProjectLevelToGlobalBadge(projectId: proj.projectId, badgeId: badge.badgeId, level: "1")
        skillsService.assignProjectLevelToGlobalBadge(globalAssingment)

        def beforeBadge = skillsService.getGlobalBadge(badge.badgeId)
        skillsService.removeProjectLevelFromGlobalBadge(globalAssingment)
        def afterBadge = skillsService.getGlobalBadge(badge.badgeId)
        then:
        beforeBadge.requiredProjectLevels.sort(){it.projectId}.collect({"${it.projectId}-${it.level}".toString()}) == ["TestProject1-1", "TestProject2-3"]
        afterBadge.requiredProjectLevels.sort(){it.projectId}.collect({"${it.projectId}-${it.level}".toString()}) == ["TestProject1-1"]
    }

    def 'reject dates when creating a global badge'() {
        Map badge = SkillsFactory.createBadge()
        Date today = new Date()

        when:
        skillsService.createGlobalBadge(badge + [startDate: today + 1, endDate: today + 2])

        then:
        SkillsClientException ex = thrown()
        ex.httpStatus == HttpStatus.BAD_REQUEST
        ex.res.body.errorCode == 'BadParam'
        ex.res.body.explanation == 'Start and end dates are not supported for global badges.'
        !skillsService.doesGlobalBadgeIdExists(badge.badgeId)
    }

    def 'reject dates when publishing a level-only global badge'() {
        Map project = SkillsFactory.createProject()
        Map badge = SkillsFactory.createBadge()
        skillsService.createProject(project)
        skillsService.createGlobalBadge(badge)
        skillsService.assignProjectLevelToGlobalBadge(projectId: project.projectId, badgeId: badge.badgeId, level: '1')

        Date today = new Date()
        Map publishRequest = badge + [enabled: 'true', startDate: hasStartDate ? today + 1 : null,
                                      endDate: hasEndDate ? today + 2 : null]

        when:
        skillsService.updateGlobalBadge(publishRequest)

        then:
        SkillsClientException ex = thrown()
        ex.httpStatus == HttpStatus.BAD_REQUEST
        ex.res.body.errorCode == 'BadParam'
        ex.res.body.explanation == 'Start and end dates are not supported for global badges.'
        def savedBadge = skillsService.getGlobalBadge(badge.badgeId)
        savedBadge.enabled == 'false'
        savedBadge.startDate == null
        savedBadge.endDate == null

        when:
        skillsService.updateGlobalBadge(badge + [enabled: 'true'])

        then:
        skillsService.getGlobalBadge(badge.badgeId).enabled == 'true'

        where:
        hasStartDate | hasEndDate
        true         | true
        true         | false
        false        | true
    }

    def "get project's levels"() {
        def proj = SkillsFactory.createProject()
        skillsService.createProject(proj)

        when:
        def res = skillsService.getLevelsForProject(proj.projectId)
        then:
        res.collect { it.level } == [1, 2, 3, 4, 5]
    }

    def 'global badge delete'() {

        Map badge = [badgeId: badgeId, name: 'Test Global Badge 1']
        skillsService.createGlobalBadge(badge)
        def res = skillsService.getAllGlobalBadges()
        assert res.size() == 1

        when:
        skillsService.deleteGlobalBadge(badgeId)
        res = skillsService.getAllGlobalBadges()

        then:
        !res
    }

    def 'global badge name already exists endpoint'() {
        Map badge = [badgeId: badgeId, name: 'Test Global Badge 1']
        skillsService.createGlobalBadge(badge)

        when:
        def res = skillsService.doesGlobalBadgeNameExists(badge.name)

        then:
        res

        cleanup:
        skillsService.deleteGlobalBadge(badgeId)
    }

    def 'global badge name special characters'() {
        String badgeName = "foo 123456789_-#()[]/*%;"
        Map badge = [badgeId: badgeId, name: badgeName]
        skillsService.createGlobalBadge(badge)

        when:
        def res = skillsService.doesGlobalBadgeNameExists(badge.name)
        def globalBadge = skillsService.getGlobalBadge(badge.badgeId)

        then:
        res
        globalBadge.name == 'foo 123456789_-#()[]/*%;'

        cleanup:
        skillsService.deleteGlobalBadge(badgeId)
    }

    def 'cannot create global badge where the name already exists'() {
        Map badge = [badgeId: badgeId, name: 'Test Global Badge 1']
        skillsService.createGlobalBadge(badge)

        when:
        Map badge2 = [badgeId: 'differentIdSameName', name: 'Test Global Badge 1']
        skillsService.createGlobalBadge(badge2)

        then:
        SkillsClientException ex = thrown()
        ex.message.contains('Badge with name [Test Global Badge 1] already exists!')

        cleanup:
        skillsService.deleteGlobalBadge(badgeId)
    }

    def 'global badge id already exists endpoint'() {
        Map badge = [badgeId: badgeId, name: 'Test Global Badge 1']
        skillsService.createGlobalBadge(badge)

        when:
        def res = skillsService.doesGlobalBadgeIdExists(badge.badgeId)

        then:
        res

        cleanup:
        skillsService.deleteGlobalBadge(badgeId)
    }

    def 'update global badge id'() {
        String origBadgeId = 'origBadgeId'
        Map badge = [badgeId: origBadgeId, name: 'Test Global Badge 1']
        skillsService.createGlobalBadge(badge)

        when:
        badge['badgeId'] = badgeId
        def res = skillsService.updateGlobalBadge(badge, origBadgeId)
        def res2 = skillsService.getGlobalBadge(badgeId)

        then:
        res
        res2

        cleanup:
        skillsService.deleteGlobalBadge(badgeId)
    }

    def 'update global badge name'() {
        Map badge = [badgeId: badgeId, name: 'Test Global Badge 1']
        skillsService.createGlobalBadge(badge)

        when:
        String newName = 'new name'
        badge['name'] = newName
        def res = skillsService.updateGlobalBadge(badge, badgeId)
        def res2 = skillsService.getGlobalBadge(badgeId)

        then:
        res
        res2.name == newName

        cleanup:
        skillsService.deleteGlobalBadge(badgeId)
    }

    def 'update global badge name and id'() {
        String origBadgeId = 'origBadgeId'
        Map badge = [badgeId: origBadgeId, name: 'Test Global Badge 1']
        skillsService.createGlobalBadge(badge)

        when:
        String newName = 'new name'
        badge['name'] = newName
        badge['badgeId'] = badgeId
        def res = skillsService.updateGlobalBadge(badge, origBadgeId)
        def res2 = skillsService.getGlobalBadge(badgeId)

        then:
        res
        res2.name == newName

        cleanup:
        skillsService.deleteGlobalBadge(badgeId)
    }

    def 'global badge cannot have the same skill added twice'() {
        String subj = "testSubj"

        Map skill1 = [projectId: projId, subjectId: subj, skillId: "skill1", name  : "Test Skill 1", type: "Skill",
                      pointIncrement: 10, numPerformToCompletion: 1, pointIncrementInterval: 8*60, numMaxOccurrencesIncrementInterval: 1]

        Map badge = [badgeId: badgeId, name: 'Test Global Badge 1']

        skillsService.createProject([projectId: projId, name: "Test Project"])
        skillsService.createSubject([projectId: projId, subjectId: subj, name: "Test Subject"])
        skillsService.createSkill(skill1)
        skillsService.createGlobalBadge(badge)
        skillsService.assignProjectLevelToGlobalBadge(projectId: projId, badgeId: badge.badgeId, level: "3")
        skillsService.assignSkillToGlobalBadge(projectId: projId, badgeId: badge.badgeId, skillId: skill1.skillId)

        when:
        skillsService.assignSkillToGlobalBadge(projectId: projId, badgeId: badge.badgeId, skillId: skill1.skillId)

        then:
        SkillsClientException ex = thrown()
        ex.message.contains("errorCode:ConstraintViolation")
        ex.message.contains("explanation:Provided skill id has already been added to this global badge.") || ex.message.contains("explanation:Data Integrity Violation")

        cleanup:
        skillsService.deleteGlobalBadge(badgeId)
    }

    def 'global badge cannot have more than one level for the same project'() {
        String subj = "testSubj"

        Map skill1 = [projectId: projId, subjectId: subj, skillId: "skill1", name  : "Test Skill 1", type: "Skill",
                      pointIncrement: 10, numPerformToCompletion: 1, pointIncrementInterval: 8*60, numMaxOccurrencesIncrementInterval: 1]

        Map badge = [badgeId: badgeId, name: 'Test Global Badge 1']

        skillsService.createProject([projectId: projId, name: "Test Project"])
        skillsService.createSubject([projectId: projId, subjectId: subj, name: "Test Subject"])
        skillsService.createSkill(skill1)
        skillsService.createGlobalBadge(badge)
        skillsService.assignProjectLevelToGlobalBadge(projectId: projId, badgeId: badge.badgeId, level: "3")
        skillsService.assignSkillToGlobalBadge(projectId: projId, badgeId: badge.badgeId, skillId: skill1.skillId)

        when:
        skillsService.assignProjectLevelToGlobalBadge(projectId: projId, badgeId: badge.badgeId, level: "3")

        then:
        SkillsClientException ex = thrown()
        ex.message.contains("errorCode:ConstraintViolation")
        ex.message.contains("explanation:Provided project already has a level assigned for this global badge.") || ex.message.contains("explanation:Data Integrity Violation")

        cleanup:
        skillsService.deleteGlobalBadge(badgeId)
    }

    def 'project admin cannot delete skill referenced by global badge'() {
        String subj = "testSubj"

        Map skill1 = [projectId: projId, subjectId: subj, skillId: "skill1", name  : "Test Skill 1", type: "Skill",
                      pointIncrement: 10, numPerformToCompletion: 1, pointIncrementInterval: 8*60, numMaxOccurrencesIncrementInterval: 1]

        Map badge = [badgeId: badgeId, name: 'Test Global Badge 1']

        skillsService.createProject([projectId: projId, name: "Test Project"])
        skillsService.createSubject([projectId: projId, subjectId: subj, name: "Test Subject"])
        skillsService.createSkill(skill1)
        skillsService.createGlobalBadge(badge)
        skillsService.assignProjectLevelToGlobalBadge(projectId: projId, badgeId: badge.badgeId, level: "3")
        skillsService.assignSkillToGlobalBadge(projectId: projId, badgeId: badge.badgeId, skillId: skill1.skillId)

        when:
        skillsService.deleteSkill([projectId: projId, subjectId: subj, skillId: "skill1"])

        then:
        SkillsClientException ex = thrown()
        ex.message.contains("Skill with id [skill1] cannot be deleted as it is currently referenced by one or more global badges")

        cleanup:
        skillsService.deleteGlobalBadge(badgeId)
    }

    def 'project admin cannot delete subject referenced by global badge'() {
        String subj = "testSubj"

        Map skill1 = [projectId: projId, subjectId: subj, skillId: "skill1", name  : "Test Skill 1", type: "Skill",
                      pointIncrement: 10, numPerformToCompletion: 1, pointIncrementInterval: 8*60, numMaxOccurrencesIncrementInterval: 1]

        Map badge = [badgeId: badgeId, name: 'Test Global Badge 1']

        skillsService.createProject([projectId: projId, name: "Test Project"])
        skillsService.createSubject([projectId: projId, subjectId: subj, name: "Test Subject"])
        skillsService.createSkill(skill1)
        skillsService.createGlobalBadge(badge)
        skillsService.assignProjectLevelToGlobalBadge(projectId: projId, badgeId: badge.badgeId, level: "3")
        skillsService.assignSkillToGlobalBadge(projectId: projId, badgeId: badge.badgeId, skillId: skill1.skillId)

        when:
        skillsService.deleteSubject([projectId: projId, subjectId: subj])

        then:
        SkillsClientException ex = thrown()
        ex.message.contains("Subject with id [${subj}] cannot be deleted as it is currently referenced by one or more global badges")

        cleanup:
        skillsService.deleteGlobalBadge(badgeId)
    }

    def 'project admin cannot delete project level referenced by global badge'() {
        String subj = "testSubj"

        Map skill1 = [projectId: projId, subjectId: subj, skillId: "skill1", name  : "Test Skill 1", type: "Skill",
                      pointIncrement: 10, numPerformToCompletion: 1, pointIncrementInterval: 8*60, numMaxOccurrencesIncrementInterval: 1]

        Map badge = [badgeId: badgeId, name: 'Test Global Badge 1']

        skillsService.createProject([projectId: projId, name: "Test Project"])
        skillsService.createSubject([projectId: projId, subjectId: subj, name: "Test Subject"])
        skillsService.createSkill(skill1)
        skillsService.createGlobalBadge(badge)
        skillsService.assignProjectLevelToGlobalBadge(projectId: projId, badgeId: badge.badgeId, level: "5")
        skillsService.assignSkillToGlobalBadge(projectId: projId, badgeId: badge.badgeId, skillId: skill1.skillId)

        when:
        skillsService.deleteLevel(projId)

        then:
        SkillsClientException ex = thrown()
        ex.message.contains("Level [5] for project with id [TestProject1] cannot be deleted as it is currently referenced by one or more global badges")

        cleanup:
        skillsService.deleteGlobalBadge(badgeId)
    }

    def 'project admin cannot delete project referenced by global badge'() {
        String subj = "testSubj"

        Map skill1 = [projectId: projId, subjectId: subj, skillId: "skill1", name  : "Test Skill 1", type: "Skill",
                      pointIncrement: 10, numPerformToCompletion: 1, pointIncrementInterval: 8*60, numMaxOccurrencesIncrementInterval: 1]

        Map badge = [badgeId: badgeId, name: 'Test Global Badge 1']

        skillsService.createProject([projectId: projId, name: "Test Project"])
        skillsService.createSubject([projectId: projId, subjectId: subj, name: "Test Subject"])
        skillsService.createSkill(skill1)
        skillsService.createGlobalBadge(badge)
        skillsService.assignProjectLevelToGlobalBadge(projectId: projId, badgeId: badge.badgeId, level: "3")
        skillsService.assignSkillToGlobalBadge(projectId: projId, badgeId: badge.badgeId, skillId: skill1.skillId)

        when:
        skillsService.deleteProject(projId)

        then:
        SkillsClientException ex = thrown()
        ex.message.contains("Project with id [TestProject1] cannot be deleted as it is currently referenced by one or more global badges")

        cleanup:
        skillsService.deleteGlobalBadge(badgeId)
    }

    def "upload global icon"(){
        ClassPathResource resource = new ClassPathResource("/dot2.png")

        Map badge = [badgeId: badgeId, name: 'Test Global Badge 1']
        skillsService.createGlobalBadge(badge)
        when:
        def file = resource.getFile()
        def result = skillsService.uploadGlobalIcon(badge, file)

        then:
        result
        result.success
        result.cssClassName == "${badgeId}-dot2png"
        result.name == "dot2.png"
    }

    def "delete global icon"(){
        ClassPathResource resource = new ClassPathResource("/dot2.png")

        Map badge = [badgeId: badgeId, name: 'Test Global Badge 1']
        skillsService.createGlobalBadge(badge)
        when:
        def file = resource.getFile()
        skillsService.uploadGlobalIcon(badge, file)
        skillsService.deleteGlobalIcon([badgeId:(badgeId), filename: "dot2.png"])
        def result = skillsService.getCustomIconsForBadge([badgeId:(badgeId)])

        then:
        !result
    }

    def "get global icons css for badge"(){
        ClassPathResource resource = new ClassPathResource("/dot2.png")

        Map badge = [badgeId: badgeId, name: 'Test Global Badge 1']
        skillsService.createGlobalBadge(badge)
        when:
        def file = resource.getFile()
        skillsService.uploadGlobalIcon(badge, file)
        def result = skillsService.getCustomIconsForBadge([badgeId:(badgeId)])
        def clientDisplayCssResult = skillsService.getCustomIconCssForGlobalBadge(badgeId)

        then:
        result == [[filename:'dot2.png', cssClassname:"${badgeId}-dot2png"]]
        clientDisplayCssResult.toString().startsWith(".${badgeId}-dot2png {\tbackground-image: url(")
    }

    def 'global badge lookups do not return inception project or skills'() {
        String subj = "testSubj"

        Map skill1 = [projectId: projId, subjectId: subj, skillId: "skill1", name  : "Test Skill 1", type: "Skill",
                      pointIncrement: 10, numPerformToCompletion: 1, pointIncrementInterval: 8*60, numMaxOccurrencesIncrementInterval: 1]
        Map skill2 = [projectId: projId, subjectId: subj, skillId: "skill2", name  : "Test Skill 2", type: "Skill",
                      pointIncrement: 10, numPerformToCompletion: 1, pointIncrementInterval: 8*60, numMaxOccurrencesIncrementInterval: 1]
        Map skill3 = [projectId: projId, subjectId: subj, skillId: "skill3", name  : "Test Skill 3", type: "Skill",
                      pointIncrement: 10, numPerformToCompletion: 1, pointIncrementInterval: 8*60, numMaxOccurrencesIncrementInterval: 1]
        Map skill4 = [projectId: projId, subjectId: subj, skillId: "skill4", name  : "Test Skill 4", type: "Skill",
                      pointIncrement: 10, numPerformToCompletion: 1, pointIncrementInterval: 8*60, numMaxOccurrencesIncrementInterval: 1*60, numMaxOccurrencesIncrementInterval: 1, dependentSkillsIds: [skill1.skillId, skill2.skillId, skill3.skillId]]
        Map skill5 = [projectId: projId, subjectId: subj, skillId: "skill5", name  : "Test Skill 5", type: "Skill",
                      pointIncrement: 10, numPerformToCompletion: 1, pointIncrementInterval: 8*60, numMaxOccurrencesIncrementInterval: 1]

        Map badge = [badgeId: badgeId, name: 'Test Global Badge 1']
        List<String> requiredSkillsIds = [skill1.skillId, skill2.skillId, skill3.skillId, skill4.skillId]

        when:
        skillsService.createProject([projectId: projId, name: "Test Project"])
        skillsService.createProject([projectId: "${projId}2".toString(), name: "Test Project 2"])
        skillsService.createSubject([projectId: projId, subjectId: subj, name: "Test Subject"])
        skillsService.createSkill(skill1)
        skillsService.createSkill(skill2)
        skillsService.createSkill(skill3)
        skillsService.createSkill(skill4)
        skillsService.createSkill(skill5)
        skillsService.createGlobalBadge(badge)
        skillsService.assignProjectLevelToGlobalBadge(projectId: projId, badgeId: badge.badgeId, level: "3")
        requiredSkillsIds.each { skillId ->
            skillsService.assignSkillToGlobalBadge(projectId: projId, badgeId: badge.badgeId, skillId: skillId)
        }

        def res = skillsService.getGlobalBadge(badgeId)
        def inception = rootSkillsService.getProject("Inception")
        def availableProjects = skillsService.getAvailableProjectsForGlobalBadge(badgeId)
        def availableSkills = skillsService.getAvailableSkillsForGlobalBadge(badgeId, "")

        then:
        res
        res.badgeId == badgeId
        res.projectId == null
        res.name == 'Test Global Badge 1'
        res.numSkills == 4
        res.requiredSkills.size() == 4
        res.requiredProjectLevels.size() == 1
        inception
        availableProjects
        !availableProjects.projects.find { it.projectId == 'Inception'}
        availableSkills
        !availableSkills.suggestedSkills.find { it.projectId == "Inception" }

        cleanup:
        skillsService.deleteGlobalBadge(badgeId)
    }

    def 'global badge project lookups'() {

        Map badge = [badgeId: badgeId, name: 'Test Global Badge 1']

        when:
        skillsService.createProject([projectId: projId, name: "Test Project"])
        skillsService.createProject([projectId: "${projId}2".toString(), name: "Test Project 2"])
        skillsService.createProject([projectId: "${projId}3".toString(), name: "Test Project 3"])
        skillsService.createProject([projectId: "${projId}4".toString(), name: "Test Project 4"])
        skillsService.createProject([projectId: "${projId}5".toString(), name: "Test Project 5"])
        skillsService.createProject([projectId: "${projId}6".toString(), name: "Test Project 6"])
        skillsService.createProject([projectId: "${projId}7".toString(), name: "Test Project 7"])
        skillsService.createProject([projectId: "${projId}8".toString(), name: "Test Project 8"])
        skillsService.createProject([projectId: "${projId}9".toString(), name: "Test Project 9"])
        skillsService.createProject([projectId: "${projId}10".toString(), name: "Test Project 10"])
        skillsService.createProject([projectId: "${projId}11".toString(), name: "Test Project 11"])
        skillsService.createProject([projectId: "${projId}12".toString(), name: "Test Project 12"])
        skillsService.createProject([projectId: "${projId}13".toString(), name: "Test Project 13"])
        skillsService.createProject([projectId: "${projId}14".toString(), name: "Test Project 14"])
        skillsService.createGlobalBadge(badge)

        def availableProjects = skillsService.getAvailableProjectsForGlobalBadge(badgeId, "")
        def filteredAvailableProjects = skillsService.getAvailableProjectsForGlobalBadge(badgeId, "3")


        then:
        availableProjects.totalAvailable == 14
        availableProjects.projects.size() == 10
        filteredAvailableProjects.totalAvailable == 2
        filteredAvailableProjects.projects.size() == 2
        filteredAvailableProjects.projects.find { it.name == "Test Project 3" }
        filteredAvailableProjects.projects.find { it.name == "Test Project 13" }

        cleanup:
        skillsService.deleteGlobalBadge(badgeId)
    }

    def 'removing skill from a disabled badge must not try to achieve badge'() {
        def proj = SkillsFactory.createProject(1)
        def subj = SkillsFactory.createSubject(1, 1)
        def skills = SkillsFactory.createSkills(5, 1, 1, 100, 1)
        skillsService.createProjectAndSubjectAndSkills(proj, subj, skills)

        List<SkillsService> users = getRandomUsers(5).collect { createService(it)}

        Map badge = [badgeId: badgeId, name: 'Test Global Badge 1']
        skillsService.createGlobalBadge(badge)
        skillsService.assignSkillToGlobalBadge(projectId: proj.projectId, badgeId: badge.badgeId, skillId: skills[0].skillId)
        skillsService.assignSkillToGlobalBadge(projectId: proj.projectId, badgeId: badge.badgeId, skillId: skills[1].skillId)

        users[0].addSkill(skills[0])
        users[0].addSkill(skills[1])
        users[1].addSkill(skills[0])
        users[1].addSkill(skills[1])
        users[2].addSkill(skills[0])

        when:
        List<UserAchievement> gbAchievements = userAchievedRepo.findAll().findAll { it.skillId == badge.badgeId }
        skillsService.removeSkillFromGlobalBadge(projectId: proj.projectId, badgeId: badge.badgeId, skillId: skills[1].skillId)
        List<UserAchievement> gbAchievementsAfterRemove = userAchievedRepo.findAll().findAll { it.skillId == badge.badgeId }
        then:
        !gbAchievements
        !gbAchievementsAfterRemove
    }

    def 'removing skill from an enabled badge must check for badge achievements'() {
        def proj = SkillsFactory.createProject(1)
        def subj = SkillsFactory.createSubject(1, 1)
        def skills = SkillsFactory.createSkills(5, 1, 1, 100, 1)
        skillsService.createProjectAndSubjectAndSkills(proj, subj, skills)

        List<SkillsService> users = getRandomUsers(5).collect { createService(it)}

        Map badge = [badgeId: badgeId, name: 'Test Global Badge 1']
        skillsService.createGlobalBadge(badge)
        skillsService.assignSkillToGlobalBadge(projectId: proj.projectId, badgeId: badge.badgeId, skillId: skills[0].skillId)
        skillsService.assignSkillToGlobalBadge(projectId: proj.projectId, badgeId: badge.badgeId, skillId: skills[1].skillId)
        badge.enabled = true
        skillsService.updateGlobalBadge(badge)

        users[0].addSkill(skills[0])
        users[1].addSkill(skills[0])
        users[2].addSkill(skills[2])

        when:
        List<UserAchievement> gbAchievements = userAchievedRepo.findAll().findAll { it.skillId == badge.badgeId }
        skillsService.removeSkillFromGlobalBadge(projectId: proj.projectId, badgeId: badge.badgeId, skillId: skills[1].skillId)
        List<UserAchievement> gbAchievementsAfterRemove = userAchievedRepo.findAll().findAll { it.skillId == badge.badgeId }
        then:
        !gbAchievements
        gbAchievementsAfterRemove.size() == 2
        gbAchievementsAfterRemove.userId.sort() == [users[0].userName, users[1].userName].sort()
    }

    def 'editing badges\'s id updates skill_id in the achievement'() {
        def proj = SkillsFactory.createProject(1)
        def subj = SkillsFactory.createSubject(1, 1)
        def skills = SkillsFactory.createSkills(5, 1, 1, 100, 1)
        skillsService.createProjectAndSubjectAndSkills(proj, subj, skills)

        List<SkillsService> users = getRandomUsers(5).collect { createService(it)}

        Map badge = [badgeId: badgeId, name: 'Test Global Badge 1']
        skillsService.createGlobalBadge(badge)
        skillsService.assignSkillToGlobalBadge(projectId: proj.projectId, badgeId: badge.badgeId, skillId: skills[0].skillId)
        badge.enabled = true
        skillsService.updateGlobalBadge(badge)

        users[0].addSkill(skills[0])
        users[1].addSkill(skills[0])
        users[2].addSkill(skills[2])

        when:
        String origId = badge.badgeId
        String newId = "otherId"
        badge.badgeId = newId

        List<UserAchievement> skillAchievements = userAchievedRepo.findAll().findAll { it.skillId == origId }

        skillsService.updateGlobalBadge(badge, origId)

        List<UserAchievement> skillAchievementsAfter = userAchievedRepo.findAll().findAll { it.skillId == newId }
        then:
        skillAchievements.userId.sort() == [users[0].userName, users[1].userName].sort()
        skillAchievementsAfter.userId.sort() == [users[0].userName, users[1].userName].sort()
    }
}
