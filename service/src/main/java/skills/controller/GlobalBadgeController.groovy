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
package skills.controller

import groovy.util.logging.Slf4j
import org.apache.commons.io.FileUtils
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.domain.PageRequest
import org.springframework.data.jpa.domain.JpaSort
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*
import org.springframework.web.multipart.MultipartFile
import org.springframework.web.servlet.ModelAndView
import skills.PublicProps
import skills.controller.exceptions.InvalidContentTypeException
import skills.controller.exceptions.MaxIconSizeExceeded
import skills.controller.exceptions.SkillsValidator
import skills.controller.request.model.ActionPatchRequest
import skills.controller.request.model.GlobalBadgeRequest
import skills.controller.result.model.*
import skills.icons.CustomIconFacade
import skills.icons.UploadedIcon
import skills.profile.EnableCallStackProf
import skills.services.*
import skills.services.admin.ProjAdminService
import skills.services.adminGroup.AdminGroupService
import skills.storage.model.SkillDef
import skills.storage.model.SkillDefWithExtra
import skills.storage.model.auth.RoleName
import skills.storage.repos.SkillDefWithExtraRepo
import skills.utils.InputSanitizer
import skills.utils.TablePageUtil

import static org.springframework.data.domain.Sort.Direction.ASC
import static org.springframework.data.domain.Sort.Direction.DESC
import static skills.services.GlobalBadgesService.AvailableSkillsResult

@RestController
@RequestMapping("/admin/badges")
@Slf4j
@EnableCallStackProf
class GlobalBadgesController {

    @Autowired
    AccessSettingsStorageService accessSettingsStorageService

    @Autowired
    LevelDefinitionStorageService levelDefinitionStorageService

    @Autowired
    GlobalBadgesService globalBadgesService

    @Autowired
    GlobalBadgeRoleService globalBadgeRoleService

    @Autowired
    AdminUsersService adminUsersService

    @Autowired
    CustomIconFacade iconFacade

    @Autowired
    PublicPropsBasedValidator propsBasedValidator

    @Autowired
    ProjAdminService projAdminService

    @Autowired
    AdminGroupService adminGroupService

    @Autowired
    AttachmentService attachmentService

    @Autowired
    GlobalBadgeUserProgressExportResult globalBadgeUserProgressExportResult

    @Autowired
    SkillDefWithExtraRepo skillDefWithExtraRepo

