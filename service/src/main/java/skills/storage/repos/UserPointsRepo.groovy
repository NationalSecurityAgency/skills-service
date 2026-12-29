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

import com.fasterxml.jackson.annotation.JsonIgnore
import groovy.transform.CompileStatic
import jakarta.persistence.QueryHint
import org.hibernate.jpa.AvailableHints
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.jpa.repository.QueryHints
import org.springframework.data.repository.CrudRepository
import org.springframework.data.repository.query.Param
import org.springframework.lang.Nullable
import skills.controller.result.model.GlobalBadgeUser
import skills.controller.result.model.ProjectUser
import skills.storage.model.SkillRelDef
import skills.storage.model.UserPoints

import java.time.LocalDateTime
import java.util.stream.Stream

@CompileStatic
interface UserPointsRepo extends CrudRepository<UserPoints, Integer> {

    // Keep the invite-only check consistent across the native quiz credit backfill queries.
    static final String QUIZ_CREDIT_PROJECT_ACCESS = '''
               and (not exists (
                     select 1 from settings s
                     where lower(s.project_id) = lower(skill.project_id) and s.setting = 'invite_only'
                       and s.type = 'Project' and s.setting_group is null and s.user_ref_id is null
                       and lower(s.value) in ('true', 'enabled', 'enable', 'on')
                    ) or exists (
                      select 1 from user_roles ur
                      where ur.user_id = q_attempt.user_id
                        and (ur.role_name = 'ROLE_SUPER_DUPER_USER'
                             or (ur.project_id = skill.project_id
                                 and ur.role_name in ('ROLE_PRIVATE_PROJECT_USER', 'ROLE_PROJECT_ADMIN')))
                    ))
    '''

    @Nullable
    UserPoints findByProjectIdAndUserIdAndSkillId(String projectId, String userId, @Nullable String skillId)

    // Points, completion, and the latest credited event are read from one source snapshot.
    @Query(value = '''select coalesce(source.points / original.point_increment, 0) * imported.point_increment as points,
                            achievement.achieved_on as achievedOn,
                            achievement.points_when_achieved as pointsWhenAchieved,
                            (select max(event.performed_on) from user_performed_skill event
                             where event.skill_ref_id = original.id and event.user_id = :userId) as performedOn
                     from skill_definition imported
                     join skill_definition original on original.id = imported.copied_from_skill_ref
                     left join user_points source on source.skill_ref_id = original.id and source.user_id = :userId
                     left join user_achievement achievement on achievement.skill_ref_id = original.id
                          and achievement.user_id = :userId and achievement.level is null
                     where imported.id = :skillRefId''', nativeQuery = true)
    @Nullable
    ImportedCreditSnapshot readImportedCredit(@Param('userId') String userId, @Param('skillRefId') Integer skillRefId)

    interface ImportedCreditSnapshot {
        Integer getPoints()
        @Nullable
        Date getAchievedOn()
        @Nullable
        Integer getPointsWhenAchieved()
        @Nullable
        Date getPerformedOn()
    }

    @Modifying
    @Query(value = '''insert into user_points(user_id, project_id, skill_id, skill_ref_id, points, created, updated)
                     values (:userId, :projectId, :skillId, :skillRefId, :points, :creditDate, :creditDate)
                     on conflict (project_id, skill_id, user_id) do update
                     set points = excluded.points, updated = excluded.updated
                     where user_points.points <> excluded.points''', nativeQuery = true)
    void reconcileImportedPoints(@Param('userId') String userId, @Param('projectId') String projectId,
                                 @Param('skillId') String skillId, @Param('skillRefId') Integer skillRefId,
                                 @Param('points') Integer points, @Param('creditDate') Date creditDate)

    // Activation schedules only discrepancies, including work for previously enabled imports.
    // This also recovers an earlier copy window after a failed/retried finalization.
    @Query(value = '''with imports as (
                         select * from skill_definition
                         where project_id = :projectId and enabled = 'true' and copied_from_skill_ref is not null
                     )
                     select distinct imported.id as skillRefId, users.user_id as userId
                     from imports imported
                     join skill_definition original on original.id = imported.copied_from_skill_ref
                     cross join lateral (
                         select user_id from user_points where skill_ref_id in (original.id, imported.id)
                         union select user_id from user_achievement where skill_ref_id in (original.id, imported.id) and level is null
                     ) users
                     left join user_points source on source.skill_ref_id = original.id and source.user_id = users.user_id
                     left join user_points destination on destination.skill_ref_id = imported.id and destination.user_id = users.user_id
                     left join user_achievement source_award on source_award.skill_ref_id = original.id and source_award.user_id = users.user_id and source_award.level is null
                     left join user_achievement destination_award on destination_award.skill_ref_id = imported.id and destination_award.user_id = users.user_id and destination_award.level is null
                     where (imported.project_id = original.project_id
                         or exists(select 1 from project_participation p where p.project_id = :projectId and p.user_id = users.user_id)
                         or exists(select 1 from user_performed_skill e where e.project_id = :projectId and e.user_id = users.user_id))
                       and (not exists(select 1 from settings s where s.project_id = :projectId and s.setting = 'user_community' and s.value = 'true')
                         or exists(select 1 from user_tags t where t.user_id = users.user_id and t.key = :userCommunityUserTagKey and t.value = :userCommunityUserTagValue))
                       and (coalesce(destination.points, 0) <> coalesce(source.points / original.point_increment, 0) * imported.point_increment
                         or source_award.achieved_on is distinct from destination_award.achieved_on)
                     order by imported.id, users.user_id''', nativeQuery = true)
    Stream<ImportedCreditDiscrepancy> findCatalogCreditDiscrepancies(@Param('projectId') String projectId,
            @Param('userCommunityUserTagKey') String userCommunityUserTagKey,
            @Param('userCommunityUserTagValue') String userCommunityUserTagValue)

    interface ImportedCreditDiscrepancy {
        Integer getSkillRefId()
        String getUserId()
    }

    @Modifying
    @Query(value = '''INSERT INTO user_points(user_id, project_id, skill_id, skill_ref_id, points)
            SELECT up.user_id, toDef.project_id, toDef.skill_id, toDef.id, (toDef.point_increment * (up.points / fromDef.point_increment))
            FROM user_points up, skill_definition toDef, skill_definition fromDef
            WHERE
                    toDef.project_id = :toProjectId and
                    toDef.copied_from_skill_ref = up.skill_ref_id and
                    toDef.copied_from_skill_ref = fromDef.id and
                    up.skill_ref_id in (:fromSkillRefIds)
                    and (toDef.project_id = fromDef.project_id
                      or exists(select 1 from user_performed_skill localEvent where localEvent.project_id = toDef.project_id and localEvent.user_id = up.user_id)
                      or exists(select 1 from project_participation participant where participant.project_id = toDef.project_id and participant.user_id = up.user_id))
                   and (not exists(
                        select 1
                        from settings s
                        where s.project_id = toDef.project_id
                          and s.setting = 'user_community' and s.value = 'true'
                       ) or (exists(
                        select 1
                        from user_tags ut
                        where ut.user_id = up.user_id
                          and ut.key = :userCommunityUserTagKey and ut.value = :userCommunityUserTagValue
                       )))     
             ON CONFLICT (project_id, skill_id, user_id) DO UPDATE SET points = excluded.points
             WHERE user_points.points <> excluded.points
                ''', nativeQuery = true)
    void copySkillUserPointsToTheImportedProjects(@Param('toProjectId') String toProjectId, @Param('fromSkillRefIds') List<Integer> fromSkillRefIds, @Param('userCommunityUserTagKey') String userCommunityUserTagKey, @Param('userCommunityUserTagValue') String userCommunityUserTagValue)

    @Modifying
    @Query(value = '''INSERT INTO user_points(user_id, project_id, skill_id, skill_ref_id, points)
            SELECT up.user_id, toDef.project_id, toDef.skill_id, toDef.id, (toDef.point_increment * (up.points / fromDef.point_increment))
            FROM user_points up, skill_definition toDef, skill_definition fromDef
            WHERE
                    toDef.project_id = :toProjectId and
                    toDef.copied_from_skill_ref = up.skill_ref_id and
                    toDef.copied_from_skill_ref = fromDef.id and
                    up.skill_ref_id in (:fromSkillRefIds) and 
                    toDef.enabled = 'true' and
                    up.user_id = :userId
             ON CONFLICT (project_id, skill_id, user_id) DO UPDATE SET points = excluded.points
             WHERE user_points.points <> excluded.points
                ''', nativeQuery = true)
    void copySingleUserSkillUserPointsToTheImportedProjects(@Param('userId') String userId, @Param('toProjectId') String toProjectId, @Param('fromSkillRefIds') List<Integer> fromSkillRefIds)

    static final String INSERT_QUIZ_SKILL_POINTS = '''
            insert into user_points (user_id, project_id, skill_ref_id, skill_id, points, created, updated)
            select q_attempt.user_id     as user_id,
                   skill.project_id      as project_id,
                   skill.id              as skill_ref_id,
                   skill.skill_id        as skill_id,
                   skill.point_increment as points,
                   q_attempt.completed   as created,
                   q_attempt.completed   as updated
            from user_quiz_attempt q_attempt,
                 quiz_to_skill_definition q_to_s,
                 skill_definition skill
            where q_attempt.status = 'PASSED'
              and q_attempt.id = (select inner_attempt.id from user_quiz_attempt inner_attempt where inner_attempt.quiz_definition_ref_id = :quizRefId and q_attempt.user_id = inner_attempt.user_id order by inner_attempt.updated desc limit 1)
              and q_attempt.quiz_definition_ref_id = :quizRefId
              and skill.id = :skillRefId
              and q_to_s.quiz_ref_id = q_attempt.quiz_definition_ref_id
              and q_to_s.skill_ref_id = skill.id
               ''' + QUIZ_CREDIT_PROJECT_ACCESS + '''
              and (not exists(
                    select 1
                    from settings s
                    where s.project_id = skill.project_id
                      and s.setting = 'user_community' and s.value = 'true'
                   ) or (exists(
                    select 1
                    from user_tags ut
                    where ut.user_id = q_attempt.user_id
                      and ut.key = :userCommunityUserTagKey and ut.value = :userCommunityUserTagValue
                   )))
              and not exists (
                  select 1
                  FROM skill_definition sdParent,
                       skill_relationship_definition srd,
                       skill_definition sdChild
                       LEFT JOIN user_achievement ua
                         ON sdChild.project_id = ua.project_id AND sdChild.skill_id = ua.skill_id AND ua.user_id = q_attempt.user_id
                  WHERE srd.parent_ref_id = sdParent.id
                    AND srd.child_ref_id = sdChild.id
                    AND srd.type = 'Dependence'
                    AND (
                      sdParent.id = :skillRefId
                      OR sdParent.id IN (
                        SELECT badge.id
                        FROM skill_definition badge,
                             skill_relationship_definition badge_to_skill,
                             skill_definition skill
                        WHERE badge_to_skill.parent_ref_id = badge.id
                          AND badge_to_skill.child_ref_id = skill.id
                          AND badge_to_skill.type = 'BadgeRequirement'
                          AND skill.id = :skillRefId
                      )
                    )
                    AND ua.skill_id IS NULL
                )     
              and not exists(
                    select 1
                    from user_points innerUP
                    where skill.id = innerUP.skill_ref_id
                      and q_attempt.user_id = innerUP.user_id
                 )'''

