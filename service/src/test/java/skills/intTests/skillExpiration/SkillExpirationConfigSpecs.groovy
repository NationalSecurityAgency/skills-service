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
package skills.intTests.skillExpiration

import groovy.json.JsonSlurper
import groovy.util.logging.Slf4j
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.SkillsClientException
import skills.intTests.utils.SkillsFactory
import skills.services.admin.skillReuse.SkillReuseIdUtil
import skills.services.attributes.ExpirationAttrs
import skills.storage.model.SkillAttributesDef
import skills.storage.repos.SkillAttributesDefRepo

import java.time.Instant
import java.time.LocalDateTime

import static skills.intTests.utils.SkillsFactory.*

@Slf4j
class SkillExpirationConfigSpecs extends DefaultIntSpec {

    @Autowired
    SkillAttributesDefRepo skillAttributesDefRepo

    def "cannot configure skill expiration for skills imported from catalog"() {
        def user = getRandomUsers(1)[0]
        def proj1 = SkillsFactory.createProject(1)
        def proj2 = SkillsFactory.createProject(2)
        def subj1 = SkillsFactory.createSubject(1, 1)
        def subj2 = SkillsFactory.createSubject(2, 2)

        def skill1 = SkillsFactory.createSkill(1, 1, 1, 1, 2, 0, 100)

        skillsService.createProject(proj1)
        skillsService.createProject(proj2)
        skillsService.createSubject(subj1)
        skillsService.createSubject(subj2)
        skillsService.createSkill(skill1)

        when:
        skillsService.exportSkillToCatalog(proj1.projectId, skill1.skillId)
        skillsService.importSkillFromCatalog(proj2.projectId, subj2.subjectId, proj1.projectId, skill1.skillId)
        skillsService.finalizeSkillsImportFromCatalog(proj2.projectId, true)

        LocalDateTime expirationDate = (new Date() - 1).toLocalDateTime() // yesterday
        skillsService.saveSkillExpirationAttributes(proj2.projectId, skill1.skillId, [
                expirationType: ExpirationAttrs.YEARLY,
                every: 1,
                monthlyDay: expirationDate.dayOfMonth,
                nextExpirationDate: expirationDate.toDate(),
        ])

        then:
        def e = thrown(Exception)
        e.getMessage().contains("Cannot configure expiration attribute on skills imported from the catalog")
    }

    def "cannot configure skill expiration for skills re-used in the same project"() {
        def p1 = createProject(1)
        def p1subj1 = createSubject(1, 1)
        def p1Skills = createSkills(10, 1, 1, 100)
        skillsService.createProjectAndSubjectAndSkills(p1, p1subj1, p1Skills)
        def p1subj2 = createSubject(1, 2)
        skillsService.createSubject(p1subj2)
        when:

        LocalDateTime expirationDate = (new Date() - 1).toLocalDateTime() // yesterday
        skillsService.saveSkillExpirationAttributes(p1.projectId, 'skill1STREUSESKILLST0', [
                expirationType: ExpirationAttrs.YEARLY,
                every: 1,
                monthlyDay: expirationDate.dayOfMonth,
                nextExpirationDate: expirationDate.toDate(),
        ])

        then:
        def e = thrown(Exception)
        e.getMessage().contains("Cannot configure expiration attribute on skills that are reused")
    }

    def "cannot delete skill expiration for skills imported from catalog"() {
        Map sourceProject = createProject(1)
        Map sourceSubject = createSubject(1, 1)
        Map sourceSkill = createSkill(1, 1, 1, 1, 10)
        skillsService.createProjectAndSubjectAndSkills(sourceProject, sourceSubject, [sourceSkill])
        skillsService.exportSkillToCatalog(sourceProject.projectId, sourceSkill.skillId)

        Map importingProject = createProject(2)
        Map importingSubject = createSubject(2, 1)
        skillsService.createProjectAndSubjectAndSkills(importingProject, importingSubject, [])
        skillsService.importSkillFromCatalog(importingProject.projectId, importingSubject.subjectId, sourceProject.projectId, sourceSkill.skillId)

        when:
        skillsService.deleteSkillExpirationAttributes(importingProject.projectId, sourceSkill.skillId)

        then:
        SkillsClientException exception = thrown()
        exception.message.contains("Cannot delete attributes of read-only skill")
    }

    def "cannot delete skill expiration for skills re-used in the same project"() {
        Map project = createProject(1)
        Map sourceSubject = createSubject(1, 1)
        Map sourceSkill = createSkill(1, 1, 1, 1, 10)
        skillsService.createProjectAndSubjectAndSkills(project, sourceSubject, [sourceSkill])

        Map reuseSubject = createSubject(1, 2)
        skillsService.createSubject(reuseSubject)
        skillsService.reuseSkillInAnotherSubject(project.projectId, sourceSkill.skillId, reuseSubject.subjectId)
        String reusedSkillId = SkillReuseIdUtil.addTag(sourceSkill.skillId, 0)

        when:
        skillsService.deleteSkillExpirationAttributes(project.projectId, reusedSkillId)

        then:
        SkillsClientException exception = thrown()
        exception.message.contains("Cannot delete attributes of read-only skill")
    }

