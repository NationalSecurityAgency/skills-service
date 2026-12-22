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

import org.springframework.data.domain.Page
import org.springframework.data.domain.PageRequest
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.lang.Nullable
import skills.controller.result.model.MyQuizAttempt
import skills.storage.model.UserQuizAttempt
import skills.storage.model.UserQuizAttempt.QuizAttemptStatus

import java.util.stream.Stream

interface UserQuizAttemptRepo extends JpaRepository<UserQuizAttempt, Long> {

    static interface QuizCounts {
        QuizAttemptStatus getStatus()
        Integer getNumAttempts()
        Integer getNumDistinctUsers()
    }
    @Nullable
    @Query(value='''select
        quizAttempt.status as status, count(quizAttempt.id) as numAttempts, count(distinct quizAttempt.user_id) as numDistinctUsers
        from user_quiz_attempt quizAttempt, quiz_definition quizDef
        where quizAttempt.quiz_definition_ref_id = quizDef.id
            and quizDef.quiz_id = ?1
            and quizAttempt.status in ('PASSED', 'FAILED')
            and quizAttempt.completed >= ?2 and quizAttempt.completed <= ?3
        group by quizAttempt.status
     ''', nativeQuery = true)
    List<QuizCounts> getUserQuizAttemptCounts(String quizId, Date startDate, Date endDate)

    @Nullable
    @Query(value = '''select AVG((extract('epoch' from quizAttempt.completed) * 1000)- (extract('epoch' from quizAttempt.started) * 1000))
            from user_quiz_attempt quizAttempt,
            quiz_definition quizDef
            where quizAttempt.quiz_definition_ref_id = quizDef.id
                    and quizDef.quiz_id = ?1
                    and quizAttempt.status  in ('PASSED', 'FAILED')
                    and quizAttempt.completed >= ?2 and quizAttempt.completed <= ?3
     ''', nativeQuery = true)
    Double getAverageMsRuntimeForQuiz(String quizId, Date startDate, Date endDate)


    @Query(value='''select count(distinct quizAttempt.user_id)
        from user_quiz_attempt quizAttempt, quiz_definition quizDef
        where quizAttempt.quiz_definition_ref_id = quizDef.id
            and quizDef.quiz_id = ?1
            and quizAttempt.status in ('PASSED', 'FAILED')
            and quizAttempt.completed >= ?2 and quizAttempt.completed <= ?3
     ''', nativeQuery = true)
    Integer getDistinctNumUsersByQuizId(String quizId, Date startDate, Date endDate)

    @Nullable
    @Query('''select quizAttempt      
        from UserQuizAttempt quizAttempt, QuizDef quizDef
        where quizAttempt.quizDefinitionRefId = quizDef.id
            and quizAttempt.userId = ?1
            and quizDef.quizId = ?2
            and quizAttempt.status = ?3
     ''')
    UserQuizAttempt getByUserIdAndQuizIdAndState(String userId, String quizId, QuizAttemptStatus quizAttemptStatus)

    static interface UserQuizAttemptStats {
        @Nullable
        Boolean getIsAttemptAlreadyInProgress()
        @Nullable
        Integer getUserNumPreviousQuizAttempts()
        @Nullable
        Boolean getUserQuizPassed()
        @Nullable
        Date getUserLastQuizAttemptCompleted()
    }

    @Nullable
    @Query('''select
            (sum(case when quizAttempt.status = :inProgressStatus then 1 else 0 end) > 0) as isAttemptAlreadyInProgress, 
            (sum(case when quizAttempt.status = :passedStatus then 1 else 0 end) > 0) as userQuizPassed,
            sum(case when quizAttempt.completed is not null then 1 else 0 end) as userNumPreviousQuizAttempts,
            max(quizAttempt.completed) as userLastQuizAttemptCompleted   
        from UserQuizAttempt quizAttempt
        where quizAttempt.userId = :userId
            and quizAttempt.quizDefinitionRefId = :quizDefId
     ''')
    UserQuizAttemptStats getUserAttemptsStats(@Param('userId') String userId,
                                              @Param('quizDefId') Integer quizDefId,
                                              @Param('inProgressStatus') QuizAttemptStatus inProgressStatus,
                                              @Param('passedStatus') QuizAttemptStatus passedStatus)


