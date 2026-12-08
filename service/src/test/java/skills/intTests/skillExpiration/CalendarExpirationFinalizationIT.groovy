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

import org.mockito.invocation.InvocationOnMock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.SkillsService
import skills.services.SkillEventAdminService
import skills.services.admin.UserAchievementExpirationService
import skills.services.attributes.ExpirationAttrs
import skills.services.attributes.SkillAttributeService
import skills.storage.model.SkillAttributesDef
import skills.storage.repos.SkillAttributesDefRepo

import java.sql.SQLException
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger

import static org.mockito.Mockito.doAnswer
import static skills.intTests.utils.SkillsFactory.*
import static skills.storage.model.SkillAttributesDef.SkillAttributesType.AchievementExpiration

class CalendarExpirationFinalizationIT extends DefaultIntSpec {

    @Autowired
    UserAchievementExpirationService expirationService

    @Autowired
    SkillAttributeService skillAttributeService

    @Autowired
    SkillAttributesDefRepo skillAttributesDefRepo

    @MockitoSpyBean
    SkillEventAdminService skillEventAdminService

    def "calendar finalization skips a boundary crossed during #phase"() {
        given:
        Clock originalClock = expirationService.clock
        Map project = createProject()
        Map subject = createSubject()
        Map skill = createSkill(1, 1, 1, 0, 1, 0, 100)
        SkillsService learner = createService(getRandomUsers(1).first())
        skillsService.createProjectAndSubjectAndSkills(project, subject, [skill])
        assert learner.addSkill(skill).body.skillApplied

        ZoneId zone = originalClock.zone
        // The February boundary is clamped, but the next deadline should return to the 31st.
        YearMonth february = YearMonth.of(YearMonth.now(originalClock).year + 1, 2)
        LocalDateTime boundary = february.atEndOfMonth().atTime(12, 0)
        Instant due = february.minusMonths(1).atDay(31).atTime(12, 0).atZone(zone).toInstant()
        Instant expectedDue = february.plusMonths(1).atDay(31).atTime(12, 0).atZone(zone).toInstant()
        skillAttributeService.saveAttrs(project.projectId, skill.skillId, AchievementExpiration,
                new ExpirationAttrs(expirationType: ExpirationAttrs.MONTHLY, every: 1, monthlyDay: '31', nextExpirationDate: Date.from(due)))
        expirationService.clock = Clock.fixed(boundary.minusMinutes(1).atZone(zone).toInstant(), zone)
        Clock afterBoundary = Clock.fixed(boundary.plusMinutes(1).atZone(zone).toInstant(), zone)

        Integer skillRefId = skillDefRepo.findByProjectIdAndSkillId(project.projectId, skill.skillId).id
        String userId = userAttrsRepo.findByUserIdIgnoreCase(learner.userName).userId
        AtomicInteger attempts = new AtomicInteger()
        doAnswer({ InvocationOnMock invocation ->
            if (attempts.incrementAndGet() == 1 && retryLearner) {
                throw new SQLException('Simulated calendar learner lock timeout', '55P03')
            }
            boolean removed = invocation.callRealMethod()
            expirationService.clock = afterBoundary
            return removed
        }).when(skillEventAdminService).deleteAllSkillEventsForSkillAndUser(skillRefId, userId)

        when:
        expirationService.checkAndExpireSkills(expirationService.getSkillAttributesForExpirationCheck())

        then:
        attempts.get() == (retryLearner ? 2 : 1)
        learner.getSingleSkillSummaryForCurrentUser(project.projectId, skill.skillId).points == 0
        Instant.parse(skillsService.getSkillExpirationAttributes(project.projectId, skill.skillId).nextExpirationDate) == expectedDue

        and: 'finalization clears the persisted cutoff'
        SkillAttributesDef storedPolicy = skillAttributesDefRepo.findByProjectIdAndSkillIdAndType(
                project.projectId, skill.skillId, AchievementExpiration.toString())
        storedPolicy != null
        skillAttributeService.convertAttrs(storedPolicy, ExpirationAttrs).calendarCycleCutoff == null

        when: 'the learner earns credit after the crossed boundary and the next sweep checks the skill'
        assert learner.addSkill(skill).body.skillApplied
        expirationService.checkAndExpireSkills(expirationService.getSkillAttributesForExpirationCheck())

        then:
        learner.getSingleSkillSummaryForCurrentUser(project.projectId, skill.skillId).points == 100

        cleanup:
        expirationService.clock = originalClock

        where:
        phase                | retryLearner
        'learner processing' | false
        'a deferred retry'   | true
    }
}
