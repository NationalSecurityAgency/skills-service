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

import jakarta.servlet.http.HttpServletRequest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Lazy
import org.springframework.http.HttpMethod
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher
import org.springframework.security.web.util.matcher.RequestMatcher
import org.springframework.stereotype.Service
import skills.services.admin.UserCommunityService
import skills.skillLoading.SharedSkillAccessService
import skills.storage.model.QuizDef
import skills.storage.model.UserQuizAttempt
import skills.storage.repos.AttachmentRepo
import skills.storage.repos.QuizAnswerDefRepo
import skills.storage.repos.QuizDefRepo
import skills.storage.repos.QuizQuestionDefRepo
import skills.storage.repos.QuizToSkillDefRepo
import skills.storage.repos.SkillRelDefRepo
import skills.storage.repos.UserQuizAttemptRepo

/** Project clients delegate a learner identity, not that learner's dashboard access. */
@Service
class ProxyTokenAuthorizationService {

    private static final List<RequestMatcher> PROJECT_APIS = [
            '/api/projects/{projectId}/**',
            '/api/myprojects/{projectId}/**',
    ].collect { String path -> PathPatternRequestMatcher.pathPattern(path) }

    private static final List<RequestMatcher> READ_HELPERS = readMatchers([
            // WebSocket destinations are independently checked by WebSocketAuthorizationChannelInterceptor.
            '/app/userInfo', '/api/quizAttempts', '/public/**', '/icons/**', '/static/**', '/assets/**', '/skills-websocket/**',
    ])

    private static final List<RequestMatcher> WRITE_HELPERS = [
            PathPatternRequestMatcher.pathPattern(HttpMethod.POST, '/api/validation/description'),
            PathPatternRequestMatcher.pathPattern(HttpMethod.POST, '/api/pageVisit'),
            PathPatternRequestMatcher.pathPattern(HttpMethod.PUT, '/api/pageVisit'),
            PathPatternRequestMatcher.pathPattern(HttpMethod.POST, '/public/log'),
            PathPatternRequestMatcher.pathPattern(HttpMethod.POST, '/skills-websocket/**'),
    ]

    private static final List<RequestMatcher> QUIZ_APIS = readMatchers([
            '/api/quizzes/{quizId}',
            '/api/quiz-definitions/{quizId}/questions/{questionId}/videoCaptions',
            '/api/quiz-definitions/{quizId}/questions/{questionId}/videoTranscript',
    ]) + [HttpMethod.POST, HttpMethod.PUT].collectMany { HttpMethod method ->
        [
                '/api/quizzes/{quizId}/attempt',
                '/api/quizzes/{quizId}/attempt/{attemptId}/answers/{answerId}',
                '/api/quizzes/{quizId}/attempt/{attemptId}/complete',
                '/api/quizzes/{quizId}/attempt/{attemptId}/fail',
        ].collect { String path -> PathPatternRequestMatcher.pathPattern(method, path) }
    }

    private static final List<RequestMatcher> ATTEMPT_APIS = readMatchers(['/api/quizAttempts/{attemptId}'])
    private static final List<RequestMatcher> DOWNLOAD_APIS = readMatchers(['/api/download/{uuid}'])
    private static final List<RequestMatcher> BADGE_ICON_APIS = readMatchers(['/api/badges/{badgeId}/customIconCss'])

    @Autowired
    QuizToSkillDefRepo quizToSkillDefRepo

    @Autowired
    UserQuizAttemptRepo quizAttemptRepo

    @Autowired
    QuizDefRepo quizDefRepo

    @Autowired
    QuizAnswerDefRepo quizAnswerRepo

    @Autowired
    QuizQuestionDefRepo quizQuestionRepo

    @Autowired
    AttachmentRepo attachmentRepo

    @Autowired
    SkillRelDefRepo skillRelDefRepo

    @Autowired
    UserCommunityService userCommunityService

    @Autowired
    @Lazy
    SharedSkillAccessService sharedSkillAccessService

    boolean isRequestAllowed(UserInfo user, HttpServletRequest request) {
        if (!user?.proxied || !user.proxyingSystemId || request == null) {
            return false
        }

        Map<String, String> variables = match(request, PROJECT_APIS)
        if (variables != null) {
            // Match MVC's decoded, context-relative path, never a query/body project ID.
            return user.proxyingSystemId == variables.projectId
        }
        if (match(request, READ_HELPERS) != null || match(request, WRITE_HELPERS) != null) {
            return true
        }

        variables = match(request, QUIZ_APIS)
        if (variables != null) {
            if (!canAccessQuiz(user, variables.quizId)) return false
            if (variables.questionId) {
                Integer questionId = parseId(variables.questionId)
                if (questionId == null || !quizQuestionRepo.findAllByQuizIdAndIds(variables.quizId, [questionId])) return false
            }
            if (variables.attemptId) {
                Integer attemptId = parseId(variables.attemptId)
                if (!canAccessAttempt(user, attemptId, variables.quizId)) return false
                if (variables.answerId) {
                    Integer answerId = parseId(variables.answerId)
                    if (answerId == null || !quizAnswerRepo.doesAnswerBelongToQuizAttempt(attemptId, answerId)) return false
                }
            }
            return true
        }

        variables = match(request, ATTEMPT_APIS)
        if (variables != null) return canAccessAttempt(user, parseId(variables.attemptId))

        variables = match(request, DOWNLOAD_APIS)
        if (variables != null) return canDownload(user, variables.uuid)

        variables = match(request, BADGE_ICON_APIS)
        if (variables != null) {
            return skillRelDefRepo.isProjectInPublishedGlobalBadge(user.proxyingSystemId, variables.badgeId)
        }
        return false
    }

