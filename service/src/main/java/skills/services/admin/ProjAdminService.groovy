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
package skills.services.admin

import callStack.profiler.Profile
import groovy.util.logging.Slf4j
import org.apache.commons.lang3.StringUtils
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import skills.auth.SkillsAuthorizationException
import skills.auth.UserInfo
import skills.auth.UserInfoService
import skills.auth.UserSkillsGrantedAuthority
import skills.controller.exceptions.ErrorCode
import skills.controller.exceptions.SkillException
import skills.controller.exceptions.SkillsValidator
import skills.controller.request.model.*
import skills.controller.result.model.*
import skills.icons.IconCssNameUtil
import skills.services.*
import skills.services.inception.InceptionProjectService
import skills.services.settings.Settings
import skills.services.settings.SettingsService
import skills.services.userActions.DashboardAction
import skills.services.userActions.DashboardItem
import skills.services.userActions.UserActionInfo
import skills.services.userActions.UserActionsHistoryService
import skills.storage.accessors.ProjDefAccessor
import skills.storage.model.*
import skills.storage.model.auth.RoleName
import skills.storage.model.auth.User
import skills.storage.repos.*
import skills.utils.ClientSecretGenerator
import skills.utils.InputSanitizer
import skills.utils.Props

import java.time.LocalDateTime
import java.time.ZoneId

@Service
@Slf4j
class ProjAdminService {

    static final String rootUserPinnedProjectGroup = "pinned_project"
    static final String myProjectGroup = "my_projects"
    static final String myProjectSetting = "my_project"
    static final String keepInCatalogSetting = "keep_in_catalog"
    public static final String PINNED = "pinned"

    @Autowired
    ProjDefRepo projDefRepo

    @Autowired
    ProjDefWithDescriptionRepo projDefWithDescriptionRepo

    @Autowired
    LevelDefinitionStorageService levelDefService

    @Autowired
    AccessSettingsStorageService accessSettingsStorageService

    @Autowired
    LockingService lockingService

    @Autowired
    CustomValidator customValidator

    @Autowired
    CreatedResourceLimitsValidator createdResourceLimitsValidator

    @Autowired
    UserInfoService userInfoService

    @Autowired
    GlobalBadgesService globalBadgesService

    @Autowired
    ProjDefAccessor projDefAccessor

    @Autowired
    ProjectSortingService sortingService

    @Autowired
    UserCommunityService userCommunityService

    @Autowired
    SettingsService settingsService

    @Autowired
    SkillDefRepo skillDefRepo

    @Autowired
    ProjectErrorService errorService

    @Autowired
    UserEventsRepo eventsRepo

    @Autowired
    ProjectExpirationService projectExpirationService

    @Autowired
    InviteOnlyProjectService inviteOnlyProjectService

    @Autowired
    UserRepo userRepo

    @Autowired
    UserRoleRepo userRoleRepo

    @Autowired
    BatchOperationsTransactionalAccessor batchOperationsTransactionalAccessor

    @Autowired
    SkillsAdminService skillsAdminService

    @Autowired
    ServiceValidatorHelper serviceValidatorHelper

    @Autowired
    CustomIconRepo customIconRepo

    @Autowired
    AttachmentService attachmentService

    @Autowired
    UserActionsHistoryService userActionsHistoryService

    @Autowired
    ArchivedUsersRepo archivedUserRepo

    @Autowired
    UserPointsRepo userPointsRepo

