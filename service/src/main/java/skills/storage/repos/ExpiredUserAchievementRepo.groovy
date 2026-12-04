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

import groovy.transform.CompileStatic
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageRequest
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.CrudRepository
import org.springframework.lang.Nullable
import org.springframework.data.repository.query.Param
import skills.controller.result.model.ExpiredSkillRes
import skills.storage.model.ExpiredUserAchievement

@CompileStatic
interface ExpiredUserAchievementRepo extends CrudRepository<ExpiredUserAchievement, Integer> {

    void deleteAllByProjectIdAndUserId(String projectId, String userId)

    @Modifying
    @Query(value = '''
        WITH expired_rows AS (
        DELETE FROM user_achievement
        WHERE
            skill_ref_id = :skillRefId AND user_id = :userId
        RETURNING user_id, project_id, skill_id, skill_ref_id, level, points_when_achieved, created, updated, expiration_notification_state)
                        INSERT INTO expired_user_achievement (user_id, project_id, skill_id, skill_ref_id, level, points_when_achieved, created, updated, expiration_notification_state)
                        SELECT user_id, project_id, skill_id, skill_ref_id, level, points_when_achieved, created, updated, expiration_notification_state FROM expired_rows;
    ''', nativeQuery = true)
    void expireAchievementsForSkillAndUser(@Param("skillRefId") Integer skillRefId, @Param("userId") String userId)

    // The attempt's audited update records the transition to PASSED. For graded attempts,
    // completed still records submission, and grade changes that keep the status do not update the attempt.
    @Query(value = '''select exists (
        select 1 from user_performed_skill where skill_ref_id = :skillRefId and user_id = :userId
            and (created >= :cutoff or updated >= :cutoff)
        union all
        select 1 from user_achievement where skill_ref_id = :skillRefId and user_id = :userId and created >= :cutoff
        union all
        select 1 from user_quiz_attempt attempt join quiz_to_skill_definition q on q.quiz_ref_id = attempt.quiz_definition_ref_id
            where q.skill_ref_id = :skillRefId and attempt.user_id = :userId and attempt.status = 'PASSED'
                and attempt.updated >= :cutoff
    )''', nativeQuery = true)
    boolean hasCalendarCreditSince(@Param('skillRefId') Integer skillRefId, @Param('userId') String userId, @Param('cutoff') Date cutoff)

    @Query(value = '''
        SELECT user_id FROM user_achievement WHERE skill_ref_id = :skillRefId
        UNION
        SELECT user_id FROM user_performed_skill WHERE skill_ref_id = :skillRefId
    ''', nativeQuery = true)
    List<String> findUsersWithAchievementsOrEvents(@Param("skillRefId") Integer skillRefId)

    @Modifying
    @Query(value = '''
        WITH expired_row AS (
        DELETE FROM user_achievement ua
        WHERE ua.id = ?1
        RETURNING user_id, project_id, skill_id, skill_ref_id, level, points_when_achieved, created, updated, expiration_notification_state)
                INSERT INTO expired_user_achievement (user_id, project_id, skill_id, skill_ref_id, level, points_when_achieved, created, updated, expiration_notification_state)
                SELECT user_id, project_id, skill_id, skill_ref_id, level, points_when_achieved, created, updated, expiration_notification_state FROM expired_row;
    ''', nativeQuery = true)
    int expireAchievementById(Integer id)

    interface DailyExpirationRow {
        Integer getAchievementId()
        Integer getSettingsId()
        String getUserId()
        boolean getExpired()
        boolean getWarn()
    }

    @Query(value = 'SELECT coalesce(max(id), 0) FROM user_achievement', nativeQuery = true)
    Integer findLatestAchievementId()

