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
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.lang.Nullable
import skills.storage.model.DayCountItem
import skills.storage.model.SkillDef
import skills.storage.model.UserPerformedSkill
import skills.storage.model.UserTagCount

@CompileStatic
interface UserPerformedSkillRepo extends JpaRepository<UserPerformedSkill, Integer> {

    interface SkillEventId {
        Integer getSkillRefId()
        Integer getEventId()
    }

    @Query('''select e.skillRefId as skillRefId, e.id as eventId from UserPerformedSkill e
              where e.userId = :userId and e.skillRefId in :skillRefIds''')
    List<SkillEventId> findSkillEventIds(@Param('userId') String userId, @Param('skillRefIds') Collection<Integer> skillRefIds)

    @Query(value = '''select count(*) > 0 and count(*) = count(case when e.id in (:eventIds) then 1 end)
                       from quiz_to_skill_definition q
                       join skill_definition s on s.id = q.skill_ref_id
                       join user_performed_skill e on e.skill_ref_id = s.id and e.user_id = :userId
                       where q.quiz_ref_id = :quizRefId and s.id = :skillRefId
                         and s.self_reporting_type = 'Quiz' and s.copied_from_skill_ref is null''', nativeQuery = true)
    boolean hasOnlyCapturedQuizEvents(@Param('quizRefId') Integer quizRefId, @Param('skillRefId') Integer skillRefId,
                                      @Param('userId') String userId, @Param('eventIds') List<Integer> eventIds)

    @Query(value = '''select distinct a.user_id from user_quiz_attempt a
        join quiz_to_skill_definition q on q.quiz_ref_id = a.quiz_definition_ref_id
        join skill_definition s on s.id = q.skill_ref_id
        where s.project_id = ?1 and a.status = 'PASSED' and s.id = ?2
          and not exists(select 1 from user_performed_skill e where e.project_id = ?1 and e.user_id = a.user_id)
        order by a.user_id''', nativeQuery = true)
    List<String> findNewLocalQuizUsers(String projectId, Integer skillRefId)

    // find an "exact" performed event;
    // may have more than 1 event with the same exact timestamp, this happens when multiple events may fall
    // within configured time window and client send the same timestamp (example UI calendar control)
    @Query('''select u from UserPerformedSkill u
              where 
              u.skillRefId in (
                select case when s.copiedFrom is not null then s.copiedFrom else s.id end as id from SkillDef s
                where s.projectId = ?1 and
                s.skillId = ?2 and
                s.enabled = 'true'
              ) and
              u.userId = ?3 and
              u.performedOn = ?4''')
    @Nullable
    List<UserPerformedSkill> findAllByProjectIdAndSkillIdAndUserIdAndPerformedOn(String projectId, String skillId, String userId, Date performedOn)

    @Query('''select u from UserPerformedSkill u
              join SkillDef s on s.id = u.skillRefId
              where u.projectId = ?1 and
              s.projectId = ?1 and
              s.enabled = 'true' and
              s.copiedFrom is null and
              u.userId = ?2 and
              u.id in ?3''')
    @Nullable
    List<UserPerformedSkill> findNativeSkillEventsForBatchDeletion(String projectId, String userId, List<Integer> ids)

    @Query('''select count(distinct(u.userId)) as userCount, ut.value as tagValue 
              from UserPerformedSkill u
              join UserTag ut on ut.userId = u.userId
              where 
              u.skillRefId in (
                select case when s.copiedFrom is not null then s.copiedFrom else s.id end as id from SkillDef s
                where s.projectId = ?1 and
                s.skillId = ?2 and
                s.enabled = 'true'
              ) and ut.key = ?3
               and exists(select 1 from SkillDef destination where destination.projectId = ?1 and destination.skillId = ?2
                 and (destination.copiedFromProjectId is null or destination.copiedFromProjectId = destination.projectId
                   or exists(select 1 from UserPerformedSkill localEvent where localEvent.projectId = destination.projectId and localEvent.userId = u.userId)
                   or exists(select 1 from ProjectParticipation participant where participant.projectId = destination.projectId and participant.userId = u.userId)))
              and not exists (select 1 from ArchivedUser au where au.userId = u.userId and au.projectId = ?1)
              group by ut.value order by userCount desc''')
    @Nullable
    List<UserTagCount> findAllByProjectIdAndSkillIdAndUserTag(String projectId, String skillId, String userTagKey, Pageable pageable)

