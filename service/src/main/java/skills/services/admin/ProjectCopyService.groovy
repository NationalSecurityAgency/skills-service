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
import groovy.json.JsonOutput
import groovy.util.logging.Slf4j
import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext
import org.apache.commons.lang3.StringUtils
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.data.domain.PageRequest
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import skills.auth.UserAuthService
import skills.auth.UserInfo
import skills.auth.UserInfoService
import skills.auth.UserSkillsGrantedAuthority
import skills.controller.exceptions.ErrorCode
import skills.controller.exceptions.SkillException
import skills.controller.request.model.*
import skills.controller.result.model.CopyValidationRes
import skills.controller.result.model.LevelDefinitionRes
import skills.controller.result.model.SettingsResult
import skills.controller.result.model.SkillDefPartialRes
import skills.icons.CustomIconFacade
import skills.services.*
import skills.services.admin.skillReuse.SkillReuseService
import skills.services.attributes.SkillAttributeService
import skills.services.attributes.SkillVideoAttrs
import skills.services.settings.Settings
import skills.services.settings.SettingsService
import skills.storage.model.*
import skills.storage.model.auth.RoleName
import skills.storage.repos.*
import skills.utils.Props
import tools.jackson.databind.JsonNode
import tools.jackson.databind.node.ObjectNode

@Service
@Slf4j
class ProjectCopyService {

    @Autowired
    CustomValidator customValidator

    @Autowired
    LockingService lockingService

    @Autowired
    ServiceValidatorHelper serviceValidatorHelper

    @Autowired
    ProjDefRepo projDefRepo

    @Autowired
    ProjDefWithDescriptionRepo projDefWithDescriptionRepo

    @Autowired
    CreatedResourceLimitsValidator createdResourceLimitsValidator

    @Autowired
    UserInfoService userInfoService

    @Autowired
    UserAuthService userAuthService

    @Autowired
    SubjAdminService subjAdminService

    @Autowired
    SkillDefWithExtraRepo skillDefWithExtraRepo

    @Autowired
    SkillsAdminService skillsAdminService

    @Autowired
    SkillRelDefRepo skillRelDefRepo

    @Autowired
    QuizToSkillDefRepo quizToSkillDefRepo

    @Autowired
    UserQuizAttemptRepo userQuizAttemptRepo

    @Autowired
    BatchOperationsTransactionalAccessor batchOperationsTransactionalAccessor

    @Autowired
    AccessSettingsStorageService accessSettingsStorageService

    @Autowired
    BadgeAdminService badgeAdminService

    @Autowired
    SkillsDepsService skillsDepsService

    @Autowired
    SkillReuseService skillReuseService

    @Autowired
    ProjAdminService projAdminService

    @Autowired
    LevelDefinitionStorageService levelDefinitionStorageService

    @Autowired
    SettingsService settingsService

    @Autowired
    SkillDefRepo skillDefRepo

    @Autowired
    CustomIconFacade customIconFacade

    @Autowired
    SkillAttributesDefRepo skillAttributesDefRepo

    @PersistenceContext
    EntityManager entityManager;

    @Autowired
    AttachmentService attachmentService

    @Autowired
    UserRoleRepo userRoleRepo

    @Autowired
    UserCommunityService userCommunityService

    @Autowired
    SkillAttributeService skillAttributeService

    @Value('#{"${skills.config.ui.maxSkillsPerSubject}"}')
    int maxSkillsPerSubject

    @Value('#{"${skills.config.ui.maxSubjectsPerProject}"}')
    int maxSubjectsPerProject

    @Transactional
    @Profile
    void copyItemsToAnotherProject(String fromProjectId, String toProjectId, CopyToAnotherProjectRequest copyRequest) {
        if (copyRequest.copyType == CopyToAnotherProjectRequestType.SelectSkills) {
            copySkillsToAnotherProject(fromProjectId, copyRequest.skillIds, toProjectId, copyRequest.toSubjectId, copyRequest.toGroupId)
        } else {
            copySubjectToAnotherProject(fromProjectId, copyRequest.fromSubjectId, toProjectId)
        }
    }

    @Transactional
    @Profile
    CopyValidationRes validateCopyItemsToAnotherProject(String fromProjectId, String toProjectId, CopyToAnotherProjectRequest copyRequest) {
        validateUserIsAndAdminOfDestProj(toProjectId, fromProjectId)
        if (copyRequest.copyType == CopyToAnotherProjectRequestType.SelectSkills) {
            return validateCopySkillsToAnotherProject(fromProjectId, copyRequest.skillIds, toProjectId, copyRequest.toSubjectId, copyRequest.toGroupId)
        }
        return validateCopySubjectToAnotherProject(fromProjectId, copyRequest.fromSubjectId, toProjectId)
    }

