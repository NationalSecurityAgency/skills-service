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
package skills.storage.repos.nativeSql

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Conditional
import org.springframework.data.domain.Pageable
import org.springframework.stereotype.Service
import skills.controller.result.model.ProjectUser
import skills.storage.model.QueryUsersCriteria
import skills.storage.model.SkillDef
import skills.storage.model.SkillDefPartial
import skills.storage.model.SkillsDBLock
import skills.storage.repos.SkillRelDefRepo
import skills.storage.repos.SkillsDBLockRepo
import skills.storage.repos.UserPointsRepo

import jakarta.persistence.EntityManager
import jakarta.persistence.ParameterMode
import jakarta.persistence.PersistenceContext
import jakarta.persistence.Query
import java.util.stream.Stream

@Conditional(DBConditions.PostgresQL)
@Service
class PostgresQlNativeRepo {

    @PersistenceContext
    EntityManager entityManager;

    @Autowired
    UserPointsRepo userPointsRepo

    @Autowired
    SkillRelDefRepo skillRelDefRepo

    @Autowired
    SkillsDBLockRepo skillsDBLockRepo

    void decrementPointsForDeletedSkill(String projectId, String deletedSkillId, String parentSubjectSkillId) {
        String q = '''
        UPDATE user_points b set points = b.points - a.points
        FROM user_points a
        WHERE a.user_id = b.user_id
            and a.project_id = :projectId and a.skill_id= :deletedSkillId and (b.skill_id= :parentSubjectSkillId or b.skill_id is null) and b.project_id = :projectId'''.toString()

        Query query = entityManager.createNativeQuery(q);
        query.setParameter("projectId", projectId);
        query.setParameter("parentSubjectSkillId", parentSubjectSkillId)
        query.setParameter("deletedSkillId", deletedSkillId)
        query.executeUpdate();
    }

    void updateOverallScoresBySummingUpAllChildSubjects(String projectId, SkillDef.ContainerType subjectType) {
        String q = '''
        update user_points points set points = sum.sumPoints
        from (
            select
                user_id as sumUserId,
                sum(pointsInner.points) as sumPoints
            from user_points pointsInner
            join skill_definition definition on pointsInner.project_id = definition.project_id and
                pointsInner.skill_id = definition.skill_id and
                definition.type = :subjectType
            where pointsInner.project_id = :projectId and definition.project_id = :projectId
            group by sumUserId
        ) as sum
        where sum.sumUserId = points.user_id and points.skill_id is null and points.project_id = :projectId'''.toString()

        Query query = entityManager.createNativeQuery(q);
        query.setParameter("projectId", projectId);
        query.setParameter("subjectType", subjectType.toString())
        query.executeUpdate();
    }