    @Nullable
    @Query('''select min(u.performedOn) from UserPerformedSkill u where u.projectId = ?1 and u.userId = ?2 and u.skillId in ?3''')
    Date findFirstPerformedSkill(String projectId, String userId, List<String> skillIds)

    void deleteByProjectIdAndSkillId(String projectId, String skillId)
    Long deleteBySkillRefId(Integer skillRefId)
    void deleteAllByUserIdAndProjectId(String userId, String projectId)
    void deleteAllByUserIdAndSkillRefIdIn(String userId, List<Integer> skillRefIds)

    @Query('''select count(u.id) from UserPerformedSkill u
              where 
              u.skillRefId in (
                select case when s.copiedFrom is not null then s.copiedFrom else s.id end as id from SkillDef s
                where s.projectId = ?2 and
                s.enabled = 'true' and
                (
                    lower(s.skillId) like lower(concat('%',?3,'%'))
                    OR lower(s.name) like lower(concat('%',?3,'%'))
                ) 
              ) and
              u.userId = ?1 and
              exists(select 1 from SkillDef destination where destination.projectId = ?2 and destination.enabled = 'true'
                and u.skillRefId = case when destination.copiedFrom is not null then destination.copiedFrom else destination.id end
                and (destination.copiedFromProjectId is null or destination.copiedFromProjectId = destination.projectId
                  or exists(select 1 from UserPerformedSkill localEvent where localEvent.projectId = destination.projectId and localEvent.userId = u.userId)
                  or exists(select 1 from ProjectParticipation participant where participant.projectId = destination.projectId and participant.userId = u.userId)))''')
    Long countByUserIdAndProjectIdAndSkillIdIgnoreCaseContaining(String userId, String projectId, String skillId)

    @Query('''select count(u.id) from UserPerformedSkill u
              where 
              u.skillRefId in (
                select case when s.copiedFrom is not null then s.copiedFrom else s.id end as id from SkillDef s
                where s.projectId = ?2 and
                s.enabled = 'true'
              ) and
              u.userId = ?1 and
              exists(select 1 from SkillDef destination where destination.projectId = ?2 and destination.enabled = 'true'
                and u.skillRefId = case when destination.copiedFrom is not null then destination.copiedFrom else destination.id end
                and (destination.copiedFromProjectId is null or destination.copiedFromProjectId = destination.projectId
                  or exists(select 1 from UserPerformedSkill localEvent where localEvent.projectId = destination.projectId and localEvent.userId = u.userId)
                  or exists(select 1 from ProjectParticipation participant where participant.projectId = destination.projectId and participant.userId = u.userId)))''')
    Long countByUserIdAndProjectId(String userId, String projectId)

    @Query('''select count(u.id) from UserPerformedSkill u
              where 
              u.skillRefId in (
                select case when s.copiedFrom is not null then s.copiedFrom else s.id end as id from SkillDef s
                where s.projectId = ?2 and
                s.skillId = ?3 and
                s.enabled = 'true'
              ) and
              u.userId = ?1''')
    Long countByUserIdAndProjectIdAndSkillId(String userId, String projectId, String skillId)

    @Query('''select count(u.id) from UserPerformedSkill u
              where 
              u.skillRefId in (
                select case when s.copiedFrom is not null then s.copiedFrom else s.id end as id from SkillDef s
                where s.projectId = ?2 and
                s.skillId = ?3 and
                s.enabled = 'true'
              ) and
              u.userId = ?1 and 
              u.performedOn > ?4 and
              u.performedOn < ?5''')
    Long countByUserIdAndProjectIdAndSkillIdAndPerformedOnGreaterThanAndPerformedOnLessThan(String userId, String projectId, String skillId, Date startDate, Date endDate)

    Boolean existsByUserId(String userId)

    @Query(value = '''select exists(select 1 from user_performed_skill
        where project_id = ?1 and user_id = ?2)''', nativeQuery = true)
    boolean existsLocalEventByProjectIdAndUserId(String projectId, String userId)

