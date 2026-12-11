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

import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.SkillsClientException
import skills.intTests.utils.SkillsFactory
import skills.intTests.utils.SkillsService

class SkillsDescriptionSpec extends DefaultIntSpec {

    void "save for the description with <del> should not remove the tag"(){
        skillsService.createProject(SkillsFactory.createProject(1))
        skillsService.createSubject(SkillsFactory.createSubject(1, 1))

        def skill = SkillsFactory.createSkill(1, 1, 1)
        String desc = "<em><del>(U) one **two** three</del></em>"
        skill.description = desc
        skillsService.createSkill(skill)

        when:
        def res = skillsService.getSkill(skill)
        then:
        res.description == desc
    }

    void "result should be empty if there are not descriptions at all"(){
        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj1 = SkillsFactory.createSubject(1, 1)
        def proj1_subj2 = SkillsFactory.createSubject(1, 2)
        List<Map> proj1_subj1_skills = SkillsFactory.createSkills(3, 1, 1)
        List<Map> proj1_subj2_skills = SkillsFactory.createSkills(3, 1, 2)

        proj1_subj2_skills.each {
            it.description = null
            it.helpUrl = null
        }

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj1)
        skillsService.createSkills(proj1_subj1_skills)
        skillsService.createSubject(proj1_subj2)
        skillsService.createSkills(proj1_subj2_skills)

