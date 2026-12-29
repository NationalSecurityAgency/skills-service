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
package skills.auth

import callStack.profiler.Profile
import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j
import org.apache.commons.collections4.CollectionUtils
import org.apache.commons.lang3.StringUtils
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Lazy
import org.springframework.dao.IncorrectResultSizeDataAccessException
import org.springframework.http.HttpMethod
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration
import org.springframework.security.core.Authentication
import org.springframework.security.core.GrantedAuthority
import org.springframework.security.core.context.SecurityContext
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.context.SecurityContextRepository
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import skills.auth.AuthUtils.RequestAttributes
import skills.services.AccessSettingsStorageService
import skills.services.LockingService
import skills.controller.exceptions.SkillsValidator
import skills.services.admin.ProjAdminService
import skills.services.inception.InceptionProjectService
import skills.services.settings.SettingsService
import skills.storage.model.SkillDef
import skills.storage.model.UserAttrs
import skills.storage.model.auth.RoleName
import skills.storage.model.auth.User
import skills.storage.model.auth.UserRole
import skills.storage.repos.AdminGroupDefRepo
import skills.storage.repos.ProjDefRepo
import skills.storage.repos.QuizDefRepo
import skills.storage.repos.QuizToSkillDefRepo
import skills.storage.repos.SkillDefRepo
import skills.storage.repos.UserAttrsRepo
import skills.storage.repos.UserRepo
import skills.storage.repos.UserRoleRepo

@Component
@Slf4j
class UserAuthService {

    private static Collection<GrantedAuthority> EMPTY_ROLES = new ArrayList<>()

    @Autowired
    UserRepo userRepository

    @Autowired
    UserRoleRepo userRoleRepo

    @Autowired
    UserAttrsRepo userAttrsRepo

    @Autowired
    AccessSettingsStorageService accessSettingsStorageService

    @Autowired
    LockingService lockingService

    @Autowired
    @Lazy
    private AuthenticationConfiguration authenticationConfiguration

    @Autowired
    InceptionProjectService inceptionProjectService

    @Autowired
    SettingsService settingsService

    @Autowired
    ProjAdminService projAdminService

    @Autowired
    ApproverRoleDecider approverRoleDecider

    @Autowired(required = false)  // only for SecurityMode.FormAuth
    SecurityContextRepository securityContextRepository

    @Autowired
    QuizToSkillDefRepo quizToSkillDefRepo

    @Autowired
    ProjDefRepo projDefRepo

    @Autowired
    QuizDefRepo quizDefRepo

    @Autowired
    AdminGroupDefRepo adminGroupDefRepo

    @Autowired
    SkillDefRepo skillDefRepo

    @Value('#{"${skills.authorization.verifyEmailAddresses:false}"}')
    Boolean verifyEmailAddresses

    @Value('#{securityConfig.authMode}}')
    AuthMode authMode = AuthMode.DEFAULT_AUTH_MODE

    @Transactional(readOnly = true)
    Collection<GrantedAuthority> loadAuthorities(UserInfo userInfo) {
        if (!userInfo || userInfo.proxied) {
            return []
        }
        RequestAttributes requestAttributes = AuthUtils.getRequestAttributes()
        List<UserRole> userRoles = userRoleRepo.findAllByUserId(userInfo.username?.toLowerCase())
        return convertRoles(userRoles, requestAttributes)
    }

    @Transactional(readOnly = true)
    @Profile
    UserInfo loadByUserId(String userId) {
        UserInfo userInfo = null
        RequestAttributes requestAttributes = AuthUtils.getRequestAttributes()
        User user = userRepository.findByUserId(userId?.toLowerCase())
        if (user) {
            UserAttrs userAttrs = userAttrsRepo.findByUserIdIgnoreCase(userId?.toLowerCase())
            userInfo = createUserInfo(user, userAttrs, requestAttributes)
            if (verifyEmailAddresses) {
                userInfo.accountNonLocked = userInfo.emailVerified
            }
        }
        return userInfo
    }