    def "save and get expiration settings" () {
        def p1 = createProject(1)
        def p1subj1 = createSubject(1, 1)
        def p1Skills = createSkills(1, 1, 1, 100)
        skillsService.createProjectAndSubjectAndSkills(p1, p1subj1, p1Skills)

        LocalDateTime expirationDate = (new Date() - 1).toLocalDateTime() // yesterday
        skillsService.saveSkillExpirationAttributes(p1.projectId, p1Skills[0].skillId, [
                expirationType: ExpirationAttrs.YEARLY,
                every: 1,
                monthlyDay: expirationDate.dayOfMonth,
                nextExpirationDate: expirationDate.toDate(),
        ])

        when:
        def attributes = skillsService.getSkillExpirationAttributes(p1.projectId, p1Skills[0].skillId)
        then:
        attributes.expirationType == ExpirationAttrs.YEARLY
        attributes.every == 1
        attributes.monthlyDay == expirationDate.dayOfMonth.toString()
        Instant.parse(attributes.nextExpirationDate) == expirationDate.toDate().toInstant()
    }

    def "reject #expirationType expiration with interval #interval"() {
        Map project = createProject(1)
        Map subject = createSubject(1, 1)
        Map skill = createSkill(1, 1, 1)
        skillsService.createProjectAndSubjectAndSkills(project, subject, [skill])
        Map settings = [expirationType: expirationType, nextExpirationDate: new Date() + 1]
        if (interval != null) {
            settings.every = interval
        }

        when:
        skillsService.saveSkillExpirationAttributes(project.projectId, skill.skillId, settings)

        then:
        SkillsClientException exception = thrown()
        exception.httpStatus == HttpStatus.BAD_REQUEST
        Map error = exception.res.body
        error.errorCode == 'BadParam'
        error.explanation == 'Expiration interval (every) must be greater than zero.'
        error.projectId == project.projectId
        error.skillId == skill.skillId
        skillsService.getSkillExpirationAttributes(project.projectId, skill.skillId).expirationType == ExpirationAttrs.NEVER

        where:
        expirationType << [ExpirationAttrs.DAILY, ExpirationAttrs.MONTHLY, ExpirationAttrs.YEARLY]
        combined:
        interval << [null, 0, -1]
    }

    def "reject #expirationType expiration without a next expiration date and preserve previous settings"() {
        Map project = createProject(1)
        Map subject = createSubject(1, 1)
        Map skill = createSkill(1, 1, 1)
        skillsService.createProjectAndSubjectAndSkills(project, subject, [skill])
        skillsService.saveSkillExpirationAttributes(project.projectId, skill.skillId,
                [expirationType: ExpirationAttrs.DAILY, every: 7])

        when:
        ResponseEntity<String> response = skillsService.wsHelper.rawRequest(HttpMethod.PUT,
                "admin/projects/${project.projectId}/skills/${skill.skillId}/expiration", [expirationType: expirationType, every: 1])

        then:
        response.statusCode == HttpStatus.BAD_REQUEST
        Map error = new JsonSlurper().parseText(response.body) as Map
        error.errorCode == 'BadParam'
        error.explanation == 'Next expiration date (nextExpirationDate) was not provided.'
        error.projectId == project.projectId
        error.skillId == skill.skillId
        Map savedSettings = skillsService.getSkillExpirationAttributes(project.projectId, skill.skillId)
        savedSettings.expirationType == ExpirationAttrs.DAILY
        savedSettings.every == 7
        savedSettings.nextExpirationDate == null

        where:
        expirationType << [ExpirationAttrs.MONTHLY, ExpirationAttrs.YEARLY]
    }

    def "reject yearly interval #interval when it advances the deadline outside the supported range"() {
        Map project = createProject(1)
        Map subject = createSubject(1, 1)
        Map skill = createSkill(1, 1, 1)
        skillsService.createProjectAndSubjectAndSkills(project, subject, [skill])
        skillsService.saveSkillExpirationAttributes(project.projectId, skill.skillId,
                [expirationType: ExpirationAttrs.DAILY, every: 7])

        when:
        skillsService.saveSkillExpirationAttributes(project.projectId, skill.skillId,
                [expirationType: ExpirationAttrs.YEARLY, every: interval, nextExpirationDate: new Date() + 1])

        then:
        SkillsClientException exception = thrown()
        exception.httpStatus == HttpStatus.BAD_REQUEST
        Map error = exception.res.body
        error.errorCode == 'BadParam'
        error.explanation == 'Expiration interval (every) advances the next expiration date outside the supported range.'
        error.projectId == project.projectId
        error.skillId == skill.skillId
        Map savedSettings = skillsService.getSkillExpirationAttributes(project.projectId, skill.skillId)
        savedSettings.expirationType == ExpirationAttrs.DAILY
        savedSettings.every == 7
        savedSettings.nextExpirationDate == null

        where:
        interval << [300_000_000, Integer.MAX_VALUE]
    }