        when:
        def res = skillsService.getSubjectDescriptions(proj1.projectId, proj1_subj2.subjectId)
        then:
        res.each {
            assert !it.description
            assert !it.href
        }
    }

    void "achievedOn is populated for the achieved skills under a subject"() {
        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj1 = SkillsFactory.createSubject(1, 1)
        def proj1_subj2 = SkillsFactory.createSubject(1, 2)
        List<Map> proj1_subj1_skills = SkillsFactory.createSkills(3, 1, 1, 100)
        List<Map> proj1_subj2_skills = SkillsFactory.createSkills(3, 1, 2)

        proj1_subj2_skills.each {
            it.description = null
            it.helpUrl = null
        }

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj1)
        skillsService.createSkills(proj1_subj1_skills)
        skillsService.createSubject(proj1_subj2)
        skillsService.createSkills(proj1_subj2_skills)

        String user = "user1"
        def addSkillRes = skillsService.addSkill([projectId: proj1.projectId, skillId: proj1_subj1_skills[0].skillId], user, new Date())
        when:
        def res = skillsService.getSubjectDescriptions(proj1.projectId, proj1_subj2.subjectId, user)
        def res1 = skillsService.getSubjectDescriptions(proj1.projectId, proj1_subj1.subjectId, user)
        then:
        addSkillRes.body.completed.find { it.type == "Skill" }
        res1.find({ it.achievedOn }).skillId == proj1_subj1_skills[0].skillId
        res1.findAll { it.skillId != proj1_subj1_skills[0].skillId }.each {
            assert !it.achievedOn
        }
        res.each {
            assert !it.achievedOn
        }
    }

    void "achievedOn is populated for the achieved skills under a badge"() {
        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj1 = SkillsFactory.createSubject(1, 1)
        def proj1_subj2 = SkillsFactory.createSubject(1, 2)
        List<Map> proj1_subj1_skills = SkillsFactory.createSkills(3, 1, 1, 100)
        List<Map> proj1_subj2_skills = SkillsFactory.createSkills(3, 1, 2)

        proj1_subj2_skills.each {
            it.description = null
            it.helpUrl = null
        }

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj1)
        skillsService.createSkills(proj1_subj1_skills)
        skillsService.createSubject(proj1_subj2)
        skillsService.createSkills(proj1_subj2_skills)

        Map badge1 = SkillsFactory.createBadge(1, 1)
        skillsService.createBadge(badge1)
        proj1_subj1_skills.each {
            skillsService.assignSkillToBadge(proj1.projectId, badge1.badgeId, it.skillId)
        }

        String user = "user1"
        def addSkillRes = skillsService.addSkill([projectId: proj1.projectId, skillId: proj1_subj1_skills[0].skillId], user, new Date())
        when:
        def res1 = skillsService.getBadgeDescriptions(proj1.projectId, badge1.badgeId, false, user)
        then:
        addSkillRes.body.completed.find { it.type == "Skill" }
        res1.find({ it.achievedOn }).skillId == proj1_subj1_skills[0].skillId
        res1.findAll { it.skillId != proj1_subj1_skills[0].skillId }.each {
            assert !it.achievedOn
        }
    }

    void "achievedOn is populated for the achieved skills under a global badge"() {
        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj1 = SkillsFactory.createSubject(1, 1)
        def proj1_subj2 = SkillsFactory.createSubject(1, 2)
        List<Map> proj1_subj1_skills = SkillsFactory.createSkills(3, 1, 1, 100)
        List<Map> proj1_subj2_skills = SkillsFactory.createSkills(3, 1, 2)

        proj1_subj2_skills.each {
            it.description = null
            it.helpUrl = null
        }

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj1)
        skillsService.createSkills(proj1_subj1_skills)
        skillsService.createSubject(proj1_subj2)
        skillsService.createSkills(proj1_subj2_skills)

        Map badge1 = SkillsFactory.createBadge(1, 1)
        skillsService.createGlobalBadge(badge1)
        proj1_subj1_skills.each {
            skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: badge1.badgeId, skillId: it.skillId])
        }
        skillsService.updateGlobalBadge(badge1 + [enabled: 'true'])

        String user = "user1"
        def addSkillRes = skillsService.addSkill([projectId: proj1.projectId, skillId: proj1_subj1_skills[0].skillId], user, new Date())
        when:
        def res1 = skillsService.getBadgeDescriptions(proj1.projectId, badge1.badgeId, true, user)
        then:
        addSkillRes.body.completed.find { it.type == "Skill" }
        res1.find({ it.achievedOn }).skillId == proj1_subj1_skills[0].skillId
        res1.findAll { it.skillId != proj1_subj1_skills[0].skillId }.each {
            assert !it.achievedOn
        }
    }

    void "subject has no skills - no descriptions for you!"(){
        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj1 = SkillsFactory.createSubject(1, 1)
        def proj1_subj2 = SkillsFactory.createSubject(1, 2)
        List<Map> proj1_subj1_skills = SkillsFactory.createSkills(3, 1, 1)

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj1)
        skillsService.createSkills(proj1_subj1_skills)
        skillsService.createSubject(proj1_subj2)

        when:
        def res = skillsService.getSubjectDescriptions(proj1.projectId, proj1_subj2.subjectId)
        then:
        !res
    }

    void "get descriptions for a subject"(){
        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj1 = SkillsFactory.createSubject(1, 1)
        def proj1_subj2 = SkillsFactory.createSubject(1, 2)
        List<Map> proj1_subj1_skills = SkillsFactory.createSkills(3, 1, 1)
        List<Map> proj1_subj2_skills = SkillsFactory.createSkills(3, 1, 2)

        proj1_subj2_skills.each {
            it.description = "Desc [${it.skillId}]".toString()
            it.helpUrl = "http://${it.skillId}".toString()
        }

        proj1_subj2_skills[1].description = null

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj1)
        skillsService.createSkills(proj1_subj1_skills)
        skillsService.createSubject(proj1_subj2)
        skillsService.createSkills(proj1_subj2_skills)

        when:
        def res = skillsService.getSubjectDescriptions(proj1.projectId, proj1_subj2.subjectId).sort { it.skillId }
        then:
        res[0].description == "Desc [${proj1_subj2_skills[0].skillId}]".toString()
        res[0].href == "http://${proj1_subj2_skills[0].skillId}".toString()

        !res[1].description
        res[1].href == "http://${proj1_subj2_skills[1].skillId}".toString()

        res[2].description == "Desc [${proj1_subj2_skills[2].skillId}]".toString()
        res[2].href == "http://${proj1_subj2_skills[2].skillId}".toString()
    }

    void "descriptions should respect root url settings"(){
        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj1 = SkillsFactory.createSubject(1, 1)
        List<Map> proj1_subj1_skills = SkillsFactory.createSkills(3, 1, 1)

        proj1_subj1_skills.each {
            it.description = "Desc [${it.skillId}]".toString()
            it.helpUrl = "/${it.skillId}".toString()
        }


        skillsService.createProject(proj1)
        skillsService.changeSetting(proj1.projectId, "help.url.root", [projectId: proj1.projectId, setting: 'help.url.root', value:"https://fakeurl.foo"])
        skillsService.createSubject(proj1_subj1)
        skillsService.createSkills(proj1_subj1_skills)

        when:
        def res = skillsService.getSubjectDescriptions(proj1.projectId, proj1_subj1.subjectId).sort { it.skillId }
        then:
        res.each {
            assert it.href.startsWith("https://fakeurl.foo")
        }
    }

    void "badge has no skills - no descriptions for you!"(){
        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj1 = SkillsFactory.createSubject(1, 1)
        def proj1_subj2 = SkillsFactory.createSubject(1, 2)
        List<Map> proj1_subj1_skills = SkillsFactory.createSkills(3, 1, 1)

        Map badge1 = SkillsFactory.createBadge(1, 1 )

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj1)
        skillsService.createSkills(proj1_subj1_skills)
        skillsService.createSubject(proj1_subj2)
        skillsService.createBadge(badge1)

        when:
        def res = skillsService.getBadgeDescriptions(proj1.projectId, badge1.badgeId)
        then:
        !res
    }

    void "global badge has no skills - no descriptions for you!"() {
        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj1 = SkillsFactory.createSubject(1, 1)
        def proj1_subj2 = SkillsFactory.createSubject(1, 2)
        List<Map> proj1_subj1_skills = SkillsFactory.createSkills(3, 1, 1)

        Map badge1 = SkillsFactory.createBadge(1, 1)

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj1)
        skillsService.createSkills(proj1_subj1_skills)
        skillsService.createSubject(proj1_subj2)
        skillsService.createGlobalBadge(badge1)
        skillsService.assignProjectLevelToGlobalBadge(projectId: proj1.projectId, badgeId: badge1.badgeId, level: "1")
        skillsService.updateGlobalBadge(badge1 + [enabled: 'true'])

        when:
        def res = skillsService.getBadgeDescriptions(proj1.projectId, badge1.badgeId, true)
        then:
        !res
    }

    void "get descriptions for a badge"(){
        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj1 = SkillsFactory.createSubject(1, 1)
        def proj1_subj2 = SkillsFactory.createSubject(1, 2)
        List<Map> proj1_subj1_skills = SkillsFactory.createSkills(3, 1, 1)
        List<Map> proj1_subj2_skills = SkillsFactory.createSkills(3, 1, 2)

        proj1_subj2_skills.each {
            it.description = "Desc [${it.skillId}]".toString()
            it.helpUrl = "http://${it.skillId}".toString()
        }

        proj1_subj2_skills[1].description = null

        Map badge1 = SkillsFactory.createBadge(1, 1 )
        Map badge2 = SkillsFactory.createBadge(1, 2)

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj1)
        skillsService.createSkills(proj1_subj1_skills)
        skillsService.createSubject(proj1_subj2)
        skillsService.createSkills(proj1_subj2_skills)

        skillsService.createBadge(badge1)
        skillsService.createBadge(badge2)

        proj1_subj1_skills.each {
            skillsService.assignSkillToBadge(proj1.projectId, badge1.badgeId, it.skillId)
        }

        proj1_subj2_skills.each {
            skillsService.assignSkillToBadge(proj1.projectId, badge2.badgeId, it.skillId)
        }

        when:
        def res = skillsService.getBadgeDescriptions(proj1.projectId, badge2.badgeId).sort { it.skillId }
        then:
        res[0].description == "Desc [${proj1_subj2_skills[0].skillId}]".toString()
        res[0].href == "http://${proj1_subj2_skills[0].skillId}".toString()

        !res[1].description
        res[1].href == "http://${proj1_subj2_skills[1].skillId}".toString()

        res[2].description == "Desc [${proj1_subj2_skills[2].skillId}]".toString()
        res[2].href == "http://${proj1_subj2_skills[2].skillId}".toString()
    }

    void "get descriptions for a global badge"(){
        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj1 = SkillsFactory.createSubject(1, 1)
        def proj1_subj2 = SkillsFactory.createSubject(1, 2)
        List<Map> proj1_subj1_skills = SkillsFactory.createSkills(3, 1, 1)
        List<Map> proj1_subj2_skills = SkillsFactory.createSkills(3, 1, 2)

        proj1_subj2_skills.each {
            it.description = "Desc [${it.skillId}]".toString()
            it.helpUrl = "http://${it.skillId}".toString()
        }

        proj1_subj2_skills[1].description = null

        Map badge1 = SkillsFactory.createBadge(1, 1 )
        Map badge2 = SkillsFactory.createBadge(1, 2)

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj1)
        skillsService.createSkills(proj1_subj1_skills)
        skillsService.createSubject(proj1_subj2)
        skillsService.createSkills(proj1_subj2_skills)

        skillsService.createGlobalBadge(badge1)
        skillsService.createGlobalBadge(badge2)

        proj1_subj1_skills.each {
            skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: badge1.badgeId, skillId: it.skillId])
        }

        proj1_subj2_skills.each {
            skillsService.assignSkillToGlobalBadge([projectId: proj1.projectId, badgeId: badge2.badgeId, skillId: it.skillId])
        }
        skillsService.updateGlobalBadge(badge1 + [enabled: 'true'])
        skillsService.updateGlobalBadge(badge2 + [enabled: 'true'])

        when:
        def res = skillsService.getBadgeDescriptions(proj1.projectId, badge2.badgeId, true).sort { it.skillId }
        then:
        res[0].description == "Desc [${proj1_subj2_skills[0].skillId}]".toString()
        res[0].href == "http://${proj1_subj2_skills[0].skillId}".toString()

        !res[1].description
        res[1].href == "http://${proj1_subj2_skills[1].skillId}".toString()

        res[2].description == "Desc [${proj1_subj2_skills[2].skillId}]".toString()
        res[2].href == "http://${proj1_subj2_skills[2].skillId}".toString()
    }

    void "get descriptions for a skill tag"() {
        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj = SkillsFactory.createSubject(1, 1)
        List<Map> subj1Skills = SkillsFactory.createSkills(7, 1, 1, 100)
        subj1Skills.each {
            it.description = "Desc [${it.skillId}]".toString()
            it.helpUrl = "http://${it.skillId}".toString()
        }
        List<Map> regSkills = subj1Skills[0..2]

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj)
        skillsService.createSkills(regSkills)

        def skillsGroup1 = subj1Skills[3]
        skillsGroup1.type = 'SkillsGroup'
        skillsService.createSkill(skillsGroup1)
        String skillsGroup1Id = skillsGroup1.skillId
        def group1Children = subj1Skills[4..6]
        group1Children.each { skill ->
            skillsService.assignSkillToSkillsGroup(skillsGroup1Id, skill)
        }
        skillsGroup1.numSkillsRequired = 2
        skillsService.updateSkill(skillsGroup1, null)

        def proj1_subj2 = SkillsFactory.createSubject(1, 2)
        List<Map> subj2Skills = SkillsFactory.createSkills(2, 1, 2)
        subj2Skills.each {
            it.description = "Desc [${it.skillId}]".toString()
            it.helpUrl = "http://${it.skillId}".toString()
        }
        skillsService.createSubject(proj1_subj2)
        subj2Skills[1].enabled = false
        skillsService.createSkills(subj2Skills)

        List<String> regSkillIds = (regSkills.collect { it.skillId }).sort()
        List<String> childSkillIds = (group1Children.collect { it.skillId }).sort()
        List<String> nonGroupSkillIds = (regSkillIds + childSkillIds).sort()
        List<String> aSkillSkillIds = (nonGroupSkillIds + [subj2Skills[0].skillId.toString()]).sort()

        skillsService.addTagToSkills(proj1.projectId, regSkillIds, "Regular Skill")
        skillsService.addTagToSkills(proj1.projectId, childSkillIds, "Group Child Skill")
        skillsService.addTagToSkills(proj1.projectId, nonGroupSkillIds, "A Skill")

        skillsService.addTagToSkills(proj1.projectId, [subj2Skills[0].skillId.toString()], "Subject2 Skill")
        skillsService.addTagToSkills(proj1.projectId, [subj2Skills[0].skillId.toString()], "A Skill")
        skillsService.addTagToSkills(proj1.projectId, [subj2Skills[1].skillId.toString()], "Disabled Skill")


        when:
        def askillTagSkillDescriptions = skillsService.getSkillTagDescriptions(proj1.projectId, 'askill').sort { it.skillId }
        def groupchildskillTagSkillDescriptions = skillsService.getSkillTagDescriptions(proj1.projectId, 'groupchildskill').sort { it.skillId }
        def regularskillTagSkillDescriptions = skillsService.getSkillTagDescriptions(proj1.projectId, 'regularskill').sort { it.skillId }
        def subject2skillTagSkillDescriptions = skillsService.getSkillTagDescriptions(proj1.projectId, 'subject2skill').sort { it.skillId }

        then:

        askillTagSkillDescriptions.size() == 7
        askillTagSkillDescriptions[0].description == "Desc [${aSkillSkillIds[0]}]".toString()
        askillTagSkillDescriptions[0].href == "http://${aSkillSkillIds[0]}".toString()
        askillTagSkillDescriptions[1].description == "Desc [${aSkillSkillIds[1]}]".toString()
        askillTagSkillDescriptions[1].href == "http://${aSkillSkillIds[1]}".toString()
        askillTagSkillDescriptions[2].description == "Desc [${aSkillSkillIds[2]}]".toString()
        askillTagSkillDescriptions[2].href == "http://${aSkillSkillIds[2]}".toString()
        askillTagSkillDescriptions[3].description == "Desc [${aSkillSkillIds[3]}]".toString()
        askillTagSkillDescriptions[3].href == "http://${aSkillSkillIds[3]}".toString()
        askillTagSkillDescriptions[4].description == "Desc [${aSkillSkillIds[4]}]".toString()
        askillTagSkillDescriptions[4].href == "http://${aSkillSkillIds[4]}".toString()
        askillTagSkillDescriptions[5].description == "Desc [${aSkillSkillIds[5]}]".toString()
        askillTagSkillDescriptions[5].href == "http://${aSkillSkillIds[5]}".toString()
        askillTagSkillDescriptions[6].description == "Desc [${aSkillSkillIds[6]}]".toString()
        askillTagSkillDescriptions[6].href == "http://${aSkillSkillIds[6]}".toString()

        groupchildskillTagSkillDescriptions.size() == 3
        groupchildskillTagSkillDescriptions[0].description == "Desc [${childSkillIds[0]}]".toString()
        groupchildskillTagSkillDescriptions[0].href == "http://${childSkillIds[0]}".toString()
        groupchildskillTagSkillDescriptions[1].description == "Desc [${childSkillIds[1]}]".toString()
        groupchildskillTagSkillDescriptions[1].href == "http://${childSkillIds[1]}".toString()
        groupchildskillTagSkillDescriptions[2].description == "Desc [${childSkillIds[2]}]".toString()
        groupchildskillTagSkillDescriptions[2].href == "http://${childSkillIds[2]}".toString()

        regularskillTagSkillDescriptions.size() == 3
        regularskillTagSkillDescriptions[0].description == "Desc [${regSkillIds[0]}]".toString()
        regularskillTagSkillDescriptions[0].href == "http://${regSkillIds[0]}".toString()
        regularskillTagSkillDescriptions[1].description == "Desc [${regSkillIds[1]}]".toString()
        regularskillTagSkillDescriptions[1].href == "http://${regSkillIds[1]}".toString()
        regularskillTagSkillDescriptions[2].description == "Desc [${regSkillIds[2]}]".toString()
        regularskillTagSkillDescriptions[2].href == "http://${regSkillIds[2]}".toString()

        subject2skillTagSkillDescriptions.size() == 1
        subject2skillTagSkillDescriptions[0].description == "Desc [${subj2Skills[0].skillId}]".toString()
        subject2skillTagSkillDescriptions[0].href == "http://${subj2Skills[0].skillId}".toString()
    }

    void "get descriptions for a SkillsGroup"() {
        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj1 = SkillsFactory.createSubject(1, 1)
        List<Map> proj1_subj1_skills = SkillsFactory.createSkills(7, 1, 1)
        def regularSkills = proj1_subj1_skills.subList(0, 3)
        def skillsGroup = proj1_subj1_skills[3]
        skillsGroup.type = 'SkillsGroup'
        def childSkills = proj1_subj1_skills.subList(4, 7)

        proj1_subj1_skills.each {
            it.description = "Desc [${it.skillId}]".toString()
            it.helpUrl = "http://${it.skillId}".toString()
        }

        proj1_subj1_skills[1].description = null
        proj1_subj1_skills[5].description = null

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj1)
        skillsService.createSkills(regularSkills)
        skillsService.createSkill(skillsGroup)
        String skillsGroupId = skillsGroup.skillId
        childSkills.each { skill ->
            skillsService.assignSkillToSkillsGroup(skillsGroupId, skill)
        }
        skillsGroup.enabled = 'true'
        skillsService.updateSkill(skillsGroup, null)

        when:
        def res = skillsService.getSubjectDescriptions(proj1.projectId, proj1_subj1.subjectId).sort { it.skillId }

        then:
        res.size() == 7

        res[0].description == "Desc [${proj1_subj1_skills[0].skillId}]".toString()
        res[0].href == "http://${proj1_subj1_skills[0].skillId}".toString()

        !res[1].description
        res[1].href == "http://${proj1_subj1_skills[1].skillId}".toString()

        res[2].description == "Desc [${proj1_subj1_skills[2].skillId}]".toString()
        res[2].href == "http://${proj1_subj1_skills[2].skillId}".toString()

        res[3].description == "Desc [${proj1_subj1_skills[3].skillId}]".toString()
        res[3].href == "http://${proj1_subj1_skills[3].skillId}".toString()

        res[4].description == "Desc [${proj1_subj1_skills[4].skillId}]".toString()
        res[4].href == "http://${proj1_subj1_skills[4].skillId}".toString()

        !res[5].description
        res[5].href == "http://${proj1_subj1_skills[5].skillId}".toString()

        res[6].description == "Desc [${proj1_subj1_skills[6].skillId}]".toString()
        res[6].href == "http://${proj1_subj1_skills[6].skillId}".toString()
    }

    void "disabled SkillsGroup's descriptions are not included"() {
        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj1 = SkillsFactory.createSubject(1, 1)
        List<Map> proj1_subj1_skills = SkillsFactory.createSkills(7, 1, 1)
        def regularSkills = proj1_subj1_skills.subList(0, 3)
        def skillsGroup = proj1_subj1_skills[3]
        skillsGroup.type = 'SkillsGroup'
        skillsGroup.enabled = 'false'
        def childSkills = proj1_subj1_skills.subList(4, 7)

        proj1_subj1_skills.each {
            it.description = "Desc [${it.skillId}]".toString()
            it.helpUrl = "http://${it.skillId}".toString()
        }

        proj1_subj1_skills[1].description = null
        proj1_subj1_skills[5].description = null

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj1)
        skillsService.createSkills(regularSkills)
        skillsService.createSkill(skillsGroup)
        String skillsGroupId = skillsGroup.skillId
        childSkills.each { skill ->
            skill.enabled = 'false'
            skillsService.assignSkillToSkillsGroup(skillsGroupId, skill)
        }

        when:
        def res = skillsService.getSubjectDescriptions(proj1.projectId, proj1_subj1.subjectId).sort { it.skillId }

        then:
        res.size() == 3

        res[0].description == "Desc [${proj1_subj1_skills[0].skillId}]".toString()
        res[0].href == "http://${proj1_subj1_skills[0].skillId}".toString()

        !res[1].description
        res[1].href == "http://${proj1_subj1_skills[1].skillId}".toString()

        res[2].description == "Desc [${proj1_subj1_skills[2].skillId}]".toString()
        res[2].href == "http://${proj1_subj1_skills[2].skillId}".toString()
    }

    void "badge's skills have no descriptions"(){
        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj1 = SkillsFactory.createSubject(1, 1)
        def proj1_subj2 = SkillsFactory.createSubject(1, 2)
        List<Map> proj1_subj1_skills = SkillsFactory.createSkills(3, 1, 1)
        List<Map> proj1_subj2_skills = SkillsFactory.createSkills(3, 1, 2)

        proj1_subj2_skills.each {
            it.description = null
            it.helpUrl = null
        }

        proj1_subj2_skills[1].description = null

        Map badge1 = SkillsFactory.createBadge(1, 1 )
        Map badge2 = SkillsFactory.createBadge(1, 2)

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj1)
        skillsService.createSkills(proj1_subj1_skills)
        skillsService.createSubject(proj1_subj2)
        skillsService.createSkills(proj1_subj2_skills)

        skillsService.createBadge(badge1)
        skillsService.createBadge(badge2)

        proj1_subj1_skills.each {
            skillsService.assignSkillToBadge(proj1.projectId, badge1.badgeId, it.skillId)
        }

        proj1_subj2_skills.each {
            skillsService.assignSkillToBadge(proj1.projectId, badge2.badgeId, it.skillId)
        }

        when:
        def res = skillsService.getBadgeDescriptions(proj1.projectId, badge2.badgeId)
        then:
        res.each {
            assert !it.description
            assert !it.href
        }
    }

    void "get descriptions for a SkillsGroup with multiple skills"() {
        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj1 = SkillsFactory.createSubject(1, 1)
        
        // Create skills for group
        List<Map> childSkills = SkillsFactory.createSkills(5, 1, 1, 100)
        
        // Create a skills group
        def skillsGroup = SkillsFactory.createSkillsGroup(1, 1, 10)

        // Set descriptions and help URLs for child skills
        childSkills.each { skill ->
            skill.description = "Desc [${skill.skillId}]".toString()
            skill.helpUrl = "http://${skill.skillId}".toString()
        }
        
        // Set one skill to have no description
        childSkills[2].description = null
        childSkills[3].helpUrl = null
        
        skillsService.createProjectAndSubjectAndSkills(proj1, proj1_subj1, [skillsGroup])

        // Assign skills to group
        String skillsGroupId = skillsGroup.skillId
        childSkills.each { skill ->
            skillsService.assignSkillToSkillsGroup(skillsGroupId, skill)
        }
        

        // Create multiple users
        List<SkillsService> users = getRandomUsers(3).collect {createService(it) }

        // Give some users achievements
        users[0].addSkill([projectId: proj1.projectId, skillId: childSkills[0].skillId])
        users[1].addSkill([projectId: proj1.projectId, skillId: childSkills[1].skillId])
        users[2].addSkill([projectId: proj1.projectId, skillId: childSkills[0].skillId])

        when:
        def res =  users[0].getGroupDescriptions(proj1.projectId, skillsGroupId).sort { it.skillId }

        then:
        res.description == [childSkills[0].description,
                                     childSkills[1].description,
                                     null,
                                     childSkills[3].description,
                                     childSkills[4].description]
        res.href == [childSkills[0].helpUrl,
                     childSkills[1].helpUrl,
                     childSkills[2].helpUrl,
                     null,
                     childSkills[4].helpUrl]
    }

    void "cannot add skills to a disabled SkillsGroup"() {
        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj1 = SkillsFactory.createSubject(1, 1)

        // Create skills for group
        List<Map> childSkills = SkillsFactory.createSkills(3, 1, 1, 100)

        // Create a disabled skills group
        def skillsGroup = SkillsFactory.createSkillsGroup(1, 1, 10)
        skillsGroup.enabled = 'false'
        // Set descriptions and help URLs for child skills
        childSkills.each { skill ->
            skill.description = "Desc [${skill.skillId}]".toString()
            skill.helpUrl = "http://${skill.skillId}".toString()
        }

        skillsService.createProjectAndSubjectAndSkills(proj1, proj1_subj1, [skillsGroup])

        String skillsGroupId = skillsGroup.skillId
        when:
        skillsService.assignSkillToSkillsGroup(skillsGroupId, childSkills[0])

        then:
        SkillsClientException e = thrown(SkillsClientException)
        e.message.contains("Cannot enable Skill [${childSkills[0].skillId}] because it's SkillsGroup [${skillsGroupId}]")
    }

    void "get descriptions for SkillsGroup where every skill is disabled should return empty"() {
        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj1 = SkillsFactory.createSubject(1, 1)
        
        // Create skills for group
        List<Map> childSkills = SkillsFactory.createSkills(3, 1, 1, 100)
        
        // Create a disabled skills group
        def skillsGroup = SkillsFactory.createSkillsGroup(1, 1, 10)

        // Set descriptions and help URLs for child skills
        childSkills.each { skill ->
            skill.description = "Desc [${skill.skillId}]".toString()
            skill.helpUrl = "http://${skill.skillId}".toString()
            skill.enabled = 'false'
        }
        skillsService.createProjectAndSubjectAndSkills(proj1, proj1_subj1, [skillsGroup])

        String skillsGroupId = skillsGroup.skillId
        childSkills.each { skill ->
            skillsService.assignSkillToSkillsGroup(skillsGroupId, skill)
        }

        SkillsService user = createService(getRandomUsers(1).first())
        when:
        def res = user.getGroupDescriptions(proj1.projectId, skillsGroupId)
        childSkills[1].enabled = 'true'
        skillsService.updateSkill(childSkills[1], null)
        def res1 = user.getGroupDescriptions(proj1.projectId, skillsGroupId)
        
        then:
        !res
        res1.description == [childSkills[1].description]
        res1.href == [childSkills[1].helpUrl]
    }

    void "get descriptions for SkillsGroup with no skills should return empty"() {
        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj1 = SkillsFactory.createSubject(1, 1)
        def skillsGroup = SkillsFactory.createSkillsGroup(1, 1, 1)
        skillsService.createProjectAndSubjectAndSkills(proj1, proj1_subj1, [skillsGroup])

        when:
        def res = skillsService.getGroupDescriptions(proj1.projectId, skillsGroup.skillId)
        then:
        !res
    }

    void "on project admin is allowed to provide userId param"() {
        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj1 = SkillsFactory.createSubject(1, 1)
        List<Map> childSkills = SkillsFactory.createSkills(5, 1, 1, 100)
        def skillsGroup = SkillsFactory.createSkillsGroup(1, 1, 10)

        skillsService.createProjectAndSubjectAndSkills(proj1, proj1_subj1, [skillsGroup])
        childSkills.each { skill ->
            skillsService.assignSkillToSkillsGroup(skillsGroup.skillId, skill)
        }

        SkillsService otherAdmin = createService(getRandomUsers(1).first())
        otherAdmin.createProject(SkillsFactory.createProject(2))

        def res = skillsService.getGroupDescriptions(proj1.projectId, skillsGroup.skillId, otherAdmin.userName)
        when:
        otherAdmin.getGroupDescriptions(proj1.projectId, skillsGroup.skillId, skillsService.userName)

        then:
        SkillsClientException e = thrown(SkillsClientException)
        e.resBody.contains("Access Denied")

        res.size() == 5
    }
}