    static final String INSERT_COPIED_PROJECT_QUIZ_POINTS = '''
            insert into user_points (user_id, project_id, skill_ref_id, skill_id, points, created, updated)
            select q_attempt.user_id     as user_id,
                   skill.project_id      as project_id,
                   skill.id              as skill_ref_id,
                   skill.skill_id        as skill_id,
                   skill.point_increment as points,
                   q_attempt.completed   as created,
                   q_attempt.completed   as updated
            from user_quiz_attempt q_attempt,
                 quiz_to_skill_definition q_to_s,
                 skill_definition skill
            where q_attempt.status = 'PASSED'
              and skill.project_id = :projectId
              and q_to_s.quiz_ref_id = q_attempt.quiz_definition_ref_id
              and q_to_s.skill_ref_id = skill.id
               ''' + QUIZ_CREDIT_PROJECT_ACCESS + '''
              and (not exists(
                    select 1
                    from settings s
                    where s.project_id = skill.project_id
                      and s.setting = 'user_community' and s.value = 'true'
                   ) or (exists(
                    select 1
                    from user_tags ut
                    where ut.user_id = q_attempt.user_id
                      and ut.key = :userCommunityUserTagKey and ut.value = :userCommunityUserTagValue
                   )))
              and not exists (
                  select 1
                  FROM skill_definition sdParent,
                       skill_relationship_definition srd,
                       skill_definition sdChild
                       LEFT JOIN user_achievement ua
                         ON sdChild.project_id = ua.project_id AND sdChild.skill_id = ua.skill_id AND ua.user_id = q_attempt.user_id
                  WHERE srd.parent_ref_id = sdParent.id
                    AND srd.child_ref_id = sdChild.id
                    AND srd.type = 'Dependence'
                    AND (
                      sdParent.id = skill.id
                      OR sdParent.id IN (
                        SELECT badge.id
                        FROM skill_definition badge,
                             skill_relationship_definition badge_to_skill,
                             skill_definition badgeSkill
                        WHERE badge_to_skill.parent_ref_id = badge.id
                          AND badge_to_skill.child_ref_id = badgeSkill.id
                          AND badge_to_skill.type = 'BadgeRequirement'
                          AND skill.id = skill.id
                      )
                    )
                    AND ua.skill_id IS NULL
                )
              and not exists(
                    select 1
                    from user_points innerUP
                    where skill.id = innerUP.skill_ref_id
                      and q_attempt.user_id = innerUP.user_id
                 )'''

    static final String INSERT_QUIZ_SKILL_PERFORMANCES = '''
            insert into user_performed_skill (user_id, project_id, skill_ref_id, skill_id, performed_on)
            select q_attempt.user_id     as user_id,
                   skill.project_id      as project_id,
                   skill.id              as skill_ref_id,
                   skill.skill_id        as skill_id,
                   q_attempt.completed   as performed_on
            from user_quiz_attempt q_attempt,
                 quiz_to_skill_definition q_to_s,
                 skill_definition skill
            where q_attempt.status = 'PASSED'
              and q_attempt.id = (select inner_attempt.id from user_quiz_attempt inner_attempt where inner_attempt.quiz_definition_ref_id = :quizRefId and q_attempt.user_id = inner_attempt.user_id order by inner_attempt.updated desc limit 1)
              and q_attempt.quiz_definition_ref_id = :quizRefId
              and skill.id = :skillRefId
              and q_to_s.quiz_ref_id = q_attempt.quiz_definition_ref_id
              and q_to_s.skill_ref_id = skill.id
               ''' + QUIZ_CREDIT_PROJECT_ACCESS + '''
              and (not exists(
                    select 1
                    from settings s
                    where s.project_id = skill.project_id
                      and s.setting = 'user_community' and s.value = 'true'
                   ) or (exists(
                    select 1
                    from user_tags ut
                    where ut.user_id = q_attempt.user_id
                      and ut.key = :userCommunityUserTagKey and ut.value = :userCommunityUserTagValue
                   )))
              and not exists (
                  select 1
                  FROM skill_definition sdParent,
                       skill_relationship_definition srd,
                       skill_definition sdChild
                       LEFT JOIN user_achievement ua
                         ON sdChild.project_id = ua.project_id AND sdChild.skill_id = ua.skill_id AND ua.user_id = q_attempt.user_id
                  WHERE srd.parent_ref_id = sdParent.id
                    AND srd.child_ref_id = sdChild.id
                    AND srd.type = 'Dependence'
                    AND (
                      sdParent.id = :skillRefId
                      OR sdParent.id IN (
                        SELECT badge.id
                        FROM skill_definition badge,
                             skill_relationship_definition badge_to_skill,
                             skill_definition skill
                        WHERE badge_to_skill.parent_ref_id = badge.id
                          AND badge_to_skill.child_ref_id = skill.id
                          AND badge_to_skill.type = 'BadgeRequirement'
                          AND skill.id = :skillRefId
                      )
                    )
                    AND ua.skill_id IS NULL
                )
              and not exists(
                    select 1
                    from user_performed_skill innerUP
                    where skill.id = innerUP.skill_ref_id
                      and q_attempt.user_id = innerUP.user_id
                 )'''

    static final String INSERT_COPIED_PROJECT_QUIZ_PERFORMANCES = '''
            insert into user_performed_skill (user_id, project_id, skill_ref_id, skill_id, performed_on)
            select q_attempt.user_id     as user_id,
                   skill.project_id      as project_id,
                   skill.id              as skill_ref_id,
                   skill.skill_id        as skill_id,
                   q_attempt.completed   as performed_on
            from user_quiz_attempt q_attempt,
                 quiz_to_skill_definition q_to_s,
                 skill_definition skill
            where q_attempt.status = 'PASSED'
              and skill.project_id = :projectId
              and q_to_s.quiz_ref_id = q_attempt.quiz_definition_ref_id
              and q_to_s.skill_ref_id = skill.id
               ''' + QUIZ_CREDIT_PROJECT_ACCESS + '''
              and (not exists(
                    select 1
                    from settings s
                    where s.project_id = skill.project_id
                      and s.setting = 'user_community' and s.value = 'true'
                   ) or (exists(
                    select 1
                    from user_tags ut
                    where ut.user_id = q_attempt.user_id
                      and ut.key = :userCommunityUserTagKey and ut.value = :userCommunityUserTagValue
                   )))
              and not exists (
                  select 1
                  FROM skill_definition sdParent,
                       skill_relationship_definition srd,
                       skill_definition sdChild
                       LEFT JOIN user_achievement ua
                         ON sdChild.project_id = ua.project_id AND sdChild.skill_id = ua.skill_id AND ua.user_id = q_attempt.user_id
                  WHERE srd.parent_ref_id = sdParent.id
                    AND srd.child_ref_id = sdChild.id
                    AND srd.type = 'Dependence'
                    AND (
                      sdParent.id = skill.id
                      OR sdParent.id IN (
                        SELECT badge.id
                        FROM skill_definition badge,
                             skill_relationship_definition badge_to_skill,
                             skill_definition badgeSkill
                        WHERE badge_to_skill.parent_ref_id = badge.id
                          AND badge_to_skill.child_ref_id = badgeSkill.id
                          AND badge_to_skill.type = 'BadgeRequirement'
                          AND skill.id = skill.id
                      )
                    )
                    AND ua.skill_id IS NULL
                )
              and not exists(
                    select 1
                    from user_performed_skill innerUP
                    where skill.id = innerUP.skill_ref_id
                      and q_attempt.user_id = innerUP.user_id
                 )'''

    static final String INSERT_QUIZ_SKILL_ACHIEVEMENTS = '''
            insert into user_achievement (user_id, project_id, skill_ref_id, skill_id, points_when_achieved, notified, achieved_on)
            select q_attempt.user_id     as user_id,
                   skill.project_id      as project_id,
                   skill.id              as skill_ref_id,
                   skill.skill_id        as skill_id,
                   skill.point_increment as points_when_achieved,
                   'false'               as notified,
                   q_attempt.completed   as achieved_on
            from user_quiz_attempt q_attempt,
                 quiz_to_skill_definition q_to_s,
                 skill_definition skill
            where q_attempt.status = 'PASSED'
              and q_attempt.id = (select inner_attempt.id from user_quiz_attempt inner_attempt where inner_attempt.quiz_definition_ref_id = :quizRefId and q_attempt.user_id = inner_attempt.user_id order by inner_attempt.updated desc limit 1)
              and q_attempt.quiz_definition_ref_id = :quizRefId
              and skill.id = :skillRefId
              and q_to_s.quiz_ref_id = q_attempt.quiz_definition_ref_id
              and q_to_s.skill_ref_id = skill.id
               ''' + QUIZ_CREDIT_PROJECT_ACCESS + '''
              and (not exists(
                    select 1
                    from settings s
                    where s.project_id = skill.project_id
                      and s.setting = 'user_community' and s.value = 'true'
                   ) or (exists(
                    select 1
                    from user_tags ut
                    where ut.user_id = q_attempt.user_id
                      and ut.key = :userCommunityUserTagKey and ut.value = :userCommunityUserTagValue
                   )))
              and not exists (
                  select 1
                  FROM skill_definition sdParent,
                       skill_relationship_definition srd,
                       skill_definition sdChild
                       LEFT JOIN user_achievement ua
                         ON sdChild.project_id = ua.project_id AND sdChild.skill_id = ua.skill_id AND ua.user_id = q_attempt.user_id
                  WHERE srd.parent_ref_id = sdParent.id
                    AND srd.child_ref_id = sdChild.id
                    AND srd.type = 'Dependence'
                    AND (
                      sdParent.id = :skillRefId
                      OR sdParent.id IN (
                        SELECT badge.id
                        FROM skill_definition badge,
                             skill_relationship_definition badge_to_skill,
                             skill_definition skill
                        WHERE badge_to_skill.parent_ref_id = badge.id
                          AND badge_to_skill.child_ref_id = skill.id
                          AND badge_to_skill.type = 'BadgeRequirement'
                          AND skill.id = :skillRefId
                      )
                    )
                    AND ua.skill_id IS NULL
                )
              and not exists(
                    select 1
                    from user_achievement innerUP
                    where skill.id = innerUP.skill_ref_id
                      and q_attempt.user_id = innerUP.user_id
                 )'''

    static final String INSERT_COPIED_PROJECT_QUIZ_ACHIEVEMENTS = '''
            insert into user_achievement (user_id, project_id, skill_ref_id, skill_id, points_when_achieved, notified, achieved_on)
            select q_attempt.user_id     as user_id,
                   skill.project_id      as project_id,
                   skill.id              as skill_ref_id,
                   skill.skill_id        as skill_id,
                   skill.point_increment as points_when_achieved,
                   'false'               as notified,
                   q_attempt.completed   as achieved_on
            from user_quiz_attempt q_attempt,
                 quiz_to_skill_definition q_to_s,
                 skill_definition skill
            where q_attempt.status = 'PASSED'
              and skill.project_id = :projectId
              and q_to_s.quiz_ref_id = q_attempt.quiz_definition_ref_id
              and q_to_s.skill_ref_id = skill.id
               ''' + QUIZ_CREDIT_PROJECT_ACCESS + '''
              and (not exists(
                    select 1
                    from settings s
                    where s.project_id = skill.project_id
                      and s.setting = 'user_community' and s.value = 'true'
                   ) or (exists(
                    select 1
                    from user_tags ut
                    where ut.user_id = q_attempt.user_id
                      and ut.key = :userCommunityUserTagKey and ut.value = :userCommunityUserTagValue
                   )))
              and not exists (
                  select 1
                  FROM skill_definition sdParent,
                       skill_relationship_definition srd,
                       skill_definition sdChild
                       LEFT JOIN user_achievement ua
                         ON sdChild.project_id = ua.project_id AND sdChild.skill_id = ua.skill_id AND ua.user_id = q_attempt.user_id
                  WHERE srd.parent_ref_id = sdParent.id
                    AND srd.child_ref_id = sdChild.id
                    AND srd.type = 'Dependence'
                    AND (
                      sdParent.id = skill.id
                      OR sdParent.id IN (
                        SELECT badge.id
                        FROM skill_definition badge,
                             skill_relationship_definition badge_to_skill,
                             skill_definition badgeSkill
                        WHERE badge_to_skill.parent_ref_id = badge.id
                          AND badge_to_skill.child_ref_id = badgeSkill.id
                          AND badge_to_skill.type = 'BadgeRequirement'
                          AND skill.id = skill.id
                      )
                    )
                    AND ua.skill_id IS NULL
                )
              and not exists(
                    select 1
                    from user_achievement innerUP
                    where skill.id = innerUP.skill_ref_id
                      and q_attempt.user_id = innerUP.user_id
                 )'''

