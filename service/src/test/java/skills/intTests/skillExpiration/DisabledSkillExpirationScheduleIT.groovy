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
package skills.intTests.skillExpiration

import org.springframework.boot.test.context.SpringBootTest
import skills.SpringBootApp
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.SkillsService
import skills.services.attributes.ExpirationAttrs

import java.time.Instant

import static skills.intTests.utils.SkillsFactory.createProject
import static skills.intTests.utils.SkillsFactory.createSkill
import static skills.intTests.utils.SkillsFactory.createSubject

@SpringBootTest(properties = ['skills.config.expireUserAchievementsSchedule=-'],
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, classes = SpringBootApp)
class DisabledSkillExpirationScheduleIT extends DefaultIntSpec {

    def "learners can earn and retain credit with no expiration run scheduled"() {
        given:
        Map project = createProject()
        Map subject = createSubject()
        Map skill = createSkill(1, 1, 1, 0, 1, 0, 100)
        SkillsService learner = createService(getRandomUsers(1).first())
        skillsService.createProjectAndSubjectAndSkills(project, subject, [skill])
        skillsService.saveSkillExpirationAttributes(project.projectId, skill.skillId,
                [expirationType: ExpirationAttrs.DAILY, every: 30])
        Date firstCredit = new Date() - 2
        Date renewedCredit = firstCredit + 1

        when:
        Map award = skillsService.addSkill(skill, learner.userName, firstCredit).body
        Map renewal = skillsService.addSkill(skill, learner.userName, renewedCredit).body
        Map detail = learner.getSingleSkillSummaryForCurrentUser(project.projectId, skill.skillId)
        Map listed = learner.getSubjectSummaryForCurrentUser(project.projectId, subject.subjectId).skills[0]

        then:
        award.skillApplied
        award.pointsEarned == 100
        Instant.parse(award.achievedOn) == firstCredit.toInstant()
        Instant.parse(award.mostRecentlyPerformedOn) == firstCredit.toInstant()
        award.expirationDate == null
        renewal.skillApplied
        renewal.pointsEarned == 0
        Instant.parse(renewal.achievedOn) == firstCredit.toInstant()
        Instant.parse(renewal.mostRecentlyPerformedOn) == renewedCredit.toInstant()
        renewal.expirationDate == null

        and:
        verifyEach([detail, listed]) { Map summary ->
            summary.points == 100
            Instant.parse(summary.achievedOn) == firstCredit.toInstant()
            Instant.parse(summary.mostRecentlyPerformedOn) == renewedCredit.toInstant()
            summary.expirationDate == null
        }
    }
}
