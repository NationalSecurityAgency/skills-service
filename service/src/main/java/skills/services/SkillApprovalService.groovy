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
package skills.services

import callStack.profiler.Profile
import groovy.util.logging.Slf4j
import org.apache.commons.lang3.tuple.Pair
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import skills.UIConfigProperties
import skills.auth.UserInfo
import skills.auth.UserInfoService
import skills.auth.UserSkillsGrantedAuthority
import skills.controller.exceptions.ErrorCode
import skills.controller.exceptions.SkillException
import skills.controller.exceptions.SkillsValidator
import skills.controller.request.model.SkillApproverConfRequest
import skills.controller.result.model.*
import skills.notify.EmailNotifier
import skills.notify.Notifier
import skills.services.admin.SkillCatalogService
import skills.services.admin.UserCommunityService
import skills.services.events.SkillEventResult
import skills.services.events.SkillEventsService
import skills.services.settings.SettingsService
import skills.services.userActions.DashboardAction
import skills.services.userActions.DashboardItem
import skills.services.userActions.UserActionInfo
import skills.services.userActions.UserActionsHistoryService
import skills.storage.accessors.SkillDefAccessor
import skills.storage.model.*
import skills.storage.model.auth.RoleName
import skills.storage.repos.*
import skills.utils.InputSanitizer
import skills.utils.RetryUtil

@Service
@Slf4j
class SkillApprovalService {

    @Value('#{"${skills.config.ui.maxTagValueLengthInApprovalWorkloadConfig:15}"}')
    int maxTagValueLengthInApprovalWorkloadConfig

    @Value('#{"${skills.config.ui.maxTagKeyLengthInApprovalWorkloadConfig:15}"}')
    int maxTagKeyLengthInApprovalWorkloadConfig

    @Autowired
    SkillApprovalRepo skillApprovalRepo

    @Autowired
    SkillEventsService skillEventsService

    @Autowired
    LockingService lockingService

    @Autowired
    PlatformTransactionManager transactionManager

    @Autowired
    SkillDefRepo skillDefRepo

    @Autowired
    SkillRelDefRepo skillRelDefRepo

    @Autowired
    SkillDefAccessor skillDefAccessor

    @Autowired
    ProjDefRepo projDefRepo

    @Autowired
    UserAttrsRepo userAttrsRepo

    @Autowired
    SettingsService settingsService

    @Autowired
    UserInfoService userInfoService

    @Autowired
    EmailNotifier notifier

    @Autowired
    FeatureService featureService

    @Autowired
    SkillCatalogService skillCatalogService

    @Autowired
    SkillApprovalConfRepo skillApprovalConfRepo

    @Autowired
    AccessSettingsStorageService accessSettingsStorageService

    @Autowired
    UserRoleRepo userRoleRepo

    @Autowired
    UserCommunityService userCommunityService

    @Autowired
    UIConfigProperties uiConfigProperties

    @Autowired
    UserActionsHistoryService userActionsHistoryService

    static class ConfExistInfo {
        boolean projConfExist = false;
        boolean fallBackApprover = false
        boolean approverHasConf = false
    }

    @Profile
    private ConfExistInfo getConfExistForApprover(String projectId, String currentApproverId) {
        Boolean confExistForProject = skillApprovalConfRepo.confExistForProject(projectId)
        if (!confExistForProject) {
            return new ConfExistInfo()
        }

        List<String> usersConfiguredForFallback = skillApprovalConfRepo.getUsersConfiguredForFallback(projectId)
        boolean hasExplicitFallbackConfigured = usersConfiguredForFallback?.find { it.equalsIgnoreCase(currentApproverId)}

        Boolean approverHasConf = hasExplicitFallbackConfigured || skillApprovalConfRepo.confExistForApprover(projectId, currentApproverId)

        new ConfExistInfo(
                projConfExist: true,
                fallBackApprover: hasExplicitFallbackConfigured || (!approverHasConf && !usersConfiguredForFallback),
                approverHasConf: approverHasConf,
        )

    }