    private UserInfo createUserInfo(User user, UserAttrs userAttrs, RequestAttributes requestAttributes) {
        List<UserRole> userRoles = userRoleRepo.findAllByUserId(user.userId.toLowerCase())
        return new UserInfo (
                username: user.userId,
                password: user.password,
                firstName: userAttrs.firstName,
                lastName: userAttrs.lastName,
                email: userAttrs.email,
                emailVerified: Boolean.valueOf(userAttrs.emailVerified),
                userDn: userAttrs.dn,
                nickname: userAttrs.nickname,
                authorities: convertRoles(userRoles, requestAttributes),
                usernameForDisplay: userAttrs.userIdForDisplay,
        )
    }

    @Transactional
    UserInfo createUser(UserInfo userInfo) {
        accessSettingsStorageService.createAppUser(userInfo, false)
        return loadByUserId(userInfo.username)
    }

    @Transactional
    UserInfo createOrUpdateOAuthUser(UserInfo userInfo, boolean useOidcIdentity) {
        AccessSettingsStorageService.UserAndUserAttrsHolder saved = accessSettingsStorageService.createOrUpdateOAuthUser(userInfo, useOidcIdentity)
        return createUserInfo(saved.user, saved.userAttrs, AuthUtils.getRequestAttributes())
    }

    @Transactional(readOnly = true)
    boolean hasOidcBinding(String userId, String oidcIdentity) {
        return userRepository.existsByUserIdAndOidcIdentity(userId, oidcIdentity)
    }

    @Transactional(readOnly = true)
    boolean isPasswordlessUnboundAccount(String userId) {
        return userRepository.existsByUserIdAndOidcIdentityIsNullAndPasswordIsNull(userId)
    }

    @Transactional
    @Profile
    UserInfo createOrUpdateUser(UserInfo userInfo, boolean refreshSecurityContext=true) {
        RequestAttributes requestAttributes = AuthUtils.getRequestAttributes()
        AccessSettingsStorageService.UserAndUserAttrsHolder userAndUserAttrs = accessSettingsStorageService.createAppUser(userInfo, true)
        UserInfo updatedUserInfo = createUserInfo(userAndUserAttrs.user, userAndUserAttrs.userAttrs, requestAttributes)
        if (userInfo.proxied) {
            updatedUserInfo.proxied = true
            updatedUserInfo.learnerSessionToken = userInfo.learnerSessionToken
            updatedUserInfo.projectSecretToken = userInfo.projectSecretToken
            updatedUserInfo.proxyingSystemId = userInfo.proxyingSystemId
            updatedUserInfo.authorities = []
        }
        if (authMode == AuthMode.FORM && refreshSecurityContext) {
            SecurityContext securityContext = SecurityContextHolder.getContext()
            Authentication authentication = securityContext?.getAuthentication()
            // A user update must never replace project-scoped authentication with
            // the user's unrestricted persisted identity (or a different user).
            if (authentication instanceof UsernamePasswordAuthenticationToken && authentication.principal instanceof UserInfo &&
                    !((UserInfo) authentication.principal).proxied) {
                Authentication updatedAuth = new UsernamePasswordAuthenticationToken(updatedUserInfo, authentication.getCredentials(), updatedUserInfo.getAuthorities())
                securityContext.setAuthentication(updatedAuth)
                securityContextRepository.saveContext(securityContext, AuthUtils.getServletRequest(), AuthUtils.getServletResponse())
            }
        }
        return updatedUserInfo
    }

    /**
     * Loads information for the specified user from the database but DOES NOT create a user
     * if no record already exists
     *
     * @param userInfo
     * @return
     */
    @Transactional(readOnly=true)
    @Profile
    UserInfo get(UserInfo userInfo) {
        RequestAttributes requestAttributes = AuthUtils.getRequestAttributes()
        AccessSettingsStorageService.UserAndUserAttrsHolder userAndUserAttrs = accessSettingsStorageService.get(userInfo)
        UserInfo retVal = null
        if (userAndUserAttrs) {
            retVal = createUserInfo(userAndUserAttrs.user, userAndUserAttrs.userAttrs, requestAttributes)
            if (userInfo.proxied) {
                retVal.authorities = []
            }
        }
        return retVal
    }

