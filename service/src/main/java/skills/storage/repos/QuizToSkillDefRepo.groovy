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
package skills.storage.repos

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.lang.Nullable
import skills.controller.result.model.QuizSkillResult
import skills.storage.model.QuizDefParent
import skills.storage.model.QuizToSkillDef
import skills.storage.model.SkillDef
import skills.storage.model.SkillDefSkinny
import skills.storage.model.SubjectAwareSkillDef
import skills.storage.model.UserQuizAttempt

interface QuizToSkillDefRepo extends JpaRepository<QuizToSkillDef, Long> {

    static interface QuizNameAndId {
        Integer getSkillRefId()
        String getQuizName()
        String getQuizId()
        Integer getQuizRefId()
        QuizDefParent.QuizType getQuizType()
        Integer getNumQuestions()
        Integer getNumTextInputQuestions()
        @Nullable
        Integer getConfiguredNumQuestionsQuizLength()
    }

    static interface ProjectIdAndSkillId {
        Integer getSkillRefId()
        String getProjectId()
        String getSkillId()
        String getEnabled()
    }

    static interface QuizAttemptInfo {
        Integer getAttemptId()
        UserQuizAttempt.QuizAttemptStatus getStatus()
        Date getUpdated()
        Integer getQuizDefRefId()
    }

    @Nullable
    @Query(value = '''select q.quiz_id as quizId,
                   max(q.id) as quizRefId, 
                   max(q.name) as quizName,
                   max(q.type) as quizType,
                   max(qToS.skill_ref_id) as skillRefId,
                   max(qSettings.value) as configuredNumQuestionsQuizLength,
                   count(question.id) as numQuestions
            from quiz_to_skill_definition qToS, quiz_definition q
                 left join quiz_settings qSettings on (q.id = qSettings.quiz_ref_id and qSettings.setting = 'quizLength')
                 left join quiz_question_definition question on (q.quiz_id = question.quiz_id)
            where qToS.skill_ref_id = ?1
              and q.id = qToS.quiz_ref_id
            group by q.quiz_id''', nativeQuery = true)
    QuizNameAndId getQuizIdBySkillIdRef(Integer skillIdRef)

    @Nullable
    @Query('''select child.name as skillName, child.skillId as skillId, child.projectId as projectId, child.groupId as groupId, child.type as type, subject.skillId as subjectId,
                     subject.name as subjectName, exists(
                       select ur.roleName from UserRole ur where ((ur.projectId = project.projectId and
                       ur.roleName in ('ROLE_PROJECT_ADMIN', 'ROLE_PROJECT_APPROVER')) OR ur.roleName = 'ROLE_SUPER_DUPER_USER') and ur.userId = ?2
                   ) as canUserAccess, subject.totalPoints as subjectPoints, project.totalPoints as projectPoints
              from QuizToSkillDef quiz, SkillDefWithExtra child
              join SkillRelDef srd on srd.child.id = child.id and srd.type in ('RuleSetDefinition', 'GroupSkillToSubject')
              join SkillDef subject on subject = srd.parent and subject.type = 'Subject'
              join ProjDef project on project.projectId = subject.projectId
              where
                    quiz.quizRefId = ?1 AND
                    child.id = quiz.skillRefId AND
                    project.projectId = child.projectId
              order by projectId, skillName asc
    ''')
    List<QuizSkillResult> getSkillsForQuizWithSubjects(Integer quizRefId, String userId)

    @Nullable
    @Query('''select skill.id as skillRefId, skill.skillId as skillId, skill.projectId as projectId, skill.enabled as enabled
            from QuizToSkillDef qToS, SkillDef skill 
            where qToS.quizRefId = ?1
                and skill.id = qToS.skillRefId''')
    List<ProjectIdAndSkillId> getSkillsForQuiz(Integer quizRefId)

    @Nullable
    @Query(value = '''select q.quiz_id as quizId,
               max(q.name) as quizName,
               max(q.type) as quizType,
               max(q.id) as quizRefId,
               qToS.skill_ref_id as skillRefId,
               max(qSettings.value) as configuredNumQuestionsQuizLength,
               count(question.id) as numQuestions,
               count(case when question.type = 'TextInput' then question.id end) as numTextInputQuestions
        from quiz_to_skill_definition qToS, quiz_definition q
             left join quiz_settings qSettings on (q.id = qSettings.quiz_ref_id and qSettings.setting = 'quizLength')
             left join quiz_question_definition question on (q.quiz_id = question.quiz_id)
        where qToS.skill_ref_id in ?1
          and q.id = qToS.quiz_ref_id
        group by q.quiz_id, qToS.skill_ref_id, qToS.skill_ref_id, q.quiz_id''', nativeQuery = true)
    List<QuizNameAndId> getQuizInfoSkillIdRef(List<Integer> skillIdRef)

    @Query('''select distinct quiz.quizId
            from QuizToSkillDef assignment, QuizDef quiz
            where assignment.quizRefId = quiz.id and assignment.skillRefId in ?1''')
    List<String> findQuizIdsBySkillRefIds(List<Integer> skillRefIds)

    // Displayed imports and reuses inherit the quiz from the same skill reference used by SkillsLoader.
    @Query('''select count(skill.id) > 0
            from SkillDef skill, QuizToSkillDef assignment
            where skill.projectId = ?2 and skill.type = 'Skill' and skill.enabled = 'true'
                and assignment.skillRefId = coalesce(skill.copiedFrom, skill.id)
                and assignment.quizRefId = (select quiz.id from QuizDef quiz where upper(quiz.quizId) = upper(?1))''')
    boolean isQuizLinkedToEnabledSkillInProject(String quizId, String projectId)