    @Profile
    private CopyValidationRes validateCopySkillsToAnotherProject(String projectId, List<String> skillIds, String otherProjectId, String otherSubjectId, String otherGroupId = null ) {
        List<SkillDefWithExtra> itemsToCopy
        SkillDefWithExtra otherSubject
        try {
            ProjDef fromProject = loadProject(projectId)
            ProjDef otherProject = loadProject(otherProjectId)
            validateProjectsCommunityStatus(fromProject, otherProject)
            if (otherSubjectId) {
                otherSubject = loadSubject(otherProject.projectId, otherSubjectId)
            } else {
                if (!otherGroupId) {
                    throw new SkillException("otherGroupId is required when otherSubjectId is not provided", projectId, null, ErrorCode.BadParam)
                }
                otherSubject = skillDefWithExtraRepo.findSubjectForGroup(otherProject.projectId, otherGroupId)
            }
            loadSkillGroup(otherProject.projectId, otherGroupId)
            itemsToCopy = getSkillsToCopy(projectId, skillIds)
        } catch (SkillException skillException) {
            return new CopyValidationRes(isAllowed: false, validationErrors: [skillException.getMessage()?.toString()])
        }

        List<SkillIdAndName> itemsToCheck = itemsToCopy.collect { new SkillIdAndName(skillId: it.skillId, skillName: it.name, description: it.description) }
        List<String> validationErrors = checkForSkillIdAndNameCollisions(itemsToCheck, otherProjectId, projectId)
        validateQuizCopyAccess(itemsToCopy, validationErrors)

        int currentSubjectSkillCount = skillRelDefRepo.countSubjectSkillsIncDisabled(otherSubject.projectId, otherSubject.skillId)
        if (currentSubjectSkillCount + itemsToCopy?.size() > maxSkillsPerSubject) {
            validationErrors.add(("Each Subject is limited to [${maxSkillsPerSubject}] Skills, " +
                    "currently [${otherSubject.skillId}] has [${currentSubjectSkillCount}] Skills, " +
                    "copying [${itemsToCopy?.size()}] would exceed the maximum").toString())
        }
        CopyValidationRes res = new CopyValidationRes(isAllowed: validationErrors?.isEmpty(), validationErrors: validationErrors)
        return res
    }

    @Profile
    private void copySkillsToAnotherProject(String projectId, List<String> skillIds, String otherProjectId, String otherSubjectId, String otherGroupId = null ) {
        ProjDef otherProject = loadProject(otherProjectId)
        lockingService.lockProject(otherProject.projectId)
        copiedAttachmentUuidsThreadLocal.set([:])
        try {
            ProjDef fromProject = loadProject(projectId)
            validateProjectsCommunityStatus(fromProject, otherProject)
            validateUserIsAndAdminOfDestProj(otherProject, projectId)

            if (otherGroupId) {
                SkillDef skillGroup = loadSkillGroup(otherProject.projectId, otherGroupId)
                if (!otherSubjectId) {
                    List<SkillDef> subjectParent = skillRelDefRepo.findParentByChildIdAndTypes(skillGroup.id, [SkillRelDef.RelationshipType.RuleSetDefinition])
                    if (subjectParent) {
                        otherSubjectId = subjectParent.first().skillId
                    }
                }
            }

            SkillDefWithExtra destinationSubject = loadSubject(otherProject.projectId, otherSubjectId)

            List<SkillDefWithExtra> skillDefs = getSkillsToCopy(projectId, skillIds)

            List<SkillInfo> allCollectedSkills = []
            List<SkillDefWithExtra> skillDefsSorted = skillDefs.sort { skillIds.indexOf(it.skillId) }
            createSkills(skillDefsSorted, fromProject.projectId, otherProject.projectId, destinationSubject.skillId, allCollectedSkills, otherGroupId, true, Boolean.valueOf(destinationSubject.enabled))
        } finally {
            copiedAttachmentUuidsThreadLocal.set([:])
        }
    }

    @Profile
    private List<SkillDefWithExtra> getSkillsToCopy(String projectId, List<String> skillIds) {
        List<SkillDefWithExtra> skillDefs = skillDefWithExtraRepo.findAllByProjectIdAndSkillIdIn(projectId, skillIds)
        if (skillDefs.size() != skillIds.size()) {
            throw new SkillException("Not all provided skill were loaded, missing skill ids are: ${skillIds - skillDefs.collect { it.skillId }}", projectId, null, ErrorCode.BadParam)
        }
        List<SkillDefWithExtra> importedSkills = skillDefs.findAll { it.copiedFromProjectId != null }
        if (importedSkills) {
            throw new SkillException("Can't copy imported skills, following skills were imported: ${importedSkills.collect { it.skillId }.sort()}", projectId, null, ErrorCode.BadParam)
        }
        return skillDefs
    }

    @Profile
    private SkillDef loadSkillGroup(String projectId, String groupId) {
        if (groupId) {
            SkillDef skillGroup = skillDefRepo.findByProjectIdAndSkillIdAndType(projectId, groupId, SkillDef.ContainerType.SkillsGroup)
            if (!skillGroup) {
                throw new SkillException("Group with id [${groupId}] does not exist.", projectId, null, ErrorCode.BadParam)
            }

            return skillGroup
        }

        return null
    }

    @Profile
    private CopyValidationRes validateCopySubjectToAnotherProject(String projectId, String subjectId, String otherProjectId) {
        SkillDefWithExtra subject
        ProjDef fromProject = loadProject(projectId)
        ProjDef otherProject = loadProject(otherProjectId)
        try {
            subject = loadSubject(projectId, subjectId)
            validateSubjectDoesNotExist(otherProjectId, subject.skillId, subject.name)
            validateProjectsCommunityStatus(fromProject, otherProject)
        } catch (SkillException skillException) {
            return new CopyValidationRes(isAllowed: false, validationErrors: [skillException.getMessage()?.toString()])
        }


        List<SkillDefRepo.SkillIdAndNameAndDesc> itemsToCopy = skillDefRepo.findSkillsIdAndNameUnderASubject(subject.id)

        List<SkillIdAndName> itemsToCheck = itemsToCopy.collect { new SkillIdAndName(skillId: it.skillId, skillName: it.skillName, description: it.description) }
        List<String> validationErrors = checkForSkillIdAndNameCollisions(itemsToCheck, otherProjectId, projectId)
        validateQuizCopyAccess(getCopyChildren(subject.projectId, subject.skillId), validationErrors)
        int currentSubjectCount = skillDefRepo.countByProjectIdAndType(otherProjectId, SkillDef.ContainerType.Subject)

        if (currentSubjectCount + itemsToCopy.size() > maxSubjectsPerProject) {
            validationErrors.add(("Each Project is limited to [${maxSubjectsPerProject}] Subjects, " +
                    "currently [${otherProjectId}] has [${currentSubjectCount}] Subjects, " +
                    "copying [${itemsToCopy?.size()}] would exceed the maximum").toString())
        }

        CopyValidationRes res = new CopyValidationRes(isAllowed: validationErrors?.isEmpty(), validationErrors: validationErrors)
        return res
    }