    private Collection<GrantedAuthority> convertRoles(List<UserRole> roles, RequestAttributes requestAttributes) {
        Collection<GrantedAuthority> grantedAuthorities = EMPTY_ROLES
        List<UserRole> addedRoles = null
        if (!CollectionUtils.isEmpty(roles)) {
            grantedAuthorities = new ArrayList<GrantedAuthority>(roles.size())
            for (UserRole role : roles) {
                if (shouldAddRole(role, requestAttributes)) {
                    addedRoles = addedRoles ?: []
                    addedRoles.add(role)
                    grantedAuthorities.add(new UserSkillsGrantedAuthority(role))
                }
            }
            UserRole quizReadOnlyRole = checkQuizReadOnlyRole(roles, addedRoles, requestAttributes)
            if (quizReadOnlyRole) {
                grantedAuthorities.add(new UserSkillsGrantedAuthority(quizReadOnlyRole))
            }
        }
        return grantedAuthorities
    }

    /**
     * quiz read only role is assigned if
     * - the user is not already quiz admin (of course!)
     * - this user is an admin of a project where quiz was associated to a skill;
     *   in this case project admin is allowed to view (but not mutate) quiz definition
     */
    @CompileStatic
    private UserRole checkQuizReadOnlyRole(List<UserRole> roles, List<UserRole> addedRoles, RequestAttributes requestAttributes) {
        UserRole role = null
        String quizId = requestAttributes.quizId
        String quizIdUnderApiEndpoint = requestAttributes.quizIdUnderApiEndpoint
        String method = requestAttributes.httpMethod

        // this role is allowed to execute get methods for /admin/* path and get/post/put under /api/* path
        // unfortunately ROLE_QUIZ_READ_ONLY doesn't quite accurately represent its function
        boolean shouldCheckForRole = (method && method == HttpMethod.GET.toString()) || StringUtils.isNotBlank(quizIdUnderApiEndpoint)
        if (shouldCheckForRole && quizId) {
            boolean isNotQuizAdmin = !addedRoles?.find { it.roleName == RoleName.ROLE_QUIZ_ADMIN }
            if (isNotQuizAdmin) {
                List<UserRole> projectAdminRoles = roles.findAll { it.roleName == RoleName.ROLE_PROJECT_ADMIN || it.roleName == RoleName.ROLE_PROJECT_APPROVER }
                if (projectAdminRoles) {
                    List<String> projectIds = projectAdminRoles.collect { it.projectId }
                    if (quizToSkillDefRepo.existQuizIdToOneOfTheProjectIdsAssociation(quizId, projectIds) &&
                            matchesQuizRole(quizId, quizId)) {
                        role = new UserRole(userId: projectAdminRoles.first().userId, quizId: quizId, roleName: RoleName.ROLE_QUIZ_READ_ONLY)
                    }
                }
            }
        }

        return role
    }

    private boolean shouldAddRole(UserRole userRole, RequestAttributes requestAttributes) {
        if (userRole.roleName in [RoleName.ROLE_PROJECT_ADMIN, RoleName.ROLE_PRIVATE_PROJECT_USER]) {
            return matchesProjectRole(requestAttributes.projectId, userRole.projectId)
        }
        if (userRole.roleName == RoleName.ROLE_PROJECT_APPROVER) {
            return ApproverRoleDecider.shouldGrantApproverRole(requestAttributes, userRole) &&
                    matchesProjectRole(requestAttributes.projectId, userRole.projectId)
        }
        if (userRole.roleName == RoleName.ROLE_QUIZ_ADMIN) {
            return matchesQuizRole(requestAttributes.quizId, userRole.quizId)
        }
        if (userRole.roleName == RoleName.ROLE_ADMIN_GROUP_OWNER) {
            return matchesResolvedResource(requestAttributes.adminGroupId, userRole.adminGroupId) {
                adminGroupDefRepo.findByAdminGroupIdIgnoreCase(requestAttributes.adminGroupId)?.adminGroupId
            }
        }
        if (userRole.roleName == RoleName.ROLE_GLOBAL_BADGE_ADMIN) {
            return matchesResolvedResource(requestAttributes.globalBadgeId, userRole.globalBadgeId) {
                skillDefRepo.findByProjectIdAndSkillIdIgnoreCaseAndType(null, requestAttributes.globalBadgeId, SkillDef.ContainerType.GlobalBadge)?.skillId
            }
        }
        return true
    }