    @Transactional()
    void saveProject(String originalProjectId, ProjectRequest projectRequest, String userIdParam = null) {
        assert projectRequest?.projectId
        assert projectRequest?.name
        validateUserCommunityProps(projectRequest, originalProjectId)

        lockingService.lockProjects()

        ProjDefWithDescription projectDefinition = originalProjectId ? projDefWithDescriptionRepo.findByProjectIdIgnoreCase(originalProjectId) : null
        if (projectRequest.projectId != projectDefinition?.projectId) {
            IdFormatValidator.validateAsciiId(projectRequest.projectId, 'Project ID', projectRequest.projectId)
            serviceValidatorHelper.validateProjectIdDoesNotExist(projectRequest.projectId, projectDefinition?.id)
        }
        if (!projectDefinition || !projectRequest.name.equalsIgnoreCase(projectDefinition.name)) {
            serviceValidatorHelper.validateProjectNameDoesNotExist(projectRequest.name, projectRequest.projectId)
        }
        final boolean isEdit = projectDefinition
        String previousName = projectDefinition?.name
        String previousProjId = projectDefinition?.projectId
        String description = projectRequest.description

        ProjDefParent savedProjDef
        if (isEdit) {
            if (previousProjId != projectRequest.projectId) {
                // Take the compaction lock before the project update can cascade to event rows.
                lockingService.lockEventCompaction()
            }
            Props.copy(projectRequest, projectDefinition)
            log.debug("Updating [{}]", projectDefinition)

            DataIntegrityExceptionHandlers.dataIntegrityViolationExceptionHandler.handle(projectDefinition.projectId) {
                projectDefinition = projDefWithDescriptionRepo.save(projectDefinition)
            }
            log.debug("Saved [{}]", projectDefinition)
            savedProjDef = projectDefinition
        } else {
            if (description && attachmentService.findAttachmentUuids(description)) {
                throw new SkillException("Attachments in the description are not allowed when creating a new project", projectRequest.projectId, null, ErrorCode.BadParam)
            }

            // TODO: temp hack around since user is not yet defined when Inception project is created
            // This will be addressed in ticket #139
            String clientSecret = new ClientSecretGenerator().generateClientSecret()

            projectDefinition = new ProjDefWithDescription(projectId: projectRequest.projectId, name: projectRequest.name,
                    clientSecret: clientSecret, description: description)
            log.debug("Created project [{}]", projectDefinition)

            if (!userInfoService.isCurrentUserASuperDuperUser()) {
                createdResourceLimitsValidator.validateNumProjectsCreated(userIdParam ?: userInfoService.getCurrentUserId())
            }

            DataIntegrityExceptionHandlers.dataIntegrityViolationExceptionHandler.handle(projectDefinition.projectId) {
                projectDefinition = projDefWithDescriptionRepo.save(projectDefinition)
            }

            log.debug("Saved [{}]", projectDefinition)
            ProjDef projDef = projDefRepo.findByProjectId(projectDefinition.projectId)
            levelDefService.createDefault(projectRequest.projectId, projDef)

            String userId = userIdParam ?: userInfoService.getCurrentUserId()
            accessSettingsStorageService.addUserRole(userId, projectRequest.projectId, RoleName.ROLE_PROJECT_ADMIN)
            log.debug("Added user role [{}] to [{}]", RoleName.ROLE_PROJECT_ADMIN, userId)

            savedProjDef = projDef
        }
        AttachmentService.CopyAttachmentRes copyRes = attachmentService.updateAttachmentsAttrsBasedOnUuidsInMarkdown(description, originalProjectId, null, null)
        if (copyRes.updated) {
            projDefWithDescriptionRepo.updateDescription(projectDefinition.projectId, copyRes.markdown)
            projectDefinition.description = copyRes.markdown
        }

        Map actionAttributes
        if (isEdit) {
            actionAttributes = [
                    id: projectDefinition.id,
                    description: projectDefinition.description
            ]
            if (previousProjId != projectDefinition.projectId) {
                actionAttributes.previousProjectId = previousProjId
                actionAttributes.newProjectId = projectDefinition.projectId
                userActionsHistoryService.handleProjectIdChange(previousProjId, projectDefinition.projectId)
            } else {
                actionAttributes.projectId = projectDefinition.projectId
            }
            if (previousName != projectDefinition.name) {
                actionAttributes.newName = projectDefinition.name
                actionAttributes.previousName = previousName
            } else {
                actionAttributes.name = projectDefinition.name
            }
        } else {
            actionAttributes = [
                    id: projectDefinition.id,
                    name: projectDefinition.name,
                    projectId: projectDefinition.projectId,
                    description: projectDefinition.description
            ]
        }
        userActionsHistoryService.saveUserAction(new UserActionInfo(
                action: isEdit ? DashboardAction.Edit : DashboardAction.Create,
                item: DashboardItem.Project,
                actionAttributes: actionAttributes,
                itemId: previousProjId ?: savedProjDef.projectId,
                itemRefId: savedProjDef.id,
                projectId: savedProjDef.projectId,
        ))

        if (projectRequest.enableProtectedUserCommunity) {
            settingsService.saveSetting(new ProjectSettingsRequest(projectId: savedProjDef.projectId, setting: Settings.USER_COMMUNITY_ONLY_PROJECT.settingName, value: Boolean.TRUE.toString()))
        }

        CustomValidationResult customValidationResult = customValidator.validate(projectRequest)
        if (!customValidationResult.valid) {
            throw new SkillException(customValidationResult.msg, ErrorCode.ParagraphValidationFailed)
        }
    }

