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

import jakarta.servlet.DispatcherType
import jakarta.servlet.http.HttpServletRequest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpMethod
import org.springframework.security.authorization.AuthorizationDecision
import org.springframework.security.authorization.AuthorizationManager
import org.springframework.security.authorization.AuthorizationResult
import org.springframework.security.core.Authentication
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException
import org.springframework.security.web.access.intercept.RequestAuthorizationContext
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher
import org.springframework.security.web.util.matcher.OrRequestMatcher
import org.springframework.security.web.util.matcher.RequestMatcher
import org.springframework.stereotype.Component
import skills.skillLoading.SharedSkillAccessService
import skills.storage.repos.AttachmentRepo
import skills.storage.repos.QuizToSkillDefRepo

import java.util.function.Supplier

/**
 * Project credentials delegate learner operations, not the learner's global identity.
 * Match proxy authentication before even permitAll routes so adding an unscoped
 * endpoint cannot implicitly grant project clients access to it.
 */
@Component
class ProjectProxyAuthorizationManager implements AuthorizationManager<RequestAuthorizationContext>, RequestMatcher {

    private static final RequestMatcher PROJECT_ENDPOINTS = PathPatternRequestMatcher.pathPattern('/api/projects/{projectId}/**')
    private static final RequestMatcher PROJECT_TOKEN = PathPatternRequestMatcher.pathPattern('/api/projects/{projectId}/token')
    private static final RequestMatcher PROJECT_ADMIN_EMAIL = new OrRequestMatcher(
            PathPatternRequestMatcher.pathPattern(HttpMethod.POST, '/api/projects/{projectId}/contact'),
            PathPatternRequestMatcher.pathPattern(HttpMethod.POST, '/api/projects/{projectId}/newInviteRequest'))
    private static final RequestMatcher DOWNLOAD = PathPatternRequestMatcher.pathPattern('/api/download/{uuid}')
    private static final RequestMatcher ERROR_ENDPOINT = PathPatternRequestMatcher.pathPattern('/error')
    private static final RequestMatcher CLIENT_READS = new OrRequestMatcher([
            '/app/userInfo', '/public/config', '/public/clientDisplay/config',
            '/public/status', '/public/isAlive', '/public/iconSetIndexes', '/error',
    ].collect { String path -> (RequestMatcher) PathPatternRequestMatcher.pathPattern(path) })
    private static final RequestMatcher CLIENT_LOG = new OrRequestMatcher(
            PathPatternRequestMatcher.pathPattern(HttpMethod.POST, '/public/log'),
            PathPatternRequestMatcher.pathPattern(HttpMethod.PUT, '/public/log'))
    private static final RequestMatcher QUIZ_READS = new OrRequestMatcher([
            '/api/quizzes/{quizId}',
            '/api/quiz-definitions/{quizId}/questions/{questionId}/videoCaptions',
            '/api/quiz-definitions/{quizId}/questions/{questionId}/videoTranscript',
    ].collect { String pattern -> (RequestMatcher) PathPatternRequestMatcher.pathPattern(pattern) })
    private static final RequestMatcher QUIZ_ATTEMPT_READ = PathPatternRequestMatcher.pathPattern('/api/quizAttempts/{attemptId}')
    private static final RequestMatcher QUIZ_ATTEMPT_WRITES = new OrRequestMatcher([
            '/api/quizzes/{quizId}/attempt', '/api/quizzes/{quizId}/attempt/{attemptId}/answers/{answerId}',
            '/api/quizzes/{quizId}/attempt/{attemptId}/complete', '/api/quizzes/{quizId}/attempt/{attemptId}/fail',
    ].collectMany { String pattern ->
        [HttpMethod.POST, HttpMethod.PUT].collect { HttpMethod method -> (RequestMatcher) PathPatternRequestMatcher.pathPattern(method, pattern) }
    })
    private static final RequestMatcher QUIZ_VALIDATION = new OrRequestMatcher(
            PathPatternRequestMatcher.pathPattern(HttpMethod.POST, '/api/validation/description'),
            PathPatternRequestMatcher.pathPattern(HttpMethod.POST, '/api/validation/addPrefixToInvalidParagraphs'))

    @Autowired
    AttachmentRepo attachmentRepo

    @Autowired
    QuizToSkillDefRepo quizToSkillDefRepo

    @Autowired
    SharedSkillAccessService sharedSkillAccessService

    @Override
    boolean matches(HttpServletRequest request) {
        Authentication authentication = SecurityContextHolder.context.authentication
        return authentication?.principal instanceof UserInfo && ((UserInfo) authentication.principal).proxied
    }