    TableResult getApprovals(String projectId, String userFilter, String skillFilter, boolean allRequests, PageRequest pageRequest) {
        String currentApproverId = userInfoService.currentUser.username
        ConfExistInfo confExistInfo = getConfExistForApprover(projectId, currentApproverId)

        if (!allRequests && confExistInfo.projConfExist) {
            if (confExistInfo.fallBackApprover) {
                Page<SkillApprovalRepo.SimpleSkillApproval> approvalPage = skillApprovalRepo.findFallbackApproverConf(projectId, userFilter, skillFilter, pageRequest)
                return buildApprovalsResult(projectId, approvalPage)
            } else if (confExistInfo.approverHasConf) {
                Page<SkillApprovalRepo.SimpleSkillApproval> approvalPage = skillApprovalRepo.findToApproveWithApproverConf(projectId, currentApproverId, userFilter, skillFilter, pageRequest)
                return buildApprovalsResult(projectId, approvalPage)
            }
            return new TableResult()
        }

        Page<SkillApprovalRepo.SimpleSkillApproval> approvalPage = skillApprovalRepo.findToApproveByProjectIdAndNotRejectedOrApproved(projectId, userFilter, skillFilter, pageRequest)

        ApproversInfo approversInfo = null
        if (allRequests) {
            if (!userInfoService.isCurrentUserAProjectAdmin() && !userInfoService.isCurrentUserASuperDuperUser()) {
                throw new SkillException("Only admins can view all requests", projectId, null, ErrorCode.AccessDenied)
            }

            List<String> assignedFallbackApprovers = skillApprovalConfRepo.getUsersConfiguredForFallback(projectId)
            List<String> implicitFallbackApprovers = assignedFallbackApprovers ? null : skillApprovalConfRepo.getImplicitFallbackApprovers(projectId)
            boolean areFallbackApproversAssigned = assignedFallbackApprovers?.size() > 0

            List<Integer> approvalRequestIds = approvalPage.getContent().collect { it.getApprovalId() }
            List<SkillApprovalRepo.ApproversForRequest> approversForRequests = skillApprovalRepo.findApproversForRequests(projectId, approvalRequestIds)

            approversInfo = new ApproversInfo(approversForRequests: approversForRequests, fallbackApprovers: areFallbackApproversAssigned ? assignedFallbackApprovers : implicitFallbackApprovers, areFallbackApproversAssigned: areFallbackApproversAssigned)
        }
        return buildApprovalsResult(projectId, approvalPage, approversInfo)
    }

    static class ApproversInfo {
        List<String> fallbackApprovers
        boolean areFallbackApproversAssigned
        List<SkillApprovalRepo.ApproversForRequest> approversForRequests
    }

    TableResult getApprovalsHistory(String projectId, String skillNameFilter, String userIdFilter, String approverUserIdFilter, PageRequest pageRequest) {
        UserInfo userInfo = userInfoService.currentUser
        boolean isApprover = userInfo.authorities?.find() {
            it instanceof UserSkillsGrantedAuthority && RoleName.ROLE_PROJECT_APPROVER == it.role?.roleName
        }
        String optionalApproverUserIdOrKeywordAll = isApprover ? userInfo.username.toLowerCase() : "All"

        Page<SkillApprovalRepo.SimpleSkillApproval> approvalPage = skillApprovalRepo.findApprovalsHistory(projectId, skillNameFilter, userIdFilter, approverUserIdFilter, optionalApproverUserIdOrKeywordAll, pageRequest)
        buildApprovalsResult(projectId, approvalPage)
    }