    private void validateQuizCopyAccess(List<SkillDefWithExtra> skillsToCopy, List<String> validationErrors) {
        List<Integer> quizSkillRefIds = collectQuizSkillRefIds(skillsToCopy)
        if (quizSkillRefIds) {
            UserInfo user = userInfoService.currentUser
            List<String> quizIds = quizToSkillDefRepo.findQuizIdsBySkillRefIds(quizSkillRefIds)
            if (quizIds.any { String quizId -> !userAuthService.isUserQuizAdmin(user, quizId) }) {
                validationErrors.add('Quiz or survey administrator access is required to copy the selected items.')
            }
        }
    }

    private List<Integer> collectQuizSkillRefIds(List<SkillDefWithExtra> skillsToCopy) {
        return skillsToCopy.findAll { it.copiedFrom == null }.collectMany { SkillDefWithExtra skill ->
            if (skill.type == SkillDef.ContainerType.SkillsGroup) {
                return collectQuizSkillRefIds(getCopyChildren(skill.projectId, skill.skillId))
            }
            return skill.selfReportingType == SkillDef.SelfReportingType.Quiz ? [skill.id] : []
        }
    }

    private static class SkillIdAndName {
        String skillId
        String skillName
        String description
    }

    @Profile
    private List<String> checkForSkillIdAndNameCollisions(List<SkillIdAndName> itemsToCopy, String otherProjectId, String origProjId) {
        List<SkillDef> destItems = skillDefRepo.findAllByProjectIdAndTypeIn(otherProjectId, [SkillDef.ContainerType.Subject, SkillDef.ContainerType.Skill, SkillDef.ContainerType.Badge, SkillDef.ContainerType.SkillsGroup])
        List<String> validationErrors = []

        List<String> destSkillIds = destItems.collect { it.getSkillId() }
        List<String> origSkillIds = itemsToCopy.collect { it.getSkillId() }
        List<String> idsAlreadyInProject = destSkillIds.intersect(origSkillIds, { a, b -> a.toLowerCase() <=> b.toLowerCase() })
        if (idsAlreadyInProject) {
            validationErrors.add("The following IDs already exist in the destination project: ${idsAlreadyInProject.sort().subList(0, Math.min(idsAlreadyInProject.size(), 10)).join(", ")}.".toString())
        }

        List<String> destSkillNames = destItems.collect { it.getName() }
        List<String> origSkillNames = itemsToCopy.collect { it.getSkillName() }
        List<String> namesAlreadyInProject = destSkillNames.intersect(origSkillNames, { a, b -> a.toLowerCase() <=> b.toLowerCase() })
        if (namesAlreadyInProject) {
            validationErrors.add("The following names already exist in the destination project: ${namesAlreadyInProject.sort().subList(0, Math.min(namesAlreadyInProject.size(), 10)).join(", ")}.".toString())
        }

        if (!validationErrors) {
            validLoop: for (SkillIdAndName skillToCheck : itemsToCopy) {
                CustomValidationResult validationResult = customValidator.validateDescription(new CustomValidator.ValidateDescReq(description:skillToCheck.description, projectId: origProjId))
                if (!validationResult.isValid()) {
                    validationErrors.add("The skill [${skillToCheck.skillName}] has a description that doesn\'t meet the validation requirements. Please fix and try again.".toString())
                }

                SkillVideoAttrs videoAttrs = skillAttributeService.getVideoAttrs(origProjId, skillToCheck.skillId)
                if (StringUtils.isNotBlank(videoAttrs?.transcript)) {
                    validationResult = customValidator.validateDescription(new CustomValidator.ValidateDescReq(description:videoAttrs.transcript, projectId:  origProjId))
                    if (!validationResult.isValid()) {
                        validationErrors.add("The skill [${skillToCheck.skillName}] has a video trascript that doesn\'t meet the validation requirements. Please fix and try again.".toString())
                    }
                }

                if (validationErrors.size() >= 3) {
                    break validLoop
                }
            }
        }


        return validationErrors
    }

    @Profile
    private void copySubjectToAnotherProject(String projectId, String subjectId, String otherProjectId) {
        ProjDef otherProject = loadProject(otherProjectId)
        lockingService.lockProject(otherProject.projectId)
        copiedAttachmentUuidsThreadLocal.set([:])
        try {
            ProjDef fromProject = loadProject(projectId)
            validateProjectsCommunityStatus(fromProject, otherProject)
            validateUserIsAndAdminOfDestProj(otherProject, projectId)
            SkillDefWithExtra subject = loadSubject(fromProject.projectId, subjectId)
            validateSubjectDoesNotExist(otherProjectId, subject.skillId, subject.name)

            List<SkillInfo> allCollectedSkills = []
            Map newIcons = subject.iconClass ? customIconFacade.copyIcons(fromProject.projectId, otherProject.projectId, [subject.iconClass]) : [:]
            saveSingleSubjectAndItsSkills(fromProject, otherProject, subject, allCollectedSkills, newIcons, true)
        } finally {
            copiedAttachmentUuidsThreadLocal.set([:])
        }
    }

    private void validateProjectsCommunityStatus(ProjDef fromProject, ProjDef otherProject) {
        if (userCommunityService.isUserCommunityOnlyProject(fromProject.projectId) && !userCommunityService.isUserCommunityOnlyProject(otherProject.projectId)) {
            String fromCommunity = userCommunityService.getProjectUserCommunity(fromProject.projectId)
            String toCommunity = userCommunityService.getProjectUserCommunity(otherProject.projectId)
            throw new SkillException("Subjects from ${fromCommunity} projects cannot be copied to ${toCommunity} projects.", fromProject.projectId, null, ErrorCode.AccessDenied)
        }
    }


