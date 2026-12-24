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
package skills.auth

import groovy.transform.CompileStatic
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Component
import skills.services.DependencyValidator
import skills.services.admin.SkillsDepsService
import skills.skillLoading.SharedSkillAccessService
import skills.storage.model.SkillDef
import skills.storage.model.UserQuizAttempt
import skills.storage.repos.QuizToSkillDefRepo
import skills.storage.repos.SkillDefRepo

@Component
@CompileStatic
class ProjectQuizAccess {

    @Autowired
    QuizToSkillDefRepo quizToSkillDefRepo
    @Autowired
    SkillDefRepo skillDefRepo
    @Autowired
    DependencyValidator dependencyValidator
    @Autowired
    SharedSkillAccessService sharedSkillAccessService
    @Autowired
    SkillsDepsService skillsDepsService
    @Autowired
    UserInfoService userInfoService

    private boolean isLinkedLocally(UserInfo caller, String quizId) {
        return quizId && quizToSkillDefRepo.isQuizLinkedToEnabledSkillInProject(quizId, caller.proxyingSystemId)
    }

    boolean isQuizInScope(UserInfo caller, String quizId) {
        // Legacy tokens need the same scope check so eligible requests can trigger token renewal.
        return isLinkedLocally(caller, quizId) || ((caller.canUseLinkedQuizzes() || caller.legacyProjectToken) &&
                !sharedQuizSkillRefs(caller, quizId).isEmpty())
    }

    boolean authorizeQuizContext(UserInfo caller, String userId, String quizId, String projectId, String skillId) {
        if (!caller?.proxied) return false

        if (caller.canUseLinkedQuizzes() && isSharedQuizContext(caller, userId, quizId, projectId, skillId)) return true
        if (isLinkedLocally(caller, quizId)) return false

        throw new AccessDeniedException('The quiz or survey is not linked to an authorized Learning Path prerequisite or Global Badge requirement')
    }

    boolean canOpenSharedQuiz(String userId, String quizId, String projectId, String skillId) {
        UserInfo caller = userInfoService.currentUser
        return caller?.proxied && (caller.canUseLinkedQuizzes() || caller.legacyProjectToken) &&
                (isSharedQuizContext(caller, userId, quizId, projectId, skillId) || isLinkedLocally(caller, quizId))
    }

    private boolean isSharedQuizContext(UserInfo caller, String userId, String quizId, String projectId, String skillId) {
        if (projectId && projectId != caller.proxyingSystemId && skillId && caller.username.equalsIgnoreCase(userId)) {
            SkillDef skill = skillDefRepo.findByProjectIdAndSkillIdIgnoreCaseAndTypeIn(projectId, skillId, [SkillDef.ContainerType.Skill])
            return skill != null && sharedQuizSkillRefs(caller, quizId).contains(skill.id)
        }
        return false
    }

    void authorizeAttempt(UserInfo caller, String quizId, UserQuizAttempt attempt) {
        if (!caller?.proxied || isLinkedLocally(caller, quizId)) return

        // Attempts belong to a learner and quiz. Access requires a currently eligible skill.
        if (caller.canUseLinkedQuizzes() && caller.username.equalsIgnoreCase(attempt.userId) &&
                !sharedQuizSkillRefs(caller, quizId).isEmpty()) return

        throw new AccessDeniedException('This quiz attempt is outside the project token scope')
    }

    boolean canUseImportedSkill(UserInfo caller, String userId, String quizId, String importingProjectId, Integer importedSkillRefId) {
        return caller.canUseLinkedQuizzes() && caller.username?.equalsIgnoreCase(userId) &&
                (caller.proxyingSystemId == importingProjectId || sharedQuizSkillRefs(caller, quizId).contains(importedSkillRefId))
    }

    private Set<Integer> sharedQuizSkillRefs(UserInfo caller, String quizId) {
        if (!quizId) return Collections.emptySet()

        String projectId = caller.proxyingSystemId
        String userId = caller.username
        Set<Integer> allowedSkillRefs = new HashSet<>()
        if (dependencyValidator.isScopedProxyForLearner(projectId, userId)) {
            Map<String, Boolean> eligibleProjects = [:]
            for (SkillDef skill : quizToSkillDefRepo.findEnabledSharedPrerequisitesForQuiz(quizId, projectId)) {
                if (eligibleProjects.computeIfAbsent(skill.projectId) { String sourceProjectId ->
                    skillsDepsService.canTakeSharedPrerequisiteQuiz(sourceProjectId)
                }) {
                    allowedSkillRefs.add(skill.id)
                }
            }
        }
        for (SkillDef skill : quizToSkillDefRepo.findEnabledGlobalBadgeSkillsForQuiz(quizId, projectId)) {
            if (sharedSkillAccessService.canReadGlobalBadgeSkill(projectId, userId, skill.projectId, skill.skillId)) {
                allowedSkillRefs.add(skill.id)
            }
        }
        return allowedSkillRefs
    }
}