    @Query('''select true from UserPerformedSkill up 
                where up.skillRefId in (
                    select case when s.copiedFrom is not null then s.copiedFrom else s.id end as id 
                    from SkillDef s 
                    where s.projectId=?2 and
                    s.enabled = 'true'
                ) and
                up.userId = ?1''')
    Boolean existsByProjectIdAndUserId(String userId, String projectId)

    static interface PerformedSkillQRes {
        String getId()
        String getProjectId()
        String getSkillName()
        String getSkillId()
        @Nullable
        String getGroupId()
        Date getPerformedOn()
        String getSubjectId()
    }
    @Query('''select u.projectId as projectId, s.name as skillName, u.skillId as skillId, s.groupId as groupId, u.performedOn as performedOn, u.id as id, subjectDef.skillId as subjectId
              from UserPerformedSkill u, SkillDef s, SkillDef subjectDef, SkillRelDef srd
              where u.skillRefId in (
                select case when s.copiedFrom is not null then s.copiedFrom else s.id end as id from SkillDef s
                where s.projectId = ?2 and
                s.enabled = 'true' and
                (
                    lower(s.skillId) like lower(concat('%',?3,'%')) 
                    OR lower(s.name) like lower(concat('%',?3,'%'))
                )
              ) 
              and u.userId = ?1
              and exists(select 1 from SkillDef destination where destination.projectId = ?2 and destination.enabled = 'true'
                and u.skillRefId = case when destination.copiedFrom is not null then destination.copiedFrom else destination.id end
                and (destination.copiedFromProjectId is null or destination.copiedFromProjectId = destination.projectId
                  or exists(select 1 from UserPerformedSkill localEvent where localEvent.projectId = destination.projectId and localEvent.userId = u.userId)
                  or exists(select 1 from ProjectParticipation participant where participant.projectId = destination.projectId and participant.userId = u.userId)))
              and u.skillRefId = s.id
              AND subjectDef = srd.parent AND 
                  s = srd.child AND
                  (srd.type = 'RuleSetDefinition' or srd.type = 'GroupSkillToSubject') AND
                  subjectDef.type = 'Subject'  ''')
    List<PerformedSkillQRes> findByUserIdAndProjectIdAndSkillIdIgnoreCaseContaining(String userId, String projectId, String skillId, Pageable pageable)

    @Query('''SELECT COUNT(DISTINCT p.skillId) from UserPerformedSkill p where p.userId = ?2 
            and p.skillRefId in (
                select case when s.copiedFrom is not null then s.copiedFrom else s.id end as id
                from SkillDef s
                where s.type = 'Skill' and s.projectId = ?1 and
                s.enabled = 'true' and
                (s.copiedFromProjectId is null or s.copiedFromProjectId = s.projectId
                  or exists(select 1 from UserPerformedSkill localEvent where localEvent.projectId = s.projectId and localEvent.userId = p.userId)
                  or exists(select 1 from ProjectParticipation participant where participant.projectId = s.projectId and participant.userId = p.userId))
            )'''
    )
    Integer countDistinctSkillIdByProjectIdAndUserId(String projectId, String userId)

    @Query('''SELECT COUNT(DISTINCT p.userId) 
                from UserPerformedSkill p
                where p.skillRefId in (
                    select case when s.copiedFrom is not null then s.copiedFrom else s.id end as id
                    from SkillDef s
                    where 
                    s.projectId=?1 and 
                    s.skillId = ?2 and
                    s.enabled = 'true'
                    and (s.copiedFromProjectId is null or s.copiedFromProjectId = s.projectId
                      or exists(select 1 from UserPerformedSkill localEvent where localEvent.projectId = s.projectId and localEvent.userId = p.userId)
                      or exists(select 1 from ProjectParticipation participant where participant.projectId = s.projectId and participant.userId = p.userId))
                ) AND not exists (select 1 from ArchivedUser au where au.userId = p.userId and au.projectId = ?1)''')
    Integer countDistinctUserIdByProjectIdAndSkillId(String projectId, String skillId)