    @Profile
    private void validateUserCommunityProps(ProjectRequest projectRequest, String originalProjectId) {
        String projId = originalProjectId ?: projectRequest.projectId
        if (projectRequest.enableProtectedUserCommunity != null) {
            if (projectRequest.enableProtectedUserCommunity) {
                String userId = userInfoService.currentUserId
                if (!userCommunityService.isUserCommunityMember(userId)) {
                    throw new SkillException("User [${userId}] is not allowed to set [enableProtectedUserCommunity] to true", projId, null, ErrorCode.AccessDenied)
                }

                EnableUserCommunityValidationRes enableProjValidationRes = userCommunityService.validateProjectForCommunity(projId)
                if (!enableProjValidationRes.isAllowed) {
                    String reasons = enableProjValidationRes.unmetRequirements.join("\n")
                    throw new SkillException("Not Allowed to set [enableProtectedUserCommunity] to true. Reasons are:\n${reasons}", projId, null, ErrorCode.AccessDenied)
                }
            } else {
                SkillsValidator.isTrue(!userCommunityService.isUserCommunityOnlyProject(projId), "Once project [enableProtectedUserCommunity=true] it cannot be flipped to false", projId)
            }
        }
    }

    @Transactional()
    void deleteProject(String projectId) {
        log.debug("Deleting project with id [{}]", projectId)
        ProjDef project = projDefRepo.findByProjectIdIgnoreCase(projectId)
        if (!project) {
            throw new SkillException("Project with id [${projectId}] does NOT exist")
        }
        projectId = project.projectId

        if (globalBadgesService.isProjectUsedInGlobalBadge(projectId)) {
            throw new SkillException("Project with id [${projectId}] cannot be deleted as it is currently referenced by one or more global badges")
        }

        SettingsResult isDeleteProtected = settingsService.getProjectSetting(projectId, "project-deletion-protection")
        if (isDeleteProtected?.value == "true") {
            throw new SkillException("Project [${projectId}] cannot be deleted as it has deletion protection enabled")
        }

        List<SkillDef> childSkills = skillDefRepo.findAllByProjectIdAndType(projectId, SkillDef.ContainerType.Skill)
        childSkills.each {
            skillsAdminService.removeCatalogImportedSkills(it)
        }

        projDefRepo.deleteByProjectIdIgnoreCase(projectId)
        log.debug("Deleted project with id [{}]", projectId)

        userActionsHistoryService.saveUserAction(new UserActionInfo(
                action: DashboardAction.Delete,
                item: DashboardItem.Project,
                itemId: projectId,
                projectId: projectId,
        ))
    }

    @Transactional()
    void pinProjectForRootUser(String projectId, User user=null) {
        if (!existsByProjectId(projectId)) {
            throw new SkillException("Project with id [${projectId}] does NOT exist")
        }
        UserProjectSettingsRequest userSettingsRequest = new UserProjectSettingsRequest(
                projectId: projectId,
                settingGroup: rootUserPinnedProjectGroup,
                setting: PINNED,
                value: projectId
        )
        settingsService.saveSetting(userSettingsRequest, user)

        String userId = user ? user.userId : loadCurrentUser(true)?.username
        sortingService.setNewProjectDisplayOrder(projectId, userId?.toLowerCase())
    }

    void pinAllExistingProjectsWhereUserIsAdminExceptInception(String userId) {
        List<String> existingProjectIdsWhereUserIsAdmin = projDefRepo.getProjectIdsByUser(userId.toLowerCase())
        if (existingProjectIdsWhereUserIsAdmin) {
            User user = userRepo.findByUserId(userId.toLowerCase())
            existingProjectIdsWhereUserIsAdmin.each { projectId ->
                if (projectId != InceptionProjectService.inceptionProjectId) {
                    pinProjectForRootUser(projectId, user)
                }
            }
        }
    }