    private TableResult buildApprovalsResult(String projectId, Page<SkillApprovalRepo.SimpleSkillApproval> skillApprovalPage, ApproversInfo approversInfo = null) {
        List<SkillApprovalRepo.SimpleSkillApproval> approvalsFromDB = skillApprovalPage.getContent()


        Map<Integer, List<SkillApprovalRepo.ApproversForRequest>> approversByApprovalId = null
        if (approversInfo) {
            approversByApprovalId = approversInfo.approversForRequests.groupBy { SkillApprovalRepo.ApproversForRequest it -> it.getApprovalRequestId() }
        }

        List<SkillApprovalResult> approvals = approvalsFromDB.collect { SkillApprovalRepo.SimpleSkillApproval simpleSkillApproval ->
            List<SkillApprovalResult.ApproverForRequest> configuredApprovers = null
            if (approversInfo) {
                List<SkillApprovalRepo.ApproversForRequest> requestForThisRequest = approversByApprovalId[simpleSkillApproval.getApprovalId()]
                if (requestForThisRequest) {
                    List<Pair> allApproveItems = []
                    requestForThisRequest.each {
                        if (it.skillConfApproverUserId) {
                            allApproveItems.add(Pair.of(it.skillConfApproverUserId, 'Skill'))
                        }
                        if (it.userConfApproverUserId) {
                            allApproveItems.add(Pair.of(it.userConfApproverUserId, 'User'))
                        }
                        if (it.tagConfigApproverId) {
                            allApproveItems.add(Pair.of(it.tagConfigApproverId, it.tagConfigUserTagKey))
                        }
                    }
                    Map<String, List<Pair>> byApproverId = allApproveItems.groupBy { Pair it -> it.left?.toString() }
                    configuredApprovers = byApproverId.collect {
                        new SkillApprovalResult.ApproverForRequest(
                                approverUserId: it.key,
                                configuredTypes: it.value.collect { it.right.toString() }.unique()
                        )
                    }
                } else {
                    List<String> fallbackTypes = approversInfo.areFallbackApproversAssigned ? ['Assigned Fallback'] : ['Default Fallback']
                    configuredApprovers = approversInfo.fallbackApprovers.collect { new SkillApprovalResult.ApproverForRequest(approverUserId: it, configuredTypes: fallbackTypes) }
                }
            }

            new SkillApprovalResult(
                    id: simpleSkillApproval.getApprovalId(),
                    userId: simpleSkillApproval.getUserId(),
                    userIdForDisplay: simpleSkillApproval.getUserIdForDisplay(),
                    projectId: projectId,
                    subjectId: simpleSkillApproval.getSubjectId(),
                    skillId: simpleSkillApproval.getSkillId(),
                    groupId: simpleSkillApproval.getGroupId(),
                    skillName: InputSanitizer.unsanitizeName(simpleSkillApproval.getSkillName()),
                    requestedOn: simpleSkillApproval.getRequestedOn().time,
                    approverActionTakenOn: simpleSkillApproval.getApproverActionTakenOn()?.time,
                    rejectedOn: simpleSkillApproval.getRejectedOn()?.time,
                    requestMsg: simpleSkillApproval.getRequestMsg(),
                    message: simpleSkillApproval.getMessage(),
                    points: simpleSkillApproval.getPoints(),
                    approverUserId: simpleSkillApproval.getApproverUserId(),
                    approverUserIdForDisplay: simpleSkillApproval.getApproverUserIdForDisplay(),
                    configuredApprovers: configuredApprovers,
            )
        }

        enrichApproversWithUserIdForDisplay(approvals)

        Integer count = (Integer)skillApprovalPage.getTotalElements()
        TableResult tableResult = new TableResult(
                data: approvals,
                count: count,
                totalCount: count
        )

        return tableResult
    }

    private void enrichApproversWithUserIdForDisplay(List<SkillApprovalResult> approvals) {
        Set<String> approverIds = new HashSet<>();
        approvals.each {
            it.configuredApprovers?.each {
                approverIds.add(it.approverUserId)
            }
        }
        List<UserAttrsRepo.UserIdForDisplayPair> userIdForDisplayPairs = userAttrsRepo.findUserNameForDisplayByUserIds(approverIds.toList())
        Map<String, String> userIdForDisplayMap = userIdForDisplayPairs.collectEntries { [it.userId, it.userIdForDisplay] }
        approvals.each {
            it.configuredApprovers?.each {
                it.approverUserIdForDisplay = userIdForDisplayMap[it.approverUserId]
            }
        }
    }