    @Query('''select distinct skill
            from SkillDef skill, QuizToSkillDef assignment
            where skill.projectId <> ?2 and skill.type = 'Skill' and skill.enabled = 'true'
                and assignment.skillRefId = coalesce(skill.copiedFrom, skill.id)
                and assignment.quizRefId = (select quiz.id from QuizDef quiz where upper(quiz.quizId) = upper(?1))
                and exists (select rel.id from SkillRelDef rel where rel.type = 'Dependence'
                    and rel.child = skill and rel.parent.projectId = ?2 and rel.parent.enabled = 'true')
                and exists (select share.id from SkillShareDef share left join share.sharedToProject destination
                    where share.skill = skill and (share.sharedToProject is null or destination.projectId = ?2))''')
    List<SkillDef> findEnabledSharedPrerequisitesForQuiz(String quizId, String projectId)

    @Query('''select distinct rel.child
            from SkillRelDef rel, QuizToSkillDef assignment
            where rel.type = 'BadgeRequirement' and rel.parent.type = 'GlobalBadge' and rel.parent.enabled = 'true'
                and rel.child.type = 'Skill' and rel.child.enabled = 'true' and rel.child.projectId <> ?2
                and assignment.skillRefId = coalesce(rel.child.copiedFrom, rel.child.id)
                and assignment.quizRefId = (select quiz.id from QuizDef quiz where upper(quiz.quizId) = upper(?1))''')
    List<SkillDef> findEnabledGlobalBadgeSkillsForQuiz(String quizId, String viewingProjectId)

    void deleteBySkillRefId(Integer skillRefId)

    Integer countByQuizRefId(Integer quizRefId)

    @Query('''select distinct(skill.projectId)
            from QuizToSkillDef qToS, QuizDef  quiz, SkillDef skill
            where quiz.id = qToS.quizRefId
                and skill.id = qToS.skillRefId
                and quiz.id = ?1
                and not exists (select 1 from Setting s2 where skill.projectId = s2.projectId and s2.setting = 'user_community' and s2.value = 'true')''')
    List<String> getNonCommunityProjectsThatThisQuizIsLinkedTo(Integer quizRefId)

    @Query('''select count(quiz) > 0
            from QuizToSkillDef qToS, QuizDef  quiz, SkillDef  skill
            where quiz.id = qToS.quizRefId
                and skill.id = qToS.skillRefId
                and quiz.quizId = ?1
                and skill.projectId in ?2 ''')
    boolean existQuizIdToOneOfTheProjectIdsAssociation(String quizId, List<String> projectIds)

    @Nullable
    @Query('''select qToS.skillRefId
            from QuizToSkillDef qToS, SkillDef skill 
            where skill.projectId = ?1
                and skill.id = qToS.skillRefId''')
    List<Integer> getSkillRefIdsWithQuizByProjectId(String projectId)

    @Nullable
    @Query('''select qToS.quizRefId from QuizToSkillDef qToS where qToS.skillRefId = ?1''')
    List<Integer> getQuizRefIdsBySkillRefId(Integer skillRefId)

    @Query('''select skill from SkillDef skill, QuizToSkillDef assignment
              where skill.projectId = ?1 and skill.type = 'Skill' and skill.enabled = 'true'
                 and skill.copiedFrom is null and skill.selfReportingType = 'Quiz'
                 and assignment.skillRefId = skill.id
                 and exists (select attempt.id from UserQuizAttempt attempt
                     where attempt.quizDefinitionRefId = assignment.quizRefId and attempt.userId = ?2 and attempt.status = ?3)
                 and not exists (select performed.id from UserPerformedSkill performed
                     where performed.skillRefId = skill.id and performed.userId = ?2)
              order by skill.id''')
    List<SkillDef> findUncreditedQuizSkills(String projectId, String userId, UserQuizAttempt.QuizAttemptStatus status)

    static interface AssociatedSkill {
        String getQuizId()
        String getSkillId()
        String getSkillName()
        String getProjectId()
        String getProjectName()
        String getSubjectId()
        boolean isInviteOnlyProj()
        boolean isUserCommunityProj()
    }

    @Nullable
    @Query(value='''select qd.quiz_id as quizId, 
                       sd.skill_id as skillId,
                       sd.name as skillName,
                       pd.project_id as projectId,
                       pd.name as projectName,
                       subject.skill_id as subjectId,
                       COALESCE(bool(exists(select 1
                              from settings s
                              where pd.project_id = s.project_id
                                and s.setting = 'invite_only'
                                and s.value = 'true'
                                and s.type = 'Project')), false) as inviteOnlyProj,
                       COALESCE(bool(exists(select 1
                              from settings s
                              where pd.project_id = s.project_id
                                and s.setting = 'user_community'
                                and s.value = 'true'
                                and s.type = 'Project')), false) as userCommunityProj
                from skill_definition sd
                         join quiz_to_skill_definition qtsd on sd.id = qtsd.skill_ref_id
                         join quiz_definition qd on qd.id = qtsd.quiz_ref_id
                         join project_definition pd on sd.project_id = pd.project_id
                         join skill_relationship_definition srd on sd.id = srd.child_ref_id and srd.type in ('RuleSetDefinition', 'GroupSkillToSubject')
                         join skill_definition subject on srd.parent_ref_id = subject.id and subject.type = 'Subject'
                where qd.quiz_id in ?1''', nativeQuery = true)
    List<AssociatedSkill> findAssociatedSkillsWhereQuizIdIn(List<String> quizIds)
}