    List<GraphRelWithAchievement> getDependencyGraphWithAchievedIndicator(String projectId, String skillId, String userId) {
        String q = '''
            WITH RECURSIVE requirements(parent_id, child_id, requires_native) AS NOT MATERIALIZED (
              select rel.parent_ref_id, rel.child_ref_id, true
              from skill_relationship_definition rel
              where rel.type = 'Dependence'
              union all
              select membership.child_ref_id, rel.child_ref_id, false
              from skill_relationship_definition membership
              join skill_definition badge on badge.id = membership.parent_ref_id and badge.type = 'Badge'
              join skill_relationship_definition rel on rel.parent_ref_id = badge.id and rel.type = 'Dependence'
              where membership.type = 'BadgeRequirement'
            ), reachable(skill_ref_id, follow_native, native_path) AS (
              select id, true, true from skill_definition where project_id = :projectId and skill_id = :skillId
              -- A node is expanded once per visibility mode, regardless of how many paths reach it.
              union
              select child.id, parent.project_id = child.project_id, current_node.native_path and req.requires_native
              from reachable current_node
              join requirements req on req.parent_id = current_node.skill_ref_id and (current_node.follow_native or not req.requires_native)
              join skill_definition parent on parent.id = req.parent_id
              join skill_definition child on child.id = req.child_id
            ), edges AS (
              select req.parent_id, req.child_id, bool_or(current_node.native_path and req.requires_native) as native_path,
                     bool_and(req.requires_native) as requires_native
              from reachable current_node
              join requirements req on req.parent_id = current_node.skill_ref_id and (current_node.follow_native or not req.requires_native)
              group by req.parent_id, req.child_id
            )
            select CAST(pd.project_id as TEXT) as parentProjectId, CAST(pd.name as TEXT) as parentProjectName,
                   parent.id as parentId, CAST(parent.skill_id as TEXT) as parentSkillId,
                   CAST(parent.name as TEXT) as parentName, CAST(parent.type as TEXT) as parentType,
                   CAST(pd1.project_id as TEXT) as childProjectId, CAST(pd1.name as TEXT) as childProjectName,
                   child.id as childId, CAST(child.skill_id as TEXT) as childSkillId, CAST(child.group_id as TEXT) as childSkillGroupId,
                   CAST(child.name as TEXT) as childName, CAST(child.type as TEXT) as childType,
                   ua.id as achievementId, edges.requires_native
            from edges
               join skill_definition parent on parent.id = edges.parent_id
               join skill_definition child on child.id = edges.child_id
               join project_definition pd on parent.project_id = pd.project_id
               join project_definition pd1 on child.project_id = pd1.project_id
               left join user_achievement ua on ua.skill_ref_id = child.id and ua.user_id = :userId
            order by edges.native_path desc, parent.skill_id, child.skill_id, parent.project_id, child.project_id
         '''.toString()

        Query query = entityManager.createNativeQuery(q);
        query.setParameter("projectId", projectId);
        query.setParameter("skillId", skillId)
        query.setParameter("userId", userId)

        List resList = query.getResultList()?.collect {
            new GraphRelWithAchievement(
                    parentProjectId: it[0],
                    parentProjectName: it[1],
                    parentId: it[2],
                    parentSkillId: it[3],
                    parentName: it[4],
                    parentType: it[5],
                    childProjectId: it[6],
                    childProjectName: it[7],
                    childId: it[8],
                    childSkillId: it[9],
                    childSkillGroupId: it[10],
                    childName: it[11],
                    childType: it[12],
                    achievementId: it[13],
                    requiresNative: it[14]
            )
        }
        return resList
    }

    void updatePointTotalsForSkill(String projectId, String subjectId, String skillId, int incrementDelta) {
        String q = '''
        WITH
            eventsRes AS (
                SELECT 
                    user_id, COUNT(id) eventCount
                FROM 
                    user_performed_skill
                WHERE 
                    skill_ref_id in (
                        select case when copied_from_skill_ref is not null then copied_from_skill_ref else id end as id 
                        from skill_definition 
                        where type = 'Skill' and project_id = :projectId and skill_id = :skillId
                    )
                GROUP BY 
                    user_id
            )
        UPDATE
            user_points points
        SET
            points = points + (eventsRes.eventCount * :incrementDelta)
        FROM
            eventsRes
        WHERE 
            eventsRes.user_id = points.user_id
            AND points.project_id=:projectId 
            AND (points.skill_id = :subjectId OR points.skill_id = :skillId OR points.skill_id IS NULL)'''

        Query query = entityManager.createNativeQuery(q);
        query.setParameter("projectId", projectId);
        query.setParameter("skillId", skillId)
        query.setParameter("subjectId", subjectId)
        query.setParameter("incrementDelta", incrementDelta)
        query.executeUpdate()
    }