    @Query('''select count(quizAttempt.id) > 0      
        from UserQuizAttempt quizAttempt, QuizDef quizDef
        where quizAttempt.quizDefinitionRefId = quizDef.id
            and quizAttempt.userId = ?1
            and quizAttempt.id = ?2
            and quizDef.quizId = ?3
     ''')
    boolean existsByUserIdAndIdAndQuizId(String userId, Integer id, String quizId)

    @Query('''select count(quizAttempt.id) > 0      
        from UserQuizAttempt quizAttempt, QuizDef quizDef
        where quizAttempt.quizDefinitionRefId = quizDef.id
            and quizAttempt.userId = ?1
            and quizAttempt.id = ?2
            and quizDef.quizId = ?3
            and quizAttempt.status = ?4
     ''')
    boolean checkQuizStatus(String userId, Integer id, String quizId, QuizAttemptStatus quizStatus)


    static interface QuizRun {
        Integer getAttemptId()
        String getUserId()
        @Nullable
        String getUserIdForDisplay()
        Date getStarted()
        @Nullable
        Date getCompleted()
        String getStatus()
        @Nullable
        String getUserTag()
        @Nullable
        String getFirstName()
        @Nullable
        String getLastName()
        @Nullable
        String getQuizType()
        @Nullable
        String getQuizName()
        @Nullable
        String getQuizId()

        @Nullable
        Integer getNumberCorrect()
        @Nullable
        Integer getTotalAnswers()
    }
    final static String FIND_QUIZ_RUNS_SQL = '''select quizAttempt.id                as attemptId,
                           quizAttempt.started           as started,
                           quizAttempt.completed         as completed,
                           case when quizDef.type = 'Survey' and quizAttempt.status = 'PASSED' then 'COMPLETED' else quizAttempt.status end as status,
                           userAttrs.user_id             as userId,
                           userAttrs.user_id_for_display as userIdForDisplay,
                           ut.value                      as userTag, 
                           userAttrs.first_name          as firstName,
                           userAttrs.last_name           as lastName,
                           quizDef.type                  as quizType,
                           quizDef.quiz_id               as quizId,
                           quizDef.name                  as quizName,
                           COALESCE(uqa.numberCorrect, 0) as numberCorrect,
                           COALESCE(uqa.totalAnswers, 0) as totalAnswers
                    from user_quiz_attempt quizAttempt
                        left join (
                                 select 
                                     user_quiz_attempt_ref_id,
                                     sum(case when status = 'CORRECT' then 1 else 0 end) as numberCorrect,
                                     count(*) as totalAnswers
                                 from user_quiz_question_attempt 
                                 group by user_quiz_attempt_ref_id
                             ) uqa on uqa.user_quiz_attempt_ref_id = quizAttempt.id,
                         quiz_definition quizDef,
                         user_attrs userAttrs
                             left join (SELECT ut.user_id, max(ut.value) AS value
                                        FROM user_tags ut
                                        WHERE lower(ut.key) = lower(:usersTableAdditionalUserTagKey)
                                        group by ut.user_id) ut ON ut.user_id = userAttrs.user_id
                    where quizAttempt.quiz_definition_ref_id = quizDef.id
                      and quizAttempt.user_id = userAttrs.user_id
                      and (quizAttempt.status = :quizAttemptStatus OR :quizAttemptStatus IS NULL)
                      and (quizAttempt.started >= :startDate and quizAttempt.started <= :endDate)
                      and (:userIdFilter = '' OR quizAttempt.user_id = :userIdFilter)
                      and (:nameQuery = '' OR lower(quizDef.name) like lower(CONCAT('%', :nameQuery, '%')))
                      and (lower(userAttrs.user_id_for_display) like lower(CONCAT('%', :userQuery, '%')) or
                      (lower(CONCAT(userAttrs.first_name, ' ', userAttrs.last_name, ' (',  userAttrs.user_id_for_display, ')')) like lower(CONCAT(\'%\', :userQuery, \'%\'))) OR
                      (lower(CONCAT(userAttrs.user_id_for_display, ' (', userAttrs.last_name, ', ', userAttrs.first_name,  ')')) like lower(CONCAT(\'%\', :userQuery, \'%\'))))
                      and quizDef.quiz_id in :quizIds
     '''

