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
package skills.services.adminGroup

import groovy.util.logging.Slf4j
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import skills.auth.UserAuthService
import skills.auth.UserInfo
import skills.auth.UserInfoService
import skills.auth.UserNameService
import skills.controller.exceptions.ErrorCode
import skills.controller.exceptions.SkillException
import skills.controller.exceptions.SkillQuizException
import skills.controller.result.model.GlobalBadgeResult
import skills.controller.result.model.ProjectResult
import skills.controller.result.model.UserRoleRes
import skills.services.AccessSettingsStorageService
import skills.services.GlobalBadgeRoleService
import skills.services.GlobalBadgesService
import skills.services.LockingService
import skills.services.admin.ProjAdminService
import skills.services.admin.UserCommunityService
import skills.services.quiz.QuizDefService
import skills.services.quiz.QuizRoleService
import skills.services.userActions.DashboardAction
import skills.services.userActions.DashboardItem
import skills.services.userActions.UserActionInfo
import skills.services.userActions.UserActionsHistoryService
import skills.storage.model.AdminGroupDef
import skills.storage.model.ProjDef
import skills.storage.model.QuizDef
import skills.storage.model.UserAttrs
import skills.storage.model.auth.RoleName
import skills.storage.repos.AdminGroupDefRepo
import skills.storage.repos.ProjDefRepo
import skills.storage.repos.QuizDefRepo
import skills.storage.repos.UserAttrsRepo
import skills.storage.repos.UserRoleRepo

@Service
@Slf4j
class AdminGroupRoleService {
    private static Set<RoleName> adminGroupSupportedRoles = [RoleName.ROLE_ADMIN_GROUP_OWNER, RoleName.ROLE_ADMIN_GROUP_MEMBER].toSet()

    @Autowired
    AccessSettingsStorageService accessSettingsStorageService

    @Autowired
    UserInfoService userInfoService

    @Autowired
    UserAuthService userAuthService

    @Autowired
    QuizDefService quizDefService

    @Autowired
    QuizDefRepo quizDefRepo

    @Autowired
    QuizRoleService quizRoleService

    @Autowired
    ProjAdminService projAdminService

    @Autowired
    GlobalBadgesService globalBadgesService

    @Autowired
    GlobalBadgeRoleService globalBadgeRoleService

    @Autowired
    UserNameService userNameService

    @Autowired
    AdminGroupDefRepo adminGroupDefRepo

    @Autowired
    UserRoleRepo userRoleRepo

    @Autowired
    ProjDefRepo projectDefRepo

    @Autowired
    UserActionsHistoryService userActionsHistoryService

    @Autowired
    UserAttrsRepo userAttrsRepo

    @Autowired
    UserCommunityService userCommunityService

    @Autowired
    LockingService lockingService

    @Transactional(readOnly = true)
    List<UserRoleRes> getAdminGroupMemberUserRoles(String adminGroupId) {
        AdminGroupDef adminGroupDef = findAdminGroupDef(adminGroupId)
        return accessSettingsStorageService.findAllAdminGroupMembers(adminGroupDef.adminGroupId)
    }