    @Override
    AuthorizationResult authorize(Supplier<? extends Authentication> authentication, RequestAuthorizationContext context) {
        Authentication caller = authentication.get()
        if (!caller?.authenticated || !(caller.principal instanceof UserInfo)) {
            return new AuthorizationDecision(false)
        }
        UserInfo user = (UserInfo) caller.principal
        HttpServletRequest request = context.request
        if (!user.proxied || !user.proxyingSystemId) {
            return new AuthorizationDecision(false)
        }

        // Preserve the original status for container error dispatches, including
        // errors raised by supported POST/PUT operations.
        if (request.dispatcherType == DispatcherType.ERROR && ERROR_ENDPOINT.matches(request)) {
            return new AuthorizationDecision(true)
        }

        boolean read = request.method in ['GET', 'HEAD']
        if ((read && CLIENT_READS.matches(request)) || CLIENT_LOG.matches(request)) {
            return new AuthorizationDecision(true)
        }

        // Only directly signed-in users can send email to project admins in their own name.
        if (PROJECT_ADMIN_EMAIL.matches(request)) {
            return new AuthorizationDecision(false)
        }

        RequestMatcher.MatchResult project = PROJECT_ENDPOINTS.matcher(request)
        if (project.isMatch() && !PROJECT_TOKEN.matches(request)) {
            String destination = AuthUtils.getCrossProjectReportDestination(request)
            return new AuthorizationDecision(project.variables.projectId == user.proxyingSystemId &&
                    (!destination || destination == user.proxyingSystemId || user.learnerSessionToken))
        }

        boolean canUseOrRenewForQuizzes = user.canUseLinkedQuizzes() || user.legacyProjectToken
        RequestMatcher.MatchResult download = DOWNLOAD.matcher(request)
        if (read && download.isMatch()) {
            String uuid = download.variables.uuid
            // Catalog imports share the linked skill's configured media. Source access checks still apply.
            if (attachmentRepo.existsByUuidAndProjectId(uuid, user.proxyingSystemId) ||
                    attachmentRepo.existsByUuidForImportedSkillMedia(uuid, user.proxyingSystemId)) {
                return new AuthorizationDecision(true)
            }
            // A learning path or global badge exposes only the configured slides for a shared skill.
            Integer slideSkillRefId = attachmentRepo.findSkillRefIdForConfiguredSlides(uuid)
            if (slideSkillRefId != null && sharedSkillAccessService.canReadSharedSkillSlides(
                    user.proxyingSystemId, user.username, slideSkillRefId)) {
                return new AuthorizationDecision(true)
            }
            return authorizeQuizRoute(request, user,
                    canUseOrRenewForQuizzes && isQuizLinkedToProject(attachmentRepo.findQuizIdForAttachment(uuid), user))
        }

        if (!canUseOrRenewForQuizzes) {
            return new AuthorizationDecision(false)
        }

        RequestMatcher.MatchResult quiz = (read ? QUIZ_READS : QUIZ_ATTEMPT_WRITES).matcher(request)
        if (quiz.isMatch()) {
            // The link scopes access to the quiz. A pass still awards credit in eligible linked projects.
            return authorizeQuizRoute(request, user, isQuizLinkedToProject(quiz.variables.quizId, user))
        }

        // The handlers resolve the quiz from the stored attempt or the validated request body.
        boolean allowedRoute = (read && QUIZ_ATTEMPT_READ.matches(request)) || QUIZ_VALIDATION.matches(request)
        return authorizeQuizRoute(request, user, allowedRoute)
    }

    private boolean isQuizLinkedToProject(String quizId, UserInfo user) {
        return quizId && quizToSkillDefRepo.isQuizLinkedToEnabledSkillInProject(quizId, user.proxyingSystemId)
    }

    private static AuthorizationDecision authorizeQuizRoute(HttpServletRequest request, UserInfo user, boolean allowed) {
        if (!allowed) {
            return new AuthorizationDecision(false)
        }
        // A cached pre-upgrade token can still authenticate but cannot establish quiz access.
        if (user.legacyProjectToken) {
            throw new InvalidBearerTokenException('Renew the project token to use quizzes')
        }
        // These URLs don't carry the project ID. Apply normal project protections using the authenticated token scope.
        request.setAttribute(AuthUtils.QUIZ_TOKEN_PROJECT, user.proxyingSystemId)
        return new AuthorizationDecision(true)
    }
}
