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
package skills.services.quiz

import callStack.profiler.Profile
import groovy.util.logging.Slf4j
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.domain.PageRequest
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import skills.auth.UserAuthService
import skills.auth.UserInfoService
import skills.controller.exceptions.ErrorCode
import skills.controller.exceptions.SkillQuizException
import skills.controller.request.model.SkillImportRequest
import skills.controller.request.model.SkillProjectCopyRequest
import skills.controller.request.model.SkillRequest
import skills.services.BadgeUtils
import skills.services.CatalogParticipantBackfillService
import skills.services.LockingService
import skills.services.RuleSetDefGraphService
import skills.services.UserAchievementsAndPointsManagement
import skills.services.admin.BatchOperationsTransactionalAccessor
import skills.services.admin.UserCommunityService
import skills.storage.model.QuizDef
import skills.storage.model.QuizToSkillDef
import skills.storage.model.SkillDef
import skills.storage.model.SkillDefMin
import skills.storage.model.SkillDefParent
import skills.storage.model.SkillDefWithExtra
import skills.storage.model.SkillRelDef
import skills.storage.model.UserAchievement
import skills.storage.model.UserQuizAttempt
import skills.storage.repos.QuizDefRepo
import skills.storage.repos.QuizToSkillDefRepo
import skills.storage.repos.UserAchievedLevelRepo
import skills.storage.repos.UserPerformedSkillRepo
import skills.storage.repos.UserPointsRepo
import skills.storage.repos.UserQuizAttemptRepo

@Service
@Slf4j
class QuizToSkillService {

    @Autowired
    QuizDefRepo quizDefRepo

    @Autowired
    QuizToSkillDefRepo quizToSkillDefRepo

    @Autowired
    UserQuizAttemptRepo quizAttemptRepo

    @Autowired
    BatchOperationsTransactionalAccessor batchOperationsTransactionalAccessor

    @Autowired
    UserAchievementsAndPointsManagement userAchievementsAndPointsManagement

    @Autowired
    RuleSetDefGraphService ruleSetDefGraphService

    @Autowired
    UserPerformedSkillRepo userPerformedSkillRepo

    @Autowired
    UserPointsRepo userPointsRepo

    @Autowired
    UserAchievedLevelRepo userAchievedRepo

    @Autowired
    UserCommunityService userCommunityService

    @Autowired
    UserAuthService userAuthService

    @Autowired
    UserInfoService userInfoService

    @Autowired CatalogParticipantBackfillService catalogBackfillService
    @Autowired LockingService lockingService

    @Transactional
    void handleQuizToSkillRelationship(SkillDef savedSkill, SkillRequest skillRequest){
        boolean isSkillCatalogImport = skillRequest instanceof SkillImportRequest
        if (savedSkill.copiedFrom != null && !isSkillCatalogImport) {
            // Edits to imported skills preserve the quiz inherited from the source skill.
            return
        }

        QuizDef quizDef = getQuizDef(skillRequest.quizId)

        if (userCommunityService.isUserCommunityOnlyQuiz(quizDef.quizId) && !userCommunityService.isUserCommunityOnlyProject(savedSkill.projectId)) {
            String msg = "Cannot assign quiz [${quizDef.quizId}] to [${savedSkill.projectId}] because project does not have [${userCommunityService.getCommunityNameBasedOnConfAndItemStatus(true)}] permission"
            throw new SkillQuizException(msg, quizDef.quizId, ErrorCode.AccessDenied)
        }

        if (!isSkillCatalogImport) {
            saveQuizToSkillAssignment(savedSkill, quizDef)
            boolean isProjectCopyRequest = skillRequest instanceof SkillProjectCopyRequest
            boolean isEnabledSkillInRequest = Boolean.valueOf(skillRequest.enabled)
            if (!isProjectCopyRequest && isEnabledSkillInRequest && hasPassingAttempt(quizDef.id)) {
                updateAffectedUserPointsAndAchievements(quizDef.id, savedSkill)
            }
        } else if (hasPassingAttempt(quizDef.id)) {
            List<Integer> fromSkillRefIds = [savedSkill.copiedFrom]
            batchOperationsTransactionalAccessor.copySkillUserPointsToTheImportedProjects(savedSkill.projectId, fromSkillRefIds)
            batchOperationsTransactionalAccessor.copySkillAchievementsToTheImportedProjects(savedSkill.projectId, fromSkillRefIds)
            updateGroupSubjectAndProjectPointsAndAchievements(savedSkill)
        }
    }

    @Transactional
    void backfillEnabledQuizSkill(SkillDef skill) {
        if (skill.selfReportingType == SkillDef.SelfReportingType.Quiz && skill.copiedFrom == null) {
            Integer quizRefId = quizToSkillDefRepo.getQuizIdBySkillIdRef(skill.id)?.quizRefId
            if (quizRefId && hasPassingAttempt(quizRefId)) {
                updateAffectedUserPointsAndAchievements(quizRefId, skill)
            }
        }
    }

    private void saveQuizToSkillAssignment(SkillDef savedSkill, QuizDef quizDef) {
        Integer skillRef = savedSkill.id

        QuizToSkillDefRepo.QuizNameAndId quizNameAndId = quizToSkillDefRepo.getQuizIdBySkillIdRef(skillRef)
        if (quizNameAndId?.quizId == quizDef.quizId) {
            return
        }

        // The association grants project admins read access to the quiz, including its runs.
        if (!userAuthService.isUserQuizAdmin(userInfoService.currentUser, quizDef.quizId)) {
            throw new AccessDeniedException("Quiz administrator access is required to assign quiz [${quizDef.quizId}] to a skill")
        }

        if (quizNameAndId) {
            quizToSkillDefRepo.deleteBySkillRefId(skillRef)
            quizToSkillDefRepo.flush()
        }
        quizToSkillDefRepo.save(new QuizToSkillDef(quizRefId: quizDef.id, skillRefId: skillRef))
    }

