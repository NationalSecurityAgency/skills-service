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
package skills.controller;

import callStack.profiler.Profile;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.joda.time.format.DateTimeFormatter;
import org.joda.time.format.ISODateTimeFormat;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import skills.controller.result.model.ProjectProgressInitializationResult;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import skills.PublicProps;
import skills.auth.UserInfo;
import skills.auth.UserInfoService;
import skills.auth.aop.AdminOrApproverGetRequestUsersOnlyWhenUserIdSupplied;
import skills.auth.inviteOnly.InviteOnlyAccessDeniedException;
import skills.controller.exceptions.AttachmentValidator;
import skills.controller.exceptions.SkillException;
import skills.controller.exceptions.SkillsValidator;
import skills.controller.request.model.PageVisitRequest;
import skills.controller.request.model.SkillEventRequest;
import skills.controller.request.model.SkillsClientVersionRequest;
import skills.controller.result.model.ModifiedDescription;
import skills.controller.result.model.RequestResult;
import skills.controller.result.model.SkillTagRes;
import skills.controller.result.model.SkillsGraphRes;
import skills.controller.result.model.UploadAttachmentResult;
import skills.controller.result.model.ValidationResult;
import skills.dbupgrade.DBUpgradeSafe;
import skills.icons.CustomIconFacade;
import skills.services.*;
import skills.services.admin.InviteOnlyProjectService;
import skills.services.admin.SkillTagService;
import skills.services.admin.SkillsDepsService;
import skills.services.events.AddSkillHelper;
import skills.services.events.SkillEventResult;
import skills.services.events.SkillEventsService;
import skills.services.events.SkillEventsTransactionalService;
import skills.skillLoading.RankingLoader;
import skills.skillLoading.SkillLearningPathLoader;
import skills.skillLoading.SharedSkillAccessService;
import skills.skillLoading.SkillsLoader;
import skills.skillLoading.SkillsService;
import skills.skillLoading.model.*;
import skills.storage.model.Attachment;
import skills.storage.model.SkillDefMin;
import skills.storage.model.SkillTag;
import skills.storage.repos.SkillDefRepo;
import skills.utils.MetricsLogger;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api")
@AdminOrApproverGetRequestUsersOnlyWhenUserIdSupplied
@skills.profile.EnableCallStackProf
class UserSkillsController {
    private Logger log = LoggerFactory.getLogger(UserSkillsController.class);

    static final DateTimeFormatter DTF = ISODateTimeFormat.dateTimeNoMillis().withLocale(Locale.ENGLISH).withZoneUTC();

    @Autowired
    private SkillEventsService skillsManagementFacade;

    @Autowired
    private SkillsLoader skillsLoader;

    @Autowired
    private SkillLearningPathLoader skillLearningPathLoader;

    @Autowired
    private SharedSkillAccessService sharedSkillAccessService;

    @Autowired
    private SkillsService skillsService;

    @Autowired
    private UserInfoService userInfoService;

    @Autowired
    private ProjectParticipationService projectParticipationService;