    static final String INSERT_QUIZ_SKILL_EVENTS = '''
            insert into user_events (user_id, project_id, skill_ref_id, event_time, event_type, count, week_number)
            select q_attempt.user_id     as user_id,
                   skill.project_id      as project_id,
                   skill.id              as skill_ref_id,
                   DATE_TRUNC('day', q_attempt.completed)   as event_time,
                   'DAILY'               as event_type,
                   1                     as count,
                   trunc((extract(epoch from date_trunc('week',q_attempt.completed)))/604800) as weeks
            from user_quiz_attempt q_attempt,
                 quiz_to_skill_definition q_to_s,
                 skill_definition skill
            where q_attempt.status = 'PASSED'
              and q_attempt.id = (select inner_attempt.id from user_quiz_attempt inner_attempt where inner_attempt.quiz_definition_ref_id = :quizRefId and q_attempt.user_id = inner_attempt.user_id order by inner_attempt.updated desc limit 1)
              and q_attempt.quiz_definition_ref_id = :quizRefId
              and skill.id = :skillRefId
              and q_to_s.quiz_ref_id = q_attempt.quiz_definition_ref_id
              and q_to_s.skill_ref_id = skill.id
              ''' + QUIZ_CREDIT_PROJECT_ACCESS + '''
              and (not exists(
                    select 1
                    from settings s
                    where s.project_id = skill.project_id
                      and s.setting = 'user_community' and s.value = 'true'
                   ) or (exists(
                    select 1
                    from user_tags ut
                    where ut.user_id = q_attempt.user_id
                      and ut.key = :userCommunityUserTagKey and ut.value = :userCommunityUserTagValue
                   )))
              and not exists (
                  select 1
                  FROM skill_definition sdParent,
                       skill_relationship_definition srd,
                       skill_definition sdChild
                       LEFT JOIN user_achievement ua
                         ON sdChild.project_id = ua.project_id AND sdChild.skill_id = ua.skill_id AND ua.user_id = q_attempt.user_id
                  WHERE srd.parent_ref_id = sdParent.id
                    AND srd.child_ref_id = sdChild.id
                    AND srd.type = 'Dependence'
                    AND (
                      sdParent.id = :skillRefId
                      OR sdParent.id IN (
                        SELECT badge.id
                        FROM skill_definition badge,
                             skill_relationship_definition badge_to_skill,
                             skill_definition skill
                        WHERE badge_to_skill.parent_ref_id = badge.id
                          AND badge_to_skill.child_ref_id = skill.id
                          AND badge_to_skill.type = 'BadgeRequirement'
                          AND skill.id = :skillRefId
                      )
                    )
                    AND ua.skill_id IS NULL
                )
              and not exists(
                    select 1
                    from user_events innerUP
                    where skill.id = innerUP.skill_ref_id
                      and q_attempt.user_id = innerUP.user_id
                )'''

    // Use one database snapshot for all credit records, including the learner's project access.
    @Modifying
    @Query(value = 'with performances as (' + INSERT_QUIZ_SKILL_PERFORMANCES +
                   '), points as (' + INSERT_QUIZ_SKILL_POINTS +
                   '), achievements as (' + INSERT_QUIZ_SKILL_ACHIEVEMENTS + ') ' +
                   INSERT_QUIZ_SKILL_EVENTS, nativeQuery = true)
    void backfillQuizSkillCredit(@Param('quizRefId') Integer quizRefId, @Param('skillRefId') Integer skillRefId,
                                @Param('userCommunityUserTagKey') String userCommunityUserTagKey,
                                @Param('userCommunityUserTagValue') String userCommunityUserTagValue)

    @Modifying
    @Query(value = 'with performances as (' + INSERT_COPIED_PROJECT_QUIZ_PERFORMANCES +
                   '), points as (' + INSERT_COPIED_PROJECT_QUIZ_POINTS + ') ' +
                   INSERT_COPIED_PROJECT_QUIZ_ACHIEVEMENTS, nativeQuery = true)
    void backfillCopiedProjectQuizCredit(@Param('projectId') String projectId,
                                         @Param('userCommunityUserTagKey') String userCommunityUserTagKey,
                                         @Param('userCommunityUserTagValue') String userCommunityUserTagValue)

    @Modifying
    @Query(value = '''INSERT INTO user_points(user_id, points, project_id)
            SELECT up.user_id, sum(points) as points, max(up.project_id) as project_id
            FROM user_points up, skill_definition sd
            WHERE
                    up.project_id = :toProjectId and
                    sd.project_id = :toProjectId and sd.id = up.skill_ref_id and sd.type = 'Skill'
            and (not exists(select 1 from skill_definition imported where imported.project_id = :toProjectId and imported.copied_from_project_id <> imported.project_id)
              or exists(select 1 from user_performed_skill e where e.project_id = :toProjectId and e.user_id = up.user_id)
              or exists(select 1 from project_participation p where p.project_id = :toProjectId and p.user_id = up.user_id))
            and not exists (select 1 from user_points innerUP where up.project_id = innerUP.project_id and up.user_id = innerUP.user_id and innerUP.skill_id is null)
            group by up.user_id;
            ''', nativeQuery = true)
    void createProjectUserPointsForTheNewUsers(@Param('toProjectId') String toProjectId)

    @Modifying
    @Query(value = '''INSERT INTO user_points(user_id, points, project_id)
            SELECT up.user_id, sum(points) as points, max(up.project_id) as project_id
            FROM user_points up, skill_definition sd
            WHERE
                    up.project_id = :toProjectId and
                    up.user_id = :userId and
                    sd.project_id = :toProjectId and sd.id = up.skill_ref_id and sd.type = 'Skill'
            and not exists (select 1 from user_points innerUP where up.project_id = innerUP.project_id and up.user_id = innerUP.user_id and innerUP.skill_id is null)
            group by up.user_id;
            ''', nativeQuery = true)
    void createProjectUserPointsForSingleNewUser(@Param('userId') String userId, @Param('toProjectId') String toProjectId)

    @Modifying
    @Query(value = '''INSERT INTO user_points(user_id, points, project_id, skill_id, skill_ref_id)
        SELECT up.user_id, sum(points) as points, max(up.project_id) as project_id, max(subject.skill_id) as skill_id, max(subject.id) as skill_ref_id
        FROM user_points up, skill_definition subject, skill_relationship_definition srd, skill_definition sd
        WHERE
          up.project_id = :toProjectId
          and subject.project_id = :toProjectId and subject.skill_id = :toSubjectId
          and subject.id = srd.parent_ref_id and sd.id = srd.child_ref_id and srd.type in ('RuleSetDefinition', 'GroupSkillToSubject')
          and sd.id = up.skill_ref_id
          and (not exists(select 1 from skill_definition imported where imported.project_id = :toProjectId and imported.copied_from_project_id <> imported.project_id)
            or exists(select 1 from user_performed_skill e where e.project_id = :toProjectId and e.user_id = up.user_id)
            or exists(select 1 from project_participation p where p.project_id = :toProjectId and p.user_id = up.user_id))
          and not exists (
            select 1 from user_points innerUP
            where
              up.project_id = innerUP.project_id
              and innerUP.skill_id = :toSubjectId
              and up.user_id = innerUP.user_id
          )
        group by up.user_id;
            ''', nativeQuery = true)
    Integer createSubjectUserPointsForTheNewUsers(@Param('toProjectId') String toProjectId, @Param('toSubjectId') String toSubjectId)

    @Modifying
    @Query(value = '''INSERT INTO user_points(user_id, points, project_id, skill_id, skill_ref_id)
        SELECT up.user_id, sum(points) as points, max(up.project_id) as project_id, max(subject.skill_id) as skill_id, max(subject.id) as skill_ref_id
        FROM user_points up, skill_definition subject, skill_relationship_definition srd, skill_definition sd
        WHERE
          up.project_id = :toProjectId
          and subject.project_id = :toProjectId and subject.skill_id = :toSubjectId
          and subject.id = srd.parent_ref_id and sd.id = srd.child_ref_id and srd.type in ('RuleSetDefinition', 'GroupSkillToSubject')
          and sd.id = up.skill_ref_id
          and up.user_id = :userId
          and not exists (
            select 1 from user_points innerUP
            where
              up.project_id = innerUP.project_id
              and innerUP.skill_id = :toSubjectId
              and up.user_id = innerUP.user_id
          )
        group by up.user_id;
            ''', nativeQuery = true)
    Integer createSubjectUserPointsForSingleNewUser(@Param('userId') String userId, @Param('toProjectId') String toProjectId, @Param('toSubjectId') String toSubjectId)

    @Nullable
    @Query('''SELECT p.points as points from UserPoints p where p.projectId=?1 and p.userId=?2 and p.skillId is null''')
    Integer findPointsByProjectIdAndUserId(String projectId, String userId)

    @Nullable
    @Query('''SELECT p.points as points from UserPoints p where p.projectId=?1 and p.userId=?2 and p.skillId=?3''')
    Integer findPointsByProjectIdAndUserIdAndSkillId(String projectId, String userId, String skillId)


    static interface RankedUserRes {
        String getUserId()
        String getUserIdForDisplay()
        @Nullable
        String getUserFirstName()
        @Nullable
        String getUserLastName()
        @Nullable
        String getUserNickname()
        Integer getPoints()
        LocalDateTime getUserFirstSeenTimestamp()
    }


    @Query('''SELECT 
                    p.userId as userId, 
                    p.points as points,
                    uAttrs.userIdForDisplay as userIdForDisplay,
                    uAttrs.firstName as userFirstName,
                    uAttrs.lastName as userLastName,
                    uAttrs.nickname as userNickname,
                    uAttrs.created as userFirstSeenTimestamp
                from UserPoints p, UserAttrs uAttrs
                where
                    p.userId = uAttrs.userId and
                    p.projectId=?1 and 
                    p.skillId is null and 
                    p.userId not in ?2 and
                    not exists (select 1 from ArchivedUser au where au.userId = p.userId and au.projectId = p.projectId) and
                    p.userId not in 
                        (select u.userId from Setting s, User u where 
                            s.userRefId=u.id and 
                            s.settingGroup='user.prefs' and
                            s.setting='rank_and_leaderboard_optOut' and
                            s.value='true' and 
                            s.projectId is null)
            ''')
    List<RankedUserRes> findUsersForLeaderboard(String projectId, List<String> excludeUserIds, Pageable pageable)