    void approve(String projectId, List<Integer> approvalRequestIds, String approvalMsg) {
        processApprovalRequests(projectId, approvalRequestIds) { SkillApproval approval, SkillDef skillDef ->
            SkillEventResult res = skillEventsService.reportSkill(projectId, skillDef.skillId, approval.userId, false, approval.requestedOn,
                    new SkillEventsService.SkillApprovalParams(disableChecks: true, updatePerformedOn: approval.updatePerformedOn))
            log.debug('Approval for [{}] yielded: {}', approval.id, res)
            approval.message = approvalMsg
            approval.approverActionTakenOn = new Date()
            approval.approverUserId = userInfoService.currentUser.username
            sendApprovalNotifications(approval, skillDef, true)
        }
    }

    void reject(String projectId, List<Integer> approvalRequestIds, String rejectionMsg) {
        processApprovalRequests(projectId, approvalRequestIds) { SkillApproval approval, SkillDef skillDef ->
            Date now = new Date()
            approval.message = rejectionMsg
            approval.rejectedOn = now
            approval.approverActionTakenOn = now
            approval.approverUserId = userInfoService.currentUser.username
            sendApprovalNotifications(approval, skillDef, false)
        }
    }

    private void processApprovalRequests(String projectId, List<Integer> ids, Closure action) {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager)
        transaction.propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
        // A managed entity loaded here could be reused after waiting for locks with Open EntityManager in View.
        skillApprovalRepo.findApprovalCandidates(ids).each { SkillApprovalRepo.ApprovalCandidate candidate ->
            if (candidate.projectId != projectId) {
                throw new SkillException("Provided approval id [${candidate.id}] does not belong to [${projectId}]", projectId, null, ErrorCode.BadParam)
            }
            RetryUtil.retryPostgresDeadlockOnce("approval request [${candidate.id}] for project [${projectId}]") {
                transaction.executeWithoutResult {
                    // Another reviewer, conversion edit, or removal may have won while this action was waiting.
                    if (skillDefRepo.readAndLockSelfReportingType(candidate.skillRefId) == SkillDef.SelfReportingType.Approval.name()) {
                        lockingService.lockForLearnerProgress(candidate.userId)
                        lockingService.lockForSkillReporting(candidate.userId, projectId)
                        SkillApproval current = skillApprovalRepo.findById(candidate.id).orElse(null)
                        if (current && !current.approverActionTakenOn) {
                            action.call(current, skillDefRepo.findById(current.skillRefId).orElseThrow())
                        }
                    }
                }
            }
        }
    }

    List<LabelCountItem> getSelfReportStats(String projectId) {
        List<SkillApprovalRepo.SkillReportingTypeAndCount> drRes = skillApprovalRepo.skillCountsGroupedByApprovalType(projectId)

        List<LabelCountItem> res = drRes.collect {
            new LabelCountItem(
                    value: it.getType() ?: 'Disabled',
                    count: it.getCount()
            )
        }

        int numOfWorkLoadConf = skillApprovalConfRepo.countConfForProjectIncludingFallbackConf(projectId)
        res.add(new LabelCountItem(value: 'WorkloadConfig', count: numOfWorkLoadConf))

        return res
    }

    List<LabelCountItem> getSkillApprovalsStats(String projectId, List<String> skillIds) {
        SkillRequestApprovalStats stats = skillApprovalRepo.countSkillRequestApprovals(projectId, skillIds)
        return [
                new LabelCountItem(value: 'SkillApprovalsRequests', count: stats?.getPending() ?: 0),
                new LabelCountItem(value: 'SkillApprovalsRejected', count: stats?.getRejected() ?: 0),
                new LabelCountItem(value: 'SkillApprovalsApproved', count: stats?.getApproved() ?: 0)
        ]
    }

    Map<Integer, List<SkillApproval>> prepareApprovalConversions(List<Integer> skillRefIds) {
        if (!skillRefIds) {
            return [:]
        }
        // Block new approval requests before taking learner locks. For a batch, acquire
        // all definition locks and all affected learner locks before reporting any credit.
        skillRefIds.sort(false).each { Integer skillRefId -> skillDefRepo.lockForSelfReportingEdit(skillRefId) }
        List<SkillApprovalRepo.PendingConversionApproval> pending = skillApprovalRepo.findPendingConversionApprovals(skillRefIds)
        pending.collect { it.userId.toLowerCase(Locale.ROOT) }.unique().sort().each { String userId ->
            lockingService.lockForLearnerProgress(userId)
        }
        // Remove User may have deleted a request before we acquired its learner lock.
        return skillApprovalRepo.findAllById(pending*.id).groupBy { it.skillRefId }
    }

    @Profile
    void modifyApprovalsWhenSelfReportingTypeChanged(SkillDefParent existing, SkillDef.SelfReportingType incomingType,
                                                     List<SkillApproval> preparedApprovals = null) {
        if (existing.selfReportingType != SkillDef.SelfReportingType.Approval || existing.selfReportingType == incomingType) {
            return
        }

        if (!incomingType || incomingType == SkillDef.SelfReportingType.Quiz || incomingType == SkillDef.SelfReportingType.Video) {
            skillDefRepo.lockForSelfReportingEdit(existing.id)
            skillApprovalRepo.deleteByProjectIdAndSkillRefId(existing.projectId, existing.id)
        } else if (incomingType == SkillDef.SelfReportingType.HonorSystem) {
            List<SkillApproval> approvals = preparedApprovals == null ?
                    (prepareApprovalConversions([existing.id])[existing.id] ?: []) : preparedApprovals
            approvals.sort { it.requestedOn }.each { SkillApproval approval ->
                skillEventsService.reportSkill(existing.projectId, existing.skillId, approval.userId, false, approval.requestedOn,
                        new SkillEventsService.SkillApprovalParams(disableChecks: true, updatePerformedOn: approval.updatePerformedOn))
            }
            skillApprovalRepo.deleteConversionApprovals(existing.id)
        }
    }

    private void sendApprovalNotifications(SkillApproval skillApproval, SkillDef skillDefinition, boolean approved) {
        String publicUrl = featureService.getPublicUrl()
        if(!publicUrl) {
            return
        }

        UserAttrs userAttrs = userAttrsRepo.findByUserIdIgnoreCase(skillApproval.userId)
        if (!userAttrs.email) {
            return
        }

        UserInfo currentUser = userInfoService.getCurrentUser()
        String sender = currentUser.getEmail()

        String subjectId = skillRelDefRepo.findSubjectSkillIdByChildId(skillDefinition.id)

        ProjectSummaryResult projDef = projDefRepo.getProjectName(skillDefinition.projectId)
        Boolean isUcProject = userCommunityService.isUserCommunityOnlyProject(skillDefinition.projectId)
        Notifier.NotificationRequest request = new Notifier.NotificationRequest(
                userIds: [skillApproval.userId],
                type: Notification.Type.SkillApprovalResponse.toString(),
                keyValParams: [
                        approver     : userInfoService.currentUser.usernameForDisplay,
                        approved     : approved,
                        skillName    : skillDefinition.name,
                        skillId      : skillDefinition.skillId,
                        groupId        : skillDefinition.groupId,
                        subjectId    : subjectId,
                        projectName  : projDef.getProjectName(),
                        projectId    : skillDefinition.projectId,
                        publicUrl    : publicUrl,
                        replyTo      : sender,
                        communityHeaderDescriptor : isUcProject ? uiConfigProperties.ui.userCommunityRestrictedDescriptor : uiConfigProperties.ui.defaultCommunityDescriptor
                ],
        )
        notifier.sendNotification(request)
    }

    @Transactional
    ApproverConfResult configureApprover(String projectId, String approverId, SkillApproverConfRequest skillApproverConfRequest) {
        validateParamConsistency(skillApproverConfRequest)
        validateApproverAccess(projectId, approverId)
        validateNotFallbackApprover(projectId, approverId)
        validatePresenceOfFallbackApprover(approverId, projectId)

        SkillApprovalConf saved
        if (skillApproverConfRequest.userId) {
            String userId = userInfoService.lookupUserId(skillApproverConfRequest.userId);
            if(!userAttrsRepo.findByUserIdIgnoreCase(userId)) {
                throw new SkillException("Provided user id [${userId}] does not exist", projectId)
            }

            SkillApprovalConf found = skillApprovalConfRepo.findByProjectIdAndApproverUserIdAndUserId(projectId, approverId, userId)
            SkillsValidator.isTrue(!found, "Already exist for projectId=[${projectId}], approverId=[${approverId}], userId=[${userId}] already exist.")
            SkillApprovalConf conf = new SkillApprovalConf(projectId: projectId, approverUserId: approverId, userId: userId)
            skillApprovalConfRepo.save(conf)
            saved = skillApprovalConfRepo.findByProjectIdAndApproverUserIdAndUserId(projectId, approverId, userId)
            assert saved
        }
        else if (skillApproverConfRequest.userTagKey) {
            SkillsValidator.isNotBlank(skillApproverConfRequest.userTagValue, "userTagValue", projectId)
            SkillsValidator.isTrue(skillApproverConfRequest.userTagKey.size() <= maxTagKeyLengthInApprovalWorkloadConfig,
                    "userTagKey must be < $maxTagKeyLengthInApprovalWorkloadConfig")
            SkillsValidator.isTrue(skillApproverConfRequest.userTagValue.size() <= maxTagValueLengthInApprovalWorkloadConfig,
                "userTagValue must be < $maxTagValueLengthInApprovalWorkloadConfig")

            String userTagKey = skillApproverConfRequest.userTagKey
            String userTagValue = skillApproverConfRequest.userTagValue
            SkillApprovalConf found = skillApprovalConfRepo.findByProjectIdAndApproverUserIdAndUserTagKeyIgnoreCaseAndUserTagValueIgnoreCase(projectId, approverId, userTagKey, userTagValue)
            SkillsValidator.isTrue(!found, "Already exist for projectId=[${projectId}], approverId=[${approverId}], userTagKey=[${userTagKey}], userTagValue=[${userTagValue}] already exist.")
            SkillApprovalConf conf = new SkillApprovalConf(projectId: projectId, approverUserId: approverId, userTagKey: userTagKey, userTagValue: userTagValue)
            skillApprovalConfRepo.save(conf)
            saved = skillApprovalConfRepo.findByProjectIdAndApproverUserIdAndUserTagKeyIgnoreCaseAndUserTagValueIgnoreCase(projectId, approverId, userTagKey, userTagValue)
            assert saved
        }
        else if (skillApproverConfRequest.skillId) {
            SkillDef skillDef = skillDefAccessor.getSkillDef(projectId, skillApproverConfRequest.skillId, [SkillDef.ContainerType.Skill])
            SkillApprovalConf found = skillApprovalConfRepo.findByProjectIdAndApproverUserIdAndSkillRefId(projectId, approverId, skillDef.id)
            SkillsValidator.isTrue(!found, "Already exist for projectId=[${projectId}], approverId=[${approverId}], skillId=[${skillApproverConfRequest.skillId}] already exist.")
            SkillApprovalConf conf = new SkillApprovalConf(projectId: projectId, approverUserId: approverId, skillRefId: skillDef.id)
            skillApprovalConfRepo.save(conf)
            saved = skillApprovalConfRepo.findByProjectIdAndApproverUserIdAndSkillRefId(projectId, approverId, skillDef.id)
            assert saved
        }

        log.info("Saved {}", saved)
        SkillApprovalConfRepo.ApproverConfResult dbRes = skillApprovalConfRepo.findConfResultById(saved.id)

        UserAttrs userAttrs = userAttrsRepo.findByUserIdIgnoreCase(approverId)
        userActionsHistoryService.saveUserAction(new UserActionInfo(
                action: DashboardAction.Configure,
                item: DashboardItem.Approver,
                actionAttributes: skillApproverConfRequest,
                itemId: userAttrs?.userIdForDisplay ?: approverId,
                projectId: projectId,
        ))
        return convertToClientRes(dbRes)
    }

    private void validateParamConsistency(SkillApproverConfRequest skillApproverConfRequest) {
        if (skillApproverConfRequest.userId) {
            SkillsValidator.isTrue(!skillApproverConfRequest.skillId && !skillApproverConfRequest.userTagValue, "Must provide only one of the config params -> approvalConf.userId || approvalConf.skillId || approvalConf.userTagPattern")
        }
        if (skillApproverConfRequest.skillId) {
            SkillsValidator.isTrue(!skillApproverConfRequest.userId && !skillApproverConfRequest.userTagValue, "Must provide only one of the config params -> approvalConf.userId || approvalConf.skillId || approvalConf.userTagPattern")
        }
        if (skillApproverConfRequest.userTagValue) {
            SkillsValidator.isTrue(!skillApproverConfRequest.userId && !skillApproverConfRequest.skillId, "Must provide only one of the config params -> approvalConf.userId || approvalConf.skillId || approvalConf.userTagPattern")
        }
    }

    private static Closure<SkillApprovalConfRepo.ApproverConfResult> isFallBackConf = { SkillApprovalConfRepo.ApproverConfResult conf ->
        !conf.userId && !conf.userTagValue && !conf.userTagKey && !conf.skillId
    }
    @Profile
    private void validatePresenceOfFallbackApprover(String approverId, String projectId) {
        List<ApproverConfResult> existingProjectConf = skillApprovalConfRepo.findAllByProjectId(projectId)
        PageRequest pageRequest = PageRequest.of(0, Integer.MAX_VALUE)
        List<RoleName> roles = [RoleName.ROLE_PROJECT_ADMIN, RoleName.ROLE_PROJECT_APPROVER]
        List<UserRoleRepo.UserRoleWithAttrs> userRoles = userRoleRepo.findRoleWithAttrsByProjectIdAndUserRoles(projectId, roles, pageRequest)
        List<String> allApprovers = userRoles.collect { it.role.userId }
        boolean hasFallBackApprover = existingProjectConf.find(isFallBackConf)
        if (!hasFallBackApprover) {
            // must have at 1 implicit fallback approver
            Set<String> existingApprovers = existingProjectConf.collect { it.approverUserId }.toSet()
            List<String> implicitFallbackApprovers = allApprovers.findAll({ !existingApprovers.contains(it) && it != approverId })
            if (!implicitFallbackApprovers) {
                throw new SkillException("Must have a least 1 fallback implicit or explicit approver. This operation will assign the last approver [${approverId}] away from fallback duties, which is sadly not allowed.", projectId, null, ErrorCode.BadParam)
            }
        }
    }

    @Profile
    private void validateApproverAccess(String projectId, String approverId) {
        List<UserRoleRes> requestedApproverRoles = accessSettingsStorageService.getUserRolesForProjectIdAndUserId(projectId, approverId)
        List<RoleName> validRoleNames = [RoleName.ROLE_PROJECT_APPROVER, RoleName.ROLE_PROJECT_ADMIN, RoleName.ROLE_SUPER_DUPER_USER]
        boolean hasValidRole = requestedApproverRoles?.find({ validRoleNames.contains(it.roleName) })
        if (!hasValidRole) {
            throw new SkillException("Approver [${approverId}] does not have permission to approve for the project [${projectId}]", projectId, null, ErrorCode.AccessDenied)
        }
    }

    int countApprovalsForProject(String projectId) {
        return skillApprovalConfRepo.countConfForProject(projectId)
    }

    List<ApproverConfResult> getProjectApproverConf(String projectId) {
        List<SkillApprovalConfRepo.ApproverConfResult> approverConfResults = skillApprovalConfRepo.findAllByProjectId(projectId)
        List<ApproverConfResult> res = approverConfResults.collect {
            convertToClientRes(it)
        }
        return res?.sort({ it.id })
    }

    private ApproverConfResult convertToClientRes(SkillApprovalConfRepo.ApproverConfResult it) {
        new ApproverConfResult(
                id: it.getId(),
                approverUserId: it.getApproverUserId(),
                userIdForDisplay: it.getUserIdForDisplay(),
                userId: it.getUserId(),
                userTagKey: it.getUserTagKey(),
                userTagValue: it.getUserTagValue(),
                skillName: it.getSkillName(),
                skillId: it.getSkillId(),
                updated: it.getUpdated()
        )
    }

    @Transactional
    void deleteApproverConfId(String projectId, Integer approverConfId) {
        Optional<SkillApprovalConf> found = skillApprovalConfRepo.findById(approverConfId)
        if (found?.isPresent()) {
            SkillApprovalConf approvalConf = found.get()
            if (approvalConf.projectId != projectId) {
                throw new SkillException("You are not authorized to delete approval with id [${approverConfId}]", projectId, null, ErrorCode.AccessDenied)
            }
            skillApprovalConfRepo.delete(approvalConf)

            UserAttrs userAttrs = userAttrsRepo.findByUserIdIgnoreCase(approvalConf.approverUserId)
            String skillId
            if (approvalConf.skillRefId) {
                Optional<SkillDef> skillDefOptional = skillDefRepo.findById(approvalConf.skillRefId)
                if (skillDefOptional.isPresent()) {
                    skillId = skillDefOptional.get().skillId
                }
            }
            userActionsHistoryService.saveUserAction(new UserActionInfo(
                    action: DashboardAction.RemoveConfiguration,
                    item: DashboardItem.Approver,
                    itemId: userAttrs?.userIdForDisplay ?: approvalConf.approverUserId,
                    projectId: projectId,
                    actionAttributes: [
                            approverUserId: approvalConf.approverUserId,
                            userId: approvalConf.userId,
                            userTagKey: approvalConf.userTagKey,
                            userTagValue: approvalConf.userTagValue,
                            skillId: skillId,
                    ]
            ))
            log.info("Removed {}", approvalConf)
        } else {
            log.warn("Failed to find SkillApprovalConf with id [{}]", approverConfId)
        }
    }

    @Transactional
    void deleteApproverForProject(String projectId, String approverUserId) {
        long numRemoved = skillApprovalConfRepo.deleteByProjectIdAndApproverUserId(projectId, approverUserId)
        log.info("Removed [{}]approver [{}] conf for [{}]", numRemoved, approverUserId, projectId)
    }

    @Transactional
    ApproverConfResult configureFallBackApprover(String projectId, String approverId) {
        validateApproverAccess(projectId, approverId)
        validateNotFallbackApprover(projectId, approverId)

        long count = skillApprovalConfRepo.countByProjectIdAndApproverUserId(projectId, approverId)
        if (count > 0) {
            throw new SkillException("Cannot configure fallback approver since this approver already has existing workload config. Approver Id = [${approverId}]", projectId, null, ErrorCode.BadParam)
        }

        SkillApprovalConf conf = new SkillApprovalConf(projectId: projectId, approverUserId: approverId)
        skillApprovalConfRepo.save(conf)
        SkillApprovalConf saved = skillApprovalConfRepo.findByProjectIdAndApproverUserIdAndRestAttributesAreNull(projectId, approverId)
        assert saved

        log.info("Saved {}", saved)
        SkillApprovalConfRepo.ApproverConfResult dbRes = skillApprovalConfRepo.findConfResultById(saved.id)
        UserAttrs approverUserAttrs = userAttrsRepo.findByUserIdIgnoreCase(dbRes.approverUserId)

        userActionsHistoryService.saveUserAction(new UserActionInfo(
                action: DashboardAction.Configure,
                item: DashboardItem.Approver,
                actionAttributes: [
                        fallbackApprover: true,
                ],
                itemId: approverUserAttrs?.userIdForDisplay ?: dbRes.approverUserId,
                projectId: projectId,
        ))
        return convertToClientRes(dbRes)
    }

    private void validateNotFallbackApprover(String projectId, String approverId) {
        SkillApprovalConf found = skillApprovalConfRepo.findByProjectIdAndApproverUserIdAndRestAttributesAreNull(projectId, approverId);
        if (found) {
            throw new SkillException(" [${approverId}] is already a fallback approver.", projectId, null, ErrorCode.BadParam)
        }
    }
}