    @Query(value = '''
        WITH policy AS (
            SELECT * FROM jsonb_to_recordset(cast(:windows AS jsonb))
                AS settings(settings_id integer, skill_ref_id integer, expire_before timestamp, warn_before timestamp)
        ), page AS MATERIALIZED (
            SELECT ua.id, ua.user_id, ua.skill_ref_id, ua.expiration_notification_state,
                   policy.settings_id, policy.expire_before, policy.warn_before
            FROM user_achievement ua
            JOIN policy ON policy.skill_ref_id = ua.skill_ref_id
            WHERE ua.id >= :afterAchievementId AND ua.id <= :lastAchievementId
              AND (ua.id, policy.settings_id) > (:afterAchievementId, :afterSettingsId)
            ORDER BY ua.id, policy.settings_id
            LIMIT :pageSize
        )
        SELECT page.id AS "achievementId", page.settings_id AS "settingsId", page.user_id AS "userId",
               coalesce(latest.performed_on < page.expire_before, false) AS expired,
               coalesce(latest.performed_on >= page.expire_before AND latest.performed_on < page.warn_before
                   AND page.expiration_notification_state IS DISTINCT FROM :warningSent, false) AS warn
        FROM page
        LEFT JOIN LATERAL (
            SELECT max(ups.performed_on) AS performed_on
            FROM user_performed_skill ups
            WHERE ups.skill_ref_id = page.skill_ref_id AND ups.user_id = page.user_id
            GROUP BY ups.skill_ref_id, ups.user_id
        ) latest ON true
        ORDER BY page.id, page.settings_id
    ''', nativeQuery = true)
    List<DailyExpirationRow> scanDailyExpirationPage(@Param('windows') String windows,
                                                    @Param('warningSent') String warningSent,
                                                    @Param('afterAchievementId') Integer afterAchievementId,
                                                    @Param('afterSettingsId') Integer afterSettingsId,
                                                    @Param('lastAchievementId') Integer lastAchievementId,
                                                    @Param('pageSize') int pageSize)

    @Query(value = '''
       SELECT eua.userId as userId,
              eua.skillId as skillId, 
              eua.expiredOn as expiredOn, 
              skill.name as skillName, 
              userAttrs.userIdForDisplay as userIdForDisplay, 
              subjectDef.skillId as subjectId,
              userAttrs.firstName as firstName,
              userAttrs.lastName as lastName
       FROM ExpiredUserAchievement eua, SkillDef skill, UserAttrs userAttrs, SkillDef subjectDef, SkillRelDef srd
       WHERE eua.projectId = :projectId AND eua.skillId = skill.skillId AND eua.projectId = skill.projectId AND userAttrs.userId = eua.userId
       AND subjectDef = srd.parent AND 
           skill = srd.child AND
           (srd.type = 'RuleSetDefinition' or srd.type = 'GroupSkillToSubject') AND
           subjectDef.type = 'Subject'       
       AND (
         :userFilter is null OR lower(userAttrs.userIdForDisplay) like lower(concat('%', :userFilter, '%')) or
         (lower(CONCAT(userAttrs.firstName, ' ', userAttrs.lastName, ' (',  userAttrs.userIdForDisplay, ')')) like lower(CONCAT(\'%\', :userFilter, \'%\'))) OR
         (lower(CONCAT(userAttrs.userIdForDisplay, ' (', userAttrs.lastName, ', ', userAttrs.firstName,  ')')) like lower(CONCAT(\'%\', :userFilter, \'%\')))
       )
       AND(:skillNameFilter is null OR lower(skill.name) like lower(concat('%', :skillNameFilter, '%')))
    ''')
    Page<ExpiredSkillRes> findAllExpiredAchievements(@Param("projectId") String projectId,
                                                     @Param("userFilter") String userFilter,
                                                     @Param("skillNameFilter") String skillNameFilter, PageRequest pageRequest)

    @Query(value = '''
        SELECT eua
        FROM ExpiredUserAchievement eua
        WHERE eua.projectId = :projectId AND eua.skillId = :skillId AND eua.userId = :userId
        ORDER BY eua.expiredOn DESC LIMIT 1
    ''')
    @Nullable
    ExpiredUserAchievement findMostRecentExpirationForSkill(@Param("projectId") String projectId, @Param("userId") String userId, @Param("skillId") String skillId)

    @Query(value = '''
        SELECT eua
        FROM ExpiredUserAchievement eua
        WHERE eua.projectId = :projectId AND eua.skillId IN (:skills) AND eua.userId = :userId
    ''')
    @Nullable
    List<ExpiredUserAchievement> findMostRecentExpirationForAllSkills(@Param("projectId") String projectId, @Param("userId") String userId, @Param("skills") List<String> skills)

    @Modifying
    @Query('''update UserAchievement set expirationNotificationState = 'NONE' where skillRefId = :skillRefId and userId = :userId''')
    void resetExpirationNotificationState(@Param("skillRefId") Integer skillRefId, @Param("userId") String userId)
}