    @Query(value = FIND_QUIZ_RUNS_SQL, nativeQuery = true)
    Page<QuizRun> findQuizRuns(@Param('quizIds') List<String> quizIds,
                               @Param('userQuery') String userQuery,
                               @Param('userIdFilter') String userIdFilter,
                               @Param('nameQuery') String nameQuery,
                               @Param('usersTableAdditionalUserTagKey') String usersTableAdditionalUserTagKey,
                               @Nullable@Param('quizAttemptStatus') String quizAttemptStatus,
                               @Param('startDate') Date startDate,
                               @Param('endDate') Date endDate,
                               PageRequest pageRequest)

    @Query(value = FIND_QUIZ_RUNS_SQL, nativeQuery = true)
    Stream<QuizRun> streamQuizRuns(@Param('quizIds') List<String> quizIds,
                                   @Param('userQuery') String userQuery,
                                   @Param('userIdFilter') String userIdFilter,
                                   @Param('nameQuery') String nameQuery,
                                   @Param('usersTableAdditionalUserTagKey') String usersTableAdditionalUserTagKey,
                                   @Nullable@Param('quizAttemptStatus') String quizAttemptStatus,
                                   @Param('startDate') Date startDate,
                                   @Param('endDate') Date endDate,
                                   PageRequest pageRequest)

    @Query(value = '''
        select attempts.id as attemptId,
               attempts.status as status,
               attempts.started as started,
               attempts.completed as completed,
               quizDef.name as quizName,
               quizDef.quizId as quizId,
               quizDef.type as quizType
        from UserQuizAttempt attempts, QuizDef quizDef
        left join QuizSetting ucSetting on (ucSetting.quizRefId = quizDef.id and ucSetting.setting = 'user_community')
        where attempts.userId=:userId and 
            attempts.quizDefinitionRefId = quizDef.id and
            attempts.status != 'INPROGRESS' and
            lower(quizDef.name) LIKE lower(CONCAT('%', :quizNameQuery, '%')) and 
            ((ucSetting.value is null or lower(ucSetting.value) = 'false') or :isUserUCMember = true) and
            (:restrictToProject = false or quizDef.quizId in :proxyQuizIds)
     ''')
    @Nullable
    Page<MyQuizAttempt> findUserQuizAttempts(
            @Param('userId') String userId,
            @Param('quizNameQuery') String quizNameQuery,
            @Param('isUserUCMember') Boolean isUserUCMember,
            @Param('restrictToProject') boolean restrictToProject,
            @Param('proxyQuizIds') List<String> proxyQuizIds,
            PageRequest pageRequest)

    @Query('''select distinct quiz.quizId from UserQuizAttempt attempt, QuizDef quiz
            where attempt.userId = ?1 and attempt.quizDefinitionRefId = quiz.id and attempt.status != 'INPROGRESS' ''')
    List<String> findDistinctQuizIdsByUserId(String userId)

    @Nullable
    @Query('''select quizAttempt from UserQuizAttempt quizAttempt where quizAttempt.quizDefinitionRefId = ?1 and quizAttempt.status in ?2''')
    List<UserQuizAttempt> findByQuizRefIdByStatus(Integer quizRefId, List<QuizAttemptStatus> status, PageRequest pageRequest)

    @Nullable
    @Query('''select quizAttempt from UserQuizAttempt quizAttempt where quizAttempt.quizDefinitionRefId = ?1 and quizAttempt.userId = ?2 and quizAttempt.status in ?3''')
    List<UserQuizAttempt> findByQuizRefIdAndUserIdAndStatus(Long quizRefId, String userId, List<QuizAttemptStatus> status, PageRequest pageRequest)