    void updatePointTotalWhenOccurrencesAreDecreased(String projectId, String subjectId, String skillId, int pointIncrement, int newOccurrences, int previousOccurrences) {
        subjectId = subjectId ?: '';
        String q = '''
            WITH
                eventsRes AS (
                    SELECT rank_filter.user_id, count(rank_filter.id) eventCount
                    FROM (
                        SELECT user_performed_skill.id, user_performed_skill.user_id,
                            rank() OVER (
                                PARTITION BY user_id
                                ORDER BY created DESC
                            )
                        FROM user_performed_skill
                        where project_id = :projectId and skill_id = :skillId
                    ) rank_filter
                    WHERE RANK >= :newOccurrences
                    group by user_id
                )
            UPDATE 
                user_points points
            SET 
                points = points - :pointsDelta 
            FROM
                eventsRes
            WHERE
                eventsRes.user_id = points.user_id
                AND points.project_id=:projectId 
                AND (points.skill_id = :subjectId OR points.skill_id = :skillId OR points.skill_id IS NULL)'''

        Query query = entityManager.createNativeQuery(q);
        query.setParameter("projectId", projectId);
        query.setParameter("skillId", skillId)
        query.setParameter("subjectId", subjectId)
        query.setParameter("newOccurrences", newOccurrences)
        query.setParameter("pointsDelta", (previousOccurrences - newOccurrences) * pointIncrement)
        query.executeUpdate()
    }

    void removeExtraEntriesOfUserPerformedSkillByUser(String projectId, String skillId, int numEventsToKeep) {
        String q = '''
            DELETE from user_performed_skill ups
            USING (SELECT rank_filter.id FROM (
                SELECT user_performed_skill.id, user_performed_skill.performed_on,
                       rank() OVER (
                           PARTITION BY user_id
                           ORDER BY performed_on ASC
                           )
                FROM user_performed_skill where project_id = :projectId and skill_id = :skillId
            ) rank_filter WHERE RANK > :numEventsToKeep) as idsToRemove
            WHERE idsToRemove.id = ups.id;'''

        Query query = entityManager.createNativeQuery(q);
        query.setParameter("projectId", projectId);
        query.setParameter("skillId", skillId)
        query.setParameter("numEventsToKeep", numEventsToKeep)
        query.executeUpdate()
    }

    void removeUserAchievementsThatDoNotMeetNewNumberOfOccurrences(String projectId, String skillId, int numOfOccurrences) {
        String q = '''
            DELETE
            FROM user_achievement ua
            USING
                 (
                     SELECT user_id, count(id) eventCount
                     FROM user_performed_skill
                     WHERE
                         skill_id = :skillId and
                         project_id = :projectId
                     GROUP BY user_id
                 ) eventsByUserId
            WHERE ua.project_id = :projectId and 
                ua.skill_id = :skillId and 
                ua.user_id = eventsByUserId.user_id and 
                eventsByUserId.eventCount < :numOfOccurrences'''

        Query query = entityManager.createNativeQuery(q);
        query.setParameter("projectId", projectId);
        query.setParameter("skillId", skillId)
        query.setParameter("numOfOccurrences", numOfOccurrences)
        query.executeUpdate()
    }