    @Query('''SELECT 
                    p.userId as userId, 
                    p.points as points,
                    uAttrs.userIdForDisplay as userIdForDisplay,
                    uAttrs.firstName as userFirstName,
                    uAttrs.lastName as userLastName,
                    uAttrs.nickname as userNickname,
                    uAttrs.created as userFirstSeenTimestamp
                from UserPoints p, UserAttrs uAttrs
                where
                    p.userId = uAttrs.userId and
                    p.projectId=?1 and 
                    p.skillId=?2 and 
                    p.userId not in ?3 and
                    not exists (select 1 from ArchivedUser au where au.userId = p.userId and au.projectId = p.projectId) and 
                    p.userId not in 
                        (select u.userId from Setting s, User u where 
                            s.userRefId=u.id and 
                            s.settingGroup='user.prefs' and
                            s.setting='rank_and_leaderboard_optOut' and
                            s.value='true' and 
                            s.projectId is null)
            ''')
    List<RankedUserRes> findUsersForLeaderboard(String projectId, String subjectId, List<String> excludeUserIds, Pageable pageable)

    @Query('''SELECT 
                    p.userId as userId, 
                    p.points as points,
                    uAttrs.userIdForDisplay as userIdForDisplay,
                    uAttrs.firstName as userFirstName,
                    uAttrs.lastName as userLastName,
                    uAttrs.nickname as userNickname,
                    uAttrs.created as userFirstSeenTimestamp
                from UserPoints p, UserAttrs uAttrs
                where
                    p.userId = uAttrs.userId and
                    p.projectId=?1 and 
                    p.skillId=?2 and
                    (p.points<?3 OR (p.points=?3 and uAttrs.created>?4)) and 
                    not exists (select 1 from ArchivedUser au where au.userId = p.userId and au.projectId = p.projectId)
            ''')
    List<RankedUserRes> findUsersForLeaderboardPointsLessOrEqual(String projectId, String subjectId, Integer points, LocalDateTime usrCreated, Pageable pageable)

    @Query('''SELECT 
                    p.userId as userId, 
                    p.points as points,
                    uAttrs.userIdForDisplay as userIdForDisplay,
                    uAttrs.firstName as userFirstName,
                    uAttrs.lastName as userLastName,
                    uAttrs.nickname as userNickname,
                    uAttrs.created as userFirstSeenTimestamp
                from UserPoints p, UserAttrs uAttrs
                where
                    p.userId = uAttrs.userId and
                    p.projectId=?1 and 
                    p.skillId is null and
                    p.points<=?2 and
                    (p.points<?2 OR (p.points=?2 and uAttrs.created>?3)) and 
                    not exists (select 1 from ArchivedUser au where au.userId = p.userId and au.projectId = p.projectId)
            ''')
    List<RankedUserRes> findUsersForLeaderboardPointsLessOrEqual(String projectId, Integer points, LocalDateTime usrCreated, Pageable pageable)

    @Query('''SELECT 
                    p.userId as userId, 
                    p.points as points,
                    uAttrs.userIdForDisplay as userIdForDisplay,
                    uAttrs.firstName as userFirstName,
                    uAttrs.lastName as userLastName,
                    uAttrs.nickname as userNickname,
                    uAttrs.created as userFirstSeenTimestamp
                from UserPoints p, UserAttrs uAttrs
                where
                    p.userId = uAttrs.userId and
                    p.projectId=?1 and 
                    p.skillId=?2 and
                    (p.points>?3 OR (p.points=?3 and uAttrs.created<?4)) and 
                    not exists (select 1 from ArchivedUser au where au.userId = p.userId and au.projectId = p.projectId)
            ''')
    List<RankedUserRes> findUsersForLeaderboardPointsMoreOrEqual(String projectId, String subjectId, Integer points, LocalDateTime userCreateDate, Pageable pageable)

    @Query('''SELECT 
                    p.userId as userId, 
                    p.points as points,
                    uAttrs.userIdForDisplay as userIdForDisplay,
                    uAttrs.firstName as userFirstName,
                    uAttrs.lastName as userLastName,
                    uAttrs.nickname as userNickname,
                    uAttrs.created as userFirstSeenTimestamp
                from UserPoints p, UserAttrs uAttrs
                where
                    p.userId = uAttrs.userId and
                    p.projectId=?1 and 
                    p.skillId is null and
                    (p.points>?2 OR (p.points=?2 and uAttrs.created<?3)) and 
                    not exists (select 1 from ArchivedUser au where au.userId = p.userId and au.projectId = p.projectId)
            ''')
    List<RankedUserRes>  findUsersForLeaderboardPointsMoreOrEqual(String projectId, Integer points, LocalDateTime createdDate, Pageable pageable)

    @Query('''SELECT DISTINCT(p.userId) from UserPoints p 
                where
                    p.projectId =?1 and
                    lower(p.userId) LIKE %?2%''' )
    List<String> findDistinctUserIdsForProject(String projectId, String userIdQuery, Pageable pageable)


    @Query('''SELECT count(up) from UserPoints up 
                where 
                up.projectId =?1 
                and up.skillId is null
                and not exists (select 1 from ArchivedUser au where au.userId = up.userId and au.projectId = up.projectId)''' )
    long countNonArchivedUsersByProjectId(String projectId)

    @Query('''SELECT count(up) from UserPoints up 
                where 
                up.projectId =?1 
                and up.skillId =?2
                and not exists (select 1 from ArchivedUser au where au.userId = up.userId and au.projectId = up.projectId)''' )
    long countNonArchivedUsersByProjectIdAndSkillId(String projectId, String skillId)

    void deleteByProjectIdAndSkillId(String projectId, String skillId)
    Long deleteBySkillRefId(Integer skillRefId)
    void deleteAllByProjectIdAndUserId(String projectId, String userId)
    boolean existsByProjectIdAndUserId(String projectId, String userId)
    void deleteAllByUserIdAndSkillRefIdIn(String userId, List<Integer> skillRefId)

    @Query('''SELECT count(p) from UserPoints p where 
            p.projectId=?1 and 
            p.skillId=?2 and 
            p.points > ?3 and 
            p.userId not in ?4 and 
            not exists (select 1 from ArchivedUser au where au.userId = p.userId and au.projectId = p.projectId) and
            p.userId not in 
                (select u.userId from Setting s, User u where 
                    s.userRefId=u.id and 
                    s.settingGroup='user.prefs' and
                    s.setting='rank_and_leaderboard_optOut' and
                    s.value='true' and 
                    s.projectId is null)''' )
    Integer calculateNumUsersWithLessScore(String projectId, String skillId, int points, List<String> excludeUserIds)

    @Query('''SELECT count(p) from UserPoints p where 
            p.projectId=?1 and 
            p.skillId is null and 
            p.points > ?2 and 
            p.userId not in ?3 and 
            not exists (select 1 from ArchivedUser au where au.userId = p.userId and au.projectId = p.projectId) and
            p.userId not in 
                (select u.userId from Setting s, User u where 
                    s.userRefId=u.id and 
                    s.settingGroup='user.prefs' and
                    s.setting='rank_and_leaderboard_optOut' and
                    s.value='true' and 
                    s.projectId is null)''' )
    Integer calculateNumUsersWithLessScore(String projectId, int points, List<String> excludeUserIds)

    @Query('''SELECT count(p) from UserPoints p, UserAttrs ua where 
            p.userId = ua.userId and 
            p.projectId=?1 and 
            p.skillId=?2 and 
            not exists (select 1 from ArchivedUser au where au.userId = p.userId and au.projectId = p.projectId) and
            (p.points > ?3 OR (p.points = ?3 and ua.created < ?4))''' )
    Integer calculateNumUsersWithHigherScoreAndIfScoreTheSameThenAfterUserCreateDate(String projectId, String skillId, int points, LocalDateTime created)

    @Query('''SELECT count(p) from UserPoints p, UserAttrs ua where
            p.userId = ua.userId and 
            p.projectId=?1 and 
            p.skillId is null and 
            not exists (select 1 from ArchivedUser au where au.userId = p.userId and au.projectId = p.projectId) and
            (p.points > ?2 OR (p.points = ?2 and ua.created < ?3))''')
    Integer calculateNumUsersWithHigherScoreAndIfScoreTheSameThenAfterUserCreateDate(String projectId, int points, LocalDateTime created)

    List<UserPoints> findByProjectIdAndSkillIdAndPointsGreaterThan(String projectId, @Nullable String skillId, int points, Pageable pageable)
    List<UserPoints> findByProjectIdAndSkillIdAndPointsLessThan(String projectId, @Nullable String skillId, int points, Pageable pageable)

    List<UserPoints> findByProjectIdAndUserId(String projectId, String userId)

    static interface SkillRefIdWithPoints {
        Integer getSkillRefId()
        Integer getPoints()
    }

    @Query(value ='''WITH skills AS (
                select case when child.copied_from_skill_ref is not null then child.copied_from_skill_ref else child.id end as id,
                       child.point_increment as point_increment,
                       child.id as originalRefId,
                       child.project_id, child.copied_from_project_id
                from skill_relationship_definition rel,
                     skill_definition child
                where rel.parent_ref_id = :parentSkillRefId
                  and rel.child_ref_id = child.id
                  and rel.type in :relationshipTypes
                  and child.type = 'Skill'
                  and child.enabled = 'true'
            )
            select skills.originalRefId skillRefId, sum(skills.point_increment) points
            from user_performed_skill up,
                 skills
            where up.user_id =:userId
              and up.skill_ref_id = skills.id
              and (skills.copied_from_project_id is null or skills.copied_from_project_id = skills.project_id
                or exists(select 1 from user_performed_skill local_event where local_event.project_id = skills.project_id and local_event.user_id = up.user_id)
                or exists(select 1 from project_participation participant where participant.project_id = skills.project_id and participant.user_id = up.user_id))
              and DATE_TRUNC('DAY', up.performed_on) = :day
            group by skills.originalRefId''', nativeQuery = true)
    List<SkillRefIdWithPoints> calculatePointsForChildSkillsForADay(@Param("userId") String userId,
                                                        @Param("parentSkillRefId") Integer parentSkillRefId,
                                                        @Param("relationshipTypes") List<String> relationshipTypes,
                                                        @Param("day") Date day)



    @Nullable
    @Query(value ='''select sum(sd.point_increment) points
            from user_performed_skill up,
                 skill_definition sd
            where up.user_id =:userId
              and sd.id = :skillRefId
              and (sd.copied_from_project_id is null or sd.copied_from_project_id = sd.project_id
                or exists(select 1 from user_performed_skill local_event where local_event.project_id = sd.project_id and local_event.user_id = up.user_id)
                or exists(select 1 from project_participation participant where participant.project_id = sd.project_id and participant.user_id = up.user_id))
              and up.skill_ref_id = (case when sd.copied_from_skill_ref is not null then sd.copied_from_skill_ref else sd.id end)
              and DATE_TRUNC('DAY', up.performed_on) = :day 
            group by up.skill_ref_id''', nativeQuery = true)
    Integer calculatePointsForSingleSkillForADay(@Param("userId") String userId,
                                                 @Param("skillRefId") Integer skillRefId,
                                                 @Param("day") Date day)