    @Transactional
    void addAdminGroupRole(String userIdParam, String adminGroupId, RoleName roleName) {
        AdminGroupDef adminGroupDef = findAdminGroupDef(adminGroupId)
        ensureValidRole(roleName, adminGroupDef.adminGroupId)
        String userId = userNameService.normalizeUserId(userIdParam)
        String currentUser = userInfoService.getCurrentUserId()
        if (currentUser?.toLowerCase(Locale.ROOT) == userId?.toLowerCase(Locale.ROOT)) {
            throw new SkillException("Cannot add roles to yourself. userId=[${userId}], adminGroupName=[${adminGroupDef.name}]", ErrorCode.AccessDenied)
        }
        Boolean existingMemberOrOwner = userRoleRepo.isUserGroupAdminMemberOrOwner(userId, adminGroupDef.adminGroupId)
        accessSettingsStorageService.addAdminGroupDefUserRoleForUser(userId, adminGroupDef.adminGroupId, roleName)

        if (!existingMemberOrOwner) {
            List<String> quizIds = userRoleRepo.findQuizIdsByAdminGroupId(adminGroupDef.adminGroupId)
            quizIds.each { quizId ->
                quizRoleService.addQuizRole(userIdParam, quizId, RoleName.ROLE_QUIZ_ADMIN, adminGroupDef.adminGroupId)
            }
            List<String> projectIds = userRoleRepo.findProjectIdsByAdminGroupId(adminGroupDef.adminGroupId)
            projectIds.each { projectId ->
                accessSettingsStorageService.addUserRole(userId, projectId, RoleName.ROLE_PROJECT_ADMIN, true, adminGroupDef.adminGroupId)
            }
            List<String> globalBadgeIds = userRoleRepo.findGlobalBadgeIdsByAdminGroupId(adminGroupDef.adminGroupId)
            globalBadgeIds.each { globalBadgeId ->
                globalBadgeRoleService.addGlobalBadgeAdminRole(userIdParam, globalBadgeId, RoleName.ROLE_GLOBAL_BADGE_ADMIN, adminGroupDef.adminGroupId)
            }
        }

        UserAttrs userAttrs = userAttrsRepo.findByUserIdIgnoreCase(userId)
        String userIdForDisplay = userAttrs?.userIdForDisplay ?: userId
        userActionsHistoryService.saveUserAction(new UserActionInfo(
                action: DashboardAction.Create, item: DashboardItem.UserRole,
                itemId: userIdForDisplay,
                actionAttributes: [
                        userRole: roleName,
                        adminGroupName: adminGroupDef.name,
                        adminGroupId: adminGroupDef.adminGroupId,
                ]
        ))
    }

    @Transactional
    void deleteAdminGroupRole(String userIdParam, String adminGroupId, RoleName roleName) {
        AdminGroupDef adminGroupDef = findAdminGroupDef(adminGroupId)
        ensureValidRole(roleName, adminGroupDef.adminGroupId)
        String userId = userIdParam?.toLowerCase(Locale.ROOT)
        String currentUser = userInfoService.getCurrentUserId()
        Integer numberOfOwners = userRoleRepo.countUserRolesByAdminGroupIdAndUserRoles(adminGroupId, [RoleName.ROLE_ADMIN_GROUP_OWNER, RoleName.ROLE_SUPER_DUPER_USER])
        Boolean canDeleteSelf = numberOfOwners > 1

        if (currentUser?.toLowerCase(Locale.ROOT) == userId && !canDeleteSelf) {
            throw new SkillException("Cannot delete roles for myself when there are no other admins. userId=[${userId}], adminGroupName=[${adminGroupDef.name}]", ErrorCode.AccessDenied)
        }
        accessSettingsStorageService.deleteAdminGroupUserRole(userId, adminGroupDef.adminGroupId, roleName)
        accessSettingsStorageService.deleteAdminGroupResourceUserRolesForUser(userId, adminGroupDef.adminGroupId)

        UserAttrs userAttrs = userAttrsRepo.findByUserIdIgnoreCase(userId)
        String userIdForDisplay = userAttrs?.userIdForDisplay ?: userId
        userActionsHistoryService.saveUserAction(new UserActionInfo(
                action: DashboardAction.Delete, item: DashboardItem.UserRole,
                itemId: userIdForDisplay,
                actionAttributes: [
                        userRole: roleName,
                        adminGroupName: adminGroupDef.name,
                        adminGroupId: adminGroupDef.adminGroupId,
                ]
        ))
    }