    private void validateUserIsAndAdminOfDestProj(ProjDef otherProject, String projectId) {
        validateUserIsAndAdminOfDestProj(otherProject.projectId, projectId)
    }

    private void validateUserIsAndAdminOfDestProj(String otherProjectId, String projectId) {
        UserInfo userInfo = userInfoService.currentUser
        // The request's project authorization covers the source. Destination
        // access must also honor community membership, even if admin roles remain.
        if (userCommunityService.isUserCommunityOnlyProject(otherProjectId) &&
                !userCommunityService.isUserCommunityMember(userInfo.username)) {
            throw new AccessDeniedException('Access is denied')
        }
        Boolean isAdminForOtherProject = userRoleRepo.isUserProjectAdmin(userInfo.username, otherProjectId)
        if (!isAdminForOtherProject) {
            throw new SkillException("User [${userInfo.username}] is not an admin for destination project [${otherProjectId}]", projectId, null, ErrorCode.BadParam)
        }
    }

    private SkillDefWithExtra loadSubject(String projectId, String subjectId) {
        SkillDefWithExtra subject = skillDefWithExtraRepo.findByProjectIdAndSkillId(projectId, subjectId)
        if (!subject) {
            throw new SkillException("Subject with id [${subjectId}] does not exist.", projectId, null, ErrorCode.BadParam)
        }
        if (subject.type != SkillDef.ContainerType.Subject) {
            throw new SkillException("Provided id [${subjectId}] is not for a subject.", projectId, null, ErrorCode.BadParam)
        }
        return subject
    }

    private void validateSubjectDoesNotExist(String toProjId, String subjectId, String subjectName) {
        if (skillDefRepo.existsByProjectIdAndSkillIdAllIgnoreCase(toProjId, subjectId)) {
            throw new SkillException("Id [${subjectId}] already exists.", subjectId, null, ErrorCode.BadParam)
        }
        if (skillDefRepo.existsByProjectIdAndNameAndTypeAllIgnoreCase(toProjId, subjectName, SkillDef.ContainerType.Subject)) {
            throw new SkillException("Subject with name [${subjectName}] already exists.", subjectId, null, ErrorCode.BadParam)
        }
    }

    @Transactional
    @Profile
    void copyProject(String originalProjectId, ProjectRequest projectRequest) {
        lockingService.lockProjects()

        copiedAttachmentUuidsThreadLocal.set([:])
        try {
            ProjDef fromProject = loadProject(originalProjectId)
            validate(projectRequest)

            ProjDef toProj = saveToProject(projectRequest, fromProject)

            CustomValidationResult customValidationResult = customValidator.validate(projectRequest)
            if (!customValidationResult.valid) {
                throw new SkillException(customValidationResult.msg)
            }

            pinProjectForRootUser(toProj)

            List<SkillInfo> allCollectedSkills = []
            def newIcons = customIconFacade.copyIcons(originalProjectId, toProj.projectId)
            saveSubjectsAndSkills(projectRequest, fromProject, toProj, allCollectedSkills, newIcons)
            updateProjectAndSubjectLevels(fromProject, toProj)
            saveBadgesAndTheirSkills(fromProject, toProj, newIcons)
            flushEntityCache()
            saveDependencies(fromProject, toProj)
            saveReusedSkills(allCollectedSkills, fromProject, toProj)
            handleQuizBasedUserPointsAndAchievements(toProj)
        } finally {
            copiedAttachmentUuidsThreadLocal.set([:])
        }
    }

    private void flushEntityCache() {
        // required because saving badges operation uses skillDefWithExtraRepo
        // but follow-on queries utilize skillDefRepo, each one has its own cache
        entityManager.flush()
        entityManager.clear()
    }

    @Profile
    private void pinProjectForRootUser(ProjDef toProj) {
        UserInfo userInfo = userInfoService.getCurrentUser()
        boolean isRoot = userInfo.authorities?.find() {
            it instanceof UserSkillsGrantedAuthority && RoleName.ROLE_SUPER_DUPER_USER == it.role?.roleName
        }
        if (isRoot) {
            projAdminService.pinProjectForRootUser(toProj.projectId)
        }
    }

    @Profile
    private void saveProjectSettings(ProjDef fromProject, toProj) {
        List<SettingsResult> settings = settingsService.loadSettingsForProject(fromProject.projectId)
        settings.each { SettingsResult fromSetting ->
            // copied projects should not be discoverable by default therefore should not carry this setting forward
            boolean discoverableProject = fromSetting.setting == Settings.PRODUCTION_MODE.settingName && fromSetting.value == Boolean.TRUE.toString()
            boolean isLevelsAsPtsSetting = fromSetting.setting == Settings.LEVEL_AS_POINTS.settingName && fromSetting.value == Boolean.TRUE.toString()
            boolean isProjectRoleSetting = fromSetting.setting == Settings.USER_PROJECT_ROLE.settingName;
            boolean isProjectUcSetting = fromSetting.setting == Settings.PROJECT_COMMUNITY_VALUE.settingName;
            if (!discoverableProject && !isLevelsAsPtsSetting && !isProjectRoleSetting && !isProjectUcSetting) {
                ProjectSettingsRequest projectSettingsRequest = new ProjectSettingsRequest(
                        projectId: toProj.projectId,
                        settingGroup: fromSetting.settingGroup,
                        setting: fromSetting.setting,
                        value: fromSetting.value,
                )
                settingsService.saveSetting(projectSettingsRequest)
            }
        }
    }

