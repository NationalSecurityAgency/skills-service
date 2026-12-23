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

    private boolean isLinkedLocally(UserInfo caller, String quizId) {
        return quizId && quizToSkillDefRepo.isQuizLinkedToEnabledSkillInProject(quizId, caller.proxyingSystemId)
    }

    boolean canAccessQuiz(UserInfo caller, String quizId) {
        return isLinkedLocally(caller, quizId) || !sharedQuizSkillRefs(caller, quizId).isEmpty()
    }

    boolean authorizeQuizContext(UserInfo caller, String userId, String quizId, String projectId, String skillId) {
        if (!caller?.proxied || isLinkedLocally(caller, quizId)) return false

        List<Integer> allowedSkillRefs = sharedQuizSkillRefs(caller, quizId)
        if (allowedSkillRefs && projectId && skillId && caller.username.equalsIgnoreCase(userId)) {
            SkillDef skill = skillDefRepo.findByProjectIdAndSkillIdIgnoreCaseAndTypeIn(projectId, skillId, [SkillDef.ContainerType.Skill])
            if (allowedSkillRefs.contains(skill?.id)) return true
        }
        throw new AccessDeniedException('The quiz is not linked to an authorized learning path prerequisite')
    }

    void authorizeAttempt(UserInfo caller, String quizId, UserQuizAttempt attempt) {
        if (!caller?.proxied || isLinkedLocally(caller, quizId)) return

        // Attempts belong to a learner and quiz. A currently eligible prerequisite grants access to that quiz.
        if (caller.username.equalsIgnoreCase(attempt.userId) && !sharedQuizSkillRefs(caller, quizId).isEmpty()) return

        throw new AccessDeniedException('This quiz attempt is outside the project token scope')
    }

    private List<Integer> sharedQuizSkillRefs(UserInfo caller, String quizId) {
        if (!quizId || !caller.canUseLinkedQuizzes()) return Collections.emptyList()

        Set<Integer> readable = dependencyValidator.readableSharedPrerequisiteIds(caller.proxyingSystemId, caller.username)
        return readable ? quizToSkillDefRepo.findEnabledPrerequisiteSkillRefsForQuiz(quizId, caller.proxyingSystemId, readable) : Collections.emptyList()
    }
}