    @Transactional()
    void unpinProjectForRootUser(String projectId, User user=null) {
        if (existsByProjectId(projectId)) {
            String currentUserIdLower = user ? user.userId.toLowerCase() : userInfoService.getCurrentUserId().toLowerCase()
            settingsService.deleteUserProjectSetting(
                    currentUserIdLower,
                    rootUserPinnedProjectGroup,
                    PINNED,
                    projectId
            )
            sortingService.deleteProjectDisplayOrder(projectId, currentUserIdLower)
        }
    }
    void unpinAllProjectsForRootUser(String userId) {
        List<SettingsResult> pinnedProjectSettings = settingsService.getUserProjectSettingsForGroup(userId.toLowerCase(), ProjAdminService.rootUserPinnedProjectGroup)
        List<String> existingPinnedProjectIds = pinnedProjectSettings.collect { it.projectId }
        if (existingPinnedProjectIds) {
            User user = userRepo.findByUserId(userId.toLowerCase())
            existingPinnedProjectIds.each { projectId ->
                unpinProjectForRootUser(projectId, user)
            }
        }
    }

    @Transactional()
    void addMyProject(String projectId, AddMyProjectRequest addMyProjectRequest) {
        if (!existsByProjectId(projectId)) {
            throw new SkillException("Project with id [${projectId}] does NOT exist")
        }

        String userId = userInfoService.getCurrentUserId()
        String currentUserIdLower = userId.toLowerCase()
        if (inviteOnlyProjectService.isInviteOnlyProject(projectId) && !inviteOnlyProjectService.canUserAccess(projectId, userId)) {
            throw new SkillsAuthorizationException("User [${userId}] does not have access to project [${projectId}]")
        }
        List<SettingsResult> allExistingProjects = settingsService.getUserProjectSettingsForAllProjectsForGroup(currentUserIdLower, myProjectGroup)
        List<SettingsRequest> finalRes = allExistingProjects.collect({
            new UserProjectSettingsRequest(
                    projectId: it.projectId,
                    settingGroup: it.settingGroup,
                    setting: it.setting,
                    value: it.value
            )
        }).sort { it.value }

        Boolean keepInCatalog = false
        SettingsRequest alreadyExistProjectRequest =  finalRes.find({ ((UserProjectSettingsRequest)it).getProjectId() == projectId && ((UserProjectSettingsRequest)it).setting == 'my_project'})
        if(!alreadyExistProjectRequest) {
            UserProjectSettingsRequest newProjectAdded = new UserProjectSettingsRequest(
                    projectId: projectId,
                    settingGroup: myProjectGroup,
                    setting: myProjectSetting,
            )

            if(addMyProjectRequest?.isHiddenProject) {
                keepInCatalog = true
            }

            // new project should always appear first in the list
            int insertIndex = 0;
            if (addMyProjectRequest?.newSortIndex != null) {
                insertIndex = Math.min(addMyProjectRequest.newSortIndex, finalRes.size() - 1)
            }
            finalRes.add(insertIndex, newProjectAdded)
        } else if (alreadyExistProjectRequest && addMyProjectRequest?.newSortIndex != null && addMyProjectRequest.newSortIndex < finalRes.size()) {
            finalRes.remove(alreadyExistProjectRequest)
            finalRes.add(addMyProjectRequest.newSortIndex, alreadyExistProjectRequest)
        }

        finalRes.eachWithIndex{ def entry, int i ->
            if(entry.setting != keepInCatalogSetting) {
                entry.value = "sort_${StringUtils.leftPad(i.toString(), 4, "0")}"
            }
        }

        if(keepInCatalog) {
            UserProjectSettingsRequest hiddenProjectAdded = new UserProjectSettingsRequest(
                    projectId: projectId,
                    settingGroup: myProjectGroup,
                    setting: keepInCatalogSetting,
                    value: true,
            )
            finalRes.push(hiddenProjectAdded)
        }

        User user = userRepo.findByUserId(currentUserIdLower)
        if (!user) {
            throw new SkillException("Failed to find user with id [${currentUserIdLower}]")
        }
        settingsService.saveSettings(finalRes, user)
    }

    @Transactional()
    void removeMyProject(String projectId) {
        if (existsByProjectId(projectId)) {
            String currentUserIdLower = userInfoService.getCurrentUserId().toLowerCase()
            settingsService.deleteUserProjectSetting(
                    currentUserIdLower,
                    myProjectGroup,
                    myProjectSetting,
                    projectId
            )
        }
    }