    @Profile
    private void updateProjectAndSubjectLevels(ProjDef fromProject, ProjDef toProj) {
        SettingsResult levelAsPointsSetting = settingsService.loadSettingsForProject(fromProject.projectId).find {
            it.setting == Settings.LEVEL_AS_POINTS.settingName && it.value == Boolean.TRUE.toString()
        }
        if (levelAsPointsSetting) {
            ProjectSettingsRequest projectSettingsRequest = new ProjectSettingsRequest(
                    projectId: toProj.projectId,
                    settingGroup: levelAsPointsSetting.settingGroup,
                    setting: levelAsPointsSetting.setting,
                    value: levelAsPointsSetting.value,
            )
            settingsService.saveSetting(projectSettingsRequest)
        }
        updateLevels(fromProject, toProj)

        List<SkillDefWithExtra> fromSubjects = skillDefWithExtraRepo.findAllByProjectIdAndType(fromProject.projectId, SkillDef.ContainerType.Subject)
        fromSubjects?.findAll { it.enabled }
                .each { SkillDefWithExtra fromSubj ->
                    updateLevels(fromProject, toProj, fromSubj.skillId)
                }
    }

    @Profile
    private void updateLevels(ProjDef fromProject, ProjDef toProj, String subjectId = null) {
        List<LevelDefinitionRes> fromLevels = levelDefinitionStorageService.getLevels(fromProject.projectId, subjectId).sort({ it.level })
        List<LevelDefinitionRes> existingLevels = levelDefinitionStorageService.getLevels(toProj.projectId, subjectId).sort({ it.level })

        // remove all the levels but the first one - this will resolve any weird issue with updates where points cannot overlap between levels
        int levelsToKeep = 1
        int levelsToRemove = existingLevels.size() - levelsToKeep

        if (levelsToRemove > 0) {
            (levelsToRemove).times {
                try {
                    levelDefinitionStorageService.deleteLastLevel(toProj.projectId, subjectId, false)
                    log.debug("PROJ COPY: [{}]=[{}] subj[{}] - removed last level", fromProject.projectId, toProj.projectId, subjectId)
                } catch (Throwable t) {
                    throw new IllegalStateException("Failed to remove last level for proj=[${toProj.projectId}] and subjectId=[${subjectId}]", t)
                }
            }
        }
        List<LevelDefinitionRes> levelsToUpdate = fromLevels.findAll { it.level <= levelsToKeep }.sort({ it.level }).reverse()
        List<LevelDefinitionRes> levelsToCreate = fromLevels.findAll { it.level > levelsToKeep }.sort({ it.level })
        levelsToUpdate.eachWithIndex { LevelDefinitionRes fromLevel, int index ->
            EditLevelRequest editLevelRequest = new EditLevelRequest(
                    percent: fromLevel.percent,
                    name: fromLevel.name,
                    iconClass: fromLevel.iconClass,
                    level: fromLevel.level,
                    pointsFrom: fromLevel.pointsFrom,
                    pointsTo: (index > 0) ? fromLevel.pointsTo : null, // levels are reversed and the highest level must always have pointTo=null
            )
            levelDefinitionStorageService.editLevel(toProj.projectId, editLevelRequest, fromLevel.level, subjectId, false)
            log.debug("PROJ COPY: [{}]=[{}] subj[{}] - edited level to [{}]", fromProject.projectId, toProj.projectId, subjectId, JsonOutput.toJson(editLevelRequest))
        }
        levelsToCreate.each { LevelDefinitionRes fromlevel ->
            NextLevelRequest nextLevelRequest = new NextLevelRequest(
                    percent: fromlevel.percent,
                    points: fromlevel.pointsFrom,
                    name: fromlevel.name,
                    iconClass: fromlevel.iconClass,
            )

            levelDefinitionStorageService.addNextLevel(toProj.projectId, nextLevelRequest, subjectId, false)
            log.debug("PROJ COPY: [{}]=[{}] subj[{}] - new level [{}]", fromProject.projectId, toProj.projectId, subjectId, JsonOutput.toJson(nextLevelRequest))
        }
    }


    private static class SkillInfo {
        SkillDefWithExtra skillDef
        String subjectId
        String groupId
    }

    private static class ReuseOperation {
        SkillInfo from
        SkillInfo to
    }

    @Profile
    private void saveReusedSkills(List<SkillInfo> allCollectedSkills, ProjDef fromProj, ProjDef toProj) {
        List<SkillInfo> reusedSkills = allCollectedSkills.findAll { it.skillDef.copiedFrom && it.skillDef.copiedFromProjectId == fromProj.projectId }
        if (reusedSkills) {
            Map<Integer, List<SkillInfo>> bySkillRefId = allCollectedSkills.groupBy { it.skillDef.id }
            List<ReuseOperation> reuseOperations = []
            reusedSkills.each { SkillInfo toReuse ->
                SkillInfo fromReuse = bySkillRefId[toReuse.skillDef.copiedFrom].first()
                reuseOperations.add(new ReuseOperation(from: fromReuse, to: toReuse))
            }

            Map<String, List<ReuseOperation>> reuseOperationsByParent = reuseOperations.groupBy {
                String fromParentId = it.from.groupId ?: it.from.subjectId
                String toParentId = it.to.groupId ?: it.to.subjectId
                return "${fromParentId}->${toParentId}"
            }
            reuseOperationsByParent.each {
                skillReuseService.reuseSkill(toProj.projectId,
                        new SkillsActionRequest(
                                skillIds: it.value.collect { it.from.skillDef.skillId },
                                subjectId: it.value[0].to.subjectId,
                                groupId: it.value[0].to.groupId,
                        ))
            }
        }
    }