    @Nullable
    @Query(value = '''SELECT attemptId, status, quizDefRefId, updated
            FROM (
                     SELECT attempt.id as attemptId, attempt.status as status, attempt.quiz_definition_ref_id as quizDefRefId, attempt.updated as updated,
                            ROW_NUMBER() OVER (PARTITION BY attempt.quiz_definition_ref_id ORDER BY attempt.updated DESC) AS rowNumber
                     FROM user_quiz_attempt attempt
                     WHERE attempt.quiz_definition_ref_id = any(:quizRefIds) AND attempt.user_id = :userId
                 ) sub
            WHERE rowNumber = 1''', nativeQuery = true)
    List<QuizToSkillDefRepo.QuizAttemptInfo> getLatestQuizAttemptsForUserByQuizIds(@Param("quizRefIds") Integer [] quizRefIds, @Param("userId") String userId)

    @Nullable
    @Query(value = '''SELECT attempt.id as attemptId, attempt.status as status, attempt.quiz_definition_ref_id as quizDefRefId, attempt.updated as updated
                     FROM user_quiz_attempt attempt
                     WHERE attempt.quiz_definition_ref_id = :quizRefId AND attempt.user_id = :userId ORDER BY attempt.updated DESC LIMIT 1''', nativeQuery = true)
    QuizToSkillDefRepo.QuizAttemptInfo getLatestQuizAttemptForUserByQuizId(@Param("quizRefId") Integer quizRefId, @Param("userId") String userId)


    List<UserQuizAttempt> findByUserIdAndQuizDefinitionRefIdAndStatus(String userId, Integer quizRefId, QuizAttemptStatus status)

    List<UserQuizAttempt> findByUserIdAndQuizDefinitionRefId(String userId, Integer quizRefId)

    @Nullable
    @Query('select q.userId from UserQuizAttempt q where q.id = ?1 and q.quizDefinitionRefId = ?2')
    String findUserIdByAttemptIdAndQuizDefinitionRefId(Integer attemptId, Integer quizRefId)

    @Query('''select q
              from UserQuizAttempt q, QuizToSkillDef qtoS
              where q.quizDefinitionRefId = qtoS.quizRefId
                    and qtoS.skillRefId in ?1
                    and q.status = ?2''')
    List<UserQuizAttempt> findByInSkillRefIdAndByStatus(List<Integer> skillRefIds, QuizAttemptStatus status, PageRequest pageRequest)

    @Query('''select q
              from UserQuizAttempt q, QuizToSkillDef qtoS
              where q.quizDefinitionRefId = qtoS.quizRefId
                    and qtoS.skillRefId = ?1
                    and q.userId = ?2
                    and q.status = ?3''')
    List<UserQuizAttempt> findBySkillRefIdAndUserIdAndByStatus(Integer skillRefId, String userId, QuizAttemptStatus status, PageRequest pageRequest)

    @Query('''select distinct qtoS.skillRefId
              from UserQuizAttempt q, QuizToSkillDef qtoS
              where q.quizDefinitionRefId = qtoS.quizRefId
                    and qtoS.skillRefId in ?1
                    and q.userId = ?2
                    and q.status = ?3''')
    List<Integer> findSkillRefIdsByUserIdAndStatus(List<Integer> skillRefIds, String userId, QuizAttemptStatus status)

    interface ProjectCleanupAttempt {
        Integer getId()
        String getStatus()
    }

    @Query(value = '''select attempt.id, attempt.status from user_quiz_attempt attempt
                      where attempt.user_id = ?2 and exists (
                          select 1 from quiz_to_skill_definition q
                          join skill_definition s on s.id = q.skill_ref_id
                          where q.quiz_ref_id = attempt.quiz_definition_ref_id
                            and s.project_id = ?1 and s.self_reporting_type = 'Quiz'
                      ) and attempt.status in ('PASSED', 'INPROGRESS', 'NEEDS_GRADING')
                      order by attempt.id''', nativeQuery = true)
    List<ProjectCleanupAttempt> findAttemptsForProjectCleanup(String projectId, String userId)