    @Query(''' select DISTINCT(sdParent)
        from SkillRelDef srd, SkillDef sdChild, SkillDef sdParent
            inner join UserPerformedSkill ups on sdParent.id = ups.skillRefId and ups.userId=?1
        where 
            srd.parent.id = sdParent.id and 
            srd.child.id=sdChild.id and
            sdChild.id in (
                select case when s.copiedFrom is not null then s.copiedFrom else s.id end as id from SkillDef s 
                where
                s.projectId=?2 and
                type = 'Skill' and
                s.skillId=?3 and
                s.enabled = 'true'
            ) and 
            srd.type='Dependence' ''')
    List<SkillDef> findPerformedParentSkills(String userId, String projectId, String skillId)

    @Query(''' select DISTINCT(sdParent)
        from SkillRelDef srd, SkillDef sdChild, SkillDef sdParent
            inner join UserPerformedSkill ups on sdParent.id = ups.skillRefId and ups.userId=?1
        where 
            srd.parent.id = sdParent.id and 
            srd.child.id=sdChild.id and
            sdChild.id in (
                select case when s.copiedFrom is not null then s.copiedFrom else s.id end as id from SkillDef s 
                where
                s.projectId=?2 and
                type = 'Skill' and
                s.enabled = 'true'
            ) and 
            ups.id in ?3 and
            srd.type='Dependence' ''')
    List<SkillDef> findPerformedParentSkillsById(String userId, String projectId, List<Integer> ids)

    @Nullable
    @Query(value = '''
        WITH skills AS (
            select case when child.copied_from_skill_ref is not null then child.copied_from_skill_ref else child.id end as id,
                   child.point_increment as pointIncrement,
                   child.project_id, child.copied_from_project_id
            from skill_definition parent,
                 skill_relationship_definition rel,
                 skill_definition child
            where parent.project_id = :projectId
              and parent.skill_id = :skillId
              and rel.parent_ref_id = parent.id
              and rel.child_ref_id = child.id
              and rel.type in ('RuleSetDefinition', 'GroupSkillToSubject')
              and child.type = 'Skill'
              and child.version <= :version
              and child.enabled = 'true'
        )
        select CAST(ups.performed_on as date) as day, SUM(skills.pointIncrement) as count
        from user_performed_skill ups,
             skills
        where ups.user_id = :userId
          and ups.skill_ref_id = skills.id
          and (skills.copied_from_project_id is null or skills.copied_from_project_id = skills.project_id
            or exists(select 1 from user_performed_skill local_event where local_event.project_id = skills.project_id and local_event.user_id = ups.user_id)
            or exists(select 1 from project_participation participant where participant.project_id = skills.project_id and participant.user_id = ups.user_id))
        group by CAST(ups.performed_on as date)''', nativeQuery = true)
    List<DayCountItem> calculatePointHistoryForSubject(@Param('projectId') String projectId,
                                                                           @Param('userId') String userId,
                                                                           @Param('skillId') String skillId,
                                                                           @Param('version') Integer version)

    @Nullable
    @Query(value = '''
        WITH skills AS (
            select case when copied_from_skill_ref is not null then copied_from_skill_ref else id end as id,
                   point_increment as pointIncrement,
                   child.project_id, child.copied_from_project_id
            from skill_definition child
            where project_id = :projectId
              and type = 'Skill'
              and version <= :version
              and enabled = 'true'
        )
        select CAST(ups.performed_on as date) as day, SUM(skills.pointIncrement) as count
        from user_performed_skill ups,
             skills
        where ups.user_id = :userId
          and ups.skill_ref_id = skills.id
          and (skills.copied_from_project_id is null or skills.copied_from_project_id = skills.project_id
            or exists(select 1 from user_performed_skill local_event where local_event.project_id = skills.project_id and local_event.user_id = ups.user_id)
            or exists(select 1 from project_participation participant where participant.project_id = skills.project_id and participant.user_id = ups.user_id))
        group by CAST(ups.performed_on as date)''', nativeQuery = true)
    List<DayCountItem> calculatePointHistoryForProject(@Param('projectId') String projectId,
                                                       @Param('userId') String userId,
                                                       @Param('version') Integer version)