    @RequestMapping(value = "/{badgeId}", method = [RequestMethod.POST, RequestMethod.PUT], produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    RequestResult saveBadge(@PathVariable("badgeId") String badgeId,
                            @RequestBody GlobalBadgeRequest badgeRequest) {
        SkillsValidator.isNotBlank(badgeId, "Badge Id")
        badgeRequest.badgeId = badgeRequest.badgeId ?: badgeId
        SkillsValidator.isNotBlank(badgeRequest?.name, "Badge Name")
        SkillsValidator.isTrue(badgeRequest.startDate == null && badgeRequest.endDate == null,
                "Start and end dates are not supported for global badges.", null, badgeId)

        IdFormatValidator.validate(badgeRequest.badgeId)

        propsBasedValidator.validateMaxStrLength(PublicProps.UiProp.maxIdLength, "Badge Id", badgeRequest.badgeId)
        propsBasedValidator.validateMinStrLength(PublicProps.UiProp.minIdLength, "Badge Id", badgeRequest.badgeId)

        propsBasedValidator.validateMaxStrLength(PublicProps.UiProp.maxBadgeNameLength, "Badge Name", badgeRequest.name)
        propsBasedValidator.validateMinStrLength(PublicProps.UiProp.minNameLength, "Badge Name", badgeRequest.name)
        propsBasedValidator.validateMaxStrLength(PublicProps.UiProp.descriptionMaxLength, "Badge Description", badgeRequest.description)

        badgeRequest.name = InputSanitizer.sanitize(badgeRequest.name)?.trim()
        badgeRequest.badgeId = InputSanitizer.sanitize(badgeRequest.badgeId)
        badgeRequest.description = InputSanitizer.sanitize(badgeRequest.description)
        badgeRequest.helpUrl = InputSanitizer.sanitizeUrl(badgeRequest.helpUrl)

        globalBadgesService.saveBadge(badgeId, badgeRequest)
        return new RequestResult(success: true)
    }

    @RequestMapping(value = "/{badgeId}/projects/{projectId}/skills/{skillId}", method = [RequestMethod.POST, RequestMethod.PUT], produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    RequestResult assignSkillToBadge(@PathVariable("badgeId") String badgeId,
                                     @PathVariable("projectId") String projectId,
                                     @PathVariable("skillId") String skillId) {
        SkillsValidator.isNotBlank(badgeId, "Badge Id")
        SkillsValidator.isNotBlank(projectId, "Project Id")
        SkillsValidator.isNotBlank(skillId, "Skill Id")

        globalBadgesService.addSkillToBadge(badgeId, projectId, skillId)
        return new RequestResult(success: true)
    }

    @RequestMapping(value = "/{badgeId}/projects/{projectId}/skills/{skillId}", method = RequestMethod.DELETE, produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    RequestResult removeSkillFromBadge(@PathVariable("badgeId") String badgeId,
                                       @PathVariable("projectId") String projectId,
                                       @PathVariable("skillId") String skillId) {
        SkillsValidator.isNotBlank(badgeId, "Badge Id", projectId)
        SkillsValidator.isNotBlank(projectId, "Project Id")
        SkillsValidator.isNotBlank(skillId, "Skill Id", projectId)

        globalBadgesService.removeSkillFromBadge(badgeId, projectId, skillId)
        return new RequestResult(success: true)
    }

    @RequestMapping(value = "/{badgeId}", method = RequestMethod.DELETE)
    void deleteGlobalBadge(@PathVariable("badgeId") String badgeId) {
        SkillsValidator.isNotBlank(badgeId, "Badge Id")

        globalBadgesService.deleteBadge(badgeId)
    }

    @RequestMapping(value = "/{badgeId}", method = RequestMethod.GET, produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    GlobalBadgeResult getBadge(@PathVariable("badgeId") String badgeId) {
        SkillsValidator.isNotBlank(badgeId, "Badge Id")

        return globalBadgesService.getBadge(badgeId)
    }

    @RequestMapping(value = "/{badgeId}", method = RequestMethod.PATCH, produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    void setBadgeDisplayOrder(@PathVariable("badgeId") String badgeId, @RequestBody ActionPatchRequest badgePatchRequest) {
        SkillsValidator.isNotBlank(badgeId, "Badge Id")
        SkillsValidator.isNotNull(badgePatchRequest.action, "Action must be provided")

        globalBadgesService.setBadgeDisplayOrder(badgeId, badgePatchRequest)
    }

    @RequestMapping(value = "/{badgeId}/skills", method = RequestMethod.GET, produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    List<SkillDefRes> getBadgeSkills(@PathVariable("badgeId") String badgeId) {
        SkillsValidator.isNotBlank(badgeId, "Badge Id")

        return globalBadgesService.getSkillsForBadge(badgeId)
    }

    @RequestMapping(value = "/{badgeId}/skills/available", method = RequestMethod.GET, produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    AvailableSkillsResult suggestBadgeSkills(@PathVariable("badgeId") String badgeId,
                                             @RequestParam String query) {
        SkillsValidator.isNotBlank(badgeId, "Badge Id")
        return globalBadgesService.getAvailableSkillsForGlobalBadge(badgeId, query)
    }

    @RequestMapping(value = "/{badgeId}/projects/available", method = RequestMethod.GET, produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    GlobalBadgesService.AvailableProjectResult getAllProjectsForBadgeId(@PathVariable("badgeId") String badgeId, @RequestParam String query) {
        return globalBadgesService.getAvailableProjectsForBadge(badgeId, query)
    }

    @RequestMapping(value = "/{badgeId}/projects/{projectId}/level/{level}", method = [RequestMethod.POST, RequestMethod.PUT], produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    RequestResult assignProjectLevelToBadge(@PathVariable("badgeId") String badgeId,
                                            @PathVariable("projectId") String projectId,
                                            @PathVariable("level") Integer level) {
        SkillsValidator.isNotBlank(badgeId, "Badge Id")
        SkillsValidator.isNotBlank(projectId, "Project Id")
        SkillsValidator.isNotNull(level, "Level")

        globalBadgesService.addProjectLevelToBadge(badgeId, projectId, level)
        return new RequestResult(success: true)
    }


    @RequestMapping(value = "/{badgeId}/projects/{projectId}/level/{level}", method = RequestMethod.DELETE, produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    RequestResult removeProjectLevelFromBadge(@PathVariable("badgeId") String badgeId,
                                              @PathVariable("projectId") String projectId,
                                              @PathVariable("level") Integer level) {
        SkillsValidator.isNotBlank(badgeId, "Badge Id", projectId)
        SkillsValidator.isNotBlank(projectId, "Project Id")
        SkillsValidator.isNotNull(level, "Level")

        globalBadgesService.removeProjectLevelFromBadge(badgeId, projectId, level)
        return new RequestResult(success: true)
    }

    @RequestMapping(value = "/{badgeId}/icons/customIcons", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    List<CustomIconResult> getGlobalCustomIcons(@PathVariable("badgeId") String badgeId) {
        return iconFacade.getGlobalBadgeCustomIcons(badgeId)
    }

    @RequestMapping(value = "/{badgeId}/icons/upload", method = [RequestMethod.PUT, RequestMethod.POST], produces = "application/json")
    @ResponseBody
    UploadedIcon addGlobalCustomIcon(@PathVariable("badgeId") String badgeId,
                                     @RequestParam("customIcon") MultipartFile icon) {
        String iconFilename = icon.originalFilename
        byte[] file = icon.bytes
        icon.contentType

        if (!icon.contentType?.toLowerCase()?.startsWith("image/")) {
            throw new InvalidContentTypeException("content-type [${icon.contentType}] is unacceptable, only image/ content-types are allowed")
        }

        if (file.length > CustomIconAdminController.maxIconFileSize) {
            throw new MaxIconSizeExceeded("[${file.length}] exceeds the maximum icon size of [${FileUtils.byteCountToDisplaySize(CustomIconAdminController.maxIconFileSize)}]")
        }

        UploadedIcon result = iconFacade.saveIcon(null, iconFilename, icon.contentType, file, badgeId)

        return result
    }

    @RequestMapping(value = "/{badgeId}/icons/{filename}", method = RequestMethod.DELETE)
    ResponseEntity<Boolean> deleteGlobalIcon(@PathVariable("badgeId") String badgeId,
                                             @PathVariable("filename") String filename) {
        iconFacade.deleteGlobalBadgeIcon(badgeId, filename)
        return ResponseEntity.ok(true)
    }

    @RequestMapping(value="/{badgeId}/projects/{projectId}/level/{currentLevel}/{newLevel}", method = [RequestMethod.POST, RequestMethod.PUT], produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Boolean> editProjectLevelForBadge(@PathVariable("badgeId") String badgeId,
                                                        @PathVariable("projectId") String projectId,
                                                        @PathVariable("currentLevel") Integer currentLevel,
                                                        @PathVariable("newLevel") Integer newLevel) {
        globalBadgesService.changeProjectLevelOnBadge(badgeId, projectId, currentLevel, newLevel)
        //this would need to trigger identification of users who meet new criteria if the level is lower
        return ResponseEntity.ok(true)
    }

    @RequestMapping(value = "/{badgeId}/users/{userKey}/roles/{roleName}", method = [RequestMethod.PUT, RequestMethod.POST], produces = MediaType.APPLICATION_JSON_VALUE)
    RequestResult addGlobalBadgeRole(@PathVariable("badgeId") String badgeId,
                              @PathVariable("userKey") String userKey,
                              @PathVariable("roleName") RoleName roleName) {
        SkillsValidator.isNotBlank(badgeId, "Global Badge Id")
        SkillsValidator.isNotNull(userKey, "userKey")
        SkillsValidator.isNotNull(roleName, "roleName")

        globalBadgeRoleService.addGlobalBadgeAdminRole(userKey, badgeId, roleName)
        return RequestResult.success()
    }

    @RequestMapping(value = "/{badgeId}/userRoles", method = RequestMethod.GET)
    TableResult getGlobalBadgeUserRoles(@PathVariable("badgeId") String badgeId) {
        SkillsValidator.isNotBlank(badgeId, "Global Badge Id")
        List<UserRoleRes> result = globalBadgeRoleService.getGlobalBadgeAdminUserRoles(badgeId)
        return new TableResult(data: result, count: result?.size(), totalCount: result?.size())
    }

    @RequestMapping(value = "/{badgeId}/users/{userKey}/roles/{roleName}", method = RequestMethod.DELETE, produces = MediaType.APPLICATION_JSON_VALUE)
    RequestResult deleteGlobalBadgeRole(@PathVariable("badgeId") String badgeId,
                                 @PathVariable("userKey") String userKey,
                                 @PathVariable("roleName") RoleName roleName) {
        SkillsValidator.isNotBlank(badgeId, "Global Badge Id")
        SkillsValidator.isNotNull(userKey, "userKey")
        SkillsValidator.isNotNull(roleName, "roleName")

        globalBadgeRoleService.deleteGlobalBadgeAdminRole(userKey, badgeId, roleName)
        return RequestResult.success()
    }

    @RequestMapping(value = "/{badgeId}/adminGroups", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    List<AdminGroupDefResult> getAdminGroupsForGlobalBadge(@PathVariable("badgeId") String badgeId) {
        SkillsValidator.isNotBlank(badgeId, "Global Badge Id")
        return adminGroupService.getAdminGroupsForGlobalBadge(badgeId)
    }

    @RequestMapping(value = "/{badgeId}/validateEnablingCommunity", method = RequestMethod.GET, produces = "application/json")
    EnableUserCommunityValidationRes validateAdminGroupForEnablingCommunity(@PathVariable("badgeId") String badgeId) {
        SkillsValidator.isNotBlank(badgeId, "badgeId")
        return globalBadgesService.validateGlobalBadgeForEnablingCommunity(badgeId)
    }

    @RequestMapping(value = "/{badgeId}/upload", method = [RequestMethod.PUT, RequestMethod.POST], produces = "application/json")
    @ResponseBody
    UploadAttachmentResult uploadFileGlobalBAdge(@RequestParam("file") MultipartFile file,
                                            @PathVariable("badgeId") String badgeId) {
        return attachmentService.saveAttachment(file, null, null, badgeId);
    }


    @GetMapping(value = "/{badgeId}/users", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    TableResult getGlobalBadgeUsers(@PathVariable("badgeId") String badgeId,
                                    @RequestParam String query,
                                    @RequestParam int limit,
                                    @RequestParam int page,
                                    @RequestParam String orderBy,
                                    @RequestParam(required = false, defaultValue = "") String userTagFilter,
                                    @RequestParam Boolean ascending) {
        SkillsValidator.isNotBlank(badgeId, "Badge Id", badgeId)
        PageRequest pageRequest = TablePageUtil.createPagingRequestWithValidation(badgeId, limit, page, orderBy, ascending)

        return adminUsersService.loadUsersPageForSkillsAcrossProjects(badgeId, query, userTagFilter, pageRequest)
    }

    @GetMapping(value = "/{badgeId}/users/export/excel")
    @ResponseBody
    ModelAndView exportGlobalBadgeUsers(@PathVariable("badgeId") String badgeId,
                                        @RequestParam String query,
                                        @RequestParam String orderBy,
                                        @RequestParam(required = false, defaultValue = "") String userTagFilter,
                                        @RequestParam Boolean ascending) {
        SkillsValidator.isNotBlank(badgeId, "Badge Id", badgeId)
        PageRequest pageRequest = PageRequest.of(0, Integer.MAX_VALUE, ascending ? ASC : DESC, orderBy)
        ModelAndView mav = new ModelAndView(globalBadgeUserProgressExportResult);

        Long badgeRefId = skillDefWithExtraRepo.findIdByProjectIdIsNullAndSkillIdIgnoreCaseAndType(badgeId, SkillDef.ContainerType.GlobalBadge)

        mav.addObject(GlobalBadgeUserProgressExportResult.BADGE_ID, badgeId)
        mav.addObject(GlobalBadgeUserProgressExportResult.ID, badgeRefId)
        mav.addObject(GlobalBadgeUserProgressExportResult.QUERY, query)
        mav.addObject(GlobalBadgeUserProgressExportResult.USER_TAG_FILTER, userTagFilter)
        mav.addObject(GlobalBadgeUserProgressExportResult.PAGE_REQUEST, pageRequest)
        return mav;

    }

}