    /**
     *  NOTE: this is query is identical to the above query the only difference is 'userPoints.day is null', if you change this query you MUST change the one above
     *
     *  the reason for duplication is that when null is provided for the 'day' parameter JPA doesn't properly generate SQL statement, I am guessing the bug is because
     *      *  the parameter is withing left join clause and they didn't handle that properly
     */
    @Query('''select sdChild, attributes, userPoints, pd.name, approval, ua.userIdForDisplay
    from SkillDef sdParent, SkillRelDef srd, SkillDef sdChild
    left join SkillAttributesDef attributes on sdChild.id = attributes.skillRefId and attributes.type = 'AchievementExpiration'
    left join UserPoints userPoints on sdChild.projectId = userPoints.projectId and sdChild.skillId = userPoints.skillId and userPoints.userId=?1
    left join ProjDef pd on sdChild.copiedFromProjectId = pd.projectId
    left join SkillApproval approval on approval.id = (
        select approval.id from SkillApproval approval where 
        (sdChild.id = approval.skillRefId OR sdChild.copiedFrom = approval.skillRefId)
        and approval.userId=?1
        order by approval.updated desc limit 1
    )
    left join UserAttrs ua on ua.userId = approval.approverUserId
      where srd.parent=sdParent and  srd.child=sdChild and (sdChild.enabled = 'true' or sdChild.type = 'SkillsGroup') and
      sdParent.projectId=?2 and sdParent.skillId=?3 and srd.type in ?4 and sdChild.version<=?5''')
    List<Object []> findChildrenAndTheirUserPoints(String userId, String projectId, String skillId, List<SkillRelDef.RelationshipType> types, Integer version)

    /**
     *  NOTE: this is query is identical to the above query the only difference is 'userPoints.day is null', if you change this query you MUST change the one above
     *
     *  the reason for duplication is that when null is provided for the 'day' parameter JPA doesn't properly generate SQL statement, I am guessing the bug is because
     *      *  the parameter is withing left join clause and they didn't handle that properly
     */
    @Query('''select sdChild, attributes, userPoints, approval
    from SkillDef sdParent, SkillRelDef srd, SkillDef sdChild
    left join SkillAttributesDef attributes on sdChild.id = attributes.skillRefId and attributes.type = 'AchievementExpiration'
    left join UserPoints userPoints on sdChild.projectId = userPoints.projectId and sdChild.skillId = userPoints.skillId and userPoints.userId=?1
    left join SkillApproval approval on sdChild.id = approval.skillRefId and approval.userId=?1 and approval.rejectedOn is null and approval.approverUserId is null
      where srd.parent=sdParent and  srd.child=sdChild and sdChild.enabled = 'true' and
      sdParent.projectId is null and sdParent.skillId=?2 and srd.type in ?3 and sdChild.version<=?4''')
    List<Object []> findGlobalChildrenAndTheirUserPoints(String userId, String skillId, List<SkillRelDef.RelationshipType> types, Integer version)

    @Query('''select sdChild.id as childId, sdChild.projectId as projectId, achievement.id as achievementId
    from SkillDef sdParent, SkillRelDef srd, SkillDef sdChild
    left join UserAchievement achievement on sdChild.projectId = achievement.projectId and sdChild.skillId = achievement.skillId and achievement.userId=?1
      where srd.parent=sdParent and  srd.child=sdChild and
      sdParent.projectId=?2 and sdParent.skillId=?3 and srd.type=?4 and sdChild.version<=?5''')
    List<PrerequisiteAchievement> findChildrenAndTheirAchievements(String userId, String projectId, String skillId, SkillRelDef.RelationshipType type, Integer version)

    static interface PrerequisiteAchievement {
        Integer getChildId()
        String getProjectId()
        @Nullable
        Integer getAchievementId()
    }

    @Query('''select sdParent.id as parentId, sdChild.id as childId, sdChild.projectId as projectId, achievement.id as achievementId
    from SkillDef sdParent, SkillRelDef srd, SkillDef sdChild
    left join UserAchievement achievement on sdChild.projectId = achievement.projectId and sdChild.skillId = achievement.skillId and achievement.userId=?1
      where srd.parent=sdParent and  srd.child=sdChild and
      sdParent.projectId=?2 and srd.type=?3 and sdChild.version<=?4''')
    List<SkillWithChildAndAchievementIndicator> findAllChildrenAndTheirAchievementsForProject(String userId, String projectId, SkillRelDef.RelationshipType type, Integer version)

    @Query('''select sdParent.id as parentId, sdChild.id as childId, sdChild.projectId as projectId, achievement.id as achievementId
    from SkillDef sdParent, SkillRelDef srd, SkillDef sdChild
    left join UserAchievement achievement on sdChild.projectId = achievement.projectId and sdChild.skillId = achievement.skillId and achievement.userId=?1
      where srd.parent=sdParent and  srd.child=sdChild and srd.type=?2 and sdChild.version<=?3''')
    List<SkillWithChildAndAchievementIndicator> findAllChildrenAndTheirAchievementsForGlobal(String userId, SkillRelDef.RelationshipType type, Integer version)

    static interface SkillWithChildAndAchievementIndicator extends PrerequisiteAchievement {
        Integer getParentId()
    }
    @Query(value = '''SELECT COUNT(distinct up.user_id) 
        from user_points up
        where up.project_id = ?1 and 
              up.skill_id is null and
              not exists (select 1 from archived_users au where au.user_id = up.user_id and au.project_id = ?1)''',
            nativeQuery = true)
    Long countDistinctUserIdByProjectId(String projectId)

    static final String PROJECT_USER_POPULATION_CTE = '''WITH activity AS (
SELECT upa.user_id,
    min(case when skill.point_increment > 0 then upa.performed_on end) as first_earned,
    max(case when skill.point_increment > 0 then upa.performed_on end) as last_earned,
    sum(skill.point_increment) as total_points
FROM user_performed_skill upa
    JOIN skill_definition skill on (
        upa.skill_ref_id = CASE when skill.copied_from_skill_ref is not null then skill.copied_from_skill_ref ELSE skill.id end
        and type = 'Skill' and skill.project_id = :projectId
        and (skill.copied_from_project_id is null or skill.copied_from_project_id = skill.project_id
          or exists(select 1 from user_performed_skill local_event where local_event.project_id = :projectId and local_event.user_id = upa.user_id)
          or exists(select 1 from project_participation participant where participant.project_id = :projectId and participant.user_id = upa.user_id))
    )
WHERE skill.enabled = 'true'
GROUP BY upa.user_id
), population AS (
    SELECT user_id FROM activity
    UNION
    SELECT user_id FROM project_participation WHERE project_id = :projectId
)'''

    @Query(value = PROJECT_USER_POPULATION_CTE + ' SELECT user_id FROM population WHERE user_id IN (:userIds)', nativeQuery = true)
    List<String> findProjectUserIds(@Param('projectId') String projectId, @Param('userIds') List<String> userIds)

    static final String PROJECT_USERS_FILTER_SQL = '''
WHERE
    ((lower(CONCAT(ua.first_name, ' ', ua.last_name, ' (',  ua.user_id_for_display, ')')) like lower(CONCAT('%', :query, '%'))) OR
     (lower(CONCAT(ua.user_id_for_display, ' (', ua.last_name, ', ', ua.first_name,  ')')) like lower(CONCAT('%', :query, '%'))) OR
     (lower(ua.user_id_for_display) like lower(CONCAT('%', :query, '%')))
        ) and
    (:userTagFilter = '' or lower(ut.value) like lower(CONCAT('%', :userTagFilter, '%'))) and
    not exists (select 1 from archived_users au where au.user_id = population.user_id and au.project_id = :projectId)
    and coalesce(metrics.total_points, 0) >= :minimumPoints
    and coalesce(metrics.total_points, 0) < :maximumPoints
'''

    static final String PROJECT_USERS_SELECT_SQL = '''
SELECT ua.user_id as userId,
    least(metrics.first_earned, participant.created) as firstUpdated,
    metrics.last_earned as lastUpdated,
    case when metrics.last_earned is null then 1 else 0 end as lastUpdatedMissing,
    coalesce(metrics.total_points, 0) as totalPoints,
    ua.first_name as firstName,
    ua.last_name as lastName,
    ua.dn as dn,
    ua.email as email,
    ua.user_id_for_display as userIdForDisplay,
    coalesce(uAchievement.level, 0) as userMaxLevel,
    ut.value as userTag
'''

    static final String PROJECT_USERS_DISPLAY_JOINS_SQL = '''
    LEFT JOIN project_participation participant ON participant.project_id = :projectId and participant.user_id = ua.user_id
    LEFT JOIN (
        SELECT uAchievement.user_id, max(uAchievement.level) as level
        FROM user_achievement uAchievement
        WHERE uAchievement.project_id = :projectId
          and uAchievement.skill_id is null
          and uAchievement.level is not null
        GROUP BY uAchievement.user_id
    ) uAchievement ON uAchievement.user_id = ua.user_id
    LEFT JOIN (
        SELECT user_id, max(value) AS value
        FROM user_tags
        WHERE key = :usersTableAdditionalUserTagKey
        GROUP BY user_id
    ) ut ON ut.user_id = ua.user_id
'''

    static final String PROJECT_USERS_CTE = PROJECT_USER_POPULATION_CTE + ''', project_users AS (
''' + PROJECT_USERS_SELECT_SQL + '''
FROM population
    LEFT JOIN activity metrics ON metrics.user_id = population.user_id
    JOIN user_attrs ua ON ua.user_id = population.user_id
''' + PROJECT_USERS_DISPLAY_JOINS_SQL + PROJECT_USERS_FILTER_SQL + ') '

    static final String MATCHING_PROJECT_USERS_FROM_SQL = '''
FROM population
    LEFT JOIN activity metrics ON metrics.user_id = population.user_id
    JOIN user_attrs ua ON ua.user_id = population.user_id
    LEFT JOIN (
        SELECT user_id, max(value) AS value
        FROM user_tags
        WHERE key = :usersTableAdditionalUserTagKey AND :userTagFilter IS DISTINCT FROM ''
        GROUP BY user_id
    ) ut ON ut.user_id = ua.user_id
''' + PROJECT_USERS_FILTER_SQL

    // The window buffers matching IDs and activity metrics, before display fields are joined.
    static final String FIND_DISTINCT_USERS_WITH_COUNT_SQL = PROJECT_USER_POPULATION_CTE + ''', matching_users AS (
    SELECT population.user_id,
           metrics.first_earned,
           metrics.last_earned,
           metrics.total_points,
           count(*) OVER () AS "totalMatchingUsers"
''' + MATCHING_PROJECT_USERS_FROM_SQL + '''
), project_users AS (
''' + PROJECT_USERS_SELECT_SQL + ''', metrics."totalMatchingUsers"
FROM matching_users metrics
    JOIN user_attrs ua ON ua.user_id = metrics.user_id
''' + PROJECT_USERS_DISPLAY_JOINS_SQL + ') SELECT * FROM project_users'

    static final String FIND_DISTINCT_USERS_SQL = PROJECT_USERS_CTE + 'SELECT * FROM project_users'
    static final String COUNT_DISTINCT_USERS_SQL = PROJECT_USER_POPULATION_CTE + ' SELECT count(*)' + MATCHING_PROJECT_USERS_FROM_SQL
    @Query(value = FIND_DISTINCT_USERS_WITH_COUNT_SQL, nativeQuery = true)
    List<ProjectUserWithCount> findDistinctProjectUsersAndUserIdLike(@Param("projectId") String projectId,
                                                                     @Param("usersTableAdditionalUserTagKey") String usersTableAdditionalUserTagKey,
                                                                     @Param("query") String query,
                                                                     @Param("minimumPoints") int minimumPoints,
                                                                     @Param("maximumPoints") int maximumPoints,
                                                                     @Param("userTagFilter") String userTagFilter,
                                                                     Pageable pageable)

    interface ProjectUserWithCount extends ProjectUser {
        @JsonIgnore
        long getTotalMatchingUsers()
    }

    @Query(value = COUNT_DISTINCT_USERS_SQL, nativeQuery = true)
    long countDistinctProjectUsersAndUserIdLike(@Param("projectId") String projectId,
                                                @Param("usersTableAdditionalUserTagKey") String usersTableAdditionalUserTagKey,
                                                @Param("query") String query,
                                                @Param("minimumPoints") int minimumPoints,
                                                @Param("maximumPoints") int maximumPoints,
                                                @Param("userTagFilter") String userTagFilter)