    boolean canAccessQuiz(UserInfo user, String quizId) {
        if (!quizId) return false
        if (quizToSkillDefRepo.isQuizAvailableToProject(quizId, user.proxyingSystemId)) return true
        QuizDef quiz = quizDefRepo.findByQuizIdIgnoreCase(quizId)
        return quiz && quizToSkillDefRepo.getEnabledSkillsForQuizIncludingCopies(quiz.id).any { QuizToSkillDefRepo.ProjectIdAndSkillId skill ->
            canAccessSharedSkill(user, skill.projectId, skill.skillId)
        }
    }

    boolean canAccessSharedSkill(UserInfo user, String projectId, String skillId) {
        if (user.proxyingSystemId == projectId) return true
        // Globally visible/inherited content alone does not delegate learner records or quiz execution.
        SharedSkillAccessService.ReadAccess access = sharedSkillAccessService.getReadAccess(user.proxyingSystemId, projectId, skillId)
        if (access == null || access == SharedSkillAccessService.ReadAccess.Inherited) return false
        if (access == SharedSkillAccessService.ReadAccess.ExplicitShare &&
                skillRelDefRepo.checkIfSkillInAnotherProjectPartOfLearningPath(user.proxyingSystemId, projectId, skillId)) return true

        // Badge delegation is independent of explicit sharing and requires a published, visible badge.
        return skillRelDefRepo.findEnabledGlobalBadgeIdsForSharedSkill(user.proxyingSystemId, projectId, skillId).any { Integer badgeId ->
            !userCommunityService.isUserCommunityOnlyGlobalBadge(badgeId) || userCommunityService.isUserCommunityMember(user.username)
        }
    }

    List<String> getAccessibleAttemptQuizIds(UserInfo user) {
        return quizAttemptRepo.findDistinctQuizIdsByUserId(user.username.toLowerCase()).findAll { String quizId ->
            canAccessQuiz(user, quizId)
        }
    }

    private boolean canAccessAttempt(UserInfo user, Integer attemptId, String requestedQuizId = null) {
        if (attemptId == null) return false
        UserQuizAttempt attempt = quizAttemptRepo.findById(attemptId).orElse(null)
        if (!attempt || !user.username.equalsIgnoreCase(attempt.userId)) return false
        QuizDef quiz = quizDefRepo.findById(attempt.quizDefinitionRefId).orElse(null)
        return quiz && (!requestedQuizId || quiz.quizId.equalsIgnoreCase(requestedQuizId)) && canAccessQuiz(user, quiz.quizId)
    }

    private boolean canDownload(UserInfo user, String uuid) {
        AttachmentRepo.AttachmentScope attachment = attachmentRepo.findScopeByUuid(uuid)
        if (!attachment) return false
        if (attachment.quizId) return canAccessQuiz(user, attachment.quizId)
        if (attachment.projectId == user.proxyingSystemId) return true
        if (attachment.projectId && attachment.skillId) {
            // Retain media on skills deliberately shared through learning paths/global badges.
            return sharedSkillAccessService.getReadAccess(user.proxyingSystemId, attachment.projectId, attachment.skillId) != null
        }
        return !attachment.projectId && attachment.skillId &&
                skillRelDefRepo.isProjectInPublishedGlobalBadge(user.proxyingSystemId, attachment.skillId)
    }

    private static Integer parseId(String value) {
        return value?.isInteger() ? value.toInteger() : null
    }

    private static Map<String, String> match(HttpServletRequest request, List<RequestMatcher> matchers) {
        for (RequestMatcher matcher : matchers) {
            RequestMatcher.MatchResult result = matcher.matcher(request)
            if (result.isMatch()) return result.variables
        }
        return null
    }

    private static List<RequestMatcher> readMatchers(List<String> paths) {
        return [HttpMethod.GET, HttpMethod.HEAD].collectMany { HttpMethod method ->
            paths.collect { String path -> PathPatternRequestMatcher.pathPattern(method, path) }
        }
    }
}