    @Transactional()
    void addQuizToAdminGroup(String adminGroupId, String quizId) {
        if (!userAuthService.isUserQuizAdmin(userInfoService.currentUser, quizId)) {
            throw new AccessDeniedException("User [${userInfoService.currentUser.username}] is not an admin for quizId [${quizId}]")
        }

        AdminGroupDef adminGroupDef = findAdminGroupDef(adminGroupId)
        QuizDef quizDef = quizDefService.findQuizDef(quizId)
        if (userCommunityService.isUserCommunityOnlyQuiz(quizId) && !userCommunityService.isUserCommunityOnlyAdminGroup(adminGroupId)) {
            String communityName = userCommunityService.getCommunityNameBasedOnConfAndItemStatus(true)
            throw new SkillQuizException("Admin Group [${adminGroupDef.name}] is not allowed to be assigned to [${quizDef.name}] Quiz as the group does not have ${communityName} permission".toString(), quizId, ErrorCode.AccessDenied)
        }

        accessSettingsStorageService.findAllAdminGroupMembers(adminGroupDef.adminGroupId).each { UserRoleRes userRoleRes ->
            accessSettingsStorageService.addQuizDefUserRoleForUser(userRoleRes.userId, quizDef.quizId, RoleName.ROLE_QUIZ_ADMIN, adminGroupId)
        }
    }

    @Transactional()
    void removeQuizFromAdminGroup(String adminGroupId, String quizId) {
        QuizDef quizDef = quizDefRepo.findByQuizIdIgnoreCase(quizId)
        if (!quizDef || !userAuthService.isUserQuizAdmin(userInfoService.currentUser, quizDef.quizId)) {
            throw new AccessDeniedException("Access is denied")
        }
        removeProjectOrQuizOrGlobalBadgeFromAdminGroup(adminGroupId, quizDef.quizId, RoleName.ROLE_QUIZ_ADMIN)
    }

    @Transactional()
    void addProjectToAdminGroup(String adminGroupId, String projectId) {
        if (!userAuthService.isUserProjectAdmin(userInfoService.currentUser, projectId)) {
            throw new AccessDeniedException("User [${userInfoService.currentUser.username}] is not an admin for projectId [${projectId}]")
        }

        AdminGroupDef adminGroupDef = findAdminGroupDef(adminGroupId)
        ProjectResult projectDef = findProjectDef(projectId)
        if (userCommunityService.isUserCommunityOnlyProject(projectId) && !userCommunityService.isUserCommunityOnlyAdminGroup(adminGroupId)) {
            throw new SkillException("Project [${projectDef.name}] is not allowed to be assigned [${adminGroupDef.name}] Admin Group", ErrorCode.AccessDenied)
        }
        accessSettingsStorageService.findAllAdminGroupMembers(adminGroupDef.adminGroupId).each { UserRoleRes userRoleRes ->
            accessSettingsStorageService.addUserRole(userRoleRes.userId, projectDef.projectId, RoleName.ROLE_PROJECT_ADMIN, false, adminGroupId)
        }
    }

    @Transactional()
    void removeProjectFromAdminGroup(String adminGroupId, String projectId) {
        ProjDef projDef = projectDefRepo.findByProjectIdIgnoreCase(projectId)
        UserInfo caller = userInfoService.currentUser
        if (!projDef || !userAuthService.isUserProjectAdmin(caller, projDef.projectId)) {
            throw new AccessDeniedException("Access is denied")
        }
        lockingService.lockProject(projDef.projectId)
        // Another removal may have revoked the caller's project role while this request waited for the lock.
        if (!userAuthService.isUserProjectAdmin(caller, projDef.projectId)) {
            throw new AccessDeniedException("Access is denied")
        }
        removeProjectOrQuizOrGlobalBadgeFromAdminGroup(adminGroupId, projDef.projectId, RoleName.ROLE_PROJECT_ADMIN)
    }