    @Profile
    private void updateAffectedUserPointsAndAchievements(Integer quizRefId, SkillDef savedSkill) {
        Integer skillRef = savedSkill.id

        List<String> firstLocalUsers = userPerformedSkillRepo.findNewLocalQuizUsers(savedSkill.projectId, skillRef)
        // Qualification retains project locks across this multi-user transaction. Take
        // all learner locks first so a concurrent visit cannot hold one while waiting on us.
        firstLocalUsers.sort().each { String userId -> lockingService.lockForSkillReporting(userId, savedSkill.projectId) }
        batchOperationsTransactionalAccessor.backfillQuizSkillCredit(quizRefId, skillRef)

        updateGroupSubjectAndProjectPointsAndAchievements(savedSkill)
        firstLocalUsers.each { String userId -> catalogBackfillService.qualify(savedSkill.projectId, userId) }
    }

    private boolean hasPassingAttempt(Integer quizRefId) {
        return !quizAttemptRepo.findByQuizRefIdByStatus(quizRefId, [UserQuizAttempt.QuizAttemptStatus.PASSED], PageRequest.of(0, 1)).empty
    }

    private void updateGroupSubjectAndProjectPointsAndAchievements(SkillDef savedSkill) {
        Integer skillRef = savedSkill.id

        if (savedSkill.groupId) {
            SkillDef group = ruleSetDefGraphService.getMyGroupParent(skillRef)
            if (group) {
                batchOperationsTransactionalAccessor.identifyAndAddGroupAchievements([group])
            }
        }

        SkillDef subject = ruleSetDefGraphService.getMySubjectParent(skillRef)
        batchOperationsTransactionalAccessor.handlePointsAndAchievementsForSubject(subject)
        batchOperationsTransactionalAccessor.handlePointsAndAchievementsForProject(savedSkill.projectId)
    }

    @Profile
    @Transactional
    void  removeQuizToSkillAssignment(SkillDefParent skillDef) {
        Integer skillRefId = skillDef.id

        quizToSkillDefRepo.deleteBySkillRefId(skillRefId)
        quizToSkillDefRepo.flush()

        long userPerformedSkillNumRemoved = userPerformedSkillRepo.deleteBySkillRefId(skillRefId)
        log.info("Removed [{}] UserPerformedSkill records for skill.id=[{}]", userPerformedSkillNumRemoved, skillRefId)
        long userPointsNumRemoved = userPointsRepo.deleteBySkillRefId(skillRefId)
        log.info("Removed [{}] UserUserPointsPerformedSkill records for skill.id=[{}]", userPointsNumRemoved, skillRefId)
        int numAchievementsRemoved = userAchievedRepo.deleteAllBySkillRefId(skillRefId)
        log.info("Removed [{}] UserAchievement records for skill.id=[{}]", numAchievementsRemoved, skillRefId)

        removeGroupAchievements(skillDef)
        removeBadgeAchievements(skillDef)

        SkillDef subject = ruleSetDefGraphService.getMySubjectParent(skillDef.id)
        batchOperationsTransactionalAccessor.removeSubjectUserPointsForNonExistentSkillDef(subject.projectId, subject.skillId)
        batchOperationsTransactionalAccessor.updateUserPointsForSubject(subject.projectId, subject.skillId)
        userAchievementsAndPointsManagement.removeSubjectLevelAchievementsIfUsersDoNotQualify(subject)

        userPointsRepo.removeOrphanedProjectPoints(skillDef.projectId)
        batchOperationsTransactionalAccessor.updateUserPointsForProject(skillDef.projectId)
        userAchievementsAndPointsManagement.removeProjectLevelAchievementsIfUsersDoNotQualify(skillDef.projectId)
    }

    @Profile
    private void removeGroupAchievements(SkillDefParent skillDef) {
        if (skillDef.groupId) {
            SkillDef group = ruleSetDefGraphService.getMyGroupParent(skillDef.id)
            if (group) {
                long userAchievementNumRemoved = userAchievedRepo.deleteAllBySkillRefId(group.id)
                log.info("Removed [{}] UserAchievement records for group.id=[{}({})]", userAchievementNumRemoved, group.skillId, group.id)
            }
        }
    }

    @Profile
    private void removeBadgeAchievements(SkillDefParent skillDef) {
        List<SkillDef> badges = ruleSetDefGraphService.getBadgesSkillBelongsTo(skillDef.id)
        badges?.each { SkillDef badge ->
            if (BadgeUtils.withinActiveTimeframe(badge)) {
                long userAchievementNumRemoved = userAchievedRepo.deleteAllBySkillRefId(badge.id)
                log.info("Removed [{}] UserAchievement records for badge.id=[{}({})]", userAchievementNumRemoved, badge.skillId, badge.id)
            }
        }
    }

    QuizToSkillDefRepo.QuizNameAndId getQuizIdForSkillRefId(Integer skillRefId) {
        return quizToSkillDefRepo.getQuizIdBySkillIdRef(skillRefId)
    }

    private QuizDef getQuizDef(String quizId) {
        QuizDef quizDef = quizDefRepo.findByQuizIdIgnoreCase(quizId)
        if (!quizDef) {
            throw new SkillQuizException("Failed to find quiz id.", quizId, ErrorCode.BadParam)
        }
        return quizDef
    }
}