    interface DeletedProjectCleanupAttempt {
        Integer getAttemptId()
        Integer getQuizRefId()
        String getQuizId()
        String getStatus()
    }

    @Query(value = '''with deleted_attempts as (
                          delete from user_quiz_attempt attempt
                          where attempt.user_id = ?2 and attempt.status in ?3 and attempt.id in ?4
                            and exists (
                                select 1 from quiz_to_skill_definition q
                                join skill_definition s on s.id = q.skill_ref_id
                                where q.quiz_ref_id = attempt.quiz_definition_ref_id
                                  and s.project_id = ?1 and s.self_reporting_type = 'Quiz'
                            )
                           returning attempt.id, attempt.quiz_definition_ref_id, attempt.status
                       )
                       select d.id as "attemptId", d.quiz_definition_ref_id as "quizRefId",
                              q.quiz_id as "quizId", d.status
                       from deleted_attempts d join quiz_definition q on q.id = d.quiz_definition_ref_id''', nativeQuery = true)
    List<DeletedProjectCleanupAttempt> deleteAttemptsForProjectAndUser(String projectId, String userId, List<String> statuses, List<Integer> attemptIds)

    @Query(value = '''with deleted_attempts as (
                          delete from user_quiz_attempt
                          where quiz_definition_ref_id = ?1 and user_id = ?2 and status = 'PASSED'
                          returning id, quiz_definition_ref_id, status
                       )
                       select d.id as "attemptId", d.quiz_definition_ref_id as "quizRefId",
                              q.quiz_id as "quizId", d.status
                       from deleted_attempts d join quiz_definition q on q.id = d.quiz_definition_ref_id''', nativeQuery = true)
    List<DeletedProjectCleanupAttempt> deletePassedAttemptsForQuizAndUser(Integer quizRefId, String userId)

    static interface TagValueCount {
        String getTagValue()
        Integer getTagCount()
    }
    @Nullable
    @Query(value = '''select tags.value as tagValue, count(attempt.id) as tagCount
                    from user_quiz_attempt attempt,
                         quiz_definition quizDef,
                         user_tags tags
                    where attempt.user_id = tags.user_id
                        and attempt.quiz_definition_ref_id = quizDef.id
                      and (attempt.started >= ?3 and attempt.started <= ?4)
                      and quizDef.quiz_id = ?1
                      and tags.key = ?2
                    group by tags.value''', nativeQuery = true)
    List<TagValueCount> getUserTagCounts(String quizId, String userTag, Date startDate, Date endDate, PageRequest pageRequest)


    static interface DateCount {
        Date getDateVal()
        Integer getCount()
    }

    @Nullable
    @Query(value = '''select DATE_TRUNC ('day', attempt.started) as dateVal, count(attempt.id) as count
                from user_quiz_attempt attempt,
                quiz_definition quizDef
                where attempt.quiz_definition_ref_id = quizDef.id
                        and quizDef.quiz_id = ?1
                        and (attempt.started >= ?2 and attempt.started <= ?3)
                group by DATE_TRUNC ('day', attempt.started)
                order by dateVal''', nativeQuery = true)
    List<DateCount> getUsageOverTime(String quizId, Date startDate, Date endDate)

    static interface AttemptCounts {
        Integer getNumAttempts()
        Integer getNumQuizAttempts()
    }
    @Query('''select 
            count(*) as numAttempts,
            COALESCE(sum(case when quizDef.type = 'Quiz' then 1 else 0 end), 0) as numQuizAttempts 
        from UserQuizAttempt attempt, QuizDef quizDef 
        where attempt.userId = ?1
            and attempt.status in ('PASSED', 'FAILED')
            and attempt.quizDefinitionRefId = quizDef.id''')
    AttemptCounts getAttemptCountsForUser(String userId)

}
