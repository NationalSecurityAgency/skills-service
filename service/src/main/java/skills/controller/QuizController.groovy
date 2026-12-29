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

import groovy.transform.Canonical
import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.domain.PageRequest
import org.springframework.http.MediaType
import org.springframework.security.access.AccessDeniedException
import org.springframework.web.bind.annotation.*
import org.springframework.web.multipart.MultipartFile
import org.springframework.web.servlet.ModelAndView
import skills.PublicProps
import skills.auth.UserAuthService
import skills.auth.UserInfo
import skills.auth.UserInfoService
import skills.controller.request.model.CopyBatchQuestionsRequest
import skills.controller.request.model.TextInputAIGradingRequest
import skills.services.admin.UserCommunityService
import skills.services.openai.OpenAIService
import skills.controller.exceptions.ErrorCode
import skills.controller.exceptions.QuizValidator
import skills.controller.exceptions.SkillQuizException
import skills.controller.exceptions.SkillsValidator
import skills.controller.request.model.ActionPatchRequest
import skills.controller.request.model.QuizDefRequest
import skills.controller.request.model.QuizPreference
import skills.controller.request.model.QuizQuestionDefRequest
import skills.controller.request.model.QuizSettingsRequest
import skills.controller.request.model.TextInputAiGradingConfRequest
import skills.controller.result.model.*
import skills.quizLoading.QuizRunService
import skills.quizLoading.QuizSettings
import skills.quizLoading.model.*
import skills.services.AttachmentService
import skills.services.VideoCaptionsService
import skills.services.adminGroup.AdminGroupService
import skills.services.attributes.SkillAttributeService
import skills.services.attributes.SkillVideoAttrs
import skills.services.attributes.SlidesAttrs
import skills.services.attributes.TextInputAiGradingAttrs
import skills.services.quiz.QuizAttributesService
import skills.services.quiz.QuizDefService
import skills.services.quiz.QuizRoleService
import skills.services.quiz.QuizSettingsService
import skills.services.slides.QuizSlidesService
import skills.services.userActions.DashboardAction
import skills.services.userActions.DashboardItem
import skills.services.userActions.UserActionsHistoryService
import skills.services.video.QuizVideoService
import skills.storage.model.UserQuizAttempt
import skills.storage.model.auth.RoleName
import skills.utils.TablePageUtil
import skills.utils.TimeRangeFormatterUtil

import java.nio.charset.StandardCharsets

import static org.springframework.data.domain.Sort.Direction.ASC
import static org.springframework.data.domain.Sort.Direction.DESC

@RestController
@RequestMapping("/admin/quiz-definitions")
@Slf4j
@skills.profile.EnableCallStackProf
class QuizController {

    @Autowired
    QuizDefService quizDefService

    @Autowired
    UserAuthService userAuthService

    @Autowired
    UserInfoService userInfoService

    @Autowired
    QuizRunService quizRunService

    @Autowired
    QuizSettingsService quizSettingsService

    @Autowired
    QuizRoleService quizRoleService

    @Autowired
    UserActionsHistoryService userActionsHistoryService

    @Autowired
    AdminGroupService adminGroupService

    @Autowired
    AttachmentService attachmentService

    @Autowired
    SkillAttributeService skillAttributeService

    @Autowired
    PublicPropsBasedValidator propsBasedValidator

    @Autowired
    QuizVideoService quizVideoService

    @Autowired
    QuizAttributesService quizAttributesService

    @Autowired
    VideoCaptionsService videoCaptionsService;

    @Autowired
    QuizSlidesService quizSlidesService

    @Autowired
    OpenAIService openAIService

    @Autowired
    QuizRunsExportResult quizRunsExportResult

    @Autowired
    UserCommunityService userCommunityService

    @RequestMapping(value = "/{quizId}", method = [RequestMethod.PUT, RequestMethod.POST], produces = "application/json")
    @ResponseBody
    QuizDefResult saveQuizDef(@PathVariable("quizId") String quizId, @RequestBody QuizDefRequest quizDefRequest) {
        return quizDefService.saveQuizDef(quizId, quizDefRequest.quizId, quizDefRequest)
    }