    private List<ProjectResult> loadProjectsForRoot(Map<String, Integer> projectIdSortOrder, String userId, Boolean isNotCommunityMember, List<String> additionalProjectIds) {
        List<SettingsResult> pinnedProjectSettings = settingsService.getUserProjectSettingsForGroup(userId, rootUserPinnedProjectGroup)
        List<String> pinnedProjects = pinnedProjectSettings.collect { it.projectId }
        List<String> projectIds = (pinnedProjects + additionalProjectIds).unique()
        List<SettingsResult> projectSettings = settingsService.getProjectSettingForAllProjectsInList("project-deletion-protection", projectIds)

        List<ProjSummaryResult> projects = projDefRepo.getAllSummariesByProjectIdIn(projectIds)
        if (isNotCommunityMember) {
            projects = projects.findAll { !it.protectedCommunityEnabled}
        }
        Set<String> pinnedProjectIds = pinnedProjects.toSet()

        List<ProjectResult> finalRes = projects?.unique({ it.projectId })?.collect({
            ProjectResult res = convert(it, projectIdSortOrder, pinnedProjectIds)
            res.userRole = RoleName.ROLE_SUPER_DUPER_USER
            SettingsResult isProtected = projectSettings.find{ setting -> setting.projectId == it.projectId}
            res.isDeleteProtected = isProtected?.value == "true"
            if (isNotCommunityMember) {
                res.userCommunity = null
            }
            return res
        })

        return finalRes
    }

    @Transactional(readOnly = true)
    List<ProjectResult> searchByProjectName(String search) {
        validateRootUser();
        List<ProjSummaryResult> projects = projDefRepo.getSummariesByNameLike(search)
        return convertProjectsWithPinnedIndicator(projects)
    }

    @Transactional(readOnly = true)
    List<ProjectResult> getAllProjects() {
        validateRootUser();
        List<ProjSummaryResult> projects = projDefRepo.getAllSummaries()
        return convertProjectsWithPinnedIndicator(projects)
    }

    private List<ProjectResult> convertProjectsWithPinnedIndicator(List<ProjSummaryResult> projects) {
        Map<String, Integer> projectIdSortOrder = [:]
        List<SettingsResult> pinnedProjectSettings = settingsService.getUserProjectSettingsForGroup(userInfoService.getCurrentUserId(), rootUserPinnedProjectGroup)
        List<String> pinnedProjects = pinnedProjectSettings.collect { it.value }
        boolean isNotCommunityMember = !userCommunityService.isUserCommunityMember(userInfoService.currentUserId);
        if (isNotCommunityMember) {
            projects = projects.findAll { !it.protectedCommunityEnabled}
        }
        List<ProjectResult> finalRes = projects?.unique({ it.projectId })?.collect({
            return convert(it, projectIdSortOrder, pinnedProjects?.toSet())
        })
        if (isNotCommunityMember) {
            finalRes.each { it.userCommunity = null }
        }
        return finalRes
    }

    private validateRootUser(){
        UserInfo userInfo = userInfoService.getCurrentUser()
        boolean isRoot = userInfo.authorities?.find() {
            it instanceof UserSkillsGrantedAuthority &&
                    (RoleName.ROLE_SUPER_DUPER_USER == it.role?.roleName)
        }
        assert isRoot
    }

    @Transactional(readOnly = true)
    List<ProjectResult> getProjects(List<String> additionalProjectIdsForRoot = []) {
        UserInfo userInfo = userInfoService.getCurrentUser()
        boolean isRoot = userInfoService.isCurrentUserASuperDuperUser()

        String userId = userInfo.username
        Map<String, Integer> projectIdSortOrder = sortingService.getUserProjectsOrder(userId)

        boolean isNotCommunityMember = !userCommunityService.isUserCommunityMember(userInfoService.currentUserId);
        List<ProjectResult> finalRes
        if (isRoot) {
            finalRes = loadProjectsForRoot(projectIdSortOrder, userId, isNotCommunityMember, additionalProjectIdsForRoot)
        } else {
            // sql join with UserRoles and there is 1-many relationship that needs to be normalized
            List<ProjSummaryResult> projects = projDefRepo.getProjectSummariesByUser(userId)
            if (isNotCommunityMember) {
                projects = projects.findAll { !it.protectedCommunityEnabled}
            }
            List<String> projectIds = projects.collect{ it.projectId }
            List<SettingsResult> projectSettings = settingsService.getProjectSettingForAllProjectsInList("project-deletion-protection", projectIds)
            finalRes = projects?.unique({ it.projectId })?.collect({
                ProjectResult res = convert(it, projectIdSortOrder)
                SettingsResult isProtected = projectSettings.find{ setting -> setting.projectId == it.projectId }
                res.isDeleteProtected = isProtected?.value == "true"
                return res
            })
        }

        if (isNotCommunityMember) {
            finalRes.each { it.userCommunity = null }
        }

        finalRes.sort() { it.displayOrder }

        if (finalRes) {
            finalRes.first().isFirst = true
            finalRes.last().isLast = true
        }

        return finalRes
    }

