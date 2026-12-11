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

import org.apache.commons.lang3.RandomStringUtils
import org.springframework.http.HttpStatus
import org.joda.time.DateTime
import org.joda.time.format.DateTimeFormat
import org.joda.time.format.DateTimeFormatter
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.SkillsClientException
import skills.intTests.utils.SkillsFactory
import skills.intTests.utils.SkillsService
import spock.lang.IgnoreIf

import java.time.Instant

import static skills.intTests.utils.SkillsFactory.*

class UserPointsSpecs extends DefaultIntSpec {

    String projId = SkillsFactory.defaultProjId

    List<String> sampleUserIds = ['haNson', 'haRry', 'tom', 'user4', 'user5']
    List<String> subjects
    List<List<String>> allSkillIds
    String badgeId

    Date threeDaysAgo = new Date() - 3
    Date twoDaysAgo = new Date() - 2
    Date yesterday = new Date() - 1

    String ultimateRoot = 'jh@dojo.com'
    SkillsService rootSkillsService
    List<String> usersWithTags

    def setup() {
        rootSkillsService = createService(ultimateRoot, 'aaaaaaaa')
        if (!rootSkillsService.isRoot()) {
            rootSkillsService.grantRoot()
        }
        usersWithTags = getRandomUsers(10)

        skillsService.deleteProjectIfExist(projId)

        subjects = ['testSubject1', 'testSubject2', 'testSubject3']
        allSkillIds = setupProjectWithSkills(subjects)
        badgeId = 'badge1'

        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], sampleUserIds.get(0), threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(1).get(0)], sampleUserIds.get(0), threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(1).get(0)], sampleUserIds.get(1), threeDaysAgo)

        skillsService.addBadge([projectId: projId, badgeId: badgeId, name: 'Badge 1'])
        skillsService.assignSkillToBadge([projectId: projId, badgeId: badgeId, skillId: allSkillIds.get(0).get(0)])
    }

    def 'recalculate user points after changing point value'() {

        skillsService.deleteProjectIfExist(projId)
        String subjectId = 'testSubject1'
        skillsService.createProject([projectId: projId, name: "Test Project"])
        skillsService.createSubject([projectId: projId, subjectId: subjectId, name: "Test Subject"])
        String skillId = addDependentSkills(projId, subjectId, 1, 1, 5).get(0)

        skillsService.addSkill(['projectId': projId, skillId: skillId], sampleUserIds.get(0), new Date() - 4)
        skillsService.addSkill(['projectId': projId, skillId: skillId], sampleUserIds.get(0), threeDaysAgo)

        when:
        def resultsBefore = skillsService.getProjectUsers(projId)

        // change point incrment from 35 to 10
        def res = skillsService.getSkill([projectId: projId, subjectId: subjectId, skillId: skillId])
        String originalSkillId = res.skillId
        res.pointIncrement = 10
        res.subjectId = subjectId
        skillsService.updateSkill(res, originalSkillId)

        def resultsAfter = skillsService.getProjectUsers(projId)

        then:
        resultsBefore
        resultsBefore.data.get(0).userId.equalsIgnoreCase(sampleUserIds.get(0))
        resultsBefore.data.get(0).totalPoints == 70

        resultsAfter
        resultsAfter.data.get(0).userId.equalsIgnoreCase(sampleUserIds.get(0))

        // totalPoints remains 70 for H2 (see UserPointsRepo.updateUserPointsForASkillInH2())
        resultsAfter.data.get(0).totalPoints == 20
    }

    def 'get subject users returns correct firstUpdated and lastUpdated date'() {
        def subj2_skills = skillsService.getSkillsForSubject(projId, subjects.get(1))
        def subj3_skills = skillsService.getSkillsForSubject(projId, subjects.get(2))

        skillsService.addSkill(['projectId': projId, skillId: subj2_skills[0].skillId], sampleUserIds.get(1), threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: subj2_skills[0].skillId], sampleUserIds.get(1), yesterday)
        skillsService.addSkill(['projectId': projId, skillId: subj3_skills[0].skillId], sampleUserIds.get(1), twoDaysAgo)

        when:
        def results1 = skillsService.getSubjectUsers(projId, subjects.get(0))
        def results2 = skillsService.getSubjectUsers(projId, subjects.get(1))
        def results3 = skillsService.getSubjectUsers(projId, subjects.get(2))

        then:
        results1
        results1.count == 1
        results1.data.size() == 1
        results2
        results2.count == 2
        results2.data.size() == 2

        // lastUpdated is null for H2 (see UserPointsRepo.findDistinctProjectUsersByProjectIdAndSubjectIdAndUserIdLike)
        Instant.parse(results1.data.sort { a, b -> b.lastUpdated <=> a.lastUpdated }.get(0).lastUpdated) == threeDaysAgo.toInstant()
        def result2User = results2.data.find { it -> it.userId == sampleUserIds.get(1).toLowerCase() }
        def result3User = results3.data.find { it -> it.userId == sampleUserIds.get(1).toLowerCase() }
        result2User
        result3User
        result2User.lastUpdated != result3User.lastUpdated
        Instant.parse(result2User.firstUpdated) == threeDaysAgo.toInstant()
        Instant.parse(result2User.lastUpdated) == yesterday.toInstant()
        Instant.parse(result3User.firstUpdated) == twoDaysAgo.toInstant()
        Instant.parse(result3User.lastUpdated) == twoDaysAgo.toInstant()
    }

    def 'get project users returns correct firstUpdated and lastUpdated date'() {
        def subj2_skills = skillsService.getSkillsForSubject(projId, subjects.get(1))
        def subj3_skills = skillsService.getSkillsForSubject(projId, subjects.get(2))

        skillsService.addSkill(['projectId': projId, skillId: subj2_skills[0].skillId], sampleUserIds.get(1), threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: subj2_skills[0].skillId], sampleUserIds.get(1), yesterday)
        skillsService.addSkill(['projectId': projId, skillId: subj3_skills[0].skillId], sampleUserIds.get(1), twoDaysAgo)

        when:
        def results = skillsService.getProjectUsers(projId)

        then:
        results
        results.count == 2
        results.data.size() == 2

        def result2User = results.data.find { it -> it.userId == sampleUserIds.get(1).toLowerCase() }
        Instant.parse(result2User.lastUpdated) == yesterday.toInstant()
        Instant.parse(result2User.firstUpdated) == threeDaysAgo.toInstant()
    }

    def 'get skill users returns correct firstUpdated and lastUpdated date'() {
        def subj2_skills = skillsService.getSkillsForSubject(projId, subjects.get(1))
        def subj3_skills = skillsService.getSkillsForSubject(projId, subjects.get(2))

        skillsService.addSkill(['projectId': projId, skillId: subj2_skills[0].skillId], sampleUserIds.get(1), threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: subj2_skills[0].skillId], sampleUserIds.get(1), yesterday)
        skillsService.addSkill(['projectId': projId, skillId: subj3_skills[0].skillId], sampleUserIds.get(1), twoDaysAgo)

        when:
        def results = skillsService.getSkillUsers(projId, subj2_skills[0].skillId)

        then:
        results
        results.count == 2
        results.data.size() == 2

        def result2User = results.data.find { it -> it.userId == sampleUserIds.get(1).toLowerCase() }
        Instant.parse(result2User.lastUpdated) == yesterday.toInstant()
        Instant.parse(result2User.firstUpdated) == threeDaysAgo.toInstant()
    }

    def 'get skill users returns correct firstUpdated and lastUpdated date for imported skill'() {
        def subj1_skills = skillsService.getSkillsForSubject(projId, subjects.get(0))

        def project2 = SkillsFactory.createProject(11)
        def project2_subject = SkillsFactory.createSubject(11, 1)
        def project2_skill2 = SkillsFactory.createSkill(11, 1, 2, 0, 10, 0, 100)
        skillsService.createProjectAndSubjectAndSkills(project2, project2_subject, [project2_skill2])
        createService(sampleUserIds.get(0)).initializeProjectProgress(project2.projectId)

        skillsService.exportSkillToCatalog(projId, subj1_skills[0].skillId)
        skillsService.importSkillFromCatalog(project2.projectId, project2_subject.subjectId, subj1_skills[0].projectId, subj1_skills[0].skillId)
        skillsService.finalizeSkillsImportFromCatalog(project2.projectId)

        when:
        def results = skillsService.getSkillUsers(project2.projectId, subj1_skills[0].skillId)

        then:
        results
        results.count == 1
        results.data.size() == 1

        def result2User = results.data.find { it -> it.userId == sampleUserIds.get(0).toLowerCase() }
        Instant.parse(result2User.lastUpdated) == threeDaysAgo.toInstant()
        Instant.parse(result2User.firstUpdated) == threeDaysAgo.toInstant()
    }

    def 'get badge users returns correct firstUpdated and lastUpdated date'() {
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], sampleUserIds.get(0), yesterday)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], sampleUserIds.get(1), threeDaysAgo)

        when:
        def results = skillsService.getBadgeUsers(projId, badgeId)

        then:
        results
        results.count == 2
        results.data.size() == 2

        def resultUser = results.data.find { it -> it.userId == sampleUserIds.get(0).toLowerCase() }
        Instant.parse(resultUser.lastUpdated) == yesterday.toInstant()
        Instant.parse(resultUser.firstUpdated) == threeDaysAgo.toInstant()

        def result2User = results.data.find { it -> it.userId == sampleUserIds.get(1).toLowerCase() }
        Instant.parse(result2User.lastUpdated) == threeDaysAgo.toInstant()
        Instant.parse(result2User.firstUpdated) == threeDaysAgo.toInstant()
    }

    def 'get project users when project exists'() {
        when:
        def results = skillsService.getProjectUsers(projId)

        then:
        results
        results.totalPoints == 9 * 35 * 4
        results.count == 2
        results.totalCount == 2
        results.data.size() == 2
        results.data.get(0).userId.equalsIgnoreCase(sampleUserIds.get(0))
        results.data.get(0).totalPoints == 70
        results.data.get(1).userId.equalsIgnoreCase(sampleUserIds.get(1))
        results.data.get(1).totalPoints == 35
        Instant.parse(results.data.sort { a, b -> b.lastUpdated <=> a.lastUpdated }.get(0).lastUpdated) == threeDaysAgo.toInstant()
    }

    def 'get project users with paging'() {
        when:
        def results1 = skillsService.getProjectUsers(projId, 1, 1)
        def results2 = skillsService.getProjectUsers(projId, 1, 2)

        then:
        results1
        results1.count == 2
        results1.totalCount == 2
        results1.data.size() == 1
        results1.data.get(0).userId.equalsIgnoreCase(sampleUserIds.get(0))
        results1.data.get(0).totalPoints == 70
        results2
        results2.count == 2
        results2.totalCount == 2
        results2.data.size() == 1
        results2.data.get(0).userId.equalsIgnoreCase(sampleUserIds.get(1))
        results2.data.get(0).totalPoints == 35
    }

    def 'get project users with paging and query'() {
        when:
        def results1 = skillsService.getProjectUsers(projId, 1, 1, "userId", true, "h")
        def results2 = skillsService.getProjectUsers(projId, 1, 2, "userId", true, "h")

        then:
        results1
        results1.count == 2 // result count
        results1.totalCount == 2  // total user count
        results1.data.size() == 1
        results1.data.get(0).userId.equalsIgnoreCase(sampleUserIds.get(0))
        results1.data.get(0).totalPoints == 70
        results2
        results2.count == 2
        results2.totalCount == 2
        results2.data.size() == 1
        results2.data.get(0).userId.equalsIgnoreCase(sampleUserIds.get(1))
        results2.data.get(0).totalPoints == 35
    }

    def 'get project users works appropriately with no maximum points'() {
        when:
        def result = skillsService.getProjectUsers(projId)

        then:
        result
        result.count == 2
        result.totalCount == 2  // total user count
        result.data.size() == 2
        result.data.get(0).userId.equalsIgnoreCase(sampleUserIds.get(0))
        result.data.get(0).totalPoints == 70
        result.data.get(1).userId.equalsIgnoreCase(sampleUserIds.get(1))
        result.data.get(1).totalPoints == 35
    }

    def 'get project users with paging and minimum points'() {
        when:
        def results1 = skillsService.getProjectUsers(projId, 10, 1, "userId", true, "", 0)
        def results2 = skillsService.getProjectUsers(projId, 10, 1, "userId", true, "", 5)

        then:
        results1
        results1.count == 2 // result count
        results1.totalCount == 2  // total user count
        results1.data.size() == 2
        results1.data.get(0).userId.equalsIgnoreCase(sampleUserIds.get(0))
        results1.data.get(0).totalPoints == 70
        results1.data.get(1).userId.equalsIgnoreCase(sampleUserIds.get(1))
        results1.data.get(1).totalPoints == 35
        results2
        results2.count == 1
        results2.totalCount == results2.count
        results2.data.size() == 1
        results2.data.get(0).userId.equalsIgnoreCase(sampleUserIds.get(0))
        results2.data.get(0).totalPoints == 70
    }


    def 'get project users with paging and maximum points'() {
        when:
        def results1 = skillsService.getProjectUsers(projId, 10, 1, "userId", true, "", 0, 100)
        def results2 = skillsService.getProjectUsers(projId, 10, 1, "userId", true, "", 0, 4)

        then:
        results1
        results1.count == 2 // result count
        results1.totalCount == 2  // total user count
        results1.data.size() == 2
        results1.data.get(0).userId.equalsIgnoreCase(sampleUserIds.get(0))
        results1.data.get(0).totalPoints == 70
        results1.data.get(1).userId.equalsIgnoreCase(sampleUserIds.get(1))
        results1.data.get(1).totalPoints == 35
        results2
        results2.count == 1
        results2.totalCount == results2.count
        results2.data.size() == 1
        results2.data.get(0).userId.equalsIgnoreCase(sampleUserIds.get(1))
        results2.data.get(0).totalPoints == 35
    }

    def 'get project users with paging and minimum and maximum points'() {
        when:
        def results1 = skillsService.getProjectUsers(projId, 10, 1, "userId", true, "", 0, 100)
        def results2 = skillsService.getProjectUsers(projId, 10, 1, "userId", true, "", 5, 80)

        then:
        results1
        results1.count == 2 // result count
        results1.totalCount == 2  // total user count
        results1.data.size() == 2
        results1.data.get(0).userId.equalsIgnoreCase(sampleUserIds.get(0))
        results1.data.get(0).totalPoints == 70
        results1.data.get(1).userId.equalsIgnoreCase(sampleUserIds.get(1))
        results1.data.get(1).totalPoints == 35
        results2
        results2.count == 1
        results2.totalCount == results2.count
        results2.data.size() == 1
        results2.data.get(0).userId.equalsIgnoreCase(sampleUserIds.get(0))
        results2.data.get(0).totalPoints == 70
    }

    def 'get subject users when project exists'() {
        when:
        def results1 = skillsService.getSubjectUsers(projId, subjects.get(0))
        def results2 = skillsService.getSubjectUsers(projId, subjects.get(1))
        def results3 = skillsService.getSubjectUsers(projId, subjects.get(2))

        then:
        results1
        results1.count == 1
        results1.totalCount == 1
        results1.data.size() == 1
        results1.data.get(0).userId.equalsIgnoreCase(sampleUserIds.get(0))
        results1.data.get(0).totalPoints == 35
        Instant.parse(results1.data.sort { a, b -> b.lastUpdated <=> a.lastUpdated }.get(0).lastUpdated) == threeDaysAgo.toInstant()

        results2
        results2.count == 2
        results2.totalCount == 2
        results2.data.size() == 2
        results2.data.get(0).userId.equalsIgnoreCase(sampleUserIds.get(0))
        results2.data.get(0).totalPoints == 35
        results2.data.get(1).userId.equalsIgnoreCase(sampleUserIds.get(1))
        results2.data.get(1).totalPoints == 35
        Instant.parse(results2.data.sort { a, b -> b.lastUpdated <=> a.lastUpdated }.get(0).lastUpdated) == threeDaysAgo.toInstant()

        results3
        results3.count == 0
        results3.totalCount == 0
        !results3.data
    }

    def 'get subject users with minimum points'() {
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(1).get(0)], sampleUserIds.get(2), threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(1).get(0)], sampleUserIds.get(3), threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(1).get(0)], sampleUserIds.get(4), threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(1).get(0)], sampleUserIds.get(2), twoDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(1).get(0)], sampleUserIds.get(3), twoDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(1).get(0)], sampleUserIds.get(4), twoDaysAgo)

        when:
        def results1 = skillsService.getSubjectUsers(projId, subjects.get(1), 10, 1, "userId", true, "", 0)
        def results2 = skillsService.getSubjectUsers(projId, subjects.get(1), 10, 1, "userId", true, "", 10)
        def results3 = skillsService.getSubjectUsers(projId, subjects.get(1), 10, 1, "userId", true, "", 25)

        then:
        results1
        results1.count == 5
        results1.totalCount == 5
        results1.data.size() == 5
        results1.data.get(0).userId.equalsIgnoreCase(sampleUserIds.get(0))
        results1.data.get(0).totalPoints == 35
        results1.data.get(1).userId.equalsIgnoreCase(sampleUserIds.get(1))
        results1.data.get(1).totalPoints == 35

        results2
        results2.count == 3
        results2.totalCount == results2.count
        results2.data.size() == 3
        results2.data.get(0).totalPoints == 70

        results3
        results3.count == 0
        results3.totalCount == 0
        results3.data.size() == 0
    }

    def 'get subject users with maximum points'() {
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(1).get(0)], sampleUserIds.get(2), threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(1).get(0)], sampleUserIds.get(3), threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(1).get(0)], sampleUserIds.get(4), threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(1).get(0)], sampleUserIds.get(2), twoDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(1).get(0)], sampleUserIds.get(3), twoDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(1).get(0)], sampleUserIds.get(4), twoDaysAgo)

        when:
        def results1 = skillsService.getSubjectUsers(projId, subjects.get(1), 10, 1, "userId", true, "", 0, 100)
        def results2 = skillsService.getSubjectUsers(projId, subjects.get(1), 10, 1, "userId", true, "", 0, 10)
        def results3 = skillsService.getSubjectUsers(projId, subjects.get(1), 10, 1, "userId", true, "", 0, 5)

        then:
        results1
        results1.count == 5
        results1.totalCount == 5
        results1.data.size() == 5
        results1.data.get(0).userId.equalsIgnoreCase(sampleUserIds.get(0))
        results1.data.get(0).totalPoints == 35
        results1.data.get(1).userId.equalsIgnoreCase(sampleUserIds.get(1))
        results1.data.get(1).totalPoints == 35

        results2
        results2.count == 2
        results2.totalCount == results2.count
        results2.data.size() == 2
        results2.data.get(0).totalPoints == 35

        results3
        results3.count == 0
        results3.totalCount == 0
        results3.data.size() == 0
    }

    def 'get subject users with minimum and maximum points'() {
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(1).get(0)], sampleUserIds.get(2), threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(1).get(0)], sampleUserIds.get(3), threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(1).get(0)], sampleUserIds.get(4), threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(1).get(0)], sampleUserIds.get(2), twoDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(1).get(0)], sampleUserIds.get(3), twoDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(1).get(0)], sampleUserIds.get(4), twoDaysAgo)

        when:
        def results1 = skillsService.getSubjectUsers(projId, subjects.get(1), 10, 1, "userId", true, "", 0, 100)
        def results2 = skillsService.getSubjectUsers(projId, subjects.get(1), 10, 1, "userId", true, "", 5, 10)
        def results3 = skillsService.getSubjectUsers(projId, subjects.get(1), 10, 1, "userId", true, "", 10, 15)

        then:
        results1
        results1.count == 5
        results1.totalCount == 5
        results1.data.size() == 5
        results1.data.get(0).userId.equalsIgnoreCase(sampleUserIds.get(0))
        results1.data.get(0).totalPoints == 35
        results1.data.get(1).userId.equalsIgnoreCase(sampleUserIds.get(1))
        results1.data.get(1).totalPoints == 35

        results2
        results2.count == 2
        results2.totalCount == results2.count
        results2.data.size() == 2
        results2.data.get(0).totalPoints == 35

        results3
        results3.count == 0
        results3.totalCount == 0
        results3.data.size() == 0
    }

    def 'get skill users when project exists'() {
        when:
        def results1 = skillsService.getSkillUsers(projId, allSkillIds.get(0).get(0))
        def results2 = skillsService.getSkillUsers(projId, allSkillIds.get(1).get(0))
        def results3 = skillsService.getSkillUsers(projId, allSkillIds.get(1).get(1))

        then:
        results1
        results1.count == 1
        results1.totalCount == 1
        results1.data.size() == 1
        results1.data.get(0).userId.equalsIgnoreCase(sampleUserIds.get(0))
        results1.data.get(0).totalPoints == 35
        Instant.parse(results2.data.sort { a, b -> b.lastUpdated <=> a.lastUpdated }.get(0).lastUpdated) == threeDaysAgo.toInstant()

        results2
        results2.count == 2
        results2.totalCount == 2
        results2.data.size() == 2
        results2.data.get(0).userId.equalsIgnoreCase(sampleUserIds.get(0))
        results2.data.get(0).totalPoints == 35
        results2.data.get(1).userId.equalsIgnoreCase(sampleUserIds.get(1))
        results2.data.get(1).totalPoints == 35
        Instant.parse(results2.data.sort { a, b -> b.lastUpdated <=> a.lastUpdated }.get(0).lastUpdated) == threeDaysAgo.toInstant()

        results3
        results3.count == 0
        results3.totalCount == 0
        !results3.data
    }

    def 'get skill users with paging when project exists'() {
        when:
        def results1 = skillsService.getSkillUsers(projId, allSkillIds.get(0).get(0), 1, 1, "userId", true, "h")
        def results2 = skillsService.getSkillUsers(projId, allSkillIds.get(1).get(0), 1, 1, "userId", true, "h")
        def results3 = skillsService.getSkillUsers(projId, allSkillIds.get(1).get(1), 1, 1, "userId", true, "h")

        then:
        results1
        results1.count == 1
        results1.totalCount == 1
        results1.data.size() == 1
        results1.data.get(0).userId.equalsIgnoreCase(sampleUserIds.get(0))
        results1.data.get(0).totalPoints == 35

        results2
        results2.count == 2
        results2.totalCount == 2
        results2.data.size() == 1
        results2.data.get(0).userId.equalsIgnoreCase(sampleUserIds.get(0))
        results2.data.get(0).totalPoints == 35

        results3
        results3.count == 0
        results3.totalCount == 0
        !results3.data
    }

    def 'get skill users with minimum points'() {
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], sampleUserIds.get(2), threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], sampleUserIds.get(3), threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], sampleUserIds.get(4), threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], sampleUserIds.get(2), twoDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], sampleUserIds.get(3), twoDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], sampleUserIds.get(4), twoDaysAgo)

        when:
        def results1 = skillsService.getSkillUsers(projId, allSkillIds.get(0).get(0), 10, 1, "userId", true, "", 0)
        def results2 = skillsService.getSkillUsers(projId, allSkillIds.get(0).get(0), 10, 1, "userId", true, "", 45)
        def results3 = skillsService.getSkillUsers(projId, allSkillIds.get(0).get(0), 10, 1, "userId", true, "", 80)

        then:
        results1
        results1.count == 4
        results1.totalCount == 4
        results1.data.size() == 4
        results1.data.get(0).userId.equalsIgnoreCase(sampleUserIds.get(0))
        results1.data.get(0).totalPoints == 35

        results2
        results2.count == 3
        results2.totalCount == results2.count

        results3
        results3.count == 0
        results3.totalCount == 0
    }


    def 'get skill users with maximum points'() {
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], sampleUserIds.get(2), threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], sampleUserIds.get(3), threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], sampleUserIds.get(4), threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], sampleUserIds.get(2), twoDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], sampleUserIds.get(3), twoDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], sampleUserIds.get(4), twoDaysAgo)

        when:
        def results1 = skillsService.getSkillUsers(projId, allSkillIds.get(0).get(0), 10, 1, "userId", true, "", 0, 100)
        def results2 = skillsService.getSkillUsers(projId, allSkillIds.get(0).get(0), 10, 1, "userId", true, "", 0, 40)
        def results3 = skillsService.getSkillUsers(projId, allSkillIds.get(0).get(0), 10, 1, "userId", true, "", 0, 10)

        then:
        results1
        results1.count == 4
        results1.totalCount == 4
        results1.data.size() == 4
        results1.data.get(0).userId.equalsIgnoreCase(sampleUserIds.get(0))
        results1.data.get(0).totalPoints == 35

        results2
        results2.count == 1
        results2.totalCount == results2.count

        results3
        results3.count == 0
        results3.totalCount == 0
    }

    def 'get skill users with minimum and maximum points'() {
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], sampleUserIds.get(2), threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], sampleUserIds.get(3), threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], sampleUserIds.get(4), threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], sampleUserIds.get(2), twoDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], sampleUserIds.get(3), twoDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], sampleUserIds.get(4), twoDaysAgo)

        when:
        def results1 = skillsService.getSkillUsers(projId, allSkillIds.get(0).get(0), 10, 1, "userId", true, "", 0, 100)
        def results2 = skillsService.getSkillUsers(projId, allSkillIds.get(0).get(0), 10, 1, "userId", true, "", 5, 51)
        def results3 = skillsService.getSkillUsers(projId, allSkillIds.get(0).get(0), 10, 1, "userId", true, "", 5, 26)
        def results4 = skillsService.getSkillUsers(projId, allSkillIds.get(0).get(0), 10, 1, "userId", true, "", 30, 35)

        then:
        results1
        results1.count == 4
        results1.totalCount == 4
        results1.data.size() == 4
        results1.data.get(0).userId.equalsIgnoreCase(sampleUserIds.get(0))
        results1.data.get(0).totalPoints == 35

        results2
        results2.count == 4
        results2.totalCount == 4

        results3
        results3.count == 1
        results3.totalCount == 1

        results4
        results4.count == 0
        results4.totalCount == 0
    }

    def 'can not get skills with negative points'() {
        when:
        skillsService.getSkillUsers(projId, allSkillIds.get(0).get(0), 10, 1, "userId", true, "", -100)

        then:
        SkillsClientException e = thrown(SkillsClientException)
        e.getResBody().contains("Minimum Points is less than 0")
    }

    def 'get badge users when project exists'() {
        when:
        def results1 = skillsService.getBadgeUsers(projId, badgeId)

        then:
        results1
        results1.count == 1
        results1.totalCount == 1
        results1.data.size() == 1
        results1.data.get(0).userId.equalsIgnoreCase(sampleUserIds.get(0))
        results1.data.get(0).totalPoints == 35
        results1.totalPoints == 35 * 4
    }

    def "user updated date is updated when a skill is achieved"() {

        //testSubject1, testSubject2
        final uid = sampleUserIds.get(0).toLowerCase()

        when:
        def users = skillsService.getProjectUsers(projId, 100).data

        def userBeforeSkillAdd = users.find { it.userId.equalsIgnoreCase(uid) }
        DateTimeFormatter formatter = DateTimeFormat.forPattern("yyyy-MM-dd'T'HH:mm:ss.SSSZ")

        def res = skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(1)], uid, new DateTime().toDate())
        assert res.body.skillApplied

        def users2 = skillsService.getProjectUsers(projId, 100).data

        def userAfterSkillAdd = users2.find { it.userId.equalsIgnoreCase(uid) }


        then:
        formatter.parseDateTime(userBeforeSkillAdd.lastUpdated).isBefore(formatter.parseDateTime(userAfterSkillAdd.lastUpdated))

    }

    @IgnoreIf({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "filter users by name"() {

        SkillsService createAcctService = createService()
        createAcctService.createUser([firstName: "John", lastName: "Doe", email: "jdoe@email.foo", password: "password"])
        createAcctService.createUser([firstName: "Jane", lastName: "Doe", email: "jadoe@email.foo", password: "password"])
        createAcctService.createUser([firstName: "Foo", lastName: "Bar", email: "fbar@email.foo", password: "password"])

        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], "jdoe@email.foo", threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], "jadoe@email.foo", threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], "fbar@email.foo", threeDaysAgo)

        when:

        def control = skillsService.getProjectUsers(projId)
        def result1 = skillsService.getProjectUsers(projId, 10, 1, "userId", true, "Jane")
        def result2 = skillsService.getProjectUsers(projId, 10, 1, "userId", true, "jadoe")
        def result3 = skillsService.getProjectUsers(projId, 10, 1, "userId", true, "Doe")

        then:

        control.data.size() == 5

        result1.data.size() == 1
        result1.data.find { it.userId.equalsIgnoreCase('jadoe@email.foo') }

        result2.data.size() == 1
        result2.data.find { it.userId.equalsIgnoreCase('jadoe@email.foo') }

        result3.data.size() == 2
        result3.data.find { it.userId.equalsIgnoreCase('jadoe@email.foo') }
        result3.data.find { it.userId.equalsIgnoreCase('jdoe@email.foo') }
    }

    @IgnoreIf({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "sort users"() {
        SkillsService createAcctService = createService()
        createAcctService.createUser([firstName: "John", lastName: "Doe", email: "jdoe@email.foo", password: "password"])
        createAcctService.createUser([firstName: "Jane", lastName: "Doe", email: "jadoe@email.foo", password: "password"])
        createAcctService.createUser([firstName: "Foo", lastName: "Bar", email: "fbar@email.foo", password: "password"])

        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], "jdoe@email.foo", threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], "jadoe@email.foo", threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], "fbar@email.foo", threeDaysAgo)

        when:
        def allUsers = skillsService.getProjectUsers(projId)
        def fooUsers = skillsService.getProjectUsers(projId, 10, 1, "userId", true, "foo")
        def fooUsersDesc = skillsService.getProjectUsers(projId, 10, 1, "userId", false, "foo")
        def fooUsersSortByFirstName = skillsService.getProjectUsers(projId, 10, 1, "firstName", true, "foo")
        def fooUsersSortByLastName = skillsService.getProjectUsers(projId, 10, 1, "lastName", true, "foo")

        then:
        allUsers.data.size() == 5
        allUsers.data[0].userId.equalsIgnoreCase('fbar@email.foo')
        allUsers.data[1].userId.equalsIgnoreCase('hanson')
        allUsers.data[2].userId.equalsIgnoreCase('harry')
        allUsers.data[3].userId.equalsIgnoreCase('jadoe@email.foo')
        allUsers.data[4].userId.equalsIgnoreCase('jdoe@email.foo')

        fooUsers.data.size() == 3
        fooUsers.data[0].userId.equalsIgnoreCase('fbar@email.foo')
        fooUsers.data[1].userId.equalsIgnoreCase('jadoe@email.foo')
        fooUsers.data[2].userId.equalsIgnoreCase('jdoe@email.foo')

        fooUsersDesc.data.size() == 3
        fooUsersDesc.data[2].userId.equalsIgnoreCase('fbar@email.foo')
        fooUsersDesc.data[1].userId.equalsIgnoreCase('jadoe@email.foo')
        fooUsersDesc.data[0].userId.equalsIgnoreCase('jdoe@email.foo')

        fooUsersSortByFirstName.data.size() == 3
        fooUsersSortByFirstName.data[0].userId.equalsIgnoreCase('fbar@email.foo')
        fooUsersSortByFirstName.data[1].userId.equalsIgnoreCase('jadoe@email.foo')
        fooUsersSortByFirstName.data[2].userId.equalsIgnoreCase('jdoe@email.foo')

        fooUsersSortByLastName.data.size() == 3
        fooUsersSortByLastName.data[0].lastName == 'Bar'
        fooUsersSortByLastName.data[1].lastName == 'Doe'
        fooUsersSortByLastName.data[2].lastName == 'Doe'
    }

    @IgnoreIf({ env["SPRING_PROFILES_ACTIVE"] == "pki" })
    def "user paging"() {
        SkillsService createAcctService = createService()
        createAcctService.createUser([firstName: "Aaa", lastName: "Aaa", email: "aaa@email.foo", password: "password"])
        createAcctService.createUser([firstName: "Bbb", lastName: "Bbb", email: "bbb@email.foo", password: "password"])
        createAcctService.createUser([firstName: "Ccc", lastName: "Ccc", email: "ccc@email.foo", password: "password"])
        createAcctService.createUser([firstName: "Ddd", lastName: "Ddd", email: "ddd@email.foo", password: "password"])
        createAcctService.createUser([firstName: "Eee", lastName: "Eee", email: "eee@email.foo", password: "password"])
        createAcctService.createUser([firstName: "Fff", lastName: "Fff", email: "fff@email.foo", password: "password"])
        createAcctService.createUser([firstName: "Ggg", lastName: "Ggg", email: "ggg@email.foo", password: "password"])
        createAcctService.createUser([firstName: "Hhh", lastName: "Hhh", email: "hhh@email.foo", password: "password"])

        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], "aaa@email.foo", threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], "bbb@email.foo", threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], "ccc@email.foo", threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], "ddd@email.foo", threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], "eee@email.foo", threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], "fff@email.foo", threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], "ggg@email.foo", threeDaysAgo)
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], "hhh@email.foo", threeDaysAgo)

        when:
        def firstPage = skillsService.getProjectUsers(projId, 5, 1, "userId", true, "foo")
        def secondPage = skillsService.getProjectUsers(projId, 5, 2, "userId", true, "foo")

        then:
        firstPage.data.size() == 5
        firstPage.data[0].userId.equalsIgnoreCase('aaa@email.foo')
        firstPage.data[1].userId.equalsIgnoreCase('bbb@email.foo')
        firstPage.data[2].userId.equalsIgnoreCase('ccc@email.foo')
        firstPage.data[3].userId.equalsIgnoreCase('ddd@email.foo')
        firstPage.data[4].userId.equalsIgnoreCase('eee@email.foo')

        secondPage.data.size() == 3
        secondPage.data[0].userId.equalsIgnoreCase('fff@email.foo')
        secondPage.data[1].userId.equalsIgnoreCase('ggg@email.foo')
        secondPage.data[2].userId.equalsIgnoreCase('hhh@email.foo')
    }


    private List<List<String>> setupProjectWithSkills(List<String> subjects = ['testSubject1', 'testSubject2'], String projectId = projId, name = "Test Project") {
        List<List<String>> skillIds = []
        skillsService.createProject([projectId: projectId, name: name])
        subjects.eachWithIndex { String subject, int index ->
            skillsService.createSubject([projectId: projectId, subjectId: subject, name: "Test Subject $index".toString()])
            skillIds << addDependentSkills(projectId, subject, 3, 1, 4)
        }
        return skillIds
    }

    private List<String> addDependentSkills(String projectId, String subject, int dependencyLevels = 1, int skillsAtEachLevel = 1, int numPerformToCompletion = 1) {
        List<String> parentSkillIds = []
        List<String> allSkillIds = []

        for (int i = 0; i < dependencyLevels; i++) {
            parentSkillIds = addSkillsForSubject(projectId, subject, skillsAtEachLevel, parentSkillIds, numPerformToCompletion)
            allSkillIds.addAll(parentSkillIds)
        }
        return allSkillIds
    }

    private List<String> addSkillsForSubject(String projectId, String subject, int numSkills = 1, List<String> dependentSkillIds = Collections.emptyList(), int numPerformToCompletion = 1) {
        List<String> skillIds = []
        for (int i = 0; i < numSkills; i++) {
            String skillId = 'skill' + RandomStringUtils.randomAlphabetic(5)
            skillsService.createSkill(
                    [
                            projectId             : projectId,
                            subjectId             : subject,
                            skillId               : skillId,
                            name                  : 'Test Skill ' + RandomStringUtils.randomAlphabetic(8),
                            pointIncrement        : 35,
                            numPerformToCompletion: numPerformToCompletion,
                            pointIncrementInterval: 8 * 60, numMaxOccurrencesIncrementInterval: 1,
                            dependenctSkillsIds   : dependentSkillIds
                    ]
            )
            skillIds << skillId
        }
        return skillIds
    }


    def 'get project users respects project id for lastUpdatedDate'() {
        when:
        // setup a second project
        String projId2 = 'proj2'
        skillsService.deleteProjectIfExist(projId2)

        List<List<String>> proj2SkillIds = setupProjectWithSkills(['testSubject1', 'testSubject2', 'testSubject3'], projId2, 'Test Project 2')

        def results = skillsService.getProjectUsers(projId)
        String mostRecentDate1 = results.data.sort { a, b -> b.lastUpdated <=> a.lastUpdated }.get(0).lastUpdated

        // report a skill for project2
        skillsService.addSkill(['projectId': projId2, skillId: proj2SkillIds.get(0).get(0)], sampleUserIds.get(0), new Date())

        // results two show not be affected
        def results2 = skillsService.getProjectUsers(projId)
        String mostRecentDate2 = results2.data.sort { a, b -> b.lastUpdated <=> a.lastUpdated }.get(0).lastUpdated

        // now report another skill for project1
        skillsService.addSkill(['projectId': projId, skillId: allSkillIds.get(0).get(0)], sampleUserIds.get(2), new Date())
        def results3 = skillsService.getProjectUsers(projId)
        String mostRecentDate3 = results3.data.sort { a, b -> b.lastUpdated <=> a.lastUpdated }.get(0).lastUpdated

        then:
        results
        results.count == 2
        results.totalCount == 2
        results.data.size() == 2

        results2.count == 2
        results2.totalCount == 2
        results2.data.size() == 2

        results3.count == 3
        results3.totalCount == 3
        results3.data.size() == 3

        mostRecentDate1 == mostRecentDate2
        mostRecentDate3 > mostRecentDate2
    }

    def 'skill users total points should not be a multiple of the actual total'() {
        def project = SkillsFactory.createProject(99)
        def subject = createSubject(99)
        def skill1 = createSkill(99, 1, 1, 0, 10, 0, 10)
        def skill2 = createSkill(99, 1, 2, 0, 10, 0, 20)

        skillsService.createProject(project)
        skillsService.createSubject(subject)
        skillsService.createSkill(skill1)
        skillsService.createSkill(skill2)

        when:
        def user = getRandomUsers(1)[0]
        skillsService.addSkill(skill1, user, new Date().minus(5))

        def skillUsersOneOccurence = skillsService.getSkillUsers(project.projectId, skill1.skillId)
        skillsService.addSkill(skill1, user, new Date().minus(3))
        def skillUsersTwoOccurrences = skillsService.getSkillUsers(project.projectId, skill1.skillId)
        skillsService.addSkill(skill1, user, new Date().minus(1))
        def skillUsersThreeOccurrences = skillsService.getSkillUsers(project.projectId, skill1.skillId)

        then:
        skillUsersOneOccurence.data[0].userId == user
        skillUsersOneOccurence.data[0].totalPoints == 10
        skillUsersTwoOccurrences.data[0].userId == user
        skillUsersTwoOccurrences.data[0].totalPoints == 20
        skillUsersThreeOccurrences.data[0].userId == user
        skillUsersThreeOccurrences.data[0].totalPoints == 30
    }

    def 'subject users total points should not be a multiple of the actual total'() {
        def project = SkillsFactory.createProject(99)
        def subject = createSubject(99)
        def skill1 = createSkill(99, 1, 1, 0, 10, 0, 10)
        def skill2 = createSkill(99, 1, 2, 0, 10, 0, 20)

        skillsService.createProject(project)
        skillsService.createSubject(subject)
        skillsService.createSkill(skill1)
        skillsService.createSkill(skill2)

        when:
        def user = getRandomUsers(1)[0]
        skillsService.addSkill(skill1, user, new Date().minus(5))

        def subjectUsersOneOccurrence = skillsService.getSubjectUsers(project.projectId, subject.subjectId)
        skillsService.addSkill(skill1, user, new Date().minus(3))
        def subjectUsersTwoOccurrences = skillsService.getSubjectUsers(project.projectId, subject.subjectId)
        skillsService.addSkill(skill1, user, new Date().minus(1))
        def subjectUsersThreeOccurrences = skillsService.getSubjectUsers(project.projectId, subject.subjectId)

        then:
        subjectUsersOneOccurrence.data[0].userId == user
        subjectUsersOneOccurrence.data[0].totalPoints == 10
        subjectUsersTwoOccurrences.data[0].userId == user
        subjectUsersTwoOccurrences.data[0].totalPoints == 20
        subjectUsersThreeOccurrences.data[0].userId == user
        subjectUsersThreeOccurrences.data[0].totalPoints == 30
    }

    def 'get project users levels'() {
        def p2 = createProject(2)
        def p2subj1 = createSubject(2, 1)
        def skill1 = createSkill(2, 1, 1, 0, 10, 512, 10,)
        skillsService.createProjectAndSubjectAndSkills(p2, p2subj1, [skill1])

        def p2subj2 = createSubject(2, 2)
        def skill2 = createSkill(2, 2, 2, 0, 10, 512, 10,)
        skillsService.createSubject(p2subj2)
        skillsService.createSkill(skill2)

        List<String> users = getRandomUsers(6)
        skillsService.addSkill(skill1, users[0])

        // overall level 1
        skillsService.addSkill(skill1, users[1], new Date() - 1)
        skillsService.addSkill(skill2, users[1])
        skillsService.addSkill(skill1, users[2], new Date() - 1)
        skillsService.addSkill(skill2, users[2])

        // overall level 2
        (5..1).each {
            skillsService.addSkill(skill1, users[3], new Date() - it)
        }

        // overall level 4
        (4..1).each {
            skillsService.addSkill(skill1, users[4], new Date() - it)
            skillsService.addSkill(skill1, users[5], new Date() - it)
        }
        (10..1).each {
            skillsService.addSkill(skill2, users[4], new Date() - it)
            skillsService.addSkill(skill2, users[5], new Date() - it)
        }

        when:
        def projRes = skillsService.getProjectUsers(p2.projectId)
        def subjRes = skillsService.getSubjectUsers(p2.projectId, p2subj1.subjectId)
        def subj2Res = skillsService.getSubjectUsers(p2.projectId, p2subj2.subjectId)

        then:
        projRes.count == 6
        projRes.totalCount == 6
        def data = users.collect { String usr -> projRes.data.find { it.userId == usr } }
        data.userMaxLevel == [0, 1, 1, 2, 4, 4]

        subjRes.count == 6
        subjRes.totalCount == 6
        def data1 = users.collect { String usr -> subjRes.data.find { it.userId == usr } }
        data1.userMaxLevel == [1, 1, 1, 3, 2, 2]

        subj2Res.count == 4
        subj2Res.totalCount == 4
        def data2 = users.collect { String usr -> subj2Res.data.find { it.userId == usr } }
        data2.userMaxLevel == [1, 1, 5, 5]
        data2.userId == [users[1], users[2], users[4], users[5]]
    }

    def 'get project users user tags'() {
        def p2 = createProject(2)
        def p2subj1 = createSubject(2, 1)
        def skill1 = createSkill(2, 1, 1, 0, 10, 512, 10,)
        skillsService.createProjectAndSubjectAndSkills(p2, p2subj1, [skill1])

        def p2subj2 = createSubject(2, 2)
        def skill2 = createSkill(2, 2, 2, 0, 10, 512, 10,)
        skillsService.createSubject(p2subj2)
        skillsService.createSkill(skill2)

        def p2Badge1 = createBadge(2, 1)
        skillsService.addBadge(p2Badge1)
        skillsService.assignSkillToBadge([projectId: p2Badge1.projectId, badgeId: p2Badge1.badgeId, skillId: skill2.skillId])

        List<String> users = usersWithTags
        skillsService.addSkill(skill1, users[0])

        // overall level 1
        skillsService.addSkill(skill1, users[1], new Date() - 1)
        skillsService.addSkill(skill2, users[1])
        skillsService.addSkill(skill1, users[2], new Date() - 1)
        skillsService.addSkill(skill2, users[2])

        // overall level 2
        (5..1).each {
            skillsService.addSkill(skill1, users[3], new Date() - it)
        }

        // overall level 4
        (4..1).each {
            skillsService.addSkill(skill1, users[4], new Date() - it)
            skillsService.addSkill(skill1, users[5], new Date() - it)
        }
        (10..1).each {
            skillsService.addSkill(skill2, users[4], new Date() - it)
            skillsService.addSkill(skill2, users[5], new Date() - it)
        }

        usersWithTags[0..5].eachWithIndex { userId, idx ->
            String tagValue = "tag${idx}"
            rootSkillsService.saveUserTag(userId, "dutyOrganization", [tagValue]);
        }

        when:
        def projRes = skillsService.getProjectUsers(p2.projectId)
        def subjRes = skillsService.getSubjectUsers(p2.projectId, p2subj1.subjectId)
        def subj2Res = skillsService.getSubjectUsers(p2.projectId, p2subj2.subjectId)
        def badgeRes = skillsService.getBadgeUsers(p2.projectId, p2Badge1.badgeId)
        def skillRes = skillsService.getSkillUsers(p2.projectId, skill2.skillId)

        then:
        projRes.count == 6
        projRes.totalCount == 6
        def data = users.collect { String usr -> projRes.data.find { it.userId == usr } }
        data.userTag == ['tag0', 'tag1', 'tag2', 'tag3', 'tag4', 'tag5']

        subjRes.count == 6
        subjRes.totalCount == 6
        def data1 = users.collect { String usr -> subjRes.data.find { it.userId == usr } }
        data1.userTag == ['tag0', 'tag1', 'tag2', 'tag3', 'tag4', 'tag5']

        subj2Res.count == 4
        subj2Res.totalCount == 4
        def data2 = users.collect { String usr -> subj2Res.data.find { it.userId == usr } }
        data2.userTag == ['tag1', 'tag2', 'tag4', 'tag5']

        badgeRes.count == 4
        badgeRes.totalCount == 4
        def data3 = users.collect { String usr -> badgeRes.data.find { it.userId == usr } }
        data3.userTag == ['tag1', 'tag2', 'tag4', 'tag5']

        skillRes.count == 4
        skillRes.totalCount == 4
        def data4 = users.collect { String usr -> skillRes.data.find { it.userId == usr } }
        data4.userTag == ['tag1', 'tag2', 'tag4', 'tag5']
    }

    def 'get project users filter by user tag'() {
        def p2 = createProject(2)
        def p2subj1 = createSubject(2, 1)
        def skill1 = createSkill(2, 1, 1, 0, 10, 512, 10,)
        skillsService.createProjectAndSubjectAndSkills(p2, p2subj1, [skill1])

        def p2subj2 = createSubject(2, 2)
        def skill2 = createSkill(2, 2, 2, 0, 10, 512, 10,)
        skillsService.createSubject(p2subj2)
        skillsService.createSkill(skill2)

        def p2Badge1 = createBadge(2, 1)
        skillsService.addBadge(p2Badge1)
        skillsService.assignSkillToBadge([projectId: p2Badge1.projectId, badgeId: p2Badge1.badgeId, skillId: skill2.skillId])

        List<String> users = usersWithTags
        skillsService.addSkill(skill1, users[0])

        // overall level 1
        skillsService.addSkill(skill1, users[1], new Date() - 1)
        skillsService.addSkill(skill2, users[1])
        skillsService.addSkill(skill1, users[2], new Date() - 1)
        skillsService.addSkill(skill2, users[2])

        // overall level 2
        (5..1).each {
            skillsService.addSkill(skill1, users[3], new Date() - it)
        }

        // overall level 4
        (4..1).each {
            skillsService.addSkill(skill1, users[4], new Date() - it)
            skillsService.addSkill(skill1, users[5], new Date() - it)
        }
        (10..1).each {
            skillsService.addSkill(skill2, users[4], new Date() - it)
            skillsService.addSkill(skill2, users[5], new Date() - it)
        }

        usersWithTags[0..5].eachWithIndex { userId, idx ->
            String tagValue = "tag${idx}"
            rootSkillsService.saveUserTag(userId, "dutyOrganization", [tagValue]);
        }

        when:
        def projRes = skillsService.getProjectUsers(p2.projectId)
        def subjRes = skillsService.getSubjectUsers(p2.projectId, p2subj1.subjectId)
        def subj2Res = skillsService.getSubjectUsers(p2.projectId, p2subj2.subjectId)
        def badgeRes = skillsService.getBadgeUsers(p2.projectId, p2Badge1.badgeId)
        def skillRes = skillsService.getSkillUsers(p2.projectId, skill2.skillId)

        def projResFiltered = skillsService.getProjectUsers(p2.projectId, 10, 1, 'userId', true, '', 0, 100, 'tag2')
        def subjResFiltered = skillsService.getSubjectUsers(p2.projectId, p2subj1.subjectId, 10, 1, 'userId', true, '', 0, 100, 'tag2')
        def subj2ResFiltered = skillsService.getSubjectUsers(p2.projectId, p2subj2.subjectId, 10, 1, 'userId', true, '', 0, 100, 'tag2')
        def badgeResFiltered = skillsService.getBadgeUsers(p2.projectId, p2Badge1.badgeId, 10, 1, 'userId', true, '', 0, 100, 'tag2')
        def skillResFiltered = skillsService.getSkillUsers(p2.projectId, skill2.skillId, 10, 1, 'userId', true, '', 0, 100, 'tag2')

        then:
        projRes.count == 6
        projRes.totalCount == 6
        def data = users.collect { String usr -> projRes.data.find { it.userId == usr } }
        data.userTag == ['tag0', 'tag1', 'tag2', 'tag3', 'tag4', 'tag5']

        subjRes.count == 6
        subjRes.totalCount == 6
        def data1 = users.collect { String usr -> subjRes.data.find { it.userId == usr } }
        data1.userTag == ['tag0', 'tag1', 'tag2', 'tag3', 'tag4', 'tag5']

        subj2Res.count == 4
        subj2Res.totalCount == 4
        def data2 = users.collect { String usr -> subj2Res.data.find { it.userId == usr } }
        data2.userTag == ['tag1', 'tag2', 'tag4', 'tag5']

        badgeRes.count == 4
        badgeRes.totalCount == 4
        def data3 = users.collect { String usr -> badgeRes.data.find { it.userId == usr } }
        data3.userTag == ['tag1', 'tag2', 'tag4', 'tag5']

        skillRes.count == 4
        skillRes.totalCount == 4
        def data4 = users.collect { String usr -> skillRes.data.find { it.userId == usr } }
        data4.userTag == ['tag1', 'tag2', 'tag4', 'tag5']

        // now check filtered results
        projResFiltered.count == 1
        projResFiltered.totalCount == 1
        def dataFiltered = users.collect { String usr -> projResFiltered.data.find { it.userId == usr } }
        dataFiltered.userTag == ['tag2']

        subjResFiltered.count == 1
        subjResFiltered.totalCount == 1
        def data1Filtered = users.collect { String usr -> subjResFiltered.data.find { it.userId == usr } }
        data1Filtered.userTag == ['tag2']

        subj2ResFiltered.count == 1
        subj2ResFiltered.totalCount == 1
        def data2Filtered = users.collect { String usr -> subj2ResFiltered.data.find { it.userId == usr } }
        data2Filtered.userTag == ['tag2']

        badgeResFiltered.count == 1
        badgeResFiltered.totalCount == 1
        def data3Filtered = users.collect { String usr -> badgeResFiltered.data.find { it.userId == usr } }
        data3Filtered.userTag == ['tag2']

        skillResFiltered.count == 1
        skillResFiltered.totalCount == 1
        def data4Filtered = users.collect { String usr -> skillResFiltered.data.find { it.userId == usr } }
        data4Filtered.userTag == ['tag2']
    }

    def 'user project points maximum filter is exclusive'() {
        skillsService.deleteProjectIfExist(projId)
        def proj = createProject()
        def subject = createSubject()
        List<Map> skills = createSkills(4, 1, 1, 100)
        def proj2 = createProject(2)
        def subject2 = createSubject(2, 2)
        List<Map> skills2 = createSkills(4, 2, 2, 100)

        skillsService.createProject(proj)
        skillsService.createSubject(subject)
        skillsService.createSkills(skills)
        skillsService.createProject(proj2)
        skillsService.createSubject(subject2)
        skillsService.createSkills(skills2)

        def users = getRandomUsers(9)
        skillsService.addSkill(skills[0], users[0], new Date())
        skillsService.addSkill(skills[1], users[0], new Date())
        skillsService.addSkill(skills[2], users[0], new Date())
        skillsService.addSkill(skills[3], users[0], new Date())

        skillsService.addSkill(skills[0], users[1], new Date())
        skillsService.addSkill(skills[1], users[1], new Date())
        skillsService.addSkill(skills[2], users[1], new Date())

        skillsService.addSkill(skills[0], users[2], new Date())
        skillsService.addSkill(skills[1], users[2], new Date())

        skillsService.addSkill(skills[0], users[3], new Date())
        skillsService.addSkill(skills[0], users[4], new Date())
        skillsService.addSkill(skills[0], users[6], new Date())
        skillsService.addSkill(skills[0], users[7], new Date())
        skillsService.addSkill(skills[0], users[8], new Date())

        skillsService.addSkill(skills2[0], users[3], new Date())
        skillsService.addSkill(skills2[1], users[3], new Date())
        skillsService.addSkill(skills2[2], users[3], new Date())
        skillsService.addSkill(skills2[3], users[3], new Date())

        skillsService.addSkill(skills2[0], users[2], new Date())
        skillsService.addSkill(skills2[1], users[2], new Date())
        skillsService.addSkill(skills2[2], users[2], new Date())

        skillsService.addSkill(skills2[0], users[1], new Date())
        skillsService.addSkill(skills2[1], users[1], new Date())

        skillsService.addSkill(skills2[0], users[0], new Date())
        skillsService.addSkill(skills2[0], users[5], new Date())

        when:
        def projFull = skillsService.getProjectUsers(projId, 10, 1, "userId", true, "", 0, 100)
        def proj76 = skillsService.getProjectUsers(projId, 10, 1, "userId", true, "", 0, 76)
        def proj75 = skillsService.getProjectUsers(projId, 10, 1, "userId", true, "", 0, 75)
        def proj50 = skillsService.getProjectUsers(projId, 10, 1, "userId", true, "", 0, 50)
        def proj25 = skillsService.getProjectUsers(projId, 10, 1, "userId", true, "", 0, 25)
        def proj2_Full = skillsService.getProjectUsers(proj2.projectId, 10, 1, "userId", true, "", 0, 100)
        def proj2_76 = skillsService.getProjectUsers(proj2.projectId, 10, 1, "userId", true, "", 0, 76)
        def proj2_75 = skillsService.getProjectUsers(proj2.projectId, 10, 1, "userId", true, "", 0, 75)
        def proj2_50 = skillsService.getProjectUsers(proj2.projectId, 10, 1, "userId", true, "", 0, 50)
        def proj2_25 = skillsService.getProjectUsers(proj2.projectId, 10, 1, "userId", true, "", 0, 25)

        then:
        projFull.count == 8
        proj76.count == 7
        proj75.count == 6
        proj50.count == 5
        proj25.count == 0
        proj2_Full.count == 5
        proj2_76.count == 4
        proj2_75.count == 3
        proj2_50.count == 2
        proj2_25.count == 0

    }

    def 'user subject points maximum filter is exclusive'() {
        skillsService.deleteProjectIfExist(projId)
        def proj = createProject()
        def subject = createSubject()
        List<Map> skills = createSkills(4, 1, 1, 100)
        def subject2 = createSubject(1, 2)
        List<Map> skills2 = createSkills(4, 1, 2, 100)

        skillsService.createProject(proj)
        skillsService.createSubject(subject)
        skillsService.createSkills(skills)
        skillsService.createSubject(subject2)
        skillsService.createSkills(skills2)

        def users = getRandomUsers(9)
        skillsService.addSkill(skills[0], users[0], new Date())
        skillsService.addSkill(skills[1], users[0], new Date())
        skillsService.addSkill(skills[2], users[0], new Date())
        skillsService.addSkill(skills[3], users[0], new Date())

        skillsService.addSkill(skills[0], users[1], new Date())
        skillsService.addSkill(skills[1], users[1], new Date())
        skillsService.addSkill(skills[2], users[1], new Date())

        skillsService.addSkill(skills[0], users[2], new Date())
        skillsService.addSkill(skills[1], users[2], new Date())

        skillsService.addSkill(skills[0], users[3], new Date())
        skillsService.addSkill(skills[0], users[4], new Date())
        skillsService.addSkill(skills[0], users[6], new Date())
        skillsService.addSkill(skills[0], users[7], new Date())
        skillsService.addSkill(skills[0], users[8], new Date())

        skillsService.addSkill(skills2[0], users[3], new Date())
        skillsService.addSkill(skills2[1], users[3], new Date())
        skillsService.addSkill(skills2[2], users[3], new Date())
        skillsService.addSkill(skills2[3], users[3], new Date())

        skillsService.addSkill(skills2[0], users[2], new Date())
        skillsService.addSkill(skills2[1], users[2], new Date())
        skillsService.addSkill(skills2[2], users[2], new Date())

        skillsService.addSkill(skills2[0], users[1], new Date())
        skillsService.addSkill(skills2[1], users[1], new Date())

        skillsService.addSkill(skills2[0], users[0], new Date())
        skillsService.addSkill(skills2[0], users[5], new Date())

        when:
        def subj100 = skillsService.getSubjectUsers(projId, subject.subjectId, 10, 1, "userId", true, "", 0, 100)
        def subj76 = skillsService.getSubjectUsers(projId, subject.subjectId, 10, 1, "userId", true, "", 0, 76)
        def subj75 = skillsService.getSubjectUsers(projId, subject.subjectId, 10, 1, "userId", true, "", 0, 75)
        def subj50 = skillsService.getSubjectUsers(projId, subject.subjectId, 10, 1, "userId", true, "", 0, 50)
        def subj25 = skillsService.getSubjectUsers(projId, subject.subjectId, 10, 1, "userId", true, "", 0, 25)
        def subj2_100 = skillsService.getSubjectUsers(projId, subject2.subjectId, 10, 1, "userId", true, "", 0, 100)
        def subj2_76 = skillsService.getSubjectUsers(projId, subject2.subjectId, 10, 1, "userId", true, "", 0, 76)
        def subj2_75 = skillsService.getSubjectUsers(projId, subject2.subjectId, 10, 1, "userId", true, "", 0, 75)
        def subj2_50 = skillsService.getSubjectUsers(projId, subject2.subjectId, 10, 1, "userId", true, "", 0, 50)
        def subj2_25 = skillsService.getSubjectUsers(projId, subject2.subjectId, 10, 1, "userId", true, "", 0, 25)

        then:
        subj100.count == 8
        subj76.count == 7
        subj75.count == 6
        subj50.count == 5
        subj25.count == 0
        subj2_100.count == 5
        subj2_76.count == 4
        subj2_75.count == 3
        subj2_50.count == 2
        subj2_25.count == 0

    }

    def 'user skill points maximum filter is exclusive'() {
        skillsService.deleteProjectIfExist(projId)
        def proj = createProject()
        def subject = createSubject()
        def skill = createSkills(1, 1, 1, 100, 4)

        skillsService.createProject(proj)
        skillsService.createSubject(subject)
        skillsService.createSkills(skill)

        def users = getRandomUsers(4)
        skillsService.addSkill(skill[0], users[0], new Date() - 3)
        skillsService.addSkill(skill[0], users[0], new Date() - 2)
        skillsService.addSkill(skill[0], users[0], new Date() - 1)
        skillsService.addSkill(skill[0], users[0], new Date())

        skillsService.addSkill(skill[0], users[1], new Date() - 2)
        skillsService.addSkill(skill[0], users[1], new Date() - 1)
        skillsService.addSkill(skill[0], users[1], new Date())

        skillsService.addSkill(skill[0], users[2], new Date() - 1)
        skillsService.addSkill(skill[0], users[2], new Date())

        skillsService.addSkill(skill[0], users[3], new Date())

        when:
        def skills100 = skillsService.getSkillUsers(projId, skill[0].skillId, 10, 1, "userId", true, "", 0, 100)
        def skills76 = skillsService.getSkillUsers(projId, skill[0].skillId, 10, 1, "userId", true, "", 0, 76)
        def skills75 = skillsService.getSkillUsers(projId, skill[0].skillId, 10, 1, "userId", true, "", 0, 75)
        def skills50 = skillsService.getSkillUsers(projId, skill[0].skillId, 10, 1, "userId", true, "", 0, 50)
        def skills25 = skillsService.getSkillUsers(projId, skill[0].skillId, 10, 1, "userId", true, "", 0, 25)

        then:
        skills100.count == 4
        skills76.count == 3
        skills75.count == 2
        skills50.count == 1
        skills25.count == 0

    }

    def 'user badge points maximum filter is exclusive' () {
        skillsService.deleteProjectIfExist(projId)
        def proj = createProject()
        def subject = createSubject()
        def skill = createSkills(1, 1, 1, 100, 4)

        skillsService.createProject(proj)
        skillsService.createSubject(subject)
        skillsService.createSkills(skill)

        def badge = createBadge(1, 1)
        badge.enabled = true
        skillsService.createBadge(badge)
        skillsService.assignSkillToBadge(proj.projectId, badge.badgeId, skill[0].skillId)
        skillsService.updateBadge(badge, badge.badgeId)

        def users = getRandomUsers(4)
        skillsService.addSkill(skill[0], users[0], new Date() - 3)
        skillsService.addSkill(skill[0], users[0], new Date() - 2)
        skillsService.addSkill(skill[0], users[0], new Date() - 1)
        skillsService.addSkill(skill[0], users[0], new Date())

        skillsService.addSkill(skill[0], users[1], new Date() - 2)
        skillsService.addSkill(skill[0], users[1], new Date() - 1)
        skillsService.addSkill(skill[0], users[1], new Date())

        skillsService.addSkill(skill[0], users[2], new Date() - 1)
        skillsService.addSkill(skill[0], users[2], new Date())

        skillsService.addSkill(skill[0], users[3], new Date())

        when:
        def badge100 = skillsService.getBadgeUsers(projId, badge.badgeId, 10, 1, "userId", true, "", 0, 100)
        def badge76 = skillsService.getBadgeUsers(projId, badge.badgeId, 10, 1, "userId", true, "", 0, 76)
        def badge75 = skillsService.getBadgeUsers(projId, badge.badgeId, 10, 1, "userId", true, "", 0, 75)
        def badge50 = skillsService.getBadgeUsers(projId, badge.badgeId, 10, 1, "userId", true, "", 0, 50)
        def badge25 = skillsService.getBadgeUsers(projId, badge.badgeId, 10, 1, "userId", true, "", 0, 25)

        then:
        badge100.count == 4
        badge76.count == 3
        badge75.count == 2
        badge50.count == 1
        badge25.count == 0

    }

    def 'get skill group users returns correct data'() {
        skillsService.deleteProjectIfExist(projId)
        def proj = createProject()
        def subject = createSubject()
        def skills = createSkills(1, 1, 1, 100, 4)

        skillsService.createProject(proj)
        skillsService.createSubject(subject)
        // Create a skills group and assign skills to it
        def skillsGroup = createSkillsGroup(1, 1, 5)
        skillsService.createSkill(skillsGroup)
        String skillsGroupId = skillsGroup.skillId
        
        skills.each { skill ->
            skillsService.assignSkillToSkillsGroup(skillsGroupId, skill)
        }

        def users = getRandomUsers(4)
        skillsService.addSkill(skills[0], users[0], new Date() - 3)
        skillsService.addSkill(skills[0], users[0], new Date() - 2)
        skillsService.addSkill(skills[0], users[0], new Date() - 1)
        skillsService.addSkill(skills[0], users[0], new Date())

        skillsService.addSkill(skills[0], users[1], new Date() - 2)
        skillsService.addSkill(skills[0], users[1], new Date() - 1)
        skillsService.addSkill(skills[0], users[1], new Date())

        skillsService.addSkill(skills[0], users[2], new Date() - 1)
        skillsService.addSkill(skills[0], users[2], new Date())

        skillsService.addSkill(skills[0], users[3], new Date())

        when:
        def results = skillsService.getSkillGroupUsers(projId, skillsGroupId)

        then:
        results
        results.count == 4
        results.totalCount == 4
        results.data.size() == 4
        results.data.get(0).userId.equalsIgnoreCase(users[0])
        results.data.get(0).totalPoints == 400
        results.data.get(0).skillsAchieved == 1
        results.data.get(1).userId.equalsIgnoreCase(users[1])
        results.data.get(1).totalPoints == 300
        results.data.get(1).skillsAchieved == 0
        results.data.get(2).userId.equalsIgnoreCase(users[2])
        results.data.get(2).totalPoints == 200
        results.data.get(2).skillsAchieved == 0
        results.data.get(3).userId.equalsIgnoreCase(users[3])
        results.data.get(3).totalPoints == 100
        results.data.get(3).skillsAchieved == 0
    }

    def 'get skill group users with paging'() {
        skillsService.deleteProjectIfExist(projId)
        def proj = createProject()
        def subject = createSubject()
        def skills = createSkills(1, 1, 1, 100, 4)

        skillsService.createProject(proj)
        skillsService.createSubject(subject)
        // Create a skills group and assign skills to it
        def skillsGroup = createSkillsGroup(1, 1, 5)
        skillsService.createSkill(skillsGroup)
        String skillsGroupId = skillsGroup.skillId
        
        skills.each { skill ->
            skillsService.assignSkillToSkillsGroup(skillsGroupId, skill)
        }

        def users = getRandomUsers(4)
        skillsService.addSkill(skills[0], users[0], new Date() - 3)
        skillsService.addSkill(skills[0], users[0], new Date() - 2)
        skillsService.addSkill(skills[0], users[0], new Date() - 1)
        skillsService.addSkill(skills[0], users[0], new Date())

        skillsService.addSkill(skills[0], users[1], new Date() - 2)
        skillsService.addSkill(skills[0], users[1], new Date() - 1)
        skillsService.addSkill(skills[0], users[1], new Date())

        skillsService.addSkill(skills[0], users[2], new Date() - 1)
        skillsService.addSkill(skills[0], users[2], new Date())

        skillsService.addSkill(skills[0], users[3], new Date())

        when:
        def results1 = skillsService.getSkillGroupUsers(projId, skillsGroupId, 2, 1)
        def results2 = skillsService.getSkillGroupUsers(projId, skillsGroupId, 2, 2)

        then:
        results1
        results1.count == 4
        results1.totalCount == 4
        results1.data.size() == 2

        results2
        results2.count == 4
        results2.totalCount == 4
        results2.data.size() == 2

        results1.data.get(0).userId != results2.data.get(0).userId
    }

    def 'get skill group users with sorting'() {
        skillsService.deleteProjectIfExist(projId)
        def proj = createProject()
        def subject = createSubject()
        def skills = createSkills(1, 1, 1, 100, 4)

        skillsService.createProject(proj)
        skillsService.createSubject(subject)
        // Create a skills group and assign skills to it
        def skillsGroup = createSkillsGroup(1, 1, 5)
        skillsService.createSkill(skillsGroup)
        String skillsGroupId = skillsGroup.skillId
        
        skills.each { skill ->
            skillsService.assignSkillToSkillsGroup(skillsGroupId, skill)
        }

        def users = getRandomUsers(4)
        skillsService.addSkill(skills[0], users[0], new Date() - 3)
        skillsService.addSkill(skills[0], users[0], new Date() - 2)
        skillsService.addSkill(skills[0], users[0], new Date() - 1)
        skillsService.addSkill(skills[0], users[0], new Date())

        skillsService.addSkill(skills[0], users[1], new Date() - 2)
        skillsService.addSkill(skills[0], users[1], new Date() - 1)
        skillsService.addSkill(skills[0], users[1], new Date())

        skillsService.addSkill(skills[0], users[2], new Date() - 1)
        skillsService.addSkill(skills[0], users[2], new Date())

        skillsService.addSkill(skills[0], users[3], new Date())

        when:
        def ascResults = skillsService.getSkillGroupUsers(projId, skillsGroupId, 10, 1, "userId", true)
        def descResults = skillsService.getSkillGroupUsers(projId, skillsGroupId, 10, 1, "userId", false)

        then:
        ascResults
        ascResults.count == 4
        ascResults.data.size() == 4

        descResults
        descResults.count == 4
        descResults.data.size() == 4

        ascResults.data.get(0).userId != descResults.data.get(0).userId
    }

    def 'get skill group users with query filter'() {
        skillsService.deleteProjectIfExist(projId)
        def proj = createProject()
        def subject = createSubject()
        def skills = createSkills(1, 1, 1, 100, 4)

        skillsService.createProject(proj)
        skillsService.createSubject(subject)
        // Create a skills group and assign skills to it
        def skillsGroup = createSkillsGroup(1, 1, 5)
        skillsService.createSkill(skillsGroup)
        String skillsGroupId = skillsGroup.skillId
        
        skills.each { skill ->
            skillsService.assignSkillToSkillsGroup(skillsGroupId, skill)
        }

        def users = getRandomUsers(4)
        skillsService.addSkill(skills[0], users[0], new Date() - 3)
        skillsService.addSkill(skills[0], users[0], new Date() - 2)
        skillsService.addSkill(skills[0], users[0], new Date() - 1)
        skillsService.addSkill(skills[0], users[0], new Date())

        skillsService.addSkill(skills[0], users[1], new Date() - 2)
        skillsService.addSkill(skills[0], users[1], new Date() - 1)
        skillsService.addSkill(skills[0], users[1], new Date())

        skillsService.addSkill(skills[0], users[2], new Date() - 1)
        skillsService.addSkill(skills[0], users[2], new Date())

        skillsService.addSkill(skills[0], users[3], new Date())

        when:
        def results = skillsService.getSkillGroupUsers(projId, skillsGroupId, 10, 1, "userId", true, users[0])
        // The query is a substring search, so overlapping certificate user IDs can also match.
        def expectedUsers = users.findAll { it.toLowerCase().contains(users[0].toLowerCase()) }

        then:
        results
        results.count == expectedUsers.size()
        results.totalCount == expectedUsers.size()
        results.data.size() == expectedUsers.size()
        results.data.userId == expectedUsers.collect { it.toLowerCase() }.sort()
    }

    def 'get skill group users with point range filter'() {
        skillsService.deleteProjectIfExist(projId)
        def proj = createProject()
        def subject = createSubject()
        def skills = createSkills(1, 1, 1, 100, 4)

        skillsService.createProject(proj)
        skillsService.createSubject(subject)
        // Create a skills group and assign skills to it
        def skillsGroup = createSkillsGroup(1, 1, 5)
        skillsService.createSkill(skillsGroup)
        String skillsGroupId = skillsGroup.skillId
        
        skills.each { skill ->
            skillsService.assignSkillToSkillsGroup(skillsGroupId, skill)
        }

        def users = getRandomUsers(4)
        skillsService.addSkill(skills[0], users[0], new Date() - 3)
        skillsService.addSkill(skills[0], users[0], new Date() - 2)
        skillsService.addSkill(skills[0], users[0], new Date() - 1)
        skillsService.addSkill(skills[0], users[0], new Date())

        skillsService.addSkill(skills[0], users[1], new Date() - 2)
        skillsService.addSkill(skills[0], users[1], new Date() - 1)
        skillsService.addSkill(skills[0], users[1], new Date())

        skillsService.addSkill(skills[0], users[2], new Date() - 1)
        skillsService.addSkill(skills[0], users[2], new Date())

        skillsService.addSkill(skills[0], users[3], new Date())

        when:
        def results = skillsService.getSkillGroupUsers(projId, skillsGroupId, 10, 1, "userId", true, "", 99, 100)

        then:
        results
        results.count == 1
        results.totalCount == 1
        results.data.size() == 1
        results.data.get(0).userId.equalsIgnoreCase(users[0])
        results.data.get(0).totalPoints == 400
    }

    def 'get skill group users with user tag filter'() {
        skillsService.deleteProjectIfExist(projId)
        def proj = createProject()
        def subject = createSubject()
        def skills = createSkills(1, 1, 1, 100, 4)

        skillsService.createProject(proj)
        skillsService.createSubject(subject)
        // Create a skills group and assign skills to it
        def skillsGroup = createSkillsGroup(1, 1, 5)
        skillsService.createSkill(skillsGroup)
        String skillsGroupId = skillsGroup.skillId
        
        skills.each { skill ->
            skillsService.assignSkillToSkillsGroup(skillsGroupId, skill)
        }

        def users = getRandomUsers(4)
        skillsService.addSkill(skills[0], users[0], new Date() - 3)
        skillsService.addSkill(skills[0], users[0], new Date() - 2)
        skillsService.addSkill(skills[0], users[0], new Date() - 1)
        skillsService.addSkill(skills[0], users[0], new Date())

        skillsService.addSkill(skills[0], users[1], new Date() - 2)
        skillsService.addSkill(skills[0], users[1], new Date() - 1)
        skillsService.addSkill(skills[0], users[1], new Date())

        skillsService.addSkill(skills[0], users[2], new Date() - 1)
        skillsService.addSkill(skills[0], users[2], new Date())

        skillsService.addSkill(skills[0], users[3], new Date())

        // Add user tags
        rootSkillsService.saveUserTag(users[0], 'dutyOrganization', ['value1'])
        rootSkillsService.saveUserTag(users[1], 'dutyOrganization', ['value2'])
//        rootSkillsService.saveUserTag(userId, "dutyOrganization", [tagValue]);

        when:
        def results = skillsService.getSkillGroupUsers(projId, skillsGroupId, 10, 1, "userId", true, "", 0, 100, 'value1')

        then:
        results
        results.count == 1
        results.totalCount == 1
        results.data.size() == 1
        results.data.get(0).userId.equalsIgnoreCase(users[0])
    }

    def 'get skill group users includes imported-only participants'() {
        List<String> users = getRandomUsers(5)

        def p1 = createProject(10)
        def p1Subj = createSubject(10, 1)
        def p1Skills = createSkills(3, 10, 1, 100, 1)
        p1Skills.each {
            it.skillId = "${it.skillId}_exported".toString()
            it.name = "${it.name}_exported".toString()
        }
        skillsService.createProjectAndSubjectAndSkills(p1, p1Subj, p1Skills)
        skillsService.bulkExportSkillsToCatalog(p1.projectId, p1Skills.collect { it.skillId })

        def p2 = createProject(11)
        def p2Subj = createSubject(11, 1)
        def p2SkillsGroup = createSkillsGroup(11, 1, 5)
        def p2LocalSkills = createSkills(2, 11, 1, 100, 1)
        skillsService.createProjectAndSubjectAndSkills(p2, p2Subj, [p2SkillsGroup].flatten())
        p2LocalSkills.each { skill ->
            skillsService.assignSkillToSkillsGroup(p2SkillsGroup.skillId, skill)
        }

        skillsService.bulkImportSkillsIntoGroupFromCatalog(p2.projectId, p2Subj.subjectId, p2SkillsGroup.skillId,
                p1Skills.collect { [projectId: it.projectId, skillId: it.skillId] })
        skillsService.finalizeSkillsImportFromCatalog(p2.projectId)
        users[0..1].each { String user -> createService(user).initializeProjectProgress(p2.projectId) }

        assert skillsService.addSkill(p1Skills[0], users[0]).body.skillApplied
        assert skillsService.addSkill(p1Skills[1], users[0]).body.skillApplied
        assert skillsService.addSkill(p1Skills[0], users[1]).body.skillApplied
        assert skillsService.addSkill(p1Skills[0], users[2]).body.skillApplied
        assert skillsService.addSkill(p1Skills[1], users[2]).body.skillApplied

        assert skillsService.addSkill(p2LocalSkills[0], users[2]).body.skillApplied
        assert skillsService.addSkill(p2LocalSkills[0], users[3]).body.skillApplied
        assert skillsService.addSkill(p2LocalSkills[1], users[3]).body.skillApplied

        when:
        Map results = skillsService.getSkillGroupUsers(p2.projectId, p2SkillsGroup.skillId)
        Map resultsWithMaxPoints = skillsService.getSkillGroupUsers(p2.projectId, p2SkillsGroup.skillId, 10, 1, "userId", true, "", 0, 60)
        Map resultsWithMinPoints = skillsService.getSkillGroupUsers(p2.projectId, p2SkillsGroup.skillId, 10, 1, "userId", true, "", 41, 100)

        then:
        results.count == 4
        results.totalCount == 4
        results.totalPoints == 500
        results.data.collectEntries { [it.userId, it.totalPoints] } == [
                (users[0]): 200, (users[1]): 100, (users[2]): 300, (users[3]): 200,
        ]
        resultsWithMaxPoints.count == 3
        resultsWithMaxPoints.totalCount == 3
        resultsWithMaxPoints.data.collectEntries { [it.userId, it.totalPoints] } == [(users[0]): 200, (users[1]): 100, (users[3]): 200]
        resultsWithMinPoints.count == 1
        resultsWithMinPoints.totalCount == 1
        resultsWithMinPoints.data.collectEntries { [it.userId, it.totalPoints] } == [(users[2]): 300]
    }

    def 'get skill group users without imports'() {
        skillsService.deleteProjectIfExist(projId)
        def proj = createProject()
        def subject = createSubject()
        def skills = createSkills(1, 1, 1, 100, 4)

        skillsService.createProject(proj)
        skillsService.createSubject(subject)
        // Create a skills group and assign skills to it
        def skillsGroup = createSkillsGroup(1, 1, 5)
        skillsService.createSkill(skillsGroup)
        String skillsGroupId = skillsGroup.skillId
        
        skills.each { skill ->
            skillsService.assignSkillToSkillsGroup(skillsGroupId, skill)
        }

        def users = getRandomUsers(4)
        skillsService.addSkill(skills[0], users[0], new Date() - 3)
        skillsService.addSkill(skills[0], users[0], new Date() - 2)
        skillsService.addSkill(skills[0], users[0], new Date() - 1)
        skillsService.addSkill(skills[0], users[0], new Date())

        skillsService.addSkill(skills[0], users[1], new Date() - 2)
        skillsService.addSkill(skills[0], users[1], new Date() - 1)
        skillsService.addSkill(skills[0], users[1], new Date())

        skillsService.addSkill(skills[0], users[2], new Date() - 1)
        skillsService.addSkill(skills[0], users[2], new Date())

        skillsService.addSkill(skills[0], users[3], new Date())

        when:
        Map results = skillsService.getSkillGroupUsers(projId, skillsGroupId)

        then:
        results.count == 4
        results.data.size() == 4
        results.totalCount == 4
        results.totalPoints == 400
        results.data.collectEntries { [it.userId, it.totalPoints] } == [
                (users[0].toLowerCase()): 400, (users[1].toLowerCase()): 300,
                (users[2].toLowerCase()): 200, (users[3].toLowerCase()): 100,
        ]
    }

    def 'get skill group users returns correct firstUpdated and lastUpdated date'() {
        skillsService.deleteProjectIfExist(projId)
        def proj = createProject()
        def subject = createSubject()
        def skills = createSkills(1, 1, 1, 100, 4)

        skillsService.createProject(proj)
        skillsService.createSubject(subject)
        // Create a skills group and assign skills to it
        def skillsGroup = createSkillsGroup(1, 1, 5)
        skillsService.createSkill(skillsGroup)
        String skillsGroupId = skillsGroup.skillId
        
        skills.each { skill ->
            skillsService.assignSkillToSkillsGroup(skillsGroupId, skill)
        }

        def users = getRandomUsers(4)
        def date1 = new Date() - 3
        def date2 = new Date() - 2
        def date3 = new Date() - 1
        def date4 = new Date()
        
        skillsService.addSkill(skills[0], users[0], date1)
        skillsService.addSkill(skills[0], users[0], date2)
        skillsService.addSkill(skills[0], users[0], date3)
        skillsService.addSkill(skills[0], users[0], date4)

        skillsService.addSkill(skills[0], users[1], date2)
        skillsService.addSkill(skills[0], users[1], date3)
        skillsService.addSkill(skills[0], users[1], date4)

        skillsService.addSkill(skills[0], users[2], date3)
        skillsService.addSkill(skills[0], users[2], date4)

        skillsService.addSkill(skills[0], users[3], date4)

        when:
        def results = skillsService.getSkillGroupUsers(projId, skillsGroupId)

        then:
        results
        results.count == 4
        results.data.size() == 4

        def resultUser = results.data.find { users[0].equalsIgnoreCase(it.userId) }
        Instant.parse(resultUser.lastUpdated) == date4.toInstant()
        Instant.parse(resultUser.firstUpdated) == date1.toInstant()

        def result2User = results.data.find { users[1].equalsIgnoreCase(it.userId) }
        Instant.parse(result2User.lastUpdated) == date4.toInstant()
        Instant.parse(result2User.firstUpdated) == date2.toInstant()
    }

    def 'get skill group users returns empty result for group with no skills'() {
        skillsService.deleteProjectIfExist(projId)
        def proj = createProject()
        def subject = createSubject()

        skillsService.createProject(proj)
        skillsService.createSubject(subject)
        // Create a skills group but don't assign any skills to it
        def skillsGroup = createSkillsGroup(1, 1, 5)
        skillsService.createSkill(skillsGroup)
        String skillsGroupId = skillsGroup.skillId

        when:
        def results = skillsService.getSkillGroupUsers(projId, skillsGroupId)

        then:
        results
        results.count == 0
        results.totalCount == 0
        results.data.size() == 0
    }

    def 'get skill group users with point range filter - various ranges'() {
        skillsService.deleteProjectIfExist(projId)
        def proj = createProject()
        def subject = createSubject()
        def skills = createSkills(1, 1, 1, 100, 4)

        skillsService.createProject(proj)
        skillsService.createSubject(subject)
        // Create a skills group and assign skills to it
        def skillsGroup = createSkillsGroup(1, 1, 5)
        skillsService.createSkill(skillsGroup)
        String skillsGroupId = skillsGroup.skillId
        
        skills.each { skill ->
            skillsService.assignSkillToSkillsGroup(skillsGroupId, skill)
        }

        def users = getRandomUsers(4)
        skillsService.addSkill(skills[0], users[0], new Date() - 3)
        skillsService.addSkill(skills[0], users[0], new Date() - 2)
        skillsService.addSkill(skills[0], users[0], new Date() - 1)
        skillsService.addSkill(skills[0], users[0], new Date())

        skillsService.addSkill(skills[0], users[1], new Date() - 2)
        skillsService.addSkill(skills[0], users[1], new Date() - 1)
        skillsService.addSkill(skills[0], users[1], new Date())

        skillsService.addSkill(skills[0], users[2], new Date() - 1)
        skillsService.addSkill(skills[0], users[2], new Date())

        skillsService.addSkill(skills[0], users[3], new Date())

        when:
        def group100 = skillsService.getSkillGroupUsers(projId, skillsGroupId, 10, 1, "userId", true, "", 0, 100)
        def group76 = skillsService.getSkillGroupUsers(projId, skillsGroupId, 10, 1, "userId", true, "", 0, 76)
        def group75 = skillsService.getSkillGroupUsers(projId, skillsGroupId, 10, 1, "userId", true, "", 0, 75)
        def group50 = skillsService.getSkillGroupUsers(projId, skillsGroupId, 10, 1, "userId", true, "", 0, 50)
        def group25 = skillsService.getSkillGroupUsers(projId, skillsGroupId, 10, 1, "userId", true, "", 0, 25)

        then:
        group100.count == 4  // All users
        group76.count == 3  // Users with 300, 200, 100 points
        group75.count == 2  // Users with 200, 100 points
        group50.count == 1  // Only user with 100 points
        group25.count == 0  // No users (25% is excluded from 0-25% range)
    }

    def 'get project users allows userTagFilter to be  omitted'() {
        when:
        def results = skillsService.getProjectUsers(projId)

        then:
        results
    }

    def 'get subject users allows userTagFilter to be  omitted'() {
        when:
        def results = skillsService.getSubjectUsers(projId, subjectId)

        then:
        results
    }

    def 'get skill users allows userTagFilter to be  omitted'() {
        when:
        def results = skillsService.getSkillUsers(projId, allSkillIds.get(0).get(0))

        then:
        results
    }

    def 'get badge users allows userTagFilter to be  omitted'() {
        when:
        def results = skillsService.getBadgeUsers(projId, badgeId)

        then:
        results
    }

    def 'get skill group users allows userTagFilter to be  omitted'() {
        when:
        skillsService.deleteProjectIfExist(projId)
        def proj = createProject()
        def subject = createSubject()
        def skills = createSkills(1, 1, 1, 100, 4)

        skillsService.createProject(proj)
        skillsService.createSubject(subject)
        // Create a skills group and assign skills to it
        def skillsGroup = createSkillsGroup(1, 1, 5)
        skillsService.createSkill(skillsGroup)
        String skillsGroupId = skillsGroup.skillId

        skills.each { skill ->
            skillsService.assignSkillToSkillsGroup(skillsGroupId, skill)
        }
        def results = skillsService.getSkillGroupUsers(projId, skillsGroupId)

        then:
        results
    }

    def 'get skill group users with sorting and paging on skillsAchieved'() {
        skillsService.deleteProjectIfExist(projId)
        def proj = createProject()
        def subject = createSubject()
        def skills = createSkills(5, 1, 1, 100, 1)
        def skillWithLotsOfPoints = createSkill(1, 1, 6, 0, 2, 1000)

        skillsService.createProject(proj)
        skillsService.createSubject(subject)
        // Create a skills group and assign skills to it
        def skillsGroup = createSkillsGroup(1, 1, 55)
        skillsService.createSkill(skillsGroup)
        String skillsGroupId = skillsGroup.skillId

        skills.each { skill ->
            skillsService.assignSkillToSkillsGroup(skillsGroupId, skill)
        }
        skillsService.assignSkillToSkillsGroup(skillsGroupId, skillWithLotsOfPoints)

        def users = getRandomUsers(6)

        // user 0: 5 skills achieved (all)
        skillsService.addSkill(skills[0], users[0], new Date() - 5)
        skillsService.addSkill(skills[1], users[0], new Date() - 4)
        skillsService.addSkill(skills[2], users[0], new Date() - 3)
        skillsService.addSkill(skills[3], users[0], new Date() - 2)
        skillsService.addSkill(skills[4], users[0], new Date() - 1)

        // user 1: 4 skills achieved
        skillsService.addSkill(skills[0], users[1], new Date() - 4)
        skillsService.addSkill(skills[1], users[1], new Date() - 3)
        skillsService.addSkill(skills[2], users[1], new Date() - 2)
        skillsService.addSkill(skills[3], users[1], new Date() - 1)

        // user 2: 3 skills achieved
        skillsService.addSkill(skills[0], users[2], new Date() - 3)
        skillsService.addSkill(skills[1], users[2], new Date() - 2)
        skillsService.addSkill(skills[2], users[2], new Date() - 1)

        // user 3: 2 skills achieved
        skillsService.addSkill(skills[0], users[3], new Date() - 2)
        skillsService.addSkill(skills[1], users[3], new Date() - 1)

        // user 4: 1 skill achieved
        skillsService.addSkill(skills[0], users[4], new Date() - 1)

        // user 4 also adds skill6 so has the most points, but should not affect being sorted on skillsAchieved
        skillsService.addSkill(skillWithLotsOfPoints, users[4], new Date() - 1)

        // user 5: 0 skills achieved (no events reported)

        when:
        def ascResults = skillsService.getSkillGroupUsers(projId, skillsGroupId, 10, 1, "skillsAchieved", true)
        def descResults = skillsService.getSkillGroupUsers(projId, skillsGroupId, 10, 1, "skillsAchieved", false)
        def ascPage1 = skillsService.getSkillGroupUsers(projId, skillsGroupId, 3, 1, "skillsAchieved", true)
        def ascPage2 = skillsService.getSkillGroupUsers(projId, skillsGroupId, 3, 2, "skillsAchieved", true)
        def descPage1 = skillsService.getSkillGroupUsers(projId, skillsGroupId, 3, 1, "skillsAchieved", false)
        def descPage2 = skillsService.getSkillGroupUsers(projId, skillsGroupId, 3, 2, "skillsAchieved", false)

        then:
        ascResults.count == 5
        ascResults.data.size() == 5
        ascResults.data[0].skillsAchieved == 1
        ascResults.data[1].skillsAchieved == 2
        ascResults.data[2].skillsAchieved == 3
        ascResults.data[3].skillsAchieved == 4
        ascResults.data[4].skillsAchieved == 5

        descResults.count == 5
        descResults.data.size() == 5
        descResults.data[0].skillsAchieved == 5
        descResults.data[1].skillsAchieved == 4
        descResults.data[2].skillsAchieved == 3
        descResults.data[3].skillsAchieved == 2
        descResults.data[4].skillsAchieved == 1

        ascPage1.count == 5
        ascPage1.data.size() == 3
        ascPage1.data[0].skillsAchieved == 1
        ascPage1.data[1].skillsAchieved == 2
        ascPage1.data[2].skillsAchieved == 3

        ascPage2.count == 5
        ascPage2.data.size() == 2
        ascPage2.data[0].skillsAchieved == 4
        ascPage2.data[1].skillsAchieved == 5

        descPage1.count == 5
        descPage1.data.size() == 3
        descPage1.data[0].skillsAchieved == 5
        descPage1.data[1].skillsAchieved == 4
        descPage1.data[2].skillsAchieved == 3

        descPage2.count == 5
        descPage2.data.size() == 2
        descPage2.data[0].skillsAchieved == 2
        descPage2.data[1].skillsAchieved == 1
    }
    def "project users reject invalid paging - limit: #limit, page: #page"() {
        when:
        skillsService.getProjectUsers(projId, limit, page)

        then:
        SkillsClientException e = thrown(SkillsClientException)
        e.httpStatus == HttpStatus.BAD_REQUEST
        e.resBody.contains('"errorCode":"BadParam"')
        e.resBody.contains(expectedMessage)

        where:
        limit | page | expectedMessage
        10    | 0    | "Page must be 1 or greater (pages are 1-based), provided=[0]"
        0     | 1    | "Limit must be greater than 0, provided=[0]"
    }

    def "paged project endpoints reject invalid paging - #endpoint, limit: #limit, page: #page"() {
        Map<String, String> endpoints = [
                'subject users'  : "/subjects/${subjects[0]}/users?query=&minimumPoints=0",
                'skill users'    : "/skills/${allSkillIds[0][0]}/users?query=&minimumPoints=0",
                'badge users'    : "/badges/${badgeId}/users?query=&minimumPoints=0",
                'group users'    : "/groups/group1/users?query=&minimumPoints=0&userTagFilter=",
                'skill tag users': "/skills/tags/tag1/users?query=&minimumPoints=0&userTagFilter=",
                'user tag users' : "/userTags/dutyOrganization/ABC/users?query=",
                'errors'         : "/errors?",
                'expirations'    : "/expirations?",
                'archived users' : "/users/archive?",
        ]
        String url = "/projects/${projId}${endpoints[endpoint]}&limit=${limit}&page=${page}&orderBy=userId&ascending=true".toString()

        when:
        skillsService.wsHelper.adminGet(url)

        then:
        SkillsClientException e = thrown(SkillsClientException)
        e.httpStatus == HttpStatus.BAD_REQUEST
        e.resBody.contains('"errorCode":"BadParam"')
        e.resBody.contains(expectedMessage)

        where:
        [endpoint, [limit, page, expectedMessage]] << [
                ['subject users', 'skill users', 'badge users', 'group users', 'skill tag users', 'user tag users',
                 'errors', 'expirations', 'archived users'],
                [
                        [10, 0, "Page must be 1 or greater (pages are 1-based), provided=[0]"],
                        [10, -1, "Page must be 1 or greater (pages are 1-based), provided=[-1]"],
                        [0, 1, "Limit must be greater than 0, provided=[0]"],
                ]
        ].combinations()
    }

}