    @QueryHints(
            @QueryHint(name = AvailableHints.HINT_FETCH_SIZE, value = "100")
    )
    @Query(value = FIND_DISTINCT_USERS_SQL, nativeQuery = true)
    Stream<ProjectUser> streamDistinctProjectUsersAndUserIdLike(@Param("projectId") String projectId,
                                                                @Param("usersTableAdditionalUserTagKey") String usersTableAdditionalUserTagKey,
                                                                @Param("query") String query,
                                                                @Param("minimumPoints") int minimumPoints,
                                                                @Param("maximumPoints") int maximumPoints,
                                                                @Param("userTagFilter") String userTagFilter,
                                                                Pageable pageable)

    static final String FIND_DISTINCT_PROJECT_USERS_BY_SKILLS_WITH_ACHIEVED_SQL = '''
    SELECT * FROM (
        SELECT 
            upa.user_id as userId, 
            min(upa.performed_on) as firstUpdated, 
            max(upa.performed_on) as lastUpdated, 
            sum(skill.point_increment) as totalPoints, 
            max(ua.first_name) as firstName, 
            max(ua.last_name) as lastName, 
            max(ua.dn) as dn, 
            max(ua.email) as email, 
            max(ua.user_id_for_display) as userIdForDisplay, 
            max(ut.value) as userTag, 
            coalesce(max(achievedSkills.skillsAchieved), 0) as skillsAchieved 
        FROM user_performed_skill upa 
        JOIN skill_definition skill on ( 
            upa.skill_ref_id = CASE when skill.copied_from_skill_ref is not null then skill.copied_from_skill_ref ELSE skill.id end 
            and type = 'Skill' 
            and skill.project_id = :projectId 
            and skill.skill_id in :skillIds 
            and (skill.copied_from_project_id is null or skill.copied_from_project_id = skill.project_id
              or exists(select 1 from user_performed_skill local_event where local_event.project_id = skill.project_id and local_event.user_id = upa.user_id)
              or exists(select 1 from project_participation participant where participant.project_id = skill.project_id and participant.user_id = upa.user_id))
        ) 
        JOIN user_attrs ua ON ua.user_id=upa.user_id 
        LEFT JOIN (
            SELECT ut.user_id, max(ut.value) AS value 
            FROM user_tags ut 
            WHERE ut.key = :usersTableAdditionalUserTagKey 
            group by ut.user_id
        ) ut ON ut.user_id=ua.user_id 
        LEFT JOIN ( 
            SELECT achieved.user_id, count(*) AS skillsAchieved 
            FROM ( 
                SELECT upa_inner.user_id, skill_inner.skill_id 
                FROM user_performed_skill upa_inner 
                JOIN skill_definition skill_inner on ( 
                    upa_inner.skill_ref_id = CASE when skill_inner.copied_from_skill_ref is not null then skill_inner.copied_from_skill_ref ELSE skill_inner.id end 
                    and skill_inner.type = 'Skill' 
                    and skill_inner.project_id = :projectId 
                    and skill_inner.skill_id in :skillIds 
                    and skill_inner.enabled = 'true' 
                    and (skill_inner.copied_from_project_id is null or skill_inner.copied_from_project_id = skill_inner.project_id
                      or exists(select 1 from user_performed_skill local_event where local_event.project_id = skill_inner.project_id and local_event.user_id = upa_inner.user_id)
                      or exists(select 1 from project_participation participant where participant.project_id = skill_inner.project_id and participant.user_id = upa_inner.user_id))
                ) 
                GROUP BY upa_inner.user_id, skill_inner.skill_id, skill_inner.total_points 
                HAVING sum(skill_inner.point_increment) = skill_inner.total_points 
            ) achieved 
            GROUP BY achieved.user_id 
        ) achievedSkills ON achievedSkills.user_id = upa.user_id 
        WHERE skill.enabled = 'true' 
          and (
            (lower(CONCAT(ua.first_name, ' ', ua.last_name, ' (', ua.user_id_for_display, ')')) like lower(CONCAT('%', :query, '%'))) 
            OR (lower(CONCAT(ua.user_id_for_display, ' (', ua.last_name, ', ', ua.first_name, ')')) like lower(CONCAT('%', :query, '%'))) 
            OR (lower(ua.user_id_for_display) like lower(CONCAT('%', :query, '%'))) 
          ) 
          and (:userTagFilter = '' or lower(ut.value) like lower(CONCAT('%', :userTagFilter, '%'))) 
          and not exists (select 1 from archived_users au where au.user_id = upa.user_id and au.project_id = :projectId) 
        GROUP BY upa.user_id 
        HAVING sum(skill.point_increment) >= :minimumPoints and sum(skill.point_increment) < :maximumPoints
    ) as user_results
    '''

    static final String FIND_DISTINCT_PROJECT_USERS_BY_SKILLS_WITH_ACHIEVED_COUNT_SQL = '''
    SELECT count(*) FROM (
        SELECT upa.user_id 
        FROM user_performed_skill upa 
        JOIN skill_definition skill on ( 
            upa.skill_ref_id = CASE when skill.copied_from_skill_ref is not null then skill.copied_from_skill_ref ELSE skill.id end 
            and type = 'Skill' 
            and skill.project_id = :projectId 
            and skill.skill_id in :skillIds 
            and (skill.copied_from_project_id is null or skill.copied_from_project_id = skill.project_id
              or exists(select 1 from user_performed_skill local_event where local_event.project_id = skill.project_id and local_event.user_id = upa.user_id)
              or exists(select 1 from project_participation participant where participant.project_id = skill.project_id and participant.user_id = upa.user_id))
        ) 
        JOIN user_attrs ua ON ua.user_id=upa.user_id 
        LEFT JOIN (
            SELECT ut.user_id, max(ut.value) AS value 
            FROM user_tags ut 
            WHERE ut.key = :usersTableAdditionalUserTagKey 
            group by ut.user_id
        ) ut ON ut.user_id=ua.user_id 
        WHERE skill.enabled = 'true' 
          and (
            (lower(CONCAT(ua.first_name, ' ', ua.last_name, ' (', ua.user_id_for_display, ')')) like lower(CONCAT('%', :query, '%'))) 
            OR (lower(CONCAT(ua.user_id_for_display, ' (', ua.last_name, ', ', ua.first_name, ')')) like lower(CONCAT('%', :query, '%'))) 
            OR (lower(ua.user_id_for_display) like lower(CONCAT('%', :query, '%'))) 
          ) 
          and (:userTagFilter = '' or lower(ut.value) like lower(CONCAT('%', :userTagFilter, '%'))) 
          and not exists (select 1 from archived_users au where au.user_id = upa.user_id and au.project_id = :projectId) 
        GROUP BY upa.user_id 
        HAVING sum(skill.point_increment) >= :minimumPoints and sum(skill.point_increment) < :maximumPoints
    ) as count_results
    '''

    static final String FIND_DISTINCT_PROJECT_USERS_BY_SKILLS_WITHOUT_ACHIEVED_SQL = '''
    SELECT
        upa.user_id as userId,
        min(upa.performed_on) as firstUpdated,
        max(upa.performed_on) as lastUpdated,
        sum(skill.point_increment) as totalPoints,
        max(ua.first_name) as firstName,
        max(ua.last_name) as lastName,
        max(ua.dn) as dn,
        max(ua.email) as email,
        max(ua.user_id_for_display) as userIdForDisplay,
        max(ut.value) as userTag,
        0 as skillsAchieved
    FROM user_performed_skill upa
        JOIN skill_definition skill on (
            upa.skill_ref_id = CASE when skill.copied_from_skill_ref is not null then skill.copied_from_skill_ref ELSE skill.id end
            and type = 'Skill' and skill.project_id = :projectId and skill.skill_id in :skillIds
            and (skill.copied_from_project_id is null or skill.copied_from_project_id = skill.project_id
              or exists(select 1 from user_performed_skill local_event where local_event.project_id = skill.project_id and local_event.user_id = upa.user_id)
              or exists(select 1 from project_participation participant where participant.project_id = skill.project_id and participant.user_id = upa.user_id))
        )
        JOIN user_attrs ua ON ua.user_id=upa.user_id
        LEFT JOIN (SELECT ut.user_id, max(ut.value) AS value FROM user_tags ut WHERE ut.key = :usersTableAdditionalUserTagKey group by ut.user_id) ut ON ut.user_id=ua.user_id
    WHERE
        skill.enabled = 'true' and
        ((lower(CONCAT(ua.first_name, ' ', ua.last_name, ' (',  ua.user_id_for_display, ')')) like lower(CONCAT('%', :query, '%'))) OR
         (lower(CONCAT(ua.user_id_for_display, ' (', ua.last_name, ', ', ua.first_name,  ')')) like lower(CONCAT('%', :query, '%'))) OR
         (lower(ua.user_id_for_display) like lower(CONCAT('%', :query, '%')))
            ) and
        (:userTagFilter = '' or lower(ut.value) like lower(CONCAT('%', :userTagFilter, '%')))
        and not exists (select 1 from archived_users au where au.user_id = upa.user_id and au.project_id = :projectId)
    GROUP BY upa.user_id
    HAVING sum(skill.point_increment) >= :minimumPoints
       and sum(skill.point_increment) < :maximumPoints
    '''

    @Query(
        value = FIND_DISTINCT_PROJECT_USERS_BY_SKILLS_WITH_ACHIEVED_SQL,
        countQuery = FIND_DISTINCT_PROJECT_USERS_BY_SKILLS_WITH_ACHIEVED_COUNT_SQL,
        nativeQuery = true
    )
    Page<ProjectUser> findDistinctProjectUsersByProjectIdAndSkillIdInAndUserIdLikeWithAchievedSkills(@Param("projectId") String projectId,
                                                                                                      @Param("usersTableAdditionalUserTagKey") String usersTableAdditionalUserTagKey,
                                                                                                      @Param("skillIds") List<String> skillIds,
                                                                                                      @Param("query") String query,
                                                                                                      @Param("minimumPoints") int minimumPoints,
                                                                                                      @Param("maximumPoints") int maximumPoints,
                                                                                                      @Param("userTagFilter") String userTagFilter,
                                                                                                      Pageable pageable)

    @Query(value = FIND_DISTINCT_PROJECT_USERS_BY_SKILLS_WITHOUT_ACHIEVED_SQL, nativeQuery = true)
    Page<ProjectUser> findDistinctProjectUsersByProjectIdAndSkillIdInAndUserIdLikeWithoutAchievedSkills(@Param("projectId") String projectId,
                                                                                                         @Param("usersTableAdditionalUserTagKey") String usersTableAdditionalUserTagKey,
                                                                                                         @Param("skillIds") List<String> skillIds,
                                                                                                         @Param("query") String query,
                                                                                                         @Param("minimumPoints") int minimumPoints,
                                                                                                         @Param("maximumPoints") int maximumPoints,
                                                                                                         @Param("userTagFilter") String userTagFilter,
                                                                                                         Pageable pageable)