    @Transactional(readOnly = true)
    ProjectResult getProject(String projectId) {
        ProjSummaryResult projectDefinition = projDefAccessor.getProjSummaryResult(projectId)
        Integer order = sortingService.getProjectSortOrder(projectId)
        ProjectResult res = convert(projectDefinition, [(projectId): order])
        boolean isCommunityMember = userCommunityService.isUserCommunityMember(userInfoService.currentUserId);
        res.userCommunity = isCommunityMember ? userCommunityService.getProjectUserCommunity(projectId) : null
        return res
    }

    @Transactional(readOnly = true)
    ProjectDescription getProjectDescription(String projectId) {
        String description = projDefAccessor.getProjDescription(projectId)
        return new ProjectDescription(projectId: projectId, description: InputSanitizer.unsanitizeForMarkdown(description))
    }

    @Transactional(readOnly = true)
    boolean isInMyProjects(String projectId, String userId) {
        SettingsResult result = settingsService.getUserProjectSetting(userId, projectId, 'my_project', 'my_projects')
        return result ? true : false
    }

    @Transactional(readOnly = true)
    boolean existsByProjectId(String projectId) {
        return projDefRepo.existsByProjectIdIgnoreCase(projectId)
    }

    @Transactional(readOnly = true)
    boolean existsByProjectName(String projectName) {
        return projDefRepo.existsByNameIgnoreCase(projectName)
    }


    @Transactional()
    void setProjectDisplayOrder(String projectId, ActionPatchRequest projectPatchRequest) {
        assert projectPatchRequest.action

        if (ActionPatchRequest.ActionType.NewDisplayOrderIndex == projectPatchRequest.action) {
            UserInfo userInfo = userInfoService.getCurrentUser()
            String userId = userInfo.username
            boolean isRootUser = userInfo.authorities?.find() {
                it instanceof UserSkillsGrantedAuthority && RoleName.ROLE_SUPER_DUPER_USER == it.role?.roleName
            }
            sortingService.updateDisplayOrderByUsingNewIndex(userId, isRootUser, projectId, projectPatchRequest)
        }
    }

    @Transactional()
    List<SimpleProjectResult> searchProjects(String projectId, String nameQuery) {
        List<ProjSummaryResult> projDefs = projDefRepo.queryProjectSummariesByNameAndNotProjectId(nameQuery.toLowerCase(), projectId, PageRequest.of(0, 5, Sort.Direction.ASC, "name"))
        return projDefs.collect {
            new SimpleProjectResult(name: it.name,
                    projectId: it.projectId,
                    created: it.created,
                    lastReportedSkill: it.lastReportedSkill)
        }
    }

    @Transactional(readOnly = true)
    String getProjectSecret(String projectId) {
        ProjDef projectDefinition = projDefAccessor.getProjDef(projectId)
        return projectDefinition.clientSecret
    }

    @Transactional
    void updateClientSecret(String projectId, String clientSecret) {
        ProjDef projDef = projDefAccessor.getProjDef(projectId)
        projDef.clientSecret = clientSecret
        userActionsHistoryService.saveUserAction(new UserActionInfo(
                action: DashboardAction.Create,
                item: DashboardItem.TrustedClientSecret,
                itemId: projectId,
                projectId: projectId,
        ))
    }

    @Transactional(readOnly = true)
    List<CustomIconResult> getCustomIcons(String projectId){
        ProjDef project = projDefAccessor.getProjDef(projectId)
        List<CustomIcon> customIcons = customIconRepo.findAllByProjectId(project.projectId)
        return customIcons?.collect { CustomIcon icon ->
            String cssClassname = IconCssNameUtil.getCssClass(icon.projectId, icon.filename)
            return new CustomIconResult(filename: icon.filename, cssClassname: cssClassname)
        }
    }

    @Transactional
    void cancelProjectExpiration(String projectId) {
        projectExpirationService.cancelExpiration(projectId)
        userActionsHistoryService.saveUserAction(new UserActionInfo(
                action: DashboardAction.CancelExpiration,
                item: DashboardItem.Project,
                itemId: projectId,
                projectId: projectId,
        ))
    }