    @Transactional()
    void addGlobalBadgeToAdminGroup(String adminGroupId, String globalBadgeId) {
        if (!userAuthService.isUserGlobalBadgeAdmin(userInfoService.currentUser, globalBadgeId)) {
            throw new AccessDeniedException("User [${userInfoService.currentUser.username}] is not an admin for globalBadgeId [${globalBadgeId}]")
        }

        AdminGroupDef adminGroupDef = findAdminGroupDef(adminGroupId)
        GlobalBadgeResult globalBadgeDef = findGlobalBadgeResult(globalBadgeId)
        if (userCommunityService.isUserCommunityOnlyGlobalBadge(globalBadgeId) && !userCommunityService.isUserCommunityOnlyAdminGroup(adminGroupId)) {
            throw new SkillException("Global Badge [${globalBadgeDef.name}] is not allowed to be assigned [${adminGroupDef.name}] Admin Group", ErrorCode.AccessDenied)
        }

        accessSettingsStorageService.findAllAdminGroupMembers(adminGroupDef.adminGroupId).each { UserRoleRes userRoleRes ->
            accessSettingsStorageService.addGlobalBadgeAdminUserRoleForUser(userRoleRes.userId, globalBadgeDef.badgeId, RoleName.ROLE_GLOBAL_BADGE_ADMIN, adminGroupId)
        }
    }

    @Transactional()
    void removeGlobalBadgeFromAdminGroup(String adminGroupId, String badgeId) {
        GlobalBadgeResult globalBadgeDef = globalBadgesService.getBadge(badgeId)
        if (!globalBadgeDef || !userAuthService.isUserGlobalBadgeAdmin(userInfoService.currentUser, globalBadgeDef.badgeId)) {
            throw new AccessDeniedException("Access is denied")
        }
        removeProjectOrQuizOrGlobalBadgeFromAdminGroup(adminGroupId, globalBadgeDef.badgeId, RoleName.ROLE_GLOBAL_BADGE_ADMIN)
    }