    int addBadgeAchievementForEligibleUsers(String projectId, String badgeId, Integer badgeRowId, Boolean notified, Date start, Date end,
                                          boolean participantLimited = false, String communityKey = '', String communityValue = '') {

        String q = '''
        WITH badgeSkills AS (
            SELECT DISTINCT sr.child_ref_id childId
            FROM skill_relationship_definition sr
            WHERE sr.parent_ref_id = :badgeRowId AND sr.type = 'BadgeRequirement'
        )
        INSERT INTO user_achievement (user_id, project_id, skill_id, skill_ref_id, notified, points_when_achieved)
        SELECT ua.user_id, :projectId, :badgeId, :badgeRowId, :notified, -1
        FROM user_achievement ua 
        WHERE ua.skill_ref_id IN (SELECT childId FROM badgeSkills) AND
        NOT EXISTS (
            SELECT 1 
            FROM user_achievement 
            WHERE skill_id = :badgeId AND 
            user_id = ua.user_id AND
            project_id = :projectId
        )
        AND NOT EXISTS (
            SELECT 1
            FROM skill_relationship_definition prerequisite
            WHERE prerequisite.parent_ref_id = :badgeRowId AND prerequisite.type = 'Dependence'
            AND NOT EXISTS (
                SELECT 1
                FROM user_achievement prerequisiteAchievement
                WHERE prerequisiteAchievement.skill_ref_id = prerequisite.child_ref_id
                AND prerequisiteAchievement.user_id = ua.user_id
            )
        )
        GROUP BY ua.user_id 
        HAVING COUNT(DISTINCT ua.skill_ref_id) = (SELECT COUNT(*) FROM badgeSkills)'''

        if (participantLimited) {
            q += ''' AND (not exists(select 1 from skill_definition imported where imported.project_id = :projectId and imported.copied_from_project_id <> imported.project_id)
              or ((exists(select 1 from user_performed_skill e where e.project_id = :projectId and e.user_id = ua.user_id)
                or exists(select 1 from project_participation p where p.project_id = :projectId and p.user_id = ua.user_id))
                and (not exists(select 1 from settings s where s.project_id = :projectId and s.setting = 'user_community' and s.value = 'true')
                  or exists(select 1 from user_tags t where t.user_id = ua.user_id and t.key = :communityKey and t.value = :communityValue))))'''
        }

        final String dateFrag = '''
        AND 
        (
            SELECT MAX(performed_on) 
            FROM user_performed_skill 
            WHERE user_id = ua.user_id AND
            skill_ref_id IN (
                SELECT sr.child_ref_id
                FROM skill_relationship_definition sr
                WHERE sr.parent_ref_id = :badgeRowId AND sr.type IN ('BadgeRequirement', 'Dependence')
            )
        ) BETWEEN :start AND :end
        '''

        boolean dateCheck = start != null && end != null

        if (dateCheck) {
            q += dateFrag
        }

        Query query = entityManager.createNativeQuery(q);
        query.setParameter('projectId', projectId)
        query.setParameter('badgeId', badgeId)
        query.setParameter('badgeRowId', badgeRowId)
        query.setParameter('notified', notified.toString())

        if (participantLimited) {
            query.setParameter('communityKey', communityKey)
            query.setParameter('communityValue', communityValue)
        }

        if (dateCheck) {
            query.setParameter('start', start)
            query.setParameter('end', end)
        }

        return query.executeUpdate()
    }

    int addGlobalBadgeAchievementForEligibleUsers(String badgeId,
                                                  Integer badgeRowId,
                                                  Boolean notified,
                                                  Integer requiredSklls,
                                                  Integer requiredLevels,
                                                  Date start,
                                                  Date end) {

        final String cteFrag = '''
        WITH badgeSkills AS (
            SELECT sr.child_ref_id childId
            FROM skill_relationship_definition sr
            INNER JOIN skill_definition sd ON sr.parent_ref_id = sd.id AND
            sd.skill_id = :badgeId AND
            sd.project_id is null
        )
        '''

        final String insertStatement = '''
        INSERT INTO user_achievement (user_id, skill_id, skill_ref_id, notified, points_when_achieved)
        '''

        final String selectFrag = 'SELECT ua.user_id, :badgeId, :badgeRowId, :notified, -1'

        final String skillDateFrag = '''
        AND
        (
            SELECT MAX(performed_on)
            FROM user_performed_skill
            WHERE user_id=ua.user_id AND
            skill_ref_id IN (SELECT childId FROM badgeSkills)
        ) BETWEEN :start AND :end
        '''

        boolean includeLevels = requiredLevels != null && requiredLevels > 0
        boolean includeSkills = requiredSklls != null && requiredSklls > 0
        boolean includeDates = start != null && end != null

        String q = insertStatement
        String levels = ''
        String skills = ''
        if (includeLevels) {
            levels = selectFrag +
            '''
            FROM USER_ACHIEVEMENT ua
            INNER JOIN GLOBAL_BADGE_LEVEL_DEFINITION g ON g.level=ua.level 
            AND g.project_id = ua.project_id AND g.skill_id = :badgeId
            WHERE ua.SKILL_ID is null 
            GROUP BY ua.user_id having count(ua.project_id) >= (SELECT count(*) FROM global_badge_level_definition WHERE skill_id = :badgeId)
        '''
        }

        if (includeSkills) {
            skills = selectFrag +
            '''
            FROM USER_ACHIEVEMENT ua
            WHERE ua.skill_ref_id IN (SELECT childId FROM badgeSkills) AND
            NOT EXISTS (
                SELECT 1 
                FROM user_achievement 
                WHERE skill_id = :badgeId AND 
                user_id = ua.user_id AND
                project_id is null
            )
            GROUP BY ua.user_id 
            HAVING COUNT(*) = (SELECT COUNT(*) FROM badgeSkills)
            '''
        }

        if (includeSkills) {
            q = cteFrag + q + skills
            if (includeDates) {
                q += skillDateFrag
            }
        }

        if (includeLevels) {
            if (includeSkills) {
                q += '''
                INTERSECT
                '''
            }

            q += levels
        }

        if(!includeSkills && !includeLevels){
            return 0;
        }

        Query query = entityManager.createNativeQuery(q);
        query.setParameter('badgeId', badgeId)
        query.setParameter('badgeRowId', badgeRowId)
        query.setParameter('notified', notified.toString())
        if (includeSkills && includeDates) {
            query.setParameter('start', start)
            query.setParameter('end', end)
        }

        return query.executeUpdate()
    }

