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
package skills.services.events;

import callStack.profiler.CProf;
import groovy.lang.Closure;
import org.apache.commons.lang3.StringUtils;
import org.joda.time.format.DateTimeFormatter;
import org.joda.time.format.ISODateTimeFormat;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import skills.PublicProps;
import skills.auth.UserAuthService;
import skills.auth.UserInfo;
import skills.auth.UserInfoService;
import skills.controller.exceptions.ErrorCode;
import skills.controller.exceptions.SkillException;
import skills.controller.exceptions.SkillsValidator;
import skills.controller.request.model.SkillEventRequest;
import skills.services.ProjectErrorService;
import skills.utils.RetryUtil;

import java.util.Date;
import java.util.Locale;

@Component
public class AddSkillHelper {

    static final DateTimeFormatter DTF = ISODateTimeFormat.dateTimeNoMillis().withLocale(Locale.ENGLISH).withZoneUTC();
    private static final Logger log = LoggerFactory.getLogger(AddSkillHelper.class);

    @Autowired
    PublicProps publicProps;

    @Autowired
    UserInfoService userInfoService;

    @Autowired
    UserAuthService userAuthService;

    @Autowired
    SkillEventsService skillsManagementFacade;

    @Autowired
    ProjectErrorService projectErrorService;

    @Autowired
    ReportEventsValidateHelper reportEventsValidateHelper;

    public SkillEventResult addSkill(String projectId, String skillId, SkillEventRequest skillEventRequest) {
        return addSkill(projectId, projectId, skillId, skillEventRequest);
    }

    public SkillEventResult addSkill(String contextProjectId, String projectId, String skillId, SkillEventRequest skillEventRequest) {
        String requestedUserId = skillEventRequest != null ? skillEventRequest.getUserId() : null;
        Long requestedTimestamp = skillEventRequest != null ? skillEventRequest.getTimestamp() : null;
        Boolean notifyIfSkillNotApplied = skillEventRequest != null ? skillEventRequest.getNotifyIfSkillNotApplied() : false;
        Boolean isRetry = skillEventRequest != null ? skillEventRequest.getIsRetry() : false;
        Date incomingDate = reportEventsValidateHelper.validateSkillEventTime(projectId, requestedTimestamp);

        if (skillEventRequest != null && skillEventRequest.getApprovalRequestedMsg() != null) {
            int maxLength = publicProps.getInt(PublicProps.UiProp.maxSelfReportMessageLength);
            int msgLength = skillEventRequest.getApprovalRequestedMsg().length();
            SkillsValidator.isTrue(msgLength <= maxLength, String.format("message has length of %d, maximum allowed length is %d", msgLength, maxLength), projectId, skillId);
        }

        SkillEventResult result;
        String currentUser = userInfoService.getCurrentUserId();
        if (skillEventRequest != null && Boolean.TRUE.equals(skillEventRequest.getDoNotRequireApproval())
                && !canSkipApproval(contextProjectId, projectId)) {
            throw new SkillException("Only project admins and root users can apply approval-based skills without approval", projectId, skillId, ErrorCode.AccessDenied);
        }
        boolean forAnotherUser = requestedUserId != null && currentUser != null && !requestedUserId.equalsIgnoreCase(currentUser);
        String idType = (skillEventRequest != null && StringUtils.isNotBlank(skillEventRequest.getUserId())) ? skillEventRequest.getIdType() : null;
        String userId = userInfoService.getUserName(requestedUserId, false, idType);
        if (log.isInfoEnabled()) {
            log.info("ReportSkill (ProjectId=[{}], SkillId=[{}], CurrentUser=[{}], RequestUser=[{}], UserId=[{}], RequestDate=[{}], IsRetry=[{}])",
                    projectId, skillId, userInfoService.getCurrentUserId(), requestedUserId, userId, toDateString(requestedTimestamp), isRetry.toString());
        }

        String prof = "retry-reportSkill";
        CProf.start(prof);
        try {
            final Date dataParam = incomingDate;
            Closure<SkillEventResult> closure = new Closure<SkillEventResult>(null) {
                @Override
                public SkillEventResult call() {
                    SkillEventsService.SkillApprovalParams skillApprovalParams = (skillEventRequest !=null && skillEventRequest.getApprovalRequestedMsg() != null) ?
                            new SkillEventsService.SkillApprovalParams(skillEventRequest.getApprovalRequestedMsg()) : new SkillEventsService.SkillApprovalParams();
                    skillApprovalParams.setForAnotherUser(forAnotherUser);
                    skillApprovalParams.setDoNotRequireApproval(skillEventRequest != null && skillEventRequest.getDoNotRequireApproval() != null ? skillEventRequest.getDoNotRequireApproval() : false);
                    return skillsManagementFacade.reportSkill(projectId, skillId, userId, notifyIfSkillNotApplied, dataParam, skillApprovalParams);
                }
            };
            result = (SkillEventResult) RetryUtil.withRetry(3, false, closure);
        } catch(SkillException ske) {
            if (ske.getErrorCode() == ErrorCode.SkillNotFound) {
                projectErrorService.invalidSkillReported(projectId, skillId);
            }
            throw ske;
        }finally {
            CProf.stop(prof);
        }
        return result;
    }

    private boolean canSkipApproval(String contextProjectId, String projectId) {
        UserInfo caller = userInfoService.getCurrentUser();
        if (caller == null || caller.isProxied()) {
            return false;
        }
        if (userInfoService.isCurrentUserASuperDuperUser()) {
            return true;
        }
        if (projectId.equalsIgnoreCase(contextProjectId)) {
            return userInfoService.isCurrentUserAProjectAdmin();
        }
        return userAuthService.isUserProjectAdmin(caller, projectId, false);
    }

    private String toDateString(Long timestamp) {
        if (timestamp != null) {
            return DTF.print(timestamp);
        }

        return "";
    }
}