    @Profile
    private void handleQuizBasedUserPointsAndAchievements(ProjDef toProj) {
        String projectId = toProj.projectId
        List<Integer> skillIdsWithQuiz = quizToSkillDefRepo.getSkillRefIdsWithQuizByProjectId(projectId)
        if (skillIdsWithQuiz) {
            List<UserQuizAttempt> firstPassedRun = userQuizAttemptRepo.findByInSkillRefIdAndByStatus(skillIdsWithQuiz, UserQuizAttempt.QuizAttemptStatus.PASSED, PageRequest.of(0, 1))
            if (firstPassedRun) {
                batchOperationsTransactionalAccessor.createUserPerformedEntriesFromPassedQuizzesForProject(projectId)
                batchOperationsTransactionalAccessor.createSkillUserPointsFromPassedQuizzesForProject(projectId)
                batchOperationsTransactionalAccessor.createUserAchievementsFromPassedQuizzes(projectId)

                List<SkillDef> skillGroups = skillDefRepo.findAllByProjectIdAndType(projectId, SkillDef.ContainerType.SkillsGroup)
                batchOperationsTransactionalAccessor.identifyAndAddGroupAchievements(skillGroups)

                List<SkillDef> subjects = skillDefRepo.findAllByProjectIdAndType(projectId, SkillDef.ContainerType.Subject)
                subjects.each { subject ->
                    batchOperationsTransactionalAccessor.handlePointsAndAchievementsForSubject(subject)
                }

                batchOperationsTransactionalAccessor.handlePointsAndAchievementsForProject(projectId)
            }
        }
    }

    @Profile
    private void saveDependencies(ProjDef fromProject, toProj) {
        List<SkillsDepsService.GraphSkillDefEdge> edges = skillsDepsService.loadGraphEdges(fromProject.projectId, SkillRelDef.RelationshipType.Dependence)
        List<SkillsDepsService.GraphSkillDefEdge> localOnlyEdges = edges.findAll { SkillsDepsService.GraphSkillDefEdge graphSkillDefEdge ->
            // Older projects may have dependencies on skills groups that the API no longer accepts.
            graphSkillDefEdge.to.projectId == fromProject.projectId && graphSkillDefEdge.from.projectId == fromProject.projectId &&
                    graphSkillDefEdge.to.type != SkillDef.ContainerType.SkillsGroup && graphSkillDefEdge.from.type != SkillDef.ContainerType.SkillsGroup
        }
        localOnlyEdges.each {
            skillsDepsService.addLearningPathItem(toProj.projectId, it.from.skillId, it.to.skillId, null, true)
        }
    }

    @Profile
    private void saveBadgesAndTheirSkills(ProjDef fromProject, ProjDef toProj, HashMap<String, String> newIcons) {
        List<SkillDefWithExtra> badges = skillDefWithExtraRepo.findAllByProjectIdAndType(fromProject.projectId, SkillDef.ContainerType.Badge)
        badges.sort { it.displayOrder }.each { SkillDefWithExtra fromBadge ->
            try {
                BadgeRequest badgeRequest = new BadgeRequest()
                Props.copy(fromBadge, badgeRequest)
                badgeRequest.badgeId = fromBadge.skillId
                badgeRequest.description = handleAttachmentsInDescription(badgeRequest.description, toProj.projectId)
                badgeRequest.enabled = Boolean.FALSE.toString()
                if (newIcons[fromBadge.iconClass]) {
                    badgeRequest.iconClass = newIcons[fromBadge.iconClass];
                }
                badgeAdminService.saveBadge(toProj.projectId, fromBadge.skillId, badgeRequest)
                List<SkillDefPartialRes> badgeSkills = skillsAdminService.getSkillsForBadge(fromProject.projectId, fromBadge.skillId)
                // imported skills are not copied
                badgeSkills = badgeSkills.findAll { !it.copiedFromProjectId}
                badgeSkills.each { SkillDefPartialRes fromBadgeSkill ->
                    badgeAdminService.addSkillToBadge(toProj.projectId, badgeRequest.badgeId, fromBadgeSkill.skillId)
                }
                // must enable it after the skills were added
                if (fromBadge.enabled == Boolean.TRUE.toString() && badgeSkills) {
                    badgeRequest.enabled = fromBadge.enabled
                    badgeAdminService.saveBadge(toProj.projectId, fromBadge.skillId, badgeRequest)
                }
            } catch (Throwable t) {
                handleItemFailure(t, fromBadge)
            }
        }
    }

    private static void handleItemFailure(Throwable t, SkillDefParent item) {
        handleItemFailure(t, item.type.toString().toLowerCase(), item.projectId, item.skillId)
    }
    private static void handleItemFailure(Throwable t, String itemType, String projectId, String skillId = SkillException.NA) {
        if (t instanceof AccessDeniedException) {
            throw t
        }
        ErrorCode errorCode = ErrorCode.InternalError
        String msg = "Error copying ${itemType}: ${skillId}"
        if (t instanceof SkillException) {
            if (t.errorCode == ErrorCode.ParagraphValidationFailed || t.errorCode == ErrorCode.AttachmentNotFound) {
                errorCode = t.errorCode
                msg = "Failed to copy a ${itemType} due to the paragraph validation. Full message: ${t.message}"
            } else {
                throw t
            }
        }
        throw new SkillException(msg, t, projectId, skillId, errorCode)
    }

    @Profile
    private void saveSubjectsAndSkills(ProjectRequest projectRequest, ProjDef fromProject, ProjDef toProj, List<SkillInfo> allCollectedSkills, HashMap<String, String> newIcons) {
        List<SkillDefWithExtra> fromSubjects = skillDefWithExtraRepo.findAllByProjectIdAndType(fromProject.projectId, SkillDef.ContainerType.Subject)
        fromSubjects?.findAll { it.enabled }
                ?.sort { it.displayOrder }
                ?.each { SkillDefWithExtra fromSubj ->
                    saveSingleSubjectAndItsSkills(fromProject, toProj, fromSubj, allCollectedSkills, newIcons)
                }
    }