    @RequestMapping(value = "/{quizId}/copy", method = [RequestMethod.PUT, RequestMethod.POST], produces = "application/json")
    @ResponseBody
    QuizDefResult copyQuiz(@PathVariable("quizId") String quizId, @RequestBody QuizDefRequest quizDefRequest) {
        return quizDefService.copyQuiz(quizId, quizDefRequest.quizId, quizDefRequest)
    }

    @RequestMapping(value = "/{quizId}", method = RequestMethod.DELETE)
    void deleteQuiz(@PathVariable("quizId") String quizId) {
        QuizValidator.isNotBlank(quizId, "Quiz Id")
        quizDefService.deleteQuiz(quizId)
    }

    @RequestMapping(value = "/{quizId}/validateEnablingCommunity", method = RequestMethod.GET, produces = "application/json")
    EnableUserCommunityValidationRes validateQuizForEnablingCommunity(@PathVariable("quizId") String quizId) {
        QuizValidator.isNotBlank(quizId, "Quiz Id")
        return quizDefService.validateQuizForEnablingCommunity(quizId)
    }

    @RequestMapping(value = "/{quizId}", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    QuizDefResult getQuizDef(@PathVariable("quizId") String quizId) {
        return quizDefService.getQuizDef(quizId)
    }

    @RequestMapping(value = "/{quizId}/skills-count", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    Integer countSkillsForQuiz(@PathVariable("quizId") String quizId) {
        return quizDefService.countNumSkillsQuizAssignedTo(quizId)
    }

    @RequestMapping(value = "/{quizId}/skills", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    List<QuizSkillResult> getSkillsForQuiz(@PathVariable("quizId") String quizId) {
        return quizDefService.getSkillsForQuiz(quizId)
    }

    @RequestMapping(value = "/{quizId}/summary", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    QuizDefSummaryResult getQuizSummary(@PathVariable("quizId") String quizId) {
        return quizDefService.getQuizDefSummary(quizId)
    }

    @RequestMapping(value = "/{quizId}/slides", method = [RequestMethod.POST, RequestMethod.PUT], produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    SlidesAttrs saveQuizSlidesAttrs(@PathVariable("quizId") String quizId,
                                    @RequestParam(name = "file", required = false) MultipartFile file,
                                    @RequestParam(name = "url", required = false) String slidesUrl,
                                    @RequestParam(name = "isAlreadyHosted", required = false, defaultValue = "false") Boolean isAlreadyHosted,
                                    @RequestParam(name = "width", required = false) Double width) {
        if (width != null && width > 100000) {
            throw new SkillQuizException("Width cannot be greater than 100000", quizId, ErrorCode.BadParam)
        }
        return quizSlidesService.saveSlides(quizId, isAlreadyHosted, file, slidesUrl, width)
    }

    @RequestMapping(value = "/{quizId}/slides", method = RequestMethod.GET, produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    SlidesAttrs getSlidesAttrs(@PathVariable("quizId") String quizId) {
        return quizSlidesService.getSlidesAttrs(quizId)
    }

    @RequestMapping(value = "/{quizId}/slides", method = RequestMethod.DELETE, produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    RequestResult deleteSlidesAttrs(@PathVariable("quizId") String quizId) {
        quizSlidesService.deleteSlidesAttrs(quizId)
        return RequestResult.success()
    }

    @RequestMapping(value = "/{quizId}/create-question", method = [RequestMethod.PUT, RequestMethod.POST], produces = "application/json")
    @ResponseBody
    QuizQuestionDefResult saveQuestionDef(@PathVariable("quizId") String quizId,
                                          @RequestBody QuizQuestionDefRequest questionDefRequest) {
        return quizDefService.saveQuestion(quizId, questionDefRequest)
    }

    @RequestMapping(value = "/{quizId}/questions/{questionId}", method = [RequestMethod.PUT, RequestMethod.POST], produces = "application/json")
    @ResponseBody
    QuizQuestionDefResult updateQuestionDef(@PathVariable("quizId") String quizId,
                                            @PathVariable("questionId") Integer questionId,
                                            @RequestBody QuizQuestionDefRequest questionDefRequest) {
        return quizDefService.saveQuestion(quizId, questionDefRequest, questionId)
    }

    @RequestMapping(value = "/{quizId}/questions/copy/{toQuizId}", method = [RequestMethod.PUT, RequestMethod.POST], produces = "application/json")
    @ResponseBody
    RequestResult copyQuestionDefToAnotherProject(@PathVariable("quizId") String quizId,
                                                          @PathVariable("toQuizId") String toQuizId,
                                                          @RequestBody List<Integer> ids) {
        toQuizId = quizDefService.findQuizDef(toQuizId).quizId
        UserInfo currentUser = userInfoService.currentUser
        if (!userAuthService.isUserQuizAdmin(currentUser, toQuizId)) {
            throw new AccessDeniedException("User [${currentUser.username}] is not an admin for quiz [${toQuizId}]")
        }
        if (userCommunityService.isUserCommunityOnlyQuiz(toQuizId) && !userCommunityService.isUserCommunityMember(currentUser.username)) {
            throw new AccessDeniedException("User [${currentUser.username}] can not copy questions to [${toQuizId}]")
        }

        quizDefService.copyQuestions(quizId, toQuizId, ids)
        return RequestResult.success()
    }

    @RequestMapping(value = "/{quizId}/questions/{questionRefId}", method = [RequestMethod.DELETE], produces = "application/json")
    @ResponseBody
    RequestResult deleteQuestionDef(@PathVariable("quizId") String quizId, @PathVariable("questionRefId") Integer questionRefId) {
        return quizDefService.deleteQuestion(quizId, questionRefId)
    }

    @RequestMapping(value = "/{quizId}/questions/{questionId}", method = RequestMethod.PATCH)
    @ResponseBody
    RequestResult updateQuestionDisplayOrder(@PathVariable("quizId") String quizId,
                                          @PathVariable("questionId") Integer questionId,
                                          @RequestBody ActionPatchRequest patchRequest) {
        QuizValidator.isNotBlank(quizId, "Quiz Id", quizId)
        QuizValidator.isNotNull(questionId, "Question Id", quizId)
        QuizValidator.isNotNull(patchRequest.action, "Action must be provided", quizId)
        QuizValidator.isNotNull(patchRequest.newDisplayOrderIndex, "newDisplayOrderIndex must be provided", quizId)

        quizDefService.setDisplayOrder(quizId, questionId, patchRequest)
        return RequestResult.success()
    }

    @RequestMapping(value = "/{quizId}/questions/{questionId}/video", method = RequestMethod.DELETE)
    RequestResult deleteQuestionVideoAttrs(@PathVariable("quizId") String quizId, @PathVariable("questionId") Integer questionId) {
        quizVideoService.deleteVideoAttrs(quizId, questionId)
        return new RequestResult(success: true)
    }

    @RequestMapping(value = "/{quizId}/questions/{questionId}/video", method = RequestMethod.GET, produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    SkillVideoAttrs getQuestionVideoAttrs(@PathVariable("quizId") String quizId, @PathVariable("questionId") Integer questionId) {
        return quizVideoService.getVideoAttrs(quizId, questionId)
    }

    @RequestMapping(value = "/{quizId}/questions/{questionId}/video", method = [RequestMethod.PUT, RequestMethod.POST], produces = "application/json")
    @ResponseBody
    SkillVideoAttrs updateVideoForQuestion(@PathVariable("quizId") String quizId,
                                                 @PathVariable("questionId") Integer questionId,
                                                 @RequestParam(name = "file", required = false) MultipartFile file,
                                                 @RequestParam(name = "videoUrl", required = false) String videoUrl,
                                                 @RequestParam(name = "isAlreadyHosted", required = false, defaultValue = "false") Boolean isAlreadyHosted,
                                                 @RequestParam(name = "captions", required = false) String captions,
                                                 @RequestParam(name = "transcript", required = false) String transcript,
                                                 @RequestParam(name = "width", required = false) Double width,
                                                 @RequestParam(name = "height", required = false) Double height,
                                                 @RequestParam(name = "allowDownloads", required = false, defaultValue = "false") Boolean allowDownloads) {

        if (captions) {
            propsBasedValidator.validateMaxStrLength(PublicProps.UiProp.maxVideoCaptionsLength, "Captions", captions)
        }
        if (transcript) {
            propsBasedValidator.validateMaxStrLength(PublicProps.UiProp.maxVideoTranscriptLength, "Transcript", transcript)
        }

        SkillVideoAttrs res = quizVideoService.saveVideo(quizId, questionId, isAlreadyHosted, file, videoUrl, captions, transcript, width, height, allowDownloads)
        return res
    }

    @PostMapping('/{quizId}/questions/{questionId}/textInputAiGradingConf')
    TextInputAiGradingAttrs saveTextInputAiGradingAttrs(@PathVariable("quizId") String quizId,
                                                        @PathVariable("questionId") Integer questionId,
                                                        @RequestBody TextInputAiGradingConfRequest gradingConfRequest) {

        return quizAttributesService.saveTextInputAiGradingAttrs(quizId, questionId, gradingConfRequest)
    }

    @GetMapping('/{quizId}/questions/{questionId}/textInputAiGradingConf')
    TextInputAiGradingAttrs getTextInputAiGradingAttrs(@PathVariable("quizId") String quizId,
                                                        @PathVariable("questionId") Integer questionId) {
        return quizAttributesService.getTextInputAiGradingAttrs(quizId, questionId)
    }

    @RequestMapping(value = "/{quizId}/questions", method = [RequestMethod.GET], produces = "application/json")
    @ResponseBody
    QuizQuestionsResult getQuestionDefs(@PathVariable("quizId") String quizId) {
        return quizDefService.getQuestionDefs(quizId)
    }

    @RequestMapping(value = "/{quizId}/questions/{questionId}", method = [RequestMethod.GET], produces = "application/json")
    @ResponseBody
    QuizQuestionDefResult getQuestionDef(@PathVariable("quizId") String quizId, @PathVariable("questionId") Integer questionId) {
        return quizDefService.getQuestionDef(quizId, questionId)
    }


    @RequestMapping(value = "/{quizId}/answers/{answerDefId}/attempts", method = [RequestMethod.GET], produces = "application/json")
    @ResponseBody
    TableResult getUserQuestionAnswerAttempts(@PathVariable("quizId") String quizId,
                                       @PathVariable("answerDefId") Integer answerDefId,
                                       @RequestParam int limit,
                                       @RequestParam int page,
                                       @RequestParam String orderBy,
                                       @RequestParam Boolean ascending,
                                       @RequestParam(required = false) String startDate,
                                       @RequestParam(required = false) String endDate) {
        PageRequest pageRequest = TablePageUtil.validateAndConstructQuizPageRequest(limit, page, orderBy, ascending)
        List<Date> dates = TimeRangeFormatterUtil.formatTimeRange(startDate, endDate)
        return quizDefService.getUserQuestionAnswers(quizId, answerDefId, pageRequest, dates[0], dates[1])
    }

    @RequestMapping(value = "/{quizId}/metrics", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    QuizMetrics getQuizMetrics(@PathVariable("quizId") String quizId, @RequestParam(required = false) String startDate, @RequestParam(required = false) String endDate) {
        List<Date> dates = TimeRangeFormatterUtil.formatTimeRange(startDate, endDate)
        return quizDefService.getMetrics(quizId, dates[0], dates[1]);
    }

    @RequestMapping(value = "/{quizId}/runs", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    TableResult getQuizRuns(@PathVariable("quizId") String quizId,
                            @RequestParam String query,
                            @RequestParam(required = false) UserQuizAttempt.QuizAttemptStatus quizAttemptStatus,
                            @RequestParam int limit,
                            @RequestParam int page,
                            @RequestParam String orderBy,
                            @RequestParam Boolean ascending,
                            @RequestParam(required = false) String startDate,
                            @RequestParam(required = false) String endDate) {
        PageRequest pageRequest = TablePageUtil.validateAndConstructQuizPageRequest(limit, page, orderBy, ascending)
        List<Date> dates = TimeRangeFormatterUtil.formatTimeRange(startDate, endDate, false)
        return quizDefService.getQuizRuns([quizId], query, "", "", quizAttemptStatus, pageRequest, dates[0], dates[1]);
    }

    @RequestMapping(value = "/{quizId}/runs/export/excel", method = RequestMethod.GET)
    ModelAndView exportQuizRuns(@PathVariable("quizId") String quizId,
                                @RequestParam String userQuery,
                                @RequestParam String orderBy,
                                @RequestParam Boolean ascending,
                                @RequestParam(required = false) String startDate,
                                @RequestParam(required = false) String endDate) {
        PageRequest pageRequest = TablePageUtil.createPagingRequest(Integer.MAX_VALUE, 1, orderBy, ascending)
        List<Date> dates = TimeRangeFormatterUtil.formatTimeRange(startDate, endDate, false)

        ModelAndView mav = new ModelAndView(quizRunsExportResult)
        mav.addObject(QuizRunsExportResult.QUIZ_IDS, [quizId])
        mav.addObject(QuizRunsExportResult.USER_QUERY, userQuery)
        mav.addObject(QuizRunsExportResult.NAME_QUERY, '')
        mav.addObject(QuizRunsExportResult.PAGE_REQUEST, pageRequest)
        mav.addObject(QuizRunsExportResult.START_DATE, dates[0])
        mav.addObject(QuizRunsExportResult.END_DATE, dates[1])
        return mav
    }

    @RequestMapping(value = "/{quizId}/runs/{attemptId}", method = RequestMethod.DELETE, produces = "application/json")
    @ResponseBody
    RequestResult deleteQuizRun(@PathVariable("quizId") String quizId, @PathVariable("attemptId") Integer attemptId) {
        quizDefService.deleteQuizRun(quizId, attemptId)
        return RequestResult.success()
    }

    @RequestMapping(value = "/{quizId}/runs/{attemptId}", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    UserGradedQuizQuestionsResult getUsersGradedResult(@PathVariable("quizId") String quizId,
                                                       @PathVariable("attemptId") Integer attemptId) {
        return quizDefService.getUsersGradedResult(quizId, attemptId);
    }

    @RequestMapping(value = "/{quizId}/users/{userId}/attempt", method = [RequestMethod.POST, RequestMethod.PUT], produces = "application/json")
    @ResponseBody
    QuizAttemptStartResult startQuizAttempt(@PathVariable("quizId") String quizId,
                                            @PathVariable("userId") String userId,
                                            @RequestBody(required = false) StartQuizAttemptReq startQuizAttemptReq) {

        String skillId = startQuizAttemptReq?.skillId
        String projectId = startQuizAttemptReq?.projectId

        return quizRunService.startQuizAttempt(userId, quizId, skillId, projectId);
    }

    @RequestMapping(value = "/{quizId}/users/{userId}/attempt/{attemptId}/answers/{answerId}", method = [RequestMethod.POST, RequestMethod.PUT], produces = "application/json")
    @ResponseBody
    RequestResult reportQuizAnswer(@PathVariable("quizId") String quizId,
                                   @PathVariable("userId") String userId,
                                   @PathVariable("attemptId") Integer attemptId,
                                   @PathVariable("answerId") Integer answerId,
                                   @RequestBody QuizReportAnswerReq quizReportAnswerReq) {
        quizRunService.reportQuestionAnswer(userId, quizId, attemptId, answerId, quizReportAnswerReq);
        return RequestResult.success()
    }

    @RequestMapping(value = ["/{quizId}/users/{userId}/attempt/{attemptId}/gradeAnswer/{answerDefId}", "/{quizId}/attempts/{attemptId}/gradeAnswer/{answerDefId}"], method = [RequestMethod.POST, RequestMethod.PUT], produces = "application/json")
    @ResponseBody
    QuizAnswerGradingResult gradeQuizAnswer(@PathVariable("quizId") String quizId,
                                            @PathVariable(value = "userId", required = false) String pathUserId,
                                            @RequestParam(value = "userId", required = false) String queryUserId,
                                            @PathVariable("attemptId") Integer attemptId,
                                            @PathVariable("answerDefId") Integer answerDefId,
                                            @RequestBody QuizGradeAnswerReq quizGradeAnswerReq) {
        String userId = pathUserId ?: queryUserId
        SkillsValidator.isNotBlank(userId, 'User Id')
        return quizRunService.gradeQuestionAnswer(userId, quizId, attemptId, answerDefId, quizGradeAnswerReq);
    }


    @RequestMapping(value = "/{quizId}/users/{userId}/attempt/{quizAttempId}/fail", method = [RequestMethod.POST, RequestMethod.PUT], produces = "application/json")
    @ResponseBody
    QuizGradedResult failQuizAttempt(@PathVariable("quizId") String quizId,
                                     @PathVariable("userId") String userId,
                                     @PathVariable("quizAttempId") Integer quizAttemptId) {
        return quizRunService.failQuizAttempt(userId, quizId, quizAttemptId);
    }

    @RequestMapping(value = "/{quizId}/users/{userId}/attempt/{quizAttempId}/complete", method = [RequestMethod.POST, RequestMethod.PUT], produces = "application/json")
    @ResponseBody
    QuizGradedResult completeQuizAttempt(@PathVariable("quizId") String quizId,
                                         @PathVariable("userId") String userId,
                                         @PathVariable("quizAttempId") Integer quizAttemptId) {
        return quizRunService.completeQuizAttempt(userId, quizId, quizAttemptId);
    }

    @RequestMapping(value = "/{quizId}/settings", method = [RequestMethod.PUT, RequestMethod.POST], produces = MediaType.APPLICATION_JSON_VALUE)
    RequestResult saveQuizSettings(@PathVariable("quizId") String quizId, @RequestBody List<QuizSettingsRequest> values) {
        QuizValidator.isNotBlank(quizId, "Quiz Id")
        QuizValidator.isNotNull(values, "Settings")

        if (values?.find {it.setting?.equalsIgnoreCase(QuizSettings.UserCommunityOnlyQuiz.setting) }) {
            throw new SkillQuizException("Not allowed to save [${QuizSettings.UserCommunityOnlyQuiz.setting}] setting using this endpoint", quizId, ErrorCode.BadParam)
        }
        quizSettingsService.saveSettings(quizId, values)

        return RequestResult.success()
    }


    @RequestMapping(value = "/{quizId}/settings", method = [RequestMethod.GET], produces = MediaType.APPLICATION_JSON_VALUE)
    List<QuizSettingsRes> getQuizSettings(@PathVariable("quizId") String quizId) {
        QuizValidator.isNotNull(quizId, "QuizId")
        return quizSettingsService.getSettings(quizId)
    }

    @RequestMapping(value = "/{quizId}/preferences/{preferenceKey}", method = [RequestMethod.PUT, RequestMethod.POST], produces = MediaType.APPLICATION_JSON_VALUE)
    RequestResult saveQuizAdminPreference(@PathVariable("quizId") String quizId, @PathVariable("preferenceKey") String preferenceKey, @RequestBody QuizPreference quizPreference) {
        QuizValidator.isNotBlank(quizId, "Quiz Id")
        QuizValidator.isNotBlank(preferenceKey, "Quiz Preference")
        QuizValidator.isNotBlank(quizPreference?.value, "Quiz Preference Value")

        quizSettingsService.saveUserPreference(quizId, preferenceKey, quizPreference)

        return RequestResult.success()
    }

    @RequestMapping(value = "/{quizId}/preferences", method = [RequestMethod.GET], produces = MediaType.APPLICATION_JSON_VALUE)
    List<QuizPreferenceRes> getQuizAdminPreferences(@PathVariable("quizId") String quizId) {
        QuizValidator.isNotNull(quizId, "QuizId")
        return quizSettingsService.getCurrentUserQuizPreferences(quizId)
    }

    @RequestMapping(value = ["/{quizId}/users/{userKey}/roles/{roleName}", "/{quizId}/userRoles/{roleName}"], method = [RequestMethod.PUT, RequestMethod.POST], produces = MediaType.APPLICATION_JSON_VALUE)
    RequestResult addQuizRole(@PathVariable("quizId") String quizId,
                           @PathVariable(value = "userKey", required = false) String pathUserKey,
                           @RequestParam(value = "userId", required = false) String queryUserKey,
                           @PathVariable("roleName") RoleName roleName) {
        String userKey = pathUserKey ?: queryUserKey
        QuizValidator.isNotBlank(quizId, "Quiz Id")
        QuizValidator.isNotNull(userKey, "userKey")
        QuizValidator.isNotNull(roleName, "roleName")

        quizRoleService.addQuizRole(userKey, quizId, roleName)
        return RequestResult.success()
    }

    @RequestMapping(value = "/{quizId}/userRoles", method = RequestMethod.GET)
    List<UserRoleRes> getQuizUserRoles(@PathVariable("quizId") String quizId) {
        QuizValidator.isNotBlank(quizId, "Quiz Id")
        return quizRoleService.getQuizUserRoles(quizId)
    }

    @RequestMapping(value = ["/{quizId}/users/{userKey}/roles/{roleName}", "/{quizId}/userRoles/{roleName}"], method = RequestMethod.DELETE, produces = MediaType.APPLICATION_JSON_VALUE)
    RequestResult deleteQuizRole(@PathVariable("quizId") String quizId,
                               @PathVariable(value = "userKey", required = false) String pathUserKey,
                               @RequestParam(value = "userId", required = false) String queryUserKey,
                               @PathVariable("roleName") RoleName roleName) {
        String userKey = pathUserKey ?: queryUserKey
        QuizValidator.isNotBlank(quizId, "Quiz Id")
        QuizValidator.isNotNull(userKey, "userKey")
        QuizValidator.isNotNull(roleName, "roleName")

        quizRoleService.deleteQuizRole(userKey, quizId, roleName)
        return RequestResult.success()
    }

    @RequestMapping(value = "/{quizId}/userTagCounts", method = [RequestMethod.GET], produces = "application/json")
    @ResponseBody
    List<LabelCountItem> getUserTagCounts(@PathVariable("quizId") String quizId,
                                          @RequestParam(required = false) String userTagKey,
                                          @RequestParam(required = false) String startDate,
                                          @RequestParam(required = false) String endDate) {
        QuizValidator.isNotBlank(quizId, "Quiz Id")
        QuizValidator.isNotBlank(userTagKey, "User Tag Key", quizId)
        List<Date> dates = TimeRangeFormatterUtil.formatTimeRange(startDate, endDate, false)
        return quizDefService.getUserTagCounts(quizId, userTagKey, dates[0], dates[1])
    }

    @RequestMapping(value = "/{quizId}/usageOverTime", method = [RequestMethod.GET], produces = "application/json")
    @ResponseBody
    List<TimestampCountItem> getUsageOverTime(@PathVariable("quizId") String quizId,
                                              @RequestParam(required = false) String startDate,
                                              @RequestParam(required = false) String endDate) {
        QuizValidator.isNotBlank(quizId, "Quiz Id")
        List<Date> dates = TimeRangeFormatterUtil.formatTimeRange(startDate, endDate, false)
        List<TimestampCountItem> res = quizDefService.getUsageOverTime(quizId, dates[0], dates[1])
        return res
    }

    @RequestMapping(value = "/{quizId}/dashboardActions", method = RequestMethod.GET, produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    @CompileStatic
    TableResult getDashboardActions(@PathVariable("quizId") String quizId,
                                    @RequestParam int limit,
                                    @RequestParam int page,
                                    @RequestParam String orderBy,
                                    @RequestParam Boolean ascending,
                                    @RequestParam(required=false) String itemFilter,
                                    @RequestParam(required=false) String userFilter,
                                    @RequestParam(required=false) String itemIdFilter,
                                    @RequestParam(required=false) String actionFilter) {
        PageRequest pageRequest = TablePageUtil.createQuizPagingRequestWithLowerBoundValidation(limit, page, orderBy, ascending)
        return userActionsHistoryService.getUsersActions(pageRequest,
                null,
                quizId,
                null,
                itemFilter? DashboardItem.valueOf(itemFilter) : null,
                userFilter ? URLDecoder.decode(userFilter, StandardCharsets.UTF_8) : null,
                null,
                itemIdFilter ? URLDecoder.decode(itemIdFilter, StandardCharsets.UTF_8) : null,
                actionFilter ? DashboardAction.valueOf(actionFilter) : null)
    }

    @RequestMapping(value = "/{quizId}/dashboardActions/filterOptions", method = RequestMethod.GET, produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    @CompileStatic
    DashboardUserActionsFilterOptions getActionFilterOptions(@PathVariable("quizId") String quizId) {
        return userActionsHistoryService.getUserActionsFilterOptions(null, quizId)
    }

    @RequestMapping(value = "/{quizId}/dashboardActions/{actionId}/attributes", method = RequestMethod.GET, produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    @CompileStatic
    Map getDashboardActionAttributes(@PathVariable("quizId") String quizId, @PathVariable("actionId") Long actionId) {
        return userActionsHistoryService.getActionAttributes(actionId, null, quizId)
    }

    @RequestMapping(value = "/{quizId}/adminGroups", method = RequestMethod.GET, produces = "application/json")
    @ResponseBody
    List<AdminGroupDefResult> getAdminGroupsForQuiz(@PathVariable("quizId") String quizId) {
        SkillsValidator.isNotBlank(quizId, "Quiz Id")
        return adminGroupService.getAdminGroupsForQuiz(quizId)
    }

    @RequestMapping(value = "/{quizId}/upload", method = [RequestMethod.PUT, RequestMethod.POST], produces = "application/json")
    @ResponseBody
    UploadAttachmentResult uploadFileToQuiz(@RequestParam("file") MultipartFile file,
                                               @PathVariable("quizId") String quizId) {
        return attachmentService.saveAttachment(file, null, quizId, null);
    }

    @RequestMapping(value = "/{quizId}/testTextInputAiGrading/{questionId}", method = [RequestMethod.PUT, RequestMethod.POST], produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    TextInputAIGradingResult testTextInputAiGrading(@PathVariable("quizId") String quizId,
                                                    @PathVariable("questionId") Integer questionId,
                                                    @RequestBody TextInputAIGradingRequest textInputAIGradingRequest) {
        QuizValidator.isNotBlank(quizId, "Quiz Id", quizId)
        QuizValidator.isNotNull(questionId, "Question Id", quizId)
        QuizValidator.isNotBlank(quizId, "Quiz Id", quizId)
        QuizValidator.isNotNull(questionId, "Minimum Confidence Level", quizId)
        QuizValidator.isTrue(textInputAIGradingRequest?.minimumConfidenceLevel >= 0, "minimumConfidenceLevel must be greater than or equal to 0", quizId)
        QuizValidator.isTrue(textInputAIGradingRequest?.minimumConfidenceLevel <= 100, "minimumConfidenceLevel must be less than or equal to 100", quizId)
        QuizValidator.isNotBlank(textInputAIGradingRequest?.correctAnswer, "Correct Answer", quizId)
        QuizQuestionDefResult questionDef = quizDefService.getQuestionDef(quizId, questionId)
        return openAIService.gradeTextInputQuizAnswer(questionDef.question, textInputAIGradingRequest.correctAnswer, textInputAIGradingRequest.minimumConfidenceLevel, textInputAIGradingRequest.studentAnswer)
    }

    @RequestMapping(value = "/{quizId}/questions/{questionId}/gradingStatus", method = RequestMethod.GET, produces = "application/json")
    RequestResult getGradingStatus(@PathVariable("quizId") String quizId, @PathVariable("questionId") Integer questionId) {
        QuizValidator.isNotBlank(quizId, "Quiz Id")
        QuizValidator.isNotNull(questionId, "Question Id")

        return new RequestResult(success: true, data: [ hasPendingGrades: quizDefService.hasUngradedQuestions(questionId) ])
    }

    @RequestMapping(value = "/{quizId}/questions/validateCopy", method = [RequestMethod.POST], produces = "application/json")
    @ResponseBody
    CopyValidationRes validateCopyItemsToAnotherProject(
            @PathVariable("quizId") String quizId,
            @RequestBody CopyBatchQuestionsRequest copyRequest) {
        QuizValidator.isNotBlank(copyRequest.destinationQuizId, "destinationQuizId", quizId)
        QuizValidator.isNotNull(copyRequest.numberOfQuestions, "numberOfQuestions", quizId)
        QuizValidator.isTrue(copyRequest.numberOfQuestions > 0, "numberOfQuestions must be greater than 0", quizId)

        String destinationQuizId = quizDefService.findQuizDef(copyRequest.destinationQuizId).quizId
        UserInfo currentUser = userInfoService.currentUser
        if (!userAuthService.isUserQuizAdmin(currentUser, destinationQuizId)) {
            throw new AccessDeniedException("User [${currentUser.username}] is not an admin for quiz [${destinationQuizId}]")
        }
        if (userCommunityService.isUserCommunityOnlyQuiz(destinationQuizId) && !userCommunityService.isUserCommunityMember(currentUser.username)) {
            throw new AccessDeniedException("User [${currentUser.username}] can not copy questions to [${destinationQuizId}]")
        }
        return quizDefService.validateCopyQuestionsToAnotherQuiz(quizId, destinationQuizId, copyRequest.numberOfQuestions)
    }
}