    void createOrUpdateUserEvent(String projectId, Integer skillRefId, String userId, Date start, String type, Integer count, Integer weekNumber) {
        //start and end date should be consistently formatted for updates to work
        String sql = '''
           INSERT INTO user_events (
            project_id,
            skill_ref_id, 
            user_id, 
            event_time, 
            count,
            event_type,
            week_number
           ) 
           VALUES (
            :projectId,
            :skillRefId, 
            :userId, 
            :start, 
            :count,
            :type,
            :weekNumber
          ) ON CONFLICT ON CONSTRAINT user_events_unique_row DO UPDATE SET count = user_events.count+excluded.count;
        '''

        Query query = entityManager.createNativeQuery(sql)
        query.setParameter("projectId", projectId)
        query.setParameter("skillRefId", skillRefId)
        query.setParameter("userId", userId)
        query.setParameter("start", start)
        query.setParameter("type", type)
        query.setParameter("count", count)
        query.setParameter("weekNumber", weekNumber)
        query.executeUpdate()
    }

    long countUsers(QueryUsersCriteria queryUsersCriteria) {
        String sql = QueryUserCriteriaHelper.generateCountSql(queryUsersCriteria)
        if (!sql) {
            return 0
        }

        Query query = entityManager.createNativeQuery(sql)
        QueryUserCriteriaHelper.setCountParams(query, queryUsersCriteria)

        return query.getSingleResult()
    }

    Stream<String> getUserIds(QueryUsersCriteria queryUsersCriteria) {
        String sql = QueryUserCriteriaHelper.generateSelectUserIdsSql(queryUsersCriteria)
        if (!sql) {
            return []
        }

        Query query = entityManager.createNativeQuery(sql)
        QueryUserCriteriaHelper.setSelectUserIdParams(query, queryUsersCriteria)

        return query.getResultStream()
    }

    void updateUserPointsForASkill(String projectId, String skillId) {
        userPointsRepo.updateUserPointsForASkill(projectId, skillId)
    }

    void updateUserPointsForSubject(String projectId, String skillId, Boolean enabledSkillsOnly) {
        userPointsRepo.updateSubjectUserPoints(projectId, skillId, false)
    }

    void updateUserPointsForProject(String projectId) {
        userPointsRepo.updateUserPointsForProject(projectId)
    }

    SkillsDBLock insertLockOrSelectExisting(String lockKey) {
        return skillsDBLockRepo.insertLockOrSelectExisting(lockKey)
    }


    List<SkillDefPartial> getSkillsWithCatalogStatusExplodeSkillGroups(String projectId, String subjectId) {
        skillRelDefRepo.getSkillsWithCatalogStatusExplodeSkillGroups(projectId, subjectId)
    }
}