    private void saveSingleSubjectAndItsSkills(ProjDef fromProject, ProjDef toProj, SkillDefWithExtra fromSubj, List<SkillInfo> allCollectedSkills, Map<String, String> newIcons, boolean validateNameAndIdCollisions = false) {
        SubjectRequest toSubj = new SubjectRequest()
        try {
            Props.copy(fromSubj, toSubj)
            toSubj.subjectId = fromSubj.skillId
            toSubj.description = handleAttachmentsInDescription(toSubj.description, toProj.projectId)
            if (newIcons[fromSubj.iconClass]) {
                toSubj.iconClass = newIcons[fromSubj.iconClass]
            }
            subjAdminService.saveSubject(toProj.projectId, fromSubj.skillId, toSubj)
        } catch (Throwable t) {
            handleItemFailure(t, fromSubj)
        }

        createSkills(fromProject.projectId, toProj.projectId, toSubj.subjectId, allCollectedSkills, null, validateNameAndIdCollisions)
    }

    @Profile
    private void createSkills(String originalProjectId, String desProjectId, String subjectId, List<SkillInfo> allCollectedSkills, String groupId = null, boolean validateNameAndIdCollisions = false) {
        List<SkillDefWithExtra> skillDefs = getCopyChildren(originalProjectId, groupId ?: subjectId)
        List<SkillDefWithExtra> skillDefsSorted = skillDefs?.sort { it.displayOrder }
        createSkills(skillDefsSorted, originalProjectId, desProjectId, subjectId, allCollectedSkills, groupId, validateNameAndIdCollisions)
    }

    private List<SkillDefWithExtra> getCopyChildren(String projectId, String parentId) {
        return skillRelDefRepo.getChildrenWithExtraAttrs(projectId, parentId,
                [SkillRelDef.RelationshipType.RuleSetDefinition, SkillRelDef.RelationshipType.SkillsGroupRequirement])
    }

    @Profile
    private void createSkills(List<SkillDefWithExtra> skillsToCopy, String originalProjectId,
                              String desProjectId, String subjectId,
                              List<SkillInfo> allCollectedSkills, String groupId = null,
                              boolean validateNameAndIdCollisions = false,
                              Boolean subjectEnabled = null) {
        allCollectedSkills.addAll(skillsToCopy.collect { new SkillInfo(skillDef: it, subjectId: subjectId, groupId: groupId) })
        skillsToCopy?.findAll { (!it.copiedFrom) }
                ?.each { SkillDefWithExtra fromSkill ->
                    if (validateNameAndIdCollisions) {
                        if (skillDefRepo.existsByProjectIdAndSkillIdAllIgnoreCase(desProjectId, fromSkill.skillId)) {
                            throw new SkillException("ID [${fromSkill.skillId}] already exists in the project [${desProjectId}]", null, null, ErrorCode.BadParam)
                        }
                        if (skillDefRepo.existsByProjectIdAndNameAndTypeAllIgnoreCase(desProjectId, fromSkill.name, fromSkill.type)) {
                            throw new SkillException("Skill with name [${fromSkill.name}] already exists in the project [${desProjectId}]", null, null, ErrorCode.BadParam)
                        }
                    }
                    try {
                        SkillProjectCopyRequest skillRequest = new SkillProjectCopyRequest()
                        Props.copy(fromSkill, skillRequest)
                        skillRequest.projectId = desProjectId
                        skillRequest.subjectId = subjectId
                        skillRequest.type = fromSkill.type?.toString()
                        skillRequest.version = 0
                        skillRequest.description = handleAttachmentsInDescription(skillRequest.description, desProjectId)
                        skillRequest.iconClass = fromSkill.iconClass
                        if(subjectEnabled != null && !subjectEnabled) {
                            skillRequest.enabled = false
                        }
                        skillRequest.selfReportingType = fromSkill.selfReportingType?.toString()
                        if (skillRequest.selfReportingType && skillRequest.selfReportingType == SkillDef.SelfReportingType.Quiz.toString()) {
                            QuizToSkillDefRepo.QuizNameAndId quizNameAndId = quizToSkillDefRepo.getQuizIdBySkillIdRef(fromSkill.id)
                            skillRequest.quizId = quizNameAndId.quizId
                        }

                        if (fromSkill.type != SkillDef.ContainerType.SkillsGroup) {
                            skillRequest.numPerformToCompletion = fromSkill.totalPoints / fromSkill.pointIncrement
                        }

                        // group partial requirement must be set after skills are added
                        Integer groupNumSkillsRequired = -1
                        if (fromSkill.type == SkillDef.ContainerType.SkillsGroup) {
                            groupNumSkillsRequired = fromSkill.numSkillsRequired
                            skillRequest.numSkillsRequired = -1
                        }
                        SkillsAdminService.SaveSkillTmpRes saveSkillTmpRes = skillsAdminService.saveSkill(fromSkill.skillId, skillRequest, true, groupId, false)
                        if (fromSkill.type == SkillDef.ContainerType.SkillsGroup) {
                            createSkills(originalProjectId, desProjectId, subjectId, allCollectedSkills, fromSkill.skillId)
                        }
                        if (groupNumSkillsRequired > 0) {
                            skillRequest.numSkillsRequired = groupNumSkillsRequired
                            skillsAdminService.saveSkill(fromSkill.skillId, skillRequest, true, groupId)
                        }

                        handleSkillAttributes(fromSkill, saveSkillTmpRes)
                    } catch (Throwable t) {
                        boolean isVideoTranscriptError = t instanceof SkillException && t?.errorCode == ErrorCode.ParagraphValidationFailed && t?.message?.contains('Video transcript validation failed')
                        if (isVideoTranscriptError) {
                            throw t
                        }
                        handleItemFailure(t, fromSkill)
                    }
                }
    }