    static final String FIND_DISTINCT_GLOBAL_BADGE_USERS_SQL = '''
    WITH levelsConf AS (
            SELECT project_id, level FROM global_badge_level_definition where skill_id = :badgeId
    ),
    skillsConfiguredForGlobalBadge AS (
            SELECT DISTINCT skill.id as skillRefId
            FROM skill_relationship_definition srd
            JOIN skill_definition globalBadge ON (srd.parent_ref_id = globalBadge.id and srd.type = 'BadgeRequirement' and globalBadge.type = 'GlobalBadge')
            JOIN skill_definition skill ON (srd.child_ref_id = skill.id and srd.type = 'BadgeRequirement' and skill.type = 'Skill')
            where globalBadge.skill_id = :badgeId and globalBadge.project_id is null
    ),
    globalBadgeSkills AS (
            SELECT skillRefId from skillsConfiguredForGlobalBadge
    UNION
            SELECT DISTINCT skilDef.id as skillRefId
            FROM global_badge_level_definition gbld
            JOIN skill_definition skilDef ON (gbld.project_id = skilDef.project_id and skilDef.type = 'Skill')
            where gbld.skill_id = :badgeId
    ),
    users AS (
            select user_id, max(updated) as lastUpdated
            from user_points
            where skill_ref_id in (select globalBadgeSkills.skillRefId from globalBadgeSkills)
            group by user_id
    ),
    projectMaxLevelAchievements AS (
            select ua.user_id, ua.project_id, max(LEAST(ua.level,levelsConf.level)) as maxLevel, max(ua.achieved_on) as mostRecentLevelAchievedOn
            from user_achievement ua
            join levelsConf levelsConf on (levelsConf.project_id = ua.project_id)
            where
            ua.project_id in (select gbld.project_id FROM global_badge_level_definition gbld where gbld.skill_id = :badgeId)
            and ua.skill_ref_id is null
            and ua.level > 0
            group by ua.user_id, ua.project_id
    ),
    levelAchievements AS (
            select user_id, SUM(maxLevel) maxLevel, max(mostRecentLevelAchievedOn) as mostRecentLevelAchievedOn from projectMaxLevelAchievements
            group by user_id
    ),
    skillAchievements AS (
            SELECT
            achievement.user_id AS user_id,
            count(skillsConfiguredForGlobalBadge.skillRefId) AS skillsAchieved,
            max(achievement.achieved_on) AS mostRecentAchievedOn
            FROM user_achievement achievement
            join skillsConfiguredForGlobalBadge on skillsConfiguredForGlobalBadge.skillRefId = achievement.skill_ref_id
            GROUP BY achievement.user_id
    ),
    userTags as (
        SELECT ut.user_id,
        max(ut.value) AS value
        FROM user_tags ut
        WHERE ut.key = :userTagKey
        and ut.user_id in (select users.user_id from users)
        group by ut.user_id
    )
    select usersAlias.user_id as userId,
    GREATEST(skillAchievements.mostRecentAchievedOn, levelAchievements.mostRecentLevelAchievedOn, usersAlias.lastUpdated) as lastUpdated,
    ua.user_id_for_display                                                                   as userIdForDisplay,
    ua.dn                                                                                    as dn,
    ua.first_name                                                                            as firstName,
    ua.last_name                                                                             as lastName,
    ua.email                                                                                 as email,
    COALESCE(levelAchievements.maxLevel, 0)                                                  as numLevelsAchieved,
    COALESCE(skillAchievements.skillsAchieved, 0)                                            as skillsAchieved,
    COALESCE(levelAchievements.maxLevel, 0) + COALESCE(skillAchievements.skillsAchieved, 0)  as totalProgress,
    userTags.value                                                                           as userTag
    from users usersAlias
    JOIN user_attrs ua ON ua.user_id = usersAlias.user_id
            LEFT JOIN skillAchievements on skillAchievements.user_id = usersAlias.user_id
            LEFT JOIN levelAchievements on levelAchievements.user_id = usersAlias.user_id
            LEFT JOIN userTags ON userTags.user_id = usersAlias.user_id
            WHERE
    (:userQuery = '' OR lower(ua.user_id_for_display) like lower(concat('%', :userQuery, '%')))
    and (:userTagFilter = '' OR lower(userTags.value) like lower(concat('%', :userTagFilter, '%')))
    '''

    @Query(value = FIND_DISTINCT_GLOBAL_BADGE_USERS_SQL, nativeQuery = true)
    List<GlobalBadgeUser> findDistinctUsersForGlobalBadge(
            @Param("badgeId") String badgeId,
            @Param("userTagKey") String usersTableAdditionalUserTagKey,
            @Param("userQuery") String userQuery,
            @Param("userTagFilter") String userTagFilter,
            Pageable pageable)

    @Query(value = FIND_DISTINCT_GLOBAL_BADGE_USERS_SQL, nativeQuery = true)
    Stream<GlobalBadgeUser> streamDistinctUsersForGlobalBadge(
            @Param("badgeId") String badgeId,
            @Param("userTagKey") String usersTableAdditionalUserTagKey,
            @Param("userQuery") String userQuery,
            @Param("userTagFilter") String userTagFilter,
            Pageable pageable)

    @Query(value = '''
WITH
    skillsConfiguredForGlobalBadge AS (
         SELECT DISTINCT skill.id as skillRefId
         FROM skill_relationship_definition srd
                  JOIN skill_definition globalBadge ON (srd.parent_ref_id = globalBadge.id and srd.type = 'BadgeRequirement' and globalBadge.type = 'GlobalBadge')
                  JOIN skill_definition skill ON (srd.child_ref_id = skill.id and srd.type = 'BadgeRequirement' and skill.type = 'Skill')
         where globalBadge.skill_id = :badgeId and globalBadge.project_id is null
     ),
     globalBadgeSkills AS (
         SELECT skillRefId from skillsConfiguredForGlobalBadge
         UNION
         SELECT DISTINCT skilDef.id as skillRefId
         FROM global_badge_level_definition gbld
                  JOIN skill_definition skilDef ON (gbld.project_id = skilDef.project_id and skilDef.type = 'Skill')
         where gbld.skill_id = :badgeId
     ),
     users AS (
         select user_id, max(updated) as lastUpdated
         from user_points
         where skill_ref_id in (select globalBadgeSkills.skillRefId from globalBadgeSkills)
         group by user_id
     ),
     userTags as (
         SELECT ut.user_id,
                max(ut.value) AS value
         FROM user_tags ut
         WHERE
             ut.key = :userTagKey
           and ut.user_id in (select users.user_id from users)
         group by ut.user_id
     )
select count(*)                                                                        as userTag
from users usersAlias
         JOIN user_attrs ua ON ua.user_id = usersAlias.user_id
         LEFT JOIN userTags ON userTags.user_id = usersAlias.user_id
WHERE
    (:userQuery = '' OR lower(ua.user_id_for_display) like lower(concat('%', :userQuery, '%')))
    and (:userTagFilter = '' OR lower(userTags.value) like lower(concat('%', :userTagFilter, '%')))
''', nativeQuery = true)
    Integer countDistinctUsersForGlobalBadge(
            @Param("badgeId") String badgeId,
            @Param("userTagKey") String usersTableAdditionalUserTagKey,
            @Param("userQuery") String userQuery,
            @Param("userTagFilter") String userTagFilter
    )

    @Query(value = '''SELECT 
                up.user_id as userId, 
                min(upa.firstPerformedOn) as firstUpdated,
                max(upa.lastPerformedOn) as lastUpdated, 
                sum(up.points) as totalPoints,
                max(ua.first_name) as firstName,
                max(ua.last_name) as lastName,
                max(ua.dn) as dn,
                max(ua.email) as email,
                max(ua.user_id_for_display) as userIdForDisplay,
                max(utCol.utColValue) as userTag 
            FROM user_points up
            LEFT JOIN (
                SELECT upa.user_id, 
                min(upa.performed_on) AS firstPerformedOn,
                max(upa.performed_on) AS lastPerformedOn 
                FROM user_performed_skill upa 
                WHERE upa.skill_ref_id in (
                    select case when copied_from_skill_ref is not null then copied_from_skill_ref else id end as id from skill_definition where type = 'Skill' and project_id = ?1 and enabled = 'true'
                )
                GROUP BY upa.user_id
            ) upa ON upa.user_id = up.user_id
            JOIN user_attrs ua ON ua.user_id=up.user_id
            JOIN user_tags ut ON ut.user_id=up.user_id
            LEFT JOIN (SELECT utCol.user_id, max(utCol.value) AS utColValue FROM user_tags utCol WHERE utCol.key = ?2 group by utCol.user_id) utCol ON utCol.user_id=ua.user_id
            WHERE 
                up.project_id=?1 and 
                ut.key = ?3 and
                ut.value = ?4 and
                (lower(CONCAT(ua.first_name, ' ', ua.last_name, ' (',  ua.user_id_for_display, ')')) like lower(CONCAT(\'%\', ?5, \'%\'))  OR
                 lower(ua.user_id_for_display) like lower(CONCAT('%', ?5, '%'))
                ) and 
                up.skill_id is null 
                AND not exists (select 1 from archived_users au where au.user_id = up.user_id and au.project_id = ?1)
            GROUP BY up.user_id''', nativeQuery = true)
    Page<ProjectUser> findDistinctProjectUsersByProjectIdAndUserTagAndUserIdLike(String projectId, String usersTableAdditionalUserTagKey, String userTagKey, String userTagValue, String userId, Pageable pageable)

    @Nullable
    @Query(value= '''
SELECT
    upa.user_id as userId,
    min(upa.performed_on) as firstUpdated,
    max(upa.performed_on) as lastUpdated,
    sum(skill.point_increment) as totalPoints,
    max(ua.first_name) as firstName,
    max(ua.last_name) as lastName,
    max(ua.dn) as dn,
    max(ua.email) as email,
    max(ua.user_id_for_display) as userIdForDisplay,
    case when max(uAchievement.level) is not null then max(uAchievement.level) else 0 end as userMaxLevel,
    max(ut.value) as userTag
FROM user_performed_skill upa
     JOIN (
            select child.*
            from skill_definition parent,
                                      skill_relationship_definition rel,
                                      skill_definition child
            where parent.project_id = :projectId
              and parent.skill_id = :parentSkillId
              and rel.parent_ref_id = parent.id
              and rel.child_ref_id = child.id
              and rel.type in ('RuleSetDefinition', 'GroupSkillToSubject', 'Tag')
              and child.type = 'Skill'
              and child.enabled = 'true'
    ) skill on ( upa.skill_ref_id = CASE when skill.copied_from_skill_ref is not null then skill.copied_from_skill_ref ELSE skill.id end
        and (skill.copied_from_project_id is null or skill.copied_from_project_id = skill.project_id
          or exists(select 1 from user_performed_skill local_event where local_event.project_id = skill.project_id and local_event.user_id = upa.user_id)
          or exists(select 1 from project_participation participant where participant.project_id = skill.project_id and participant.user_id = upa.user_id)))
    LEFT JOIN (
        SELECT uAchievement.user_id, max(uAchievement.level) as level
        FROM user_achievement uAchievement
        WHERE uAchievement.project_id = :projectId
          and uAchievement.skill_id = :parentSkillId
          and uAchievement.level is not null
        GROUP BY uAchievement.user_id
    ) uAchievement ON uAchievement.user_id = upa.user_id
    JOIN user_attrs ua ON ua.user_id = upa.user_id
    LEFT JOIN (
        SELECT ut.user_id, max(ut.value) AS value FROM user_tags ut WHERE ut.key = :usersTableAdditionalUserTagKey group by ut.user_id
    ) ut ON ut.user_id = ua.user_id
WHERE
    skill.enabled = 'true'
    and (
        (lower(CONCAT(ua.first_name, ' ', ua.last_name, ' (',  ua.user_id_for_display, ')')) like lower(CONCAT('%', :query, '%'))) OR
        (lower(CONCAT(ua.user_id_for_display, ' (', ua.last_name, ', ', ua.first_name,  ')')) like lower(CONCAT('%', :query, '%'))) OR
        (lower(ua.user_id_for_display) like lower(CONCAT('%', :query, '%')))
    ) 
    and (:userTagFilter = '' or lower(ut.value) like lower(CONCAT('%', :userTagFilter, '%'))) 
    and not exists (select 1 from archived_users au where au.user_id = upa.user_id and au.project_id = :projectId)
GROUP BY upa.user_id
HAVING
    sum(skill.point_increment) >= :minimumPoints
   and sum(skill.point_increment) < :maximumPoints
    ''', nativeQuery = true)
    Page<ProjectUser> findDistinctProjectUsersByProjectIdAndParentSkillIdAndUserIdLike(@Param("projectId") String projectId,
                                                                                       @Param("usersTableAdditionalUserTagKey") String usersTableAdditionalUserTagKey,
                                                                                       @Param("parentSkillId") String parentSkillId,
                                                                                       @Param("query") String userId,
                                                                                       @Param("minimumPoints") int minimumPoints,
                                                                                       @Param("maximumPoints") int maximumPoints,
                                                                                       @Param("userTagFilter") String userTagFilter,
                                                                                       Pageable pageable)