    @Transactional(readOnly = true)
    String lookupMyProjectName(String userId, String projectId){
        ProjectSummaryResult mySummary = projDefRepo.getMyProjectName(userId, projectId)
        if (!mySummary) {
            throw new SkillException("Project not found", projectId, null, ErrorCode.ProjectNotFound)
        }

        return mySummary.projectName
    }

    @Transactional(readOnly = true)
    String lookupProjectName(String projectId){
        ProjectSummaryResult mySummary = projDefRepo.getProjectName(projectId)
        if (!mySummary) {
            throw new SkillException("Project not found", projectId, null, ErrorCode.ProjectNotFound)
        }

        return InputSanitizer.unsanitizeName(mySummary.projectName)
    }

    void rebuildUserAndProjectPoints(String projectId) {
        log.info("Rebuilding user and project points for project [{}]", projectId)

        // update `skill_definition.total_points` for skill groups, subjects and the project
        log.info("Updating skill_definition.total_points for [{}] project", projectId)
        List<SkillDef> skillGroups = skillDefRepo.findAllByProjectIdAndType(projectId, SkillDef.ContainerType.SkillsGroup)
        skillGroups.each { SkillDef skillGroup ->
            batchOperationsTransactionalAccessor.updateGroupTotalPoints(projectId, skillGroup.skillId)
        }
        List<SkillDef> subjects = skillDefRepo.findAllByProjectIdAndType(projectId, SkillDef.ContainerType.Subject)
        subjects.each { SkillDef subject ->
            batchOperationsTransactionalAccessor.updateSubjectTotalPoints(projectId, subject.skillId)
        }
        batchOperationsTransactionalAccessor.updateProjectsTotalPoints(projectId)

        // update `user_points.points` for all existing users
        log.info("Updating user_points.points for [{}] project", projectId)
        subjects.each { subject ->
            log.info("Updating UserPoints for the existing users for [{}-{}] subject", projectId, subject.skillId)
            batchOperationsTransactionalAccessor.updateUserPointsForSubject(projectId, subject.skillId)

            log.info("Identifying subject level achievements for [{}-{}] subject", projectId, subject.skillId)
            batchOperationsTransactionalAccessor.identifyAndAddSubjectLevelAchievements(subject.projectId, subject.skillId)
        }

        log.info("Identifying group achievements for [{}] groups in project [{}]", skillGroups.size(), projectId)
        batchOperationsTransactionalAccessor.identifyAndAddGroupAchievements(skillGroups)

        SettingsResult settingsResult = settingsService.getProjectSetting(projectId, Settings.LEVEL_AS_POINTS.settingName)
        boolean pointsBased = settingsResult ? settingsResult.isEnabled() : false
        log.info("Updating UserPoints for the existing users for [{}] project", projectId)
        batchOperationsTransactionalAccessor.updateUserPointsForProject(projectId)
        log.info("Identifying and adding project level achievements for [{}] project, pointsBased=[{}]", projectId, pointsBased)
        batchOperationsTransactionalAccessor.identifyAndAddProjectLevelAchievements(projectId, pointsBased)

        log.info("Completed rebuilding user and project points for project [{}]", projectId)
    }

    @Profile
    private ProjectResult convert(ProjSummaryResult definition, Map<String, Integer> projectIdSortOrder, Set<String> pinnedProjectIds = []) {
        Integer order = projectIdSortOrder?.get(definition.getProjectId())
        ProjectResult res = new ProjectResult(
                projectId: definition.getProjectId(),
                name: InputSanitizer.unsanitizeName(definition.getName()),
                totalPoints: definition.getTotalPoints() - (definition.getTotalPointsReused() ?: 0),
                numSubjects: definition.getNumSubjects(),
                numGroups: definition.getNumGroups(),
                displayOrder: order != null ? order : 0,
                pinned: pinnedProjectIds?.contains(definition.getProjectId()),
                created: definition.getCreated(),
                expiring: definition.getExpiring(),
                expirationTriggered: definition.getExpirationTriggered(),
                numSkillsDisabled: definition.getNumSkillsDisabled(),
                numSkillsReused: definition.getNumSkillsReused() ?: 0,
                totalPointsReused: definition.getTotalPointsReused() ?: 0,
                userRole: definition.getUserRole(),
                userCommunity: userCommunityService.getCommunityNameBasedOnConfAndItemStatus(definition.getProtectedCommunityEnabled())
        )
        res.numBadges = definition.numBadges
        res.numSkills = definition.numSkills
        res.numSkillsDisabled = definition.getNumSkillsDisabled()
        res.numErrors = definition.numErrors
        res.lastReportedSkill = definition.lastReportedSkill

        res
    }

