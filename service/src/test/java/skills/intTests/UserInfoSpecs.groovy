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

import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.SkillsFactory

class UserInfoSpecs extends DefaultIntSpec {

    private static final String MIXED_CASE_USER_ID = 'UserInfoSpecsUserA'

    def "look up and remove the same project user by mixed-case ID under locale #locale"() {
        String user = MIXED_CASE_USER_ID
        String canonicalUserId = user.toLowerCase(Locale.ROOT)
        String userIdForDisplay = "${isPkiMode ? canonicalUserId : user} for display"
        createService(user)

        def proj1 = SkillsFactory.createProject(1)
        def proj1_subj = SkillsFactory.createSubject(1, 1)
        List<Map> proj1_skills = SkillsFactory.createSkills(3, 1, 1, 40)

        skillsService.createProject(proj1)
        skillsService.createSubject(proj1_subj)
        skillsService.createSkills(proj1_skills)

        skillsService.addSkill([projectId: proj1.projectId, skillId: proj1_skills.get(0).skillId], user, new Date())

        expect:
        skillsService.getProjectUsers(proj1.projectId).count == 1

        when:
        Map userInfo
        Map removal
        Locale previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(locale)
            userInfo = skillsService.getUserInfoForProject(proj1.projectId, user)
            removal = skillsService.removeUserFromProject(proj1.projectId, user)
        } finally {
            Locale.setDefault(previousLocale)
        }

        then:
        userInfo?.userId == canonicalUserId
        userInfo?.userIdForDisplay == userIdForDisplay
        removal.success
        skillsService.getProjectUsers(proj1.projectId).count == 0

        where:
        locale << [Locale.ENGLISH, Locale.forLanguageTag('tr-TR')]
    }

    def "read project user details and delete #deletionType skill events by mixed-case ID under Turkish locale"() {
        Map project = SkillsFactory.createProject(1)
        Map subject = SkillsFactory.createSubject(1, 1)
        List<Map> skills = SkillsFactory.createSkills(2, 1, 1, 100)
        skillsService.createProjectAndSubjectAndSkills(project, subject, skills)
        String projectId = project.projectId
        Date performedOn = new Date()
        skills.each { Map skill ->
            assert skillsService.addSkill(skill, MIXED_CASE_USER_ID, performedOn).body.skillApplied
        }
        String canonicalUserId = MIXED_CASE_USER_ID.toLowerCase(Locale.ROOT)
        Map event = skillsService.getPerformedSkillsForUserId(canonicalUserId, projectId).data.find { Map row ->
            row.skillId == skills.first().skillId
        }

        when:
        Map performedSkills
        Map stats
        List<Map> tags
        Map deletion
        Locale previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag('tr-TR'))
            performedSkills = skillsService.getPerformedSkillsForUserId(MIXED_CASE_USER_ID, projectId)
            stats = skillsService.getUserStats(projectId, MIXED_CASE_USER_ID)
            tags = skillsService.getUserTags(projectId, MIXED_CASE_USER_ID)
            switch (deletionType) {
                case 'single':
                    deletion = skillsService.deleteSkillEvent([projectId: projectId, skillId: event.skillId,
                            userId: MIXED_CASE_USER_ID, timestamp: performedOn.time])
                    break
                case 'selected':
                    deletion = skillsService.deleteSkillEventBatch(projectId, MIXED_CASE_USER_ID, [event.id])
                    break
                case 'all':
                    deletion = skillsService.deleteAllSkillEvents([projectId: projectId, userId: MIXED_CASE_USER_ID])
                    break
            }
        } finally {
            Locale.setDefault(previousLocale)
        }

        then:
        performedSkills.totalCount == 2
        performedSkills.data*.skillId.toSet() == skills*.skillId.toSet()
        stats.numSkills == 2
        stats.userTotalPoints == 200
        tags == []
        deletion.success

        and:
        Map remaining = skillsService.getPerformedSkillsForUserId(canonicalUserId, projectId)
        remaining.totalCount == remainingCount
        (remaining.data ?: [])*.skillId == (remainingCount ? [skills.last().skillId] : [])

        where:
        deletionType | remainingCount
        'single'     | 1
        'selected'   | 1
        'all'        | 0
    }

}