    @Nullable
    @Query('SELECT up.points from UserPoints up where up.projectId=?1 and up.userId=?2 and up.skillRefId=?3')
    Integer getPointsByProjectIdAndUserIdAndSkillRefId(String projectId, String userId, @Nullable Integer skillRefId)

    @Nullable
    @Query('SELECT up.points from UserPoints up where up.projectId=?1 and up.userId=?2 and up.skillRefId is null')
    Integer getPointsByProjectIdAndUserId(String projectId, String userId)

    @Nullable
    @Query(value ='''WITH skills AS (
                select case when child.copied_from_skill_ref is not null then child.copied_from_skill_ref else child.id end as id,
                       child.point_increment as point_increment,
                       child.project_id, child.copied_from_project_id
                from skill_relationship_definition rel,
                     skill_definition child
                where rel.parent_ref_id = :parentSkillRefId
                  and rel.child_ref_id = child.id
                  and rel.type in ('RuleSetDefinition', 'SkillsGroupRequirement', 'GroupSkillToSubject')
                  and child.type = 'Skill'
                  and child.enabled = 'true'
            )
            select sum(skills.point_increment)
            from user_performed_skill up,
                 skills
            where up.user_id =:userId
              and up.skill_ref_id = skills.id
              and (skills.copied_from_project_id is null or skills.copied_from_project_id = skills.project_id
                or exists(select 1 from user_performed_skill local_event where local_event.project_id = skills.project_id and local_event.user_id = up.user_id)
                or exists(select 1 from project_participation participant where participant.project_id = skills.project_id and participant.user_id = up.user_id))
              and DATE_TRUNC('DAY', up.performed_on) = :day ''', nativeQuery = true)
    Integer getParentsPointsForAGivenDay(@Param("userId") String userId, @Param("parentSkillRefId") Integer parentSkillRefId, @Param("day") Date day)

    @Modifying
    @Query(value = '''UPDATE 
                        user_points up 
                        SET points = points+?4 
                    WHERE 
                        up.project_id=?1 
                        AND 
                            (
                                up.skill_id=?2 
                                OR up.skill_id=?3 
                                OR up.skill_id IS NULL
                            ) 
                        AND EXISTS 
                            (
                                SELECT 1 FROM user_achievement ua 
                                WHERE ua.project_id=?1 
                                    AND ua.skill_id=?3 
                                    AND ua.user_id = up.user_id
                            )''', nativeQuery = true)
    void updateAchievedSkillPoints(String projectId, String subjectId, String skillId, int pointDelta)

    @Modifying
    @Query(value = '''
            WITH skill AS (
                select case when copied_from_skill_ref is not null then copied_from_skill_ref else id end as id,
                       point_increment as pointIncrement
                from skill_definition
                where project_id = :projectId 
                    and skill_id = :skillId
            ),
            userPoints AS (
                SELECT ups.user_id, sum(skill.pointIncrement) as newPoints
                FROM user_performed_skill ups, skill
                where ups.skill_ref_id = skill.id
                group by ups.user_id
            )
            UPDATE user_points
            SET points = userPoints.newPoints
            FROM userPoints
            where userPoints.user_id = user_points.user_id and project_id = :projectId and skill_id = :skillId''', nativeQuery=true)
    void updateUserPointsForASkill(@Param("projectId") String projectId, @Param("skillId") String skillId)

    @Modifying
    @Query(value = '''
            WITH skills AS (
                select case when child.copied_from_skill_ref is not null then child.copied_from_skill_ref else child.id end as id,
                       child.point_increment as pointIncrement
                from skill_definition parent,
                     skill_relationship_definition rel,
                     skill_definition child
                where parent.project_id = :projectId
                  and parent.skill_id = :skillId
                  and rel.parent_ref_id = parent.id
                  and rel.child_ref_id = child.id
                  and rel.type in ('RuleSetDefinition', 'SkillsGroupRequirement')
                  and child.type = 'Skill'
                  and child.enabled = 'true'
            ),
            userPoints AS (
                SELECT ups.user_id, sum(skills.pointIncrement) as newPoints
                FROM user_performed_skill ups,
                     skills
                where ups.skill_ref_id = skills.id
                group by ups.user_id
            )
            UPDATE user_points
            SET points = userPoints.newPoints
            FROM userPoints
            where userPoints.user_id = user_points.user_id and project_id = :projectId and skill_id = :skillId''', nativeQuery=true)
    void updateUserPointsForASubjectOrGroup(@Param("projectId") String projectId, @Param("skillId") String skillId)

    @Modifying
    @Query(value = '''
               WITH pointsToUpdate as (
                    select up.user_id, sum(up.points) as newPoints
                    from skill_definition sd,
                    user_points up
                    where sd.id = up.skill_ref_id
                          and up.project_id = :projectId
                          and sd.type = 'Subject'
                    group by up.user_id
                )
                update user_points up set points = pointsToUpdate.newPoints
                        from pointsToUpdate
                where up.user_id = pointsToUpdate.user_id
                and up.project_id = :projectId and up.skill_id is null
                and (not exists(select 1 from skill_definition imported where imported.project_id = :projectId and imported.copied_from_project_id <> imported.project_id)
                  or exists(select 1 from user_performed_skill e where e.project_id = :projectId and e.user_id = up.user_id)
                  or exists(select 1 from project_participation p where p.project_id = :projectId and p.user_id = up.user_id));''', nativeQuery=true)
    void updateUserPointsForProject(@Param("projectId") String projectId)

    @Modifying
    @Query(value = '''
               WITH pointsToUpdate as (
                    select up.user_id, sum(up.points) as newPoints
                    from skill_definition sd,
                    user_points up
                    where sd.id = up.skill_ref_id
                          and up.project_id = :projectId
                          and up.user_id = :userId
                          and sd.type = 'Subject'
                    group by up.user_id
                )
                update user_points up set points = pointsToUpdate.newPoints
                        from pointsToUpdate
                where up.user_id = pointsToUpdate.user_id
                and up.project_id = :projectId and up.skill_id is null;''', nativeQuery=true)
    void updateUserPointsForProjectAndUser(@Param("projectId") String projectId, @Param("userId") String userId)

    @Modifying
    @Query(value = '''
             WITH pointsToUpdate as (
                select up.user_id userId, sum(up.points) as newPoints
                from skill_definition parent,
                     skill_relationship_definition rel,
                     skill_definition child,
                     user_points up
                where parent.project_id = :projectId
                  and parent.skill_id = :skillId
                  and rel.parent_ref_id = parent.id
                  and rel.child_ref_id = child.id
                  and rel.type in ('RuleSetDefinition', 'GroupSkillToSubject')
                  and child.type = 'Skill'
                  and (child.enabled = 'true' or 'false' = :enabledSkillsOnly)
                  and child.id = up.skill_ref_id
                group by up.user_id
            )
            update user_points up set points = pointsToUpdate.newPoints
            from pointsToUpdate
            where up.user_id = pointsToUpdate.userId
              and up.project_id = :projectId and up.skill_id = :skillId
              and (not exists(select 1 from skill_definition imported where imported.project_id = :projectId and imported.copied_from_project_id <> imported.project_id)
                or exists(select 1 from user_performed_skill e where e.project_id = :projectId and e.user_id = up.user_id)
                or exists(select 1 from project_participation p where p.project_id = :projectId and p.user_id = up.user_id))''', nativeQuery = true)
    void updateSubjectUserPoints(@Param("projectId") String projectId, @Param("skillId") String skillId, @Param('enabledSkillsOnly') Boolean enabledSkillsOnly)


    @Modifying
    @Query(value = '''
             WITH pointsToUpdate as (
                select up.user_id userId, sum(up.points) as newPoints
                from skill_definition parent,
                     skill_relationship_definition rel,
                     skill_definition child,
                     user_points up
                where parent.project_id = :projectId
                  and parent.skill_id = :skillId
                  and rel.parent_ref_id = parent.id
                  and rel.child_ref_id = child.id
                  and rel.type in ('RuleSetDefinition', 'GroupSkillToSubject')
                  and child.type = 'Skill'
                  and (child.enabled = 'true' or 'false' = :enabledSkillsOnly)
                  and child.id = up.skill_ref_id
                  and up.user_id = :userId
                group by up.user_id
            )
            update user_points up set points = pointsToUpdate.newPoints
            from pointsToUpdate
            where up.user_id = pointsToUpdate.userId
              and up.project_id = :projectId and up.skill_id = :skillId''', nativeQuery = true)
    int updateSubjectUserPointsForUser(@Param("userId") String userId, @Param("projectId") String projectId, @Param("skillId") String skillId, @Param('enabledSkillsOnly') Boolean enabledSkillsOnly)

    @Modifying
    @Query(value = '''delete from user_points up 
            where 
                up.project_id = :projectId
                and up.skill_id = :subjectId
                and up.user_id not in (
                     select up.user_id userId
                        from skill_definition parent,
                             skill_relationship_definition rel,
                             skill_definition child,
                             user_points up
                        where parent.project_id = :projectId
                          and parent.skill_id = :subjectId
                          and rel.parent_ref_id = parent.id
                          and rel.child_ref_id = child.id
                          and rel.type in ('RuleSetDefinition', 'GroupSkillToSubject')
                          and child.type = 'Skill'
                          and child.id = up.skill_ref_id
                        group by up.user_id
                )
            ''', nativeQuery = true)
    int removeSubjectUserPointsForNonExistentSkillDef(@Param("projectId") String projectId, @Param("subjectId") String subjectId)

    @Modifying
    @Query('''delete from UserPoints where projectId = :projectId and points = 0''')
    void deleteZeroPointEntries(@Param("projectId") String projectId)

    @Modifying
    @Query('''delete from UserPoints up where up.projectId = :projectId and 
                                                up.userId in (
                                                    select upp.userId 
                                                    from UserPoints upp 
                                                    where upp.projectId = :projectId 
                                                    group by upp.userId 
                                                    having count(upp.id) = 1
                                                )''')
    void removeOrphanedProjectPoints(@Param("projectId") String projectId)

    @Modifying
    @Query('''delete from UserPoints up where up.projectId = :projectId and up.userId = :userId and
                                                up.userId in (
                                                    select upp.userId 
                                                    from UserPoints upp 
                                                    where upp.projectId = :projectId 
                                                    and upp.userId = :userId 
                                                    group by upp.userId 
                                                    having count(upp.id) = 1
                                                )''')
    void removeOrphanedProjectPointsForUser(@Param("projectId") String projectId, @Param("userId") String userId)

    List<UserPoints> findByUserIdAndProjectIdInAndSkillRefIdIsNull(String userId, List<String> projectIds)

}