    def "reject daily interval #interval when the cutoff is outside the supported timestamp range"() {
        Map project = createProject(1)
        Map subject = createSubject(1, 1)
        Map skill = createSkill(1, 1, 1)
        skillsService.createProjectAndSubjectAndSkills(project, subject, [skill])
        skillsService.saveSkillExpirationAttributes(project.projectId, skill.skillId,
                [expirationType: ExpirationAttrs.DAILY, every: 7])

        when:
        skillsService.saveSkillExpirationAttributes(project.projectId, skill.skillId,
                [expirationType: ExpirationAttrs.DAILY, every: interval])

        then:
        SkillsClientException exception = thrown()
        exception.httpStatus == HttpStatus.BAD_REQUEST
        Map error = exception.res.body
        error.errorCode == 'BadParam'
        error.explanation == 'Expiration interval (every) places the daily cutoff outside the supported timestamp range.'
        error.projectId == project.projectId
        error.skillId == skill.skillId
        Map savedSettings = skillsService.getSkillExpirationAttributes(project.projectId, skill.skillId)
        savedSettings.expirationType == ExpirationAttrs.DAILY
        savedSettings.every == 7

        where:
        interval << [2_000_000, Integer.MAX_VALUE]
    }

    def "save never expiration without an interval or date"() {
        Map project = createProject(1)
        Map subject = createSubject(1, 1)
        Map skill = createSkill(1, 1, 1)
        skillsService.createProjectAndSubjectAndSkills(project, subject, [skill])
        skillsService.saveSkillExpirationAttributes(project.projectId, skill.skillId,
                [expirationType: ExpirationAttrs.DAILY, every: 7])

        when:
        skillsService.saveSkillExpirationAttributes(project.projectId, skill.skillId, [expirationType: ExpirationAttrs.NEVER])
        Map savedSettings = skillsService.getSkillExpirationAttributes(project.projectId, skill.skillId)

        then:
        savedSettings.expirationType == ExpirationAttrs.NEVER
        savedSettings.every == null
        savedSettings.nextExpirationDate == null
    }

    def "delete expiration attributes" () {
        def p1 = createProject(1)
        def p1subj1 = createSubject(1, 1)
        def p1Skills = createSkills(1, 1, 1, 100)
        skillsService.createProjectAndSubjectAndSkills(p1, p1subj1, p1Skills)

        LocalDateTime expirationDate = (new Date() - 1).toLocalDateTime() // yesterday
        skillsService.saveSkillExpirationAttributes(p1.projectId, p1Skills[0].skillId, [
                expirationType: ExpirationAttrs.YEARLY,
                every: 1,
                monthlyDay: expirationDate.dayOfMonth,
                nextExpirationDate: expirationDate.toDate(),
        ])


        when:

        def t1_attributes = skillsService.getSkillExpirationAttributes(p1.projectId, p1Skills[0].skillId)
        SkillAttributesDef t1_skillAttributes = skillAttributesDefRepo.findByProjectIdAndSkillIdAndType(p1.projectId, p1Skills[0].skillId, SkillAttributesDef.SkillAttributesType.AchievementExpiration.toString())

        skillsService.deleteSkillExpirationAttributes(p1.projectId, p1Skills[0].skillId)

        def t2_attributes = skillsService.getSkillExpirationAttributes(p1.projectId, p1Skills[0].skillId)
        SkillAttributesDef t2_skillAttributes = skillAttributesDefRepo.findByProjectIdAndSkillIdAndType(p1.projectId, p1Skills[0].skillId, SkillAttributesDef.SkillAttributesType.AchievementExpiration.toString())

        then:

        t1_attributes.expirationType == ExpirationAttrs.YEARLY
        t1_attributes.every == 1
        t1_attributes.monthlyDay == expirationDate.dayOfMonth.toString()
        Instant.parse(t1_attributes.nextExpirationDate) == expirationDate.toDate().toInstant()
        t1_skillAttributes

        t2_attributes.expirationType == ExpirationAttrs.NEVER
        t2_attributes.every == null
        t2_attributes.monthlyDay == null
        t2_attributes.nextExpirationDate == null
        !t2_skillAttributes
    }

    def "can only set expiration attributes for a skill"() {
        def p1 = createProject(1)
        def p1subj1 = createSubject(1, 1)
        def p1skillsGroup = SkillsFactory.createSkillsGroup(1, 1, 50)
        skillsService.createProjectAndSubjectAndSkills(p1, p1subj1, [p1skillsGroup])
        def p1Skills = createSkills(6, 1, 1, 100)
        p1Skills.each {
            skillsService.assignSkillToSkillsGroup(p1skillsGroup.skillId, it)
        }
        when:
        LocalDateTime expirationDate = (new Date() - 1).toLocalDateTime() // yesterday
        skillsService.saveSkillExpirationAttributes(p1.projectId, p1skillsGroup.skillId, [
                expirationType: ExpirationAttrs.YEARLY,
                every: 1,
                monthlyDay: expirationDate.dayOfMonth,
                nextExpirationDate: expirationDate.toDate(),
        ])

        then:
        SkillsClientException skillsClientException = thrown()
        skillsClientException.message.contains("Failed to find skillId")
    }
}