    private final ThreadLocal<Map<String,String>> copiedAttachmentUuidsThreadLocal = new ThreadLocal<>();
    @Profile
    private String handleAttachmentsInDescription(String description, String newProjectId) {
        Map<String,String> copiedAttachmentUuids = copiedAttachmentUuidsThreadLocal.get()
        String res = description
        if (description) {
            attachmentService.findAttachmentUuids(res).each { String uuid ->
                Attachment attachment = attachmentService.getAttachment(uuid)
                if (!attachment) {
                    throw new SkillException("Attachment not found: uuid=[${uuid}], description=[${description}]", ErrorCode.AttachmentNotFound)
                }
                String copiedUuid = copiedAttachmentUuids[uuid]
                if (!copiedUuid) {
                    Attachment copiedAttachment = attachmentService.copyAttachmentWithNewUuid(attachment, newProjectId)
                    copiedUuid = copiedAttachment.uuid
                    copiedAttachmentUuids[uuid] = copiedUuid
                    copiedAttachmentUuidsThreadLocal.set(copiedAttachmentUuids)
                }
                res = res.replaceAll(uuid, copiedUuid)
            }
        }

        return res
    }

    @Profile
    private void handleSkillAttributes(SkillDefWithExtra fromSkill, SkillsAdminService.SaveSkillTmpRes toSkill) {
        List<SkillAttributesDef> skillAttributesDefs =skillAttributesDefRepo.findAllBySkillRefId(fromSkill.id)
        skillAttributesDefs?.each {
            boolean isHandled = handleInternallyHostedVideo(it, fromSkill, toSkill)
            if (!isHandled) {
                SkillAttributesDef copySkillAttributeDef = new SkillAttributesDef()
                copySkillAttributeDef.type = it.type
                copySkillAttributeDef.attributes = it.attributes
                copySkillAttributeDef.skillRefId = toSkill.skillRefId

                if (it.type == SkillAttributesDef.SkillAttributesType.AchievementExpiration) {
                    JsonNode expirationAttrs = SkillAttributeService.mapper.readTree(it.attributes)
                    if (expirationAttrs instanceof ObjectNode && expirationAttrs.remove('calendarCycleCutoff') != null) {
                        copySkillAttributeDef.attributes = SkillAttributeService.mapper.writeValueAsString(expirationAttrs)
                    }
                }

                skillAttributesDefRepo.save(copySkillAttributeDef)
            }
        }
    }

    @Profile
    private boolean handleInternallyHostedVideo(SkillAttributesDef attributesDef, SkillDefWithExtra fromSkill, SkillsAdminService.SaveSkillTmpRes toSkill) {
        if (attributesDef.type == SkillAttributesDef.SkillAttributesType.Video) {
            SkillVideoAttrs videoAttrs = skillAttributeService.convertAttrs(attributesDef, SkillVideoAttrs.class)
            if (StringUtils.isNotBlank(videoAttrs.transcript)) {
                CustomValidationResult validationResult = customValidator.validateDescription(new CustomValidator.ValidateDescReq(description:videoAttrs.transcript, projectId: fromSkill.projectId))
                if (!validationResult.valid) {
                    String msg = "Video transcript validation failed, fullMessage=[${validationResult.msg}]"
                    throw new SkillException(msg, null, fromSkill.projectId, fromSkill.skillId, ErrorCode.ParagraphValidationFailed)
                }
            }
            if (!videoAttrs.isInternallyHosted) {
                return false
            }
            String uuid = videoAttrs.videoUrl.split("/")[-1]
            Attachment videoAttachment = attachmentService.getAttachment(uuid)
            Attachment newVideoAttachment = attachmentService.copyAttachmentWithNewUuid(videoAttachment, toSkill.projectId, null, toSkill.skillId)
            String newVideoUrl = videoAttrs.videoUrl.replaceAll(uuid, newVideoAttachment.uuid)
            SkillVideoAttrs copy = new SkillVideoAttrs()
            Props.copy(videoAttrs, copy)
            copy.videoUrl = newVideoUrl
            copy.internallyHostedAttachmentUuid = newVideoAttachment.uuid
            skillAttributeService.saveVideoAttrs(toSkill.projectId, toSkill.skillId, copy)

            return true
        }

        return false
    }


    @Profile
    private ProjDef saveToProject(ProjectRequest projectRequest, ProjDef fromProject) {
        try {
            projectRequest.description = null  // any description in the request should be ignored
            projAdminService.saveProject(null, projectRequest)
            ProjDef toProj = projDefRepo.findByProjectId(projectRequest.projectId)
            saveProjectSettings(fromProject, toProj)
            String description = projDefWithDescriptionRepo.getDescriptionByProjectId(fromProject.projectId)
            description = handleAttachmentsInDescription(description, toProj.projectId)
            projectRequest.description = description
            // re-run validation with updated description
            CustomValidationResult customValidationResult = customValidator.validate(projectRequest)
            if (!customValidationResult.valid) {
                throw new SkillException(customValidationResult.msg)
            }
            projDefWithDescriptionRepo.updateDescription(toProj.projectId, description)
            return toProj
        } catch (Throwable t) {
            handleItemFailure(t, 'project', fromProject.projectId)
        }
    }

    @Profile
    private ProjDef loadProject(String projectId) {
        ProjDef res = projDefRepo.findByProjectIdIgnoreCase(projectId)
        if (!res) {
            throw new SkillException("Project with id [${projectId}] does not exist", projectId, null, ErrorCode.BadParam)
        }
        return res
    }

    @Profile
    private void validate(ProjectRequest projectRequest) {
        if (!userInfoService.isCurrentUserASuperDuperUser()){
            createdResourceLimitsValidator.validateNumProjectsCreated(userInfoService.getCurrentUserId())
        }
        serviceValidatorHelper.validateProjectIdDoesNotExist(projectRequest.projectId)
        serviceValidatorHelper.validateProjectNameDoesNotExist(projectRequest.name, projectRequest.projectId)
    }

}