    private void removeProjectOrQuizOrGlobalBadgeFromAdminGroup(String adminGroupId, String projectOrQuizOrGlobalBadgeId, RoleName roleName) {
        AdminGroupDef adminGroupDef = findAdminGroupDef(adminGroupId)
        String currentUser = userInfoService.getCurrentUserId()
        // remove all members of this admin group, except current user (unless the current user remains an admin from a different group)
        if (roleName == RoleName.ROLE_QUIZ_ADMIN) {
            if (!userRoleRepo.existsByQuizIdAndAdminGroupIdAndRoleName(projectOrQuizOrGlobalBadgeId, adminGroupDef.adminGroupId, roleName)) {
                throw new AccessDeniedException("Quiz [${projectOrQuizOrGlobalBadgeId}] is not assigned to admin group [${adminGroupDef.adminGroupId}]")
            }
            userRoleRepo.deleteByQuizIdAndAdminGroupIdAndRoleName(projectOrQuizOrGlobalBadgeId, adminGroupDef.adminGroupId, RoleName.ROLE_QUIZ_ADMIN)
            if (!userRoleRepo.isUserQuizGroupAdmin(currentUser, projectOrQuizOrGlobalBadgeId)) {
                accessSettingsStorageService.addQuizDefUserRoleForUser(currentUser, projectOrQuizOrGlobalBadgeId, RoleName.ROLE_QUIZ_ADMIN)
            }
        } else if (roleName == RoleName.ROLE_PROJECT_ADMIN) {
            if (!userRoleRepo.existsByProjectIdAndAdminGroupIdAndRoleName(projectOrQuizOrGlobalBadgeId, adminGroupDef.adminGroupId, roleName)) {
                throw new AccessDeniedException("Project [${projectOrQuizOrGlobalBadgeId}] is not assigned to admin group [${adminGroupDef.adminGroupId}]")
            }
            boolean callerHadGroupRole = userRoleRepo.findByUserIdAndRoleNameAndProjectIdAndAdminGroupId(
                    currentUser, roleName, projectOrQuizOrGlobalBadgeId, adminGroupDef.adminGroupId) != null
            userRoleRepo.deleteByProjectIdAndAdminGroupIdAndRoleName(projectOrQuizOrGlobalBadgeId, adminGroupDef.adminGroupId, RoleName.ROLE_PROJECT_ADMIN)
            boolean callerLostAdminAccess = callerHadGroupRole && !userRoleRepo.isUserProjectAdmin(currentUser, projectOrQuizOrGlobalBadgeId)
            if (callerLostAdminAccess || !userRoleRepo.existsByProjectIdAndRoleName(projectOrQuizOrGlobalBadgeId, roleName)) {
                accessSettingsStorageService.addUserRole(currentUser, projectOrQuizOrGlobalBadgeId, RoleName.ROLE_PROJECT_ADMIN)
            }
        } else if (roleName == RoleName.ROLE_GLOBAL_BADGE_ADMIN) {
            if (!userRoleRepo.existsByGlobalBadgeIdAndAdminGroupIdAndRoleName(projectOrQuizOrGlobalBadgeId, adminGroupDef.adminGroupId, roleName)) {
                throw new AccessDeniedException("Global badge [${projectOrQuizOrGlobalBadgeId}] is not assigned to admin group [${adminGroupDef.adminGroupId}]")
            }
            userRoleRepo.deleteByGlobalBadgeIdAndAdminGroupIdAndRoleName(projectOrQuizOrGlobalBadgeId, adminGroupDef.adminGroupId, RoleName.ROLE_GLOBAL_BADGE_ADMIN)
            if (!userRoleRepo.isUserGlobalBadgeGroupAdmin(currentUser, projectOrQuizOrGlobalBadgeId)) {
                accessSettingsStorageService.addGlobalBadgeAdminUserRoleForUser(currentUser, projectOrQuizOrGlobalBadgeId, RoleName.ROLE_GLOBAL_BADGE_ADMIN)
            }
        } else {
            throw new SkillException("Unexpected role [${roleName}] removing project or quiz from admin group, adminGroupName=[${adminGroupDef.name}]", ErrorCode.BadParam)
        }

        UserAttrs userAttrs = userAttrsRepo.findByUserIdIgnoreCase(currentUser)
        String userIdForDisplay = userAttrs?.userIdForDisplay ?: currentUser
        userActionsHistoryService.saveUserAction(new UserActionInfo(
                action: DashboardAction.Delete, item: DashboardItem.AdminGroup,
                itemId: userIdForDisplay,
                actionAttributes: [
                    adminGroupName: adminGroupDef.name,
                    adminGroupId: adminGroupDef.adminGroupId,
                ]
        ))
    }


    static void ensureValidRole(RoleName roleName, String adminGroupId) {
        if (!adminGroupSupportedRoles.contains(roleName)) {
            throw new SkillException("Provided [${roleName}] is not a admin group role, admin group id [${adminGroupId}].", ErrorCode.BadParam)
        }
    }

    private AdminGroupDef findAdminGroupDef(String adminGroupId) {
        AdminGroupDef adminGroupDef = adminGroupDefRepo.findByAdminGroupIdIgnoreCase(adminGroupId)
        if (!adminGroupDef) {
            throw new SkillException("Failed to find admin group id [${adminGroupId}].", ErrorCode.BadParam)
        }
        return adminGroupDef
    }

    private ProjectResult findProjectDef(String projectId) {
        ProjectResult projectDef = projAdminService.getProject(projectId)
        if (!projectDef) {
            throw new SkillException("Failed to find project with id [${projectId}].", ErrorCode.BadParam)
        }
        return projectDef
    }

    private GlobalBadgeResult findGlobalBadgeResult(String globalBadgeId) {
        GlobalBadgeResult globalBadgeDef = globalBadgesService.getBadge(globalBadgeId)
        if (!globalBadgeDef) {
            throw new SkillException("Failed to find global badge with id [${globalBadgeId}].", ErrorCode.BadParam)
        }
        return globalBadgeDef
    }
}