    @Query('''select CAST(ups.performedOn as date) as day, count(ups.id) as count
        from UserPerformedSkill ups
        where
        ups.skillRefId in (
            select case when s.copiedFrom is not null then s.copiedFrom else s.id end as id
            from SkillDef s
            where s.type = 'Skill' and
            s.skillId = :skillId and
            s.projectId = :projectId and
            s.enabled = 'true' and
            (s.copiedFromProjectId is null or s.copiedFromProjectId = s.projectId
              or exists(select 1 from UserPerformedSkill localEvent where localEvent.projectId = s.projectId and localEvent.userId = ups.userId)
              or exists(select 1 from ProjectParticipation participant where participant.projectId = s.projectId and participant.userId = ups.userId))
        ) and
        ups.performedOn > :from and 
        not exists (select 1 from ArchivedUser au where au.userId = ups.userId and au.projectId = :projectId)
        group by CAST(ups.performedOn as date)
    ''')
    List<DayCountItem> countsByDay(@Param('projectId') String projectId, @Param('skillId') String skillId, @Param("from") Date from)

    @Query("SELECT p from UserPerformedSkill p where p.skillRefId=?1 and p.created > ?2 and p.created < ?3" )
    List<UserPerformedSkill> findAllBySkillRefIdWithinTimeRange(Integer skillRefId, Date start, Date end)

    @Nullable
    List<UserPerformedSkill> findAllBySkillRefIdAndUserId(Integer skillRefId, String userId)

    @Nullable
    List<UserPerformedSkill> findAllBySkillRefId(Integer skillRefId)

    @Nullable
    // returns oldest UPS for skill/user
    @Query(value = '''
        select performed.* from user_performed_skill performed
        join skill_definition skill on skill.id = performed.skill_ref_id
        where performed.skill_ref_id = ?1 and performed.user_id = ?2
        order by performed.performed_on, performed.id
        limit 1 for key share of skill
    ''', nativeQuery = true)
    UserPerformedSkill findOldestCreditForRenewal(Integer skillRefId, String userId)

    @Nullable
    // returns most recent UPS for skill/user
    UserPerformedSkill findTopBySkillRefIdAndUserIdOrderByPerformedOnDesc(Integer skillRefId, String userId)

    @Query('''SELECT MAX(ups.performedOn) FROM UserPerformedSkill ups WHERE ups.skillRefId = ?1 AND ups.userId = ?2''')
    Optional<Date> findLatestPerformedOn(Integer skillRefId, String userId)

    interface SkillCreditDates {
        Integer getSkillRefId()
        @Nullable
        Date getAchievedOn()
        @Nullable
        Date getPerformedOn()
    }

    // Read both dates in one snapshot. A copy can lag behind its source after expiration and re-earning.
    @Query(value = '''WITH RECURSIVE credit_source AS (
                          SELECT id AS requested_id, id AS credit_id, copied_from_skill_ref
                          FROM skill_definition WHERE id IN (:skillRefIds)
                          UNION ALL
                          SELECT credit_source.requested_id, source.id, source.copied_from_skill_ref
                          FROM credit_source JOIN skill_definition source ON source.id = credit_source.copied_from_skill_ref
                      )
                      SELECT credit_source.requested_id AS skillRefId, MIN(local_award.achieved_on) AS achievedOn,
                             CASE WHEN credit_source.requested_id = credit_source.credit_id
                                    OR MIN(local_award.achieved_on) = MIN(source_award.achieved_on)
                                  THEN MAX(ups.performed_on) END AS performedOn
                      FROM credit_source
                      LEFT JOIN user_achievement local_award ON local_award.skill_ref_id = credit_source.requested_id
                          AND local_award.user_id = :userId AND local_award.level IS NULL
                      LEFT JOIN user_achievement source_award ON source_award.skill_ref_id = credit_source.credit_id
                          AND source_award.user_id = :userId AND source_award.level IS NULL
                          AND credit_source.requested_id <> credit_source.credit_id
                      LEFT JOIN user_performed_skill ups ON ups.skill_ref_id = credit_source.credit_id AND ups.user_id = :userId
                      WHERE credit_source.copied_from_skill_ref IS NULL
                      GROUP BY credit_source.requested_id, credit_source.credit_id''', nativeQuery = true)
    List<SkillCreditDates> findSkillCreditDates(@Param('userId') String userId, @Param('skillRefIds') List<Integer> skillRefIds)

}