    @PostMapping(value = "/projects/{projectId}/progress/initialize",
            consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ProjectProgressInitializationResult> initializeProgress(
            @PathVariable("projectId") String projectId, HttpServletRequest request,
            @RequestBody Map<String, Object> body) {
        SkillsValidator.isTrue(
                request.getParameter("userId") == null,
                "userId must not be supplied; initialization uses the authenticated learner.",
                projectId);
        SkillsValidator.isTrue(
                request.getParameter("idType") == null,
                "idType must not be supplied; initialization uses the authenticated learner.",
                projectId);
        SkillsValidator.isTrue(
                body.isEmpty(),
                "Progress initialization does not accept request body fields.",
                projectId);
        ProjectProgressInitializationResult result = projectParticipationService.initialize(
                projectId, userInfoService.getUserName(null));
        return ResponseEntity.ok(result);
    }

    @Autowired
    private CustomIconFacade customIconFacade;

    @Autowired
    private RankingLoader rankingLoader;

    @Autowired
    private PublicProps publicProps;

    @Autowired
    SelfReportingService selfReportingService;

    @Value("${skills.config.ui.pointHistoryInDays:3650}")
    Integer maxDaysBack;

    @Autowired
    AddSkillHelper addSkillHelper;

    @Autowired
    SkillEventsTransactionalService skillEventsTransactionalService;

    @Autowired
    CustomValidator customValidator;

    @Autowired
    SkillsDepsService skillsDepsService;

    @Autowired
    GlobalBadgesService globalBadgesService;

    @Autowired
    MetricsLogger metricsLogger;

    @Autowired
    VersionService versionService;

    @Autowired
    AttachmentService attachmentService;

    @Autowired
    VideoStreamService videoStreamService;

    @Autowired
    InviteOnlyProjectService inviteOnlyProjectService;

    @Autowired
    AccessSettingsStorageService accessSettingsStorageService;

    @Autowired
    VideoCaptionsService videoCaptionsService;

    @Autowired
    GlobalBadgesService globalBadgeService;

    @Autowired
    SkillTagService skillTagService;

    @Value("${skills.config.allowedVideoUploadMimeTypes}")
    List<MediaType> allowedVideoUploadMimeTypes;

    private int getProvidedVersionOrReturnDefault(Integer versionParam) {
        if (versionParam != null) {
            return versionParam;
        }

        return publicProps.getInt(PublicProps.UiProp.maxSkillVersion);
    }

    @DBUpgradeSafe
    @RequestMapping(value = "/projects/{projectId}/skillsClientVersion", method = {RequestMethod.PUT, RequestMethod.POST}, produces = "application/json")
    @ResponseBody
    RequestResult setSkillsClientVersion(@PathVariable(name = "projectId") String projectId,
                                         @RequestBody SkillsClientVersionRequest skillsClientVersion,
                                         @RequestHeader(value = "User-Agent") String userAgent,
                                         @RequestHeader(value = "X-FORWARDED-FOR", required = false) String remoteAddr,
                                         HttpServletRequest request) {
        String remoteIp = StringUtils.isNotBlank(remoteAddr) ? remoteAddr : request.getRemoteAddr();
        log.info("SkillsClient ["+skillsClientVersion.getSkillsClientVersion()+"], " +
                "projectId ["+projectId+"], " +
                "User-Agent ["+userAgent+"], " +
                "remoteIp ["+remoteIp+"]");

        versionService.compareClientVersions(skillsClientVersion.getSkillsClientVersion(), projectId);

        return RequestResult.success();
    }

    @RequestMapping(value = "/projects/{projectId}/level", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    public Integer getUserLevel(@PathVariable(name = "projectId") String projectId,
                                @RequestParam(name = "userId", required = false) String userIdParam) {
        String userId = userInfoService.getUserName(userIdParam);
        return skillsLoader.getUserLevel(projectId, userId);
    }

    @RequestMapping(value = "/projects/{projectId}/navigableItems", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    @Profile
    public List<SkillDefRepo.ProjNavItemWithAchievements> navigableItems(HttpServletRequest request,
                                                                                               @PathVariable("projectId") String projectId,
                                                                                               @RequestParam(name = "userId", required = false) String userIdParam,
                                                                                               @RequestParam(name = "idType", required = false) String idType) {
        String userId = userInfoService.getUserName(userIdParam, true, idType);
        return skillsService.navigableItems(projectId, userId);
    }

    @RequestMapping(value = "/projects/{projectId}/summary", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    @Profile
    public OverallSkillSummary getSkillsSummary(HttpServletRequest request,
                                                @PathVariable("projectId") String projectId,
                                                @RequestParam(name = "userId", required = false) String userIdParam,
                                                @RequestParam(name = "version", required = false) Integer version,
                                                @RequestParam(name = "idType", required = false) String idType) {
        String userId = userInfoService.getUserName(userIdParam, true, idType);

        log.debug("userId is {} and userIdParam is {}", userId, userIdParam);
        return skillsLoader.loadOverallSummary(projectId, userId, getProvidedVersionOrReturnDefault(version));
    }

    private boolean isRequestFromDashboard(HttpServletRequest request) throws UnknownHostException{
            InetAddress requestorIp = InetAddress.getByName(request.getRemoteAddr());
            log.debug("remote port: [{}], local port: [{}]", request.getRemotePort(), request.getLocalPort());
            return (requestorIp.isAnyLocalAddress() || requestorIp.isLoopbackAddress())
                    && (request.getRemotePort() == request.getLocalPort());
    }

    @RequestMapping(value = "/projects/{projectId}/subjects/{subjectId}/summary", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    public SkillSubjectSummary getSubjectSummary(@PathVariable("projectId") String projectId,
                                                 @PathVariable("subjectId") String subjectId,
                                                 @RequestParam(name = "userId", required = false) String userIdParam,
                                                 @RequestParam(name = "version", required = false) Integer version,
                                                 @RequestParam(name = "idType", required = false) String idType,
                                                 @RequestParam(name = "includeSkills", required = false, defaultValue = "true") String includeSkills) {
        String userId = userInfoService.getUserName(userIdParam, true, idType);
        return skillsLoader.loadSubject(projectId, userId, subjectId, getProvidedVersionOrReturnDefault(version), Boolean.valueOf(includeSkills));
    }

    @RequestMapping(value = "/projects/{projectId}/subjects/{subjectId}/descriptions", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    public List<SkillDescription> getSubjectSkillsDescriptions(@PathVariable("projectId") String projectId,
                                                               @PathVariable("subjectId") String subjectId,
                                                               @RequestParam(name = "userId", required = false) String userIdParam,
                                                               @RequestParam(name = "version", required = false) Integer version,
                                                               @RequestParam(name = "idType", required = false) String idType) {
        String userId = userInfoService.getUserName(userIdParam, true, idType);
        return skillsLoader.loadSubjectDescriptions(projectId, subjectId, userId, getProvidedVersionOrReturnDefault(version));
    }

    @RequestMapping(value = "/projects/{projectId}/groups/{groupId}/summary", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    public SkillsGroupSummary getSkillsGroupSummary(@PathVariable("projectId") String projectId,
                                                     @PathVariable("groupId") String groupId,
                                                     @RequestParam(name = "userId", required = false) String userIdParam,
                                                     @RequestParam(name = "version", required = false) Integer version,
                                                     @RequestParam(name = "idType", required = false) String idType) {
        String userId = userInfoService.getUserName(userIdParam, true, idType);
        return skillsLoader.loadSkillsGroupSummary(projectId, groupId, userId, getProvidedVersionOrReturnDefault(version));
    }

    @RequestMapping(value = "/projects/{projectId}/tags/{tagId}/summary", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    public SkillTagSummary getSkillTagSummary(@PathVariable("projectId") String projectId,
                                               @PathVariable("tagId") String tagId,
                                               @RequestParam(name = "userId", required = false) String userIdParam,
                                               @RequestParam(name = "version", required = false) Integer version,
                                               @RequestParam(name = "idType", required = false) String idType) {
        String userId = userInfoService.getUserName(userIdParam, true, idType);
        return skillsLoader.loadSkillTagSummary(projectId, tagId, userId, getProvidedVersionOrReturnDefault(version));
    }

    @RequestMapping(value = "/projects/{projectId}/groups/{groupId}/descriptions", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    public List<SkillDescription> getGroupSkillsDescriptions(@PathVariable("projectId") String projectId,
                                                               @PathVariable("groupId") String groupId,
                                                               @RequestParam(name = "userId", required = false) String userIdParam,
                                                               @RequestParam(name = "version", required = false) Integer version,
                                                               @RequestParam(name = "idType", required = false) String idType) {
        String userId = userInfoService.getUserName(userIdParam, true, idType);
        return skillsLoader.loadGroupDescriptions(projectId, groupId, userId, getProvidedVersionOrReturnDefault(version));
    }

    /**
     * Note: skill version is not applicable to a single skill;
     * there is no reason exclude dependency skills as the system will not allow to dependent skills with later version
     */
    @RequestMapping(value = "/projects/{projectId}/skills/{skillId}/summary", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    public SkillSummary getSkillSummary(@PathVariable("projectId") String projectId,
                                        @PathVariable("skillId") String skillId,
                                        @RequestParam(name = "userId", required = false) String userIdParam,
                                        @RequestParam(name = "idType", required = false) String idType) {
        String userId = userInfoService.getUserName(userIdParam, true, idType);
        return skillsLoader.loadSkillSummary(projectId, userId, null, skillId, null);
    }

    /**
     * Note: skill version is not applicable to a single skill;
     * there is no reason exclude dependency skills as the system will not allow to dependent skills with later version
     */
    @RequestMapping(value = "/projects/{projectId}/subjects/{subjectId}/skills/{skillId}/summary", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    public SkillSummary getSkillSummary(@PathVariable("projectId") String projectId,
                                        @PathVariable("subjectId") String subjectId,
                                        @PathVariable("skillId") String skillId,
                                        @RequestParam(name = "userId", required = false) String userIdParam,
                                        @RequestParam(name = "idType", required = false) String idType) {
        String userId = userInfoService.getUserName(userIdParam, true, idType);
        return skillsLoader.loadSkillSummary(projectId, userId, null, skillId, subjectId);
    }

    @RequestMapping(value = "/projects/{projectId}/skills/{skillId}/description", method = RequestMethod.GET)
    @ResponseBody
    public Map<String, String> getSkillDescription(@PathVariable("projectId") String projectId,
                                                   @PathVariable("skillId") String skillId) {
        return skillsLoader.loadGroupDescription(projectId, skillId);
    }

    /**
     * Note: skill version is not applicable to a single skill;
     * there is no reason exclude dependency skills as the system will not allow to dependent skills with later version
     */
    @RequestMapping(value = "/projects/{projectId}/projects/{crossProjectId}/skills/{skillId}/summary", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    public SkillSummary getCrossProjectSkillSummary(@PathVariable("projectId") String projectId,
                                                    @PathVariable("crossProjectId") String crossProjectId,
                                                    @PathVariable("skillId") String skillId,
                                                    @RequestParam(name = "userId", required = false) String userIdParam,
                                                    @RequestParam(name = "idType", required = false) String idType) {
        String userId = userInfoService.getUserName(userIdParam, true, idType);
        return skillLearningPathLoader.loadSharedSkillSummary(projectId, userId, crossProjectId, skillId, null);
    }

    /**
     * Note: skill version is not applicable to a single skill;
     * there is no reason exclude dependency skills as the system will not allow to dependent skills with later version
     */
    @RequestMapping(value = "/projects/{projectId}/projects/{crossProjectId}/subjects/{subjectId}/skills/{skillId}/summary", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    public SkillSummary getCrossProjectSkillSummary(@PathVariable("projectId") String projectId,
                                                    @PathVariable("subjectId") String subjectId,
                                                    @PathVariable("crossProjectId") String crossProjectId,
                                                    @PathVariable("skillId") String skillId,
                                                    @RequestParam(name = "userId", required = false) String userIdParam,
                                                    @RequestParam(name = "idType", required = false) String idType) {
        String userId = userInfoService.getUserName(userIdParam, true, idType);
        return skillLearningPathLoader.loadSharedSkillSummary(projectId, userId, crossProjectId, skillId, subjectId);
    }

    @RequestMapping(value = "/projects/{projectId}/badges/summary", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    public List<SkillBadgeSummary> getAllBadgesSummary(@PathVariable("projectId") String projectId,
                                                       @RequestParam(name = "userId", required = false) String userIdParam,
                                                       @RequestParam(name = "version", required = false) Integer version,
                                                       @RequestParam(name = "idType", required = false) String idType) {
        String userId = userInfoService.getUserName(userIdParam, true, idType);
        List<SkillBadgeSummary> badgeSummaries = skillsLoader.loadBadgeSummaries(projectId, userId, getProvidedVersionOrReturnDefault(version));

        // add any global badges as well
        badgeSummaries.addAll(skillsLoader.loadGlobalBadgeSummaries(userId, projectId, getProvidedVersionOrReturnDefault(version)));
        return badgeSummaries;
    }


    @RequestMapping(value = "/projects/{projectId}/tags/summary", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    public List<SkillTagSummary> getAllTagsSummary(@PathVariable("projectId") String projectId,
                                                       @RequestParam(name = "userId", required = false) String userIdParam,
                                                       @RequestParam(name = "version", required = false) Integer version,
                                                       @RequestParam(name = "idType", required = false) String idType) {
        String userId = userInfoService.getUserName(userIdParam, true, idType);
        return skillsLoader.loadTagSummaries(projectId, userId, getProvidedVersionOrReturnDefault(version));
    }

    @RequestMapping(value = "/projects/{projectId}/badges/{badgeId}/descriptions", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    public List<SkillDescription> getBadgeSkillsDescriptions(@PathVariable("projectId") String projectId,
                                                             @PathVariable("badgeId") String badgeId,
                                                             @RequestParam(name = "version", required = false) Integer version,
                                                             @RequestParam(name = "userId", required = false) String userIdParam,
                                                             @RequestParam(name = "global", required = false) Boolean isGlobal) {
        String userId = userInfoService.getUserName(userIdParam, true);
        if (isGlobal != null && isGlobal) {
            globalBadgeService.validateProjectParticipatesInGlobalBadge(projectId, badgeId);
            return skillsLoader.loadGlobalBadgeDescriptions(badgeId, userId, getProvidedVersionOrReturnDefault(version));
        } else {
            return skillsLoader.loadBadgeDescriptions(projectId, badgeId, userId, getProvidedVersionOrReturnDefault(version));
        }
    }

    @RequestMapping(value = "/projects/{projectId}/tags/{tagId}/descriptions", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    public List<SkillDescription> getSkillTagSkillsDescriptions(@PathVariable("projectId") String projectId,
                                                                @PathVariable("tagId") String tagId,
                                                                @RequestParam(name = "version", required = false) Integer version,
                                                                @RequestParam(name = "userId", required = false) String userIdParam) {
        String userId = userInfoService.getUserName(userIdParam, true);
        return skillsLoader.loadSkillTagDescriptions(projectId, tagId, userId, getProvidedVersionOrReturnDefault(version));
    }


    @RequestMapping(value = "/projects/{projectId}/badges/{badgeId}/summary", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    public SkillBadgeSummary getBadgeSummary(@PathVariable("projectId") String projectId,
                                             @PathVariable("badgeId") String badgeId,
                                             @RequestParam(name = "userId", required = false) String userIdParam,
                                             @RequestParam(name = "version", required = false) Integer version,
                                             @RequestParam(name = "global", required = false) Boolean isGlobal,
                                             @RequestParam(name = "idType", required = false) String idType,
                                             @RequestParam(name = "includeSkills", required = false, defaultValue = "true") String includeSkills) {
        String userId = userInfoService.getUserName(userIdParam, true, idType);
        if (isGlobal != null && isGlobal) {
            globalBadgeService.validateProjectParticipatesInGlobalBadge(projectId, badgeId);
            return skillsLoader.loadGlobalBadge(userId, projectId, badgeId, getProvidedVersionOrReturnDefault(version), Boolean.valueOf(includeSkills));
        } else {
            return skillsLoader.loadBadge(projectId, userId, badgeId, getProvidedVersionOrReturnDefault(version), Boolean.valueOf(includeSkills));
        }
    }

    @RequestMapping(value = "/projects/{projectId}/pointHistory", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    public UserPointHistorySummary getProjectsPointHistory(@PathVariable("projectId") String projectId,
                                                           @RequestParam(name = "userId", required = false) String userIdParam,
                                                           @RequestParam(name = "version", required = false) Integer version,
                                                           @RequestParam(name = "idType", required = false) String idType,
                                                           @RequestParam(name = "minNumOfDaysBeforeReturningHistory", required = false, defaultValue = "2") Integer minNumOfDaysBeforeReturningHistory
                                                           ) {
        String userId = userInfoService.getUserName(userIdParam, true, idType);
        return skillsLoader.loadPointHistorySummary(projectId, userId, maxDaysBack, null, getProvidedVersionOrReturnDefault(version), minNumOfDaysBeforeReturningHistory);
    }

    @RequestMapping(value = "/projects/{projectId}/subjects/{subjectId}/pointHistory", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    public UserPointHistorySummary getSubjectsPointHistory(@PathVariable("projectId") String projectId,
                                                           @PathVariable("subjectId") String subjectId,
                                                           @RequestParam(name = "userId", required = false) String userIdParam,
                                                           @RequestParam(name = "version", required = false) Integer version,
                                                           @RequestParam(name = "idType", required = false) String idType,
                                                           @RequestParam(name = "minNumOfDaysBeforeReturningHistory", required = false, defaultValue = "2") Integer minNumOfDaysBeforeReturningHistory) {
        String userId = userInfoService.getUserName(userIdParam, true, idType);
        return skillsLoader.loadPointHistorySummary(projectId, userId, maxDaysBack, subjectId, getProvidedVersionOrReturnDefault(version), minNumOfDaysBeforeReturningHistory);
    }

    @RequestMapping(value = "/projects/{projectId}/skills/{skillId}/dependencies", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    public SkillDependencyInfo loadSkillDependencyInfo(@PathVariable("projectId") String projectId,
                                                       @PathVariable("skillId") String skillId,
                                                       @RequestParam(name = "userId", required = false) String userIdParam,
                                                       @RequestParam(name = "idType", required = false) String idType) {
        String userId = userInfoService.getUserName(userIdParam, true, idType);
        SkillDependencyInfo result = skillsLoader.loadSkillDependencyInfo(projectId, userId, skillId);
        result.setDependencies(skillsDepsService.filterAccessibleDependencies(projectId, skillId, result.getDependencies(), userId));
        return result;
    }

    @RequestMapping(value = "/projects/{projectId}/dependency/graph", method = RequestMethod.GET, produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    SkillsGraphRes getDependencyGraphForProject(@PathVariable("projectId") String projectId,
                                                 @RequestParam(name = "userId", required = false) String userIdParam,
                                                 @RequestParam(name = "version", required = false) Integer version,
                                                 @RequestParam(name = "idType", required = false) String idType) {
        SkillsValidator.isNotBlank(projectId, "Project Id");
        String userId = userInfoService.getUserName(userIdParam, true, idType);

        return skillsDepsService.getUserDependentSkillsGraph(projectId, userId, getProvidedVersionOrReturnDefault(version));
    }

    @GetMapping(value = "/projects/{projectId}/skills/{skillId}/learningPath", produces = MediaType.APPLICATION_JSON_VALUE)
    public SkillDependencyInfo loadSkillLearningPath(@PathVariable("projectId") String projectId,
                                                     @PathVariable("skillId") String skillId,
                                                     @RequestParam(name = "userId", required = false) String userIdParam,
                                                     @RequestParam(name = "idType", required = false) String idType,
                                                     @RequestParam(name = "version", required = false) Integer version,
                                                     @RequestParam(name = "crossProjectId", required = false) String crossProjectId,
                                                     @RequestParam(name = "includeBadgeSkills", defaultValue = "true") boolean includeBadgeSkills) {
        SkillsValidator.isNotBlank(projectId, "Project Id");
        SkillsValidator.isNotBlank(skillId, "Skill Id");
        String userId = userInfoService.getUserName(userIdParam, true, idType);
        return skillLearningPathLoader.load(projectId, userId, skillId, getProvidedVersionOrReturnDefault(version), crossProjectId, includeBadgeSkills);
    }

    @RequestMapping(value = "/projects/{projectId}/skills/{skillId}", method = {RequestMethod.PUT, RequestMethod.POST}, produces = "application/json")
    @ResponseBody
    @Profile
    public SkillEventResult addSkill(@PathVariable("projectId") String projectId,
                                     @PathVariable("skillId") String skillId,
                                     @RequestBody(required = false) SkillEventRequest skillEventRequest) {
        return addSkillHelper.addSkill(projectId, skillId, skillEventRequest);
    }

    @RequestMapping(value = "/projects/{projectId}/crossProject/{crossProjectId}/skills/{skillId}", method = {RequestMethod.PUT, RequestMethod.POST}, produces = "application/json")
    @ResponseBody
    @Profile
    public SkillEventResult addCrossProjectSkill(@PathVariable("projectId") String projectId,
                                     @PathVariable("crossProjectId") String crossProjectId,
                                     @PathVariable("skillId") String skillId,
                                      @RequestBody(required = false) SkillEventRequest skillEventRequest) {
        validateCrossProjectSkillLink(projectId, crossProjectId, skillId);
        return addSkillHelper.addSkill(projectId, crossProjectId, skillId, skillEventRequest);
    }

    @PostMapping(value = {"/projects/{projectId}/skills/{skillId}/validation/description",
            "/projects/{projectId}/crossProject/{crossProjectId}/skills/{skillId}/validation/description"},
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ValidationResult validateApprovalJustification(@PathVariable("projectId") String projectId,
                                                          @PathVariable(value = "crossProjectId", required = false) String crossProjectId,
                                                          @PathVariable("skillId") String skillId,
                                                          @RequestBody Map<String, String> body) {
        String reportingProjectId = getApprovalReportingProjectId(projectId, crossProjectId, skillId);
        String value = body.get("value");
        int maxLength = publicProps.getInt(PublicProps.UiProp.maxSelfReportMessageLength);
        validateApprovalJustificationLength(value, maxLength, projectId, skillId);
        CustomValidationResult result = selfReportingService.validateJustification(reportingProjectId, value);
        ValidationResult response = new ValidationResult();
        response.setValid(result.isValid());
        response.setMsg(result.getMsg());
        response.setValidationFailedDetails(result.getValidationFailedDetails());
        return response;
    }

    @PostMapping(value = {"/projects/{projectId}/skills/{skillId}/validation/addPrefixToInvalidParagraphs",
            "/projects/{projectId}/crossProject/{crossProjectId}/skills/{skillId}/validation/addPrefixToInvalidParagraphs"},
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ModifiedDescription addPrefixToApprovalJustification(@PathVariable("projectId") String projectId,
                                                               @PathVariable(value = "crossProjectId", required = false) String crossProjectId,
                                                               @PathVariable("skillId") String skillId,
                                                               @RequestBody Map<String, String> body) {
        String reportingProjectId = getApprovalReportingProjectId(projectId, crossProjectId, skillId);
        String value = body.get("value");
        int maxLength = publicProps.getInt(PublicProps.UiProp.maxSelfReportMessageLength);
        validateApprovalJustificationLength(value, maxLength, projectId, skillId);
        String prefix = body.get("prefix");
        int maxPrefixLength = 64;
        SkillsValidator.isTrue(StringUtils.length(prefix) <= maxPrefixLength,
                "Prefix must not exceed " + maxPrefixLength + " characters.", projectId, skillId);
        SkillsValidator.isNotBlank(prefix, "prefix", projectId, skillId);
        return customValidator.addPrefixToInvalidParagraphs(value, prefix, reportingProjectId, false, null, null, maxLength);
    }

    private void validateApprovalJustificationLength(String value, int maxLength, String projectId, String skillId) {
        SkillsValidator.isTrue(StringUtils.length(value) <= maxLength,
                "Approval justification must not exceed " + maxLength + " characters.", projectId, skillId);
    }

    private String getApprovalReportingProjectId(String projectId, String crossProjectId, String skillId) {
        if (crossProjectId != null) {
            validateCrossProjectSkillLink(projectId, crossProjectId, skillId);
        }
        String skillProjectId = crossProjectId != null ? crossProjectId : projectId;
        return skillEventsTransactionalService.getApprovalReportingProjectId(userInfoService.getCurrentUserId(), skillProjectId, skillId);
    }

    private void validateCrossProjectSkillLink(String projectId, String crossProjectId, String skillId) {
        boolean partOfLP = skillsDepsService.checkIfSkillInAnotherProjectPartOfLearningPath(projectId, crossProjectId, skillId);
        if (!partOfLP) {
            UserInfo caller = userInfoService.getCurrentUser();
            boolean partOfGB = caller != null && caller.isProjectSecretToken()
                    ? sharedSkillAccessService.hasAccessibleGlobalBadgeRequirement(projectId, caller.getUsername(), crossProjectId, skillId)
                    : globalBadgesService.checkIfSkillBelongsToBadgeThatThisProjectIsPartOf(projectId, crossProjectId, skillId);
            SkillsValidator.isTrue(partOfGB, "The provided crossProjectId and skillId must be associated with this project either through a Learning Path chain or via a Global Badge");
        }
    }

    @RequestMapping(value = "/projects/{projectId}/rank", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    public SkillsRanking getRanking(@PathVariable("projectId") String projectId,
                                    @RequestParam(name = "userId", required = false) String userIdParam,
                                    @RequestParam(name = "idType", required = false) String idType) {
        String userId = userInfoService.getUserName(userIdParam, true, idType);
        return rankingLoader.getUserSkillsRanking(projectId, userId);
    }

    @RequestMapping(value = "/projects/{projectId}/subjects/{subjectId}/rank", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    public SkillsRanking getRankingBySubject(@PathVariable("projectId") String projectId,
                                             @PathVariable("subjectId") String subjectId,
                                             @RequestParam(name = "userId", required = false) String userIdParam,
                                             @RequestParam(name = "idType", required = false) String idType) {
        String userId = userInfoService.getUserName(userIdParam, true, idType);
        return rankingLoader.getUserSkillsRanking(projectId, userId, subjectId);
    }

    @RequestMapping(value = "/projects/{projectId}/rankDistribution/usersPerLevel", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    public List<UsersPerLevel> getUsersPerLevel(@PathVariable("projectId") String projectId) {
        return rankingLoader.getUserCountsPerLevel(projectId);
    }

    @RequestMapping(value = "/projects/{projectId}/subjects/{subjectId}/rankDistribution/usersPerLevel", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    public List<UsersPerLevel> getUsersPerLevelForSubject(@PathVariable("projectId") String projectId, @PathVariable("subjectId") String subjectId) {
        return rankingLoader.getUserCountsPerLevel(projectId, false, subjectId);
    }


    @RequestMapping(value = "/projects/{projectId}/rankDistribution", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    public SkillsRankingDistribution getRankingDistribution(@PathVariable("projectId") String projectId,
                                                            @RequestParam(name = "userId", required = false) String userIdParam,
                                                            @RequestParam(name = "idType", required = false) String idType) {
        String userId = userInfoService.getUserName(userIdParam, true, idType);
        return rankingLoader.getRankingDistribution(projectId, userId);
    }

    @RequestMapping(value = "/projects/{projectId}/subjects/{subjectId}/rankDistribution", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    public SkillsRankingDistribution getRankingDistributionBySubject(@PathVariable("projectId") String projectId,
                                                                     @PathVariable("subjectId") String subjectId,
                                                                     @RequestParam(name = "userId", required = false) String userIdParam,
                                                                     @RequestParam(name = "idType", required = false) String idType) {
        String userId = userInfoService.getUserName(userIdParam, true, idType);
        return rankingLoader.getRankingDistribution(projectId, userId, subjectId);
    }

    @RequestMapping(value = "/projects/{id}/customIconCss", method = RequestMethod.GET, produces = "text/css")
    @ResponseBody
    public String getCustomIconCss(@PathVariable("id") String projectId) {
        return customIconFacade.generateCss(projectId);
    }

    @RequestMapping(value = "/badges/{id}/customIconCss", method = RequestMethod.GET, produces = "text/css")
    @ResponseBody
    public String getCustomGlobalIconCss(@PathVariable("id") String globalBadgeId) {
        return customIconFacade.generateGlobalBadgeCss(globalBadgeId);
    }

    @GetMapping(value = "/projects/{projectId}/badges/{badgeId}/customIconCss", produces = "text/css")
    public String getProjectGlobalBadgeIconCss(@PathVariable("projectId") String projectId,
                                              @PathVariable("badgeId") String badgeId) {
        globalBadgeService.validateProjectParticipatesInGlobalBadge(projectId, badgeId);
        return customIconFacade.generateGlobalBadgeCss(badgeId);
    }

    private String toDateString(Long timestamp) {
        if (timestamp != null) {
            return DTF.print(timestamp);
        }

        return "";
    }


    @RequestMapping(value = "/projects/{projectId}/rejections/{id}", method = RequestMethod.DELETE, produces = "application/json")
    @ResponseBody
    public RequestResult removeRejectionFromView(@PathVariable("projectId") String projectId,
                                                 @PathVariable("id") Integer approvalId,
                                                 @RequestParam(name = "userId", required = false) String userIdParam,
                                                 @RequestParam(name = "idType", required = false) String idType) {
        String userId = userInfoService.getUserName(userIdParam, true, idType);
        selfReportingService.removeRejectionFromView(projectId, userId, approvalId);

        return RequestResult.success();
    }

    @RequestMapping(value = "/projects/{projectId}/leaderboard", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    public LeaderboardRes getLeaderboard(@PathVariable("projectId") String projectId,
                                    @RequestParam(name = "userId", required = false) String userIdParam,
                                    @RequestParam(name = "idType", required = false) String idType,
                                    @RequestParam(name = "type", required = false) LeaderboardRes.Type type) {
        String userId = userInfoService.getUserName(userIdParam, true, idType);
        return rankingLoader.getLeaderboard(projectId, userId, type);
    }

    @RequestMapping(value = "/projects/{projectId}/subjects/{subjectId}/leaderboard", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    public LeaderboardRes getSubjectLeaderboard(@PathVariable("projectId") String projectId,
                                                @PathVariable("subjectId") String subjectId,
                                                @RequestParam(name = "userId", required = false) String userIdParam,
                                                @RequestParam(name = "idType", required = false) String idType,
                                                @RequestParam(name = "type", required = false) LeaderboardRes.Type type) {
        String userId = userInfoService.getUserName(userIdParam, true, idType);
        return rankingLoader.getLeaderboard(projectId, userId, type, subjectId);
    }

    @RequestMapping(value = "/pageVisit", method = {RequestMethod.PUT, RequestMethod.POST}, produces = "application/json")
    @ResponseBody
    @Profile
    public RequestResult pageVisit(@RequestBody(required = true) PageVisitRequest pageVisitRequest) {
        metricsLogger.logPageVisit(pageVisitRequest);
        return RequestResult.success();
    }

    @RequestMapping(value = "/projects/{projectId}/pageVisit", method = {RequestMethod.PUT, RequestMethod.POST}, produces = "application/json")
    @ResponseBody
    @Profile
    public RequestResult projectPageVisit(@PathVariable("projectId") String projectId,
                                         @RequestBody PageVisitRequest pageVisitRequest) {
        SkillsValidator.isTrue(pageVisitRequest.getProjectId() == null || projectId.equals(pageVisitRequest.getProjectId()),
                "Project ID in the request must match the URL", projectId, null);
        pageVisitRequest.setProjectId(projectId);
        pageVisitRequest.setSkillDisplay(true);
        // MetricsLogger obtains the learner identity from the authenticated principal.
        metricsLogger.logPageVisit(pageVisitRequest);
        return RequestResult.success();
    }

    @RequestMapping(value = "/projects/{projectId}/skills/visited/{skillId}", method = {RequestMethod.PUT, RequestMethod.POST}, produces = "application/json")
    @ResponseBody
    @Profile
    public RequestResult updateLastSkillIdViewed(@PathVariable("projectId") String projectId,
                                                 @PathVariable("skillId") String skillId) {
        skillsLoader.documentLastViewedSkillId(projectId, skillId);
        return RequestResult.success();
    }

    @RequestMapping(value = "/projects/{projectId}/skills/{skillId}/upload", method = {RequestMethod.PUT, RequestMethod.POST}, produces = "application/json")
    @ResponseBody
    @Profile
    public UploadAttachmentResult uploadFileForSkill(@RequestParam("file") MultipartFile file,
                                              @PathVariable("projectId") String projectId,
                                              @PathVariable("skillId") String skillId) {
        String userId = userInfoService.getCurrentUserId();
        SkillDefMin destination = skillEventsTransactionalService.findApprovalAttachmentDestination(userId, projectId, skillId);
        if (destination != null) {
            SkillsValidator.isTrue(projectId.equalsIgnoreCase(destination.getProjectId()),
                    "Attachment uploads are not available for cross-project approval requests.", projectId, skillId);
            skillId = destination.getSkillId();
        }
        return attachmentService.saveAttachment(file, projectId, null, skillId);
    }

    @GetMapping(value = "/projects/{projectId}/skills/{skillId}/videoCaptions", produces = MediaType.TEXT_PLAIN_VALUE)
    @ResponseBody
    @Profile
    public String getVideoCaptions(@PathVariable("projectId") String projectId, @PathVariable("skillId") String skillId) {
        return videoCaptionsService.getVideoCaptions(projectId, skillId);
    }

    @GetMapping(value = "/projects/{projectId}/skills/{skillId}/videoTranscript", produces = MediaType.TEXT_PLAIN_VALUE)
    @ResponseBody
    @Profile
    public String getVideoTranscript(@PathVariable("projectId") String projectId, @PathVariable("skillId") String skillId) {
        return videoCaptionsService.getVideoTranscript(projectId, skillId);
    }

    @GetMapping(value = "/projects/{projectId}/projects/{crossProjectId}/skills/{skillId}/videoTranscript", produces = MediaType.TEXT_PLAIN_VALUE)
    public String getSharedVideoTranscript(@PathVariable("projectId") String projectId,
                                          @PathVariable("crossProjectId") String crossProjectId,
                                          @PathVariable("skillId") String skillId) {
        sharedSkillAccessService.validateReadAccess(projectId, crossProjectId, skillId);
        return videoCaptionsService.getVideoTranscript(crossProjectId, skillId);
    }

    @GetMapping(value = "/projects/{projectId}/projects/{crossProjectId}/skills/{skillId}/videoCaptions", produces = MediaType.TEXT_PLAIN_VALUE)
    public String getSharedVideoCaptions(@PathVariable("projectId") String projectId,
                                        @PathVariable("crossProjectId") String crossProjectId,
                                        @PathVariable("skillId") String skillId) {
        sharedSkillAccessService.validateReadAccess(projectId, crossProjectId, skillId);
        return videoCaptionsService.getVideoCaptions(crossProjectId, skillId);
    }

    @RequestMapping(value = "/download/{uuid}", method = RequestMethod.GET, produces = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    @Transactional(readOnly = true)
    public void download(@PathVariable("uuid") String uuid,
                         @RequestParam(name = "alwaysReturnContentDispositionForPdf", required = false, defaultValue = "false") Boolean alwaysReturnContentDispositionForPdf,
                         @RequestHeader(value = "Range", required = false) String rangeHeader,
                         HttpServletResponse response) {
        Attachment attachment = attachmentService.getAttachmentForDownload(uuid);
        if (attachment == null) {
            throw new SkillException("Attachment for uuid [" + uuid + "] does not exist");
        }

        if (attachment.getProjectId() != null && inviteOnlyProjectService.isInviteOnlyProject(attachment.getProjectId())) {
            String userId = userInfoService.getCurrentUserId();
            if (!inviteOnlyProjectService.isPrivateProjRoleOrAdminRole(attachment.getProjectId(), userId) && !userInfoService.isCurrentUserASuperDuperUser()) {
                throw new InviteOnlyAccessDeniedException("Access is denied", attachment.getProjectId());
            }
        }

        String contentType = attachment.getContentType().toLowerCase();
        boolean isVideoType = AttachmentValidator.isAllowedAttachmentMimeTypeBoolean(contentType, allowedVideoUploadMimeTypes);
        if (isVideoType) {
            videoStreamService.streamVideo(attachment, rangeHeader, response);
        } else {
            try (InputStream inputStream = attachment.getContent().getBinaryStream();
                 OutputStream outputStream = response.getOutputStream()) {
                response.setContentType(attachment.getContentType());
                if (alwaysReturnContentDispositionForPdf || !StringUtils.equalsIgnoreCase(attachment.getContentType(), "application/pdf")) {
                    response.setHeader("Content-Disposition", "attachment; filename=\"" + attachment.getFilename() + "\"");
                }

                IOUtils.copy(inputStream, outputStream);
            } catch (Exception e) {
                throw new SkillException("Error closing stream resources", e);
            }
        }
    }

    @RequestMapping(value = "/projects/{projectId}/skills/tags", method = RequestMethod.GET, produces = "application/json")
    List<SkillTagRes> getTagsForProject(@PathVariable("projectId") String projectId,
                                        @RequestParam(required = false, value = "includeDisabled", defaultValue = "false") Boolean includeDisabled) {
        SkillsValidator.isNotBlank(projectId, "projectId");
        List<SkillTagRes> tags = skillTagService.getTagsForProject(projectId, includeDisabled);
        return tags != null ? tags.stream().filter(tag -> tag.getNumSkills() > 0).collect(Collectors.toList()) : null;
    }

    @RequestMapping(value = "/projects/{projectId}/subjects/{subjectId}/skills/tags", method = RequestMethod.GET, produces = "application/json")
    List<SkillTagRes> getTagsForSubject(@PathVariable("projectId") String projectId,
                                        @PathVariable("subjectId") String subjectId,
                                        @RequestParam(required = false, value = "includeDisabled", defaultValue = "false") Boolean includeDisabled) {
        SkillsValidator.isNotBlank(projectId, "projectId");
        SkillsValidator.isNotBlank(subjectId, "Subject Id", projectId);
        List<SkillTagRes> tagResponses = null;
        List<SkillTagRes> tags = skillTagService.getTagsForSubject(projectId, subjectId, includeDisabled);
        return tags != null ? tags.stream().filter(tag -> tag.getNumSkills() > 0).collect(Collectors.toList()) : null;
    }
}