    @Profile
    private long countNumSkillsForProject(ProjDef definition) {
        skillDefRepo.countByProjectIdAndType(definition.projectId, SkillDef.ContainerType.Skill)
    }

    @Profile
    private UserInfo loadCurrentUser(boolean failIfNoCurrentUser = true) {
        UserInfo currentUser = userInfoService.getCurrentUser()
        if (!currentUser && failIfNoCurrentUser) {
            throw new SkillsAuthorizationException('No current user found')
        }
        return currentUser
    }

    LatestEvent getLastReportedSkillEvent(String projectId) {
        LocalDateTime ldt = eventsRepo.getLatestEventDateForProject(projectId)
        Date date = (ldt != null) ? Date.from(ldt.atZone(ZoneId.systemDefault()).toInstant()) : null;
        new LatestEvent(lastReportedSkillDate: date)
    }

    @Transactional(readOnly = true)
    EnableUserCommunityValidationRes validateProjectForEnablingCommunity(String projectId) {
        return userCommunityService.validateProjectForCommunity(projectId)
    }

    @Transactional(readOnly = true)
    boolean isUserCommunityRestrictedProject(String projectId) {
        return userCommunityService.isUserCommunityOnlyProject(projectId)
    }

    @Transactional
    void archiveUsers(String projectId, ArchiveUsersRequest archiveUsersRequest) {
        List<String> userIds = archiveUsersRequest.userIds
        SkillsValidator.isNotNull(userIds, 'userIds', projectId)
        if (userIds.isEmpty()) {
            return
        }

        // Serialize with project-user removal so it cannot race the eligibility check and archive write.
        lockingService.lockEventCompaction()
        Set<String> projectUserIds = userPointsRepo.findProjectUserIds(projectId, userIds).toSet()
        SkillsValidator.isTrue(projectUserIds.containsAll(userIds),
                'All users must belong to the project before they can be archived', projectId)

        archivedUserRepo.saveAll(userIds.collect { String userId -> new ArchivedUser(projectId: projectId, userId: userId) })
        userActionsHistoryService.saveUserActions(userIds.collect { String userId ->
            return new UserActionInfo(
                action: DashboardAction.ArchiveUser,
                item: DashboardItem.Project,
                itemId: userId,
                projectId: projectId,
        )})
    }

    @Transactional
    void restoreArchiveUser(String projectId, String userId) {
        ArchivedUser archivedUser = archivedUserRepo.findByProjectIdAndUserId(projectId, userId)
        assert archivedUser, "RESTORE FAILED -> no archived user found for projectId [$projectId], userId [$userId] and roleName [$roleName]"

        archivedUserRepo.delete(archivedUser)
        userActionsHistoryService.saveUserAction(new UserActionInfo(
                    action: DashboardAction.RestoreArchivedUser,
                    item: DashboardItem.Project,
                    itemId: userId,
                    projectId: projectId,
        ))
    }

    @Transactional(readOnly = true)
    boolean isUserArchived(String projectId, String userId) {
        return archivedUserRepo.existsByProjectIdAndUserId(projectId, userId)
    }

    TableResult findAllArchivedUsers(String projectId, PageRequest pageRequest) {
        Page<ArchivedUsersRepo.ArchivedUserWithAttrs> results = archivedUserRepo.findAllByProjectId(projectId, pageRequest)
        def totalArchivedUsers = results.getTotalElements()
        def data = results.getContent().collect { convert(it) };
        return new TableResult(data: data, count: data.size(), totalCount: totalArchivedUsers)
    }

    private static ArchivedUserRes convert(ArchivedUsersRepo.ArchivedUserWithAttrs input) {
        ArchivedUserRes res = new ArchivedUserRes(
                userId: input.archivedUser.userId,
                userIdForDisplay: input.attrs.userIdForDisplay,
                projectId: input.archivedUser.projectId,
                firstName: input.attrs.firstName,
                lastName: input.attrs.lastName,
                email: input.attrs.email,
                dn: input.attrs.dn,
        )
        return res
    }

}