    boolean matchesProjectRole(String requestedId, String roleId) {
        return matchesResolvedResource(requestedId, roleId) { projDefRepo.findByProjectIdIgnoreCase(requestedId)?.projectId }
    }

    private boolean matchesQuizRole(String requestedId, String roleId) {
        return matchesResolvedResource(requestedId, roleId) { quizDefRepo.findByQuizIdIgnoreCase(requestedId)?.quizId }
    }

    private static boolean matchesResolvedResource(String requestedId, String roleId, Closure<String> resolveId) {
        if (!AuthUtils.matchesResourceId(requestedId, roleId)) {
            return false
        }
        // A role applies only when the database resolves the request to that one stored ID.
        try {
            return roleId == resolveId.call()
        } catch (IncorrectResultSizeDataAccessException ignored) {
            return false
        }
    }

    @Transactional(readOnly = true)
    boolean rootExists() {
        return accessSettingsStorageService.rootAdminExists()
    }

    @Transactional
    UserInfo createFirstRoot(UserInfo userInfo) {
        lockAndValidateFirstRoot()
        // Email settings must be configured before verification can be required.
        userInfo.emailVerified = true
        UserInfo createdUser = createUser(userInfo)
        grantRoot(createdUser.username)
        return createdUser
    }

    @Transactional
    void grantFirstRoot(String userId) {
        lockAndValidateFirstRoot()
        grantRoot(userId)
    }

    private void lockAndValidateFirstRoot() {
        // Reuse the pre-existing global-settings DB lock to serialize both bootstrap paths,
        // including across app instances. Bootstrap is rare, so sharing this lock avoids a
        // dedicated lock row with minimal contention. Hold it through the root grant's commit.
        lockingService.lockGlobalSettings()
        SkillsValidator.isTrue(!rootExists(), 'A root user already exists! Granting additional root privileges requires a root user to grant them!')
    }

    @Transactional
    void grantRoot(String userId) {
        accessSettingsStorageService.grantRoot(userId)

        // super user gets assigned to Inception project
        inceptionProjectService.createInceptionAndAssignUser(userId)

        projAdminService.pinAllExistingProjectsWhereUserIsAdminExceptInception(userId)
    }

    @Transactional(readOnly = true)
    boolean userExists(String userId) {
        return userRepository.existsByUserIdIgnoreCase(userId)
    }

    boolean isUserProjectAdmin(UserInfo userInfo, String projectId, Boolean allowRoot = true) {
        boolean isRoot = userInfo.authorities?.find() {
            it instanceof UserSkillsGrantedAuthority && RoleName.ROLE_SUPER_DUPER_USER == it.role?.roleName
        }
        if (isRoot && allowRoot) {
            return true
        } else {
            return userRoleRepo.isUserProjectAdmin(userInfo.username, projectId)
        }
    }

    boolean isUserQuizAdmin(UserInfo userInfo, String quizId, Boolean allowRoot = true) {
        boolean isRoot = userInfo.authorities?.find() {
            it instanceof UserSkillsGrantedAuthority && RoleName.ROLE_SUPER_DUPER_USER == it.role?.roleName
        }
        if (isRoot && allowRoot) {
            return true
        } else {
            return userRoleRepo.isUserQuizAdmin(userInfo.username, quizId)
        }
    }

    boolean isUserGlobalBadgeAdmin(UserInfo userInfo, String globalBadgeId, Boolean allowRoot = true) {
        boolean isRoot = userInfo.authorities?.find() {
            it instanceof UserSkillsGrantedAuthority && RoleName.ROLE_SUPER_DUPER_USER == it.role?.roleName
        }
        if (isRoot && allowRoot) {
            return true
        } else {
            return userRoleRepo.isUserGlobalBadgeAdmin(userInfo.username, globalBadgeId)
        }
    }
}
