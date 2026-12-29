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

import groovy.transform.ToString
import groovy.util.logging.Slf4j
import org.apache.commons.lang3.StringUtils
import org.hibernate.engine.jdbc.proxy.BlobProxy
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Lazy
import org.springframework.http.MediaType
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.util.unit.DataSize
import org.springframework.web.multipart.MultipartFile
import skills.auth.ProjectProxyAttachmentAccess
import skills.auth.ProjectQuizAccess
import skills.auth.UserAuthService
import skills.auth.UserInfo
import skills.auth.UserInfoService
import skills.controller.exceptions.AttachmentValidator
import skills.controller.exceptions.ErrorCode
import skills.controller.exceptions.SkillException
import skills.controller.exceptions.SkillsValidator
import skills.controller.result.model.UploadAttachmentResult
import skills.services.admin.InviteOnlyProjectService
import skills.services.admin.UserCommunityService
import skills.storage.model.Attachment
import skills.storage.model.UserQuizAttempt
import skills.storage.repos.AttachmentRepo
import skills.storage.repos.SkillDefWithExtraRepo
import skills.storage.repos.UserQuizAttemptRepo

import java.util.regex.Pattern

@Slf4j
@Service
class AttachmentService {

    private static final Pattern UUID_PATTERN = ~/\[.*?\]\(\/api\/download\/([^\)\r\n]*)\)/

    @Autowired
    AttachmentRepo attachmentRepo

    @Autowired
    UserInfoService userInfoService

    @Autowired
    SkillDefWithExtraRepo skillDefWithExtraRepo

    @Autowired
    UserCommunityService userCommunityService

    @Autowired
    InviteOnlyProjectService inviteOnlyProjectService

    @Autowired
    @Lazy
    ProjectProxyAttachmentAccess projectProxyAttachmentAccess

    @Autowired
    @Lazy
    ProjectQuizAccess projectQuizAccess

    @Autowired
    UserQuizAttemptRepo userQuizAttemptRepo

    @Autowired
    @Lazy
    UserAuthService userAuthService

    @Value('${skills.config.allowedAttachmentMimeTypes}')
    List<MediaType> allowedAttachmentMimeTypes;

    @Value('${skills.config.maxAttachmentSize:10MB}')
    DataSize maxAttachmentSize;

    @Transactional
    UploadAttachmentResult saveAttachment(MultipartFile file,
                                          String projectId,
                                          String quizId,
                                          String skillId,
                                          Integer quizAttemptId = null) {
        boolean isAtLeastOneIdPresent = !StringUtils.isBlank(projectId) || !StringUtils.isBlank(quizId) || !StringUtils.isBlank(skillId);
        SkillsValidator.isTrue(isAtLeastOneIdPresent,
                "Attachment must be associated to either a projectId or a quizId or a skillId");

        AttachmentValidator.isWithinMaxAttachmentSize(file.getSize(), maxAttachmentSize);
        AttachmentValidator.isAllowedAttachmentMimeType(file.getContentType(), allowedAttachmentMimeTypes);

        String userId = userInfoService.getCurrentUserId();
        String uuid = UUID.randomUUID().toString()

        Attachment attachment = new Attachment(
                filename: file.originalFilename,
                contentType: file.contentType,
                uuid: uuid,
                size: file.size,
                userId: userId,
                projectId: projectId,
                quizId: quizId,
                quizAttemptId: quizAttemptId,
                skillId: skillId)
        attachment.setContent(BlobProxy.generateProxy(file.inputStream, file.size))
        persistAttachment(attachment);
        return new UploadAttachmentResult(
                filename: file.originalFilename,
                contentType: file.contentType,
                href: "/api/download/${uuid}",
                uuid: uuid,
                size: file.size,
                userId: userId,
                projectId: projectId,
                quizId: quizId,
                skillId: skillId,
        )
    }

    private void validateUCRules(Attachment attachment, String newProjectId, String newQuizId, String newSkillId) {
        if (userCommunityService.isUserCommunityConfigured()) {
            boolean isFromUC = false
            if (attachment.projectId) {
                isFromUC = userCommunityService.isUserCommunityOnlyProject(attachment.projectId)
            }
            if (!isFromUC && attachment.quizId) {
                isFromUC = userCommunityService.isUserCommunityOnlyQuiz(attachment.quizId)
            }
            if (!isFromUC && attachment.skillId && !attachment.projectId) {
                isFromUC = userCommunityService.isUserCommunityOnlyGlobalBadge(attachment.skillId)
            }

            if (isFromUC && !newProjectId && !newQuizId && !newSkillId) {
                log.warn("Cannot copy attachment with uuid=[${attachment.uuid}], projectId=[${attachment.projectId}] quizId=[${attachment.quizId}] to a non-UC destination")
                throw new SkillException("Not authorized to copy the attachment", ErrorCode.AccessDenied)
            }

            boolean toUC = false
            if (newProjectId) {
                toUC = userCommunityService.isUserCommunityOnlyProject(newProjectId)
            }
            if (!toUC && !newProjectId && newSkillId) {
                toUC = userCommunityService.isUserCommunityOnlyGlobalBadge(newSkillId)
            }
            if (!toUC && newQuizId) {
                toUC = userCommunityService.isUserCommunityOnlyQuiz(newQuizId)
            }

            if (isFromUC && !toUC) {
                throw new SkillException("Not allowed to copy attachments with uuid=[${attachment.uuid}]", null, null, ErrorCode.AccessDenied)
            }

            if (toUC || isFromUC) {
                String userId = userInfoService.getCurrentUserId();
                if (!userCommunityService.isUserCommunityMember(userId)) {
                    log.warn("User attempted to copy attachment with uuid=[${attachment.uuid}] from projectId=[${attachment.projectId}],skillId=[${attachment.skillId}],quizId=[${attachment.quizId}] TO projectId=[${newProjectId}],skillId=[${newSkillId}]quizId=[${newQuizId}] but user is not UC member")
                    throw new SkillException("Not authorized to copy the attachment", ErrorCode.AccessDenied)
                }
            }
        }
    }

    @Transactional(readOnly = true)
    void validateCurrentUserCanReadAttachmentsInMarkdown(String markdown) {
        List<String> attachmentUuids = findAttachmentUuids(markdown)
        if (!attachmentUuids) {
            return
        }

        List<Attachment> attachments = attachmentRepo.findByUuidIn(attachmentUuids)
        if (attachments.size() != attachmentUuids.size()) {
            throw new SkillException('Not authorized to reference the attachment', ErrorCode.AccessDenied)
        }
        attachments.each { Attachment attachment ->
            validateCurrentUserCanReadSourceAttachment(attachment, 'reference')
        }
    }

    private void validateCurrentUserCanReadSourceAttachment(Attachment attachment, String action = 'copy') {
        UserInfo caller = userInfoService.currentUser
        authorizeQuizAnswerAttachment(attachment, caller)
        if (caller?.proxied && !projectProxyAttachmentAccess.canReadSource(caller, attachment.uuid)) {
            throw new AccessDeniedException('The source attachment is outside the project token scope')
        }

        if (attachment.projectId &&
                inviteOnlyProjectService.isInviteOnlyProject(attachment.projectId)) {
            String userId = caller?.username

            boolean canAccess = inviteOnlyProjectService.isPrivateProjRoleOrAdminRole(attachment.projectId, userId)
                    || userInfoService.isCurrentUserASuperDuperUser()

            if (!canAccess) {
                log.warn("User [{}] attempted to {} an attachment uuid=[{}] from inaccessible project [{}]",
                        userId, action, attachment.uuid, attachment.projectId
                )
                throw new SkillException("Not authorized to ${action} the attachment", ErrorCode.AccessDenied)
            }
        }
    }

    private void authorizeQuizAnswerAttachment(Attachment attachment, UserInfo caller) {
        if (attachment.quizAttemptId == null) {
            return
        }
        UserQuizAttempt attempt = userQuizAttemptRepo.findById(attachment.quizAttemptId.longValue()).orElse(null)
        if (!attempt || !caller?.username ||
                (!caller.username.equalsIgnoreCase(attempt.userId) && !userAuthService.canReviewQuiz(caller, attachment.quizId))) {
            throw new AccessDeniedException('Access is denied')
        }
        projectQuizAccess.authorizeAttempt(caller, attachment.quizId, attempt)
        if (userCommunityService.isUserCommunityOnlyQuiz(attachment.quizId) && !userCommunityService.isUserCommunityMember(caller.username)) {
            throw new AccessDeniedException('Access is denied')
        }
    }

    @Transactional
    Attachment copyAttachmentWithNewUuid(Attachment attachment, String newProjectId = null, String newQuizId = null, String skillId = null,
                                         Integer quizAttemptId = null) {
        validateCurrentUserCanReadSourceAttachment(attachment)
        validateUCRules(attachment, newProjectId, newQuizId, skillId)
        Attachment res = constructNewAttachmentWithNewUuid(attachment, newProjectId, newQuizId, skillId)
        res.quizAttemptId = quizAttemptId
        persistAttachment(res)
        return res
    }

    static Attachment constructNewAttachmentWithNewUuid(Attachment attachment, String newProjectId = null, String newQuizId = null, String newSkillId = null) {
        boolean isAtLeastOneIdPresent = !StringUtils.isBlank(newProjectId) || !StringUtils.isBlank(newQuizId) || !StringUtils.isBlank(newSkillId);
        if (!isAtLeastOneIdPresent) {
            throw new SkillException("Must provide projectId, quizId or skillId when creating a new attachment from another attachment uuid=[${attachment?.uuid}]", ErrorCode.BadParam)
        }

        String uuid = UUID.randomUUID().toString()
        Attachment res = new Attachment(
                filename: attachment.filename,
                contentType: attachment.contentType,
                uuid: uuid,
                size: attachment.size,
                userId: attachment.userId,
                projectId: newProjectId,
                quizId: newQuizId,
                skillId: newSkillId,
                content: attachment.content
        )
        return res
    }


    @Transactional(readOnly = true)
    Attachment getAttachment(String uuid) {
        return attachmentRepo.findByUuid(uuid)
    }

    @Transactional(readOnly = true)
    Attachment getAttachmentForDownload(String uuid) {
        Attachment attachment = attachmentRepo.findByUuid(uuid)
        if (attachment) {
            authorizeQuizAnswerAttachment(attachment, userInfoService.currentUser)
        }
        return attachment
    }

    @Transactional
    Integer deleteGlobalBadgeAttachments(String globalBadgeId) {
        return attachmentRepo.deleteBySkillIdAndProjectIdIsNull(globalBadgeId)
    }

    @Transactional
    String copyAttachmentsForIncomingDescription(String description, String projectId, String skillId, String quizId, boolean doNotSaveSkillId = false) {
        String res = description
        if (description) {
            List<String> attachmentUuids = findAttachmentUuids(description)
            Map<String, Attachment> attachmentsByUuid =
                    attachmentRepo.findByUuidIn(attachmentUuids).collectEntries {
                        [(it.uuid): it]
                    }
            attachmentUuids?.each { String uuid ->
                Attachment attachment = attachmentsByUuid[uuid]
                if (attachment) {
                    boolean isProjDifferent = projectId && attachment.projectId && projectId != attachment.projectId
                    boolean isQuizDifferent = quizId && attachment.quizId && quizId != attachment.quizId
                    boolean isSkillDifferent = projectId && attachment.skillId != skillId
                    boolean onlyDestSkillId = skillId && (!projectId && !quizId)
                    boolean isOnlyDestSkillIdDifferent = onlyDestSkillId && (attachment.quizId || attachment.projectId || (attachment.skillId && attachment.skillId?.equalsIgnoreCase(skillId)))

                    if (attachment.quizAttemptId != null || isProjDifferent || isQuizDifferent || isSkillDifferent || isOnlyDestSkillIdDifferent) {
                        // skill id will be updated later in the stack
                        // cannot set it here as skill was not saved yet
                        Attachment newAttachment = copyAttachmentWithNewUuid(attachment, projectId, quizId, doNotSaveSkillId ? null : skillId)
                        res = res.replace("(/api/download/${attachment.uuid})", "(/api/download/${newAttachment.uuid})")
                    }
                } else {
                    log.warn("updateAttachmentsInIncomingDescription: failed to find attachment with uuid: [${uuid}]. method params are projectId=[${projectId}], skillId=[${skillId}], quizId=[${quizId}]")
                }
            }
        }

        return res
    }

    static class CopyAttachmentRes {
        boolean updated = false
        String markdown = ""
    }
    @ToString(includeNames = true)
    static class CopyAttachmentReq {
        String markdown

        String projectId
        String originalSkillId
        String newSkillId

        String quizId
        String originalQuizId
        Integer questionId = -1
        Integer attemptId = -1
        Integer answerAttemptId = -1
    }

    @Transactional
    CopyAttachmentRes updateAttachmentsAttrsBasedOnUuidsInMarkdown(String markdown, String projectId, String quizId, String originalSkillId, String newSkillId = null) {
        return updateAttachmentsAttrsBasedOnUuidsInMarkdown(new CopyAttachmentReq(
                markdown: markdown,
                projectId: projectId,
                quizId: quizId,
                originalSkillId: originalSkillId,
                newSkillId: newSkillId
        ))
    }

    @Transactional
    CopyAttachmentRes updateAttachmentsAttrsBasedOnUuidsInMarkdown(CopyAttachmentReq attachmentReq) {
        String newSkillId = attachmentReq.newSkillId ?: attachmentReq.originalSkillId
        Integer destinationAttemptId = attachmentReq.attemptId > -1 ? attachmentReq.attemptId : null
        CopyAttachmentRes res = new CopyAttachmentRes(markdown: attachmentReq.markdown)
        if (res.markdown) {
            List<String> attachmentUuids = findAttachmentUuids(res.markdown)
            Map<String, Attachment> attachmentsByUuid =
                    attachmentRepo.findByUuidIn(attachmentUuids).collectEntries {
                        [(it.uuid): it]
                    }
            attachmentUuids?.each { String uuid ->
                Attachment attachment = attachmentsByUuid[uuid]
                if (attachment) {
                    boolean isFromProj = StringUtils.isNotBlank(attachment.projectId)
                    boolean isFromGb = StringUtils.isNotBlank(attachment.skillId) && !isFromProj
                    boolean isFromQuiz =  StringUtils.isNotBlank(attachment.quizId)

                    boolean isToProj = StringUtils.isNotBlank(attachmentReq.projectId)
                    boolean isToGb = StringUtils.isNotBlank(attachmentReq.newSkillId) && !isToProj
                    boolean isToQuiz =  StringUtils.isNotBlank(attachmentReq.quizId)

                    boolean isBetweenDomains = (isFromProj && (isToGb || isToQuiz))
                            || (isFromGb && (isToQuiz || isToProj)
                            || (isFromQuiz) && (isToGb || isToProj))


                    boolean isProjDifferent = isToProj && isFromProj && attachmentReq.projectId != attachment.projectId
                    boolean isSkillIdMissing = !isFromQuiz && isToProj && isFromProj && attachment.projectId == attachmentReq.projectId && !attachment.skillId && attachmentReq.originalSkillId
                    if (!isBetweenDomains && isSkillIdMissing) {
                        // check if the attachment is used by another non-skill description
                        if (attachmentRepo.isAttachmentUsedInProjDesc(attachment.uuid)) {
                            isSkillIdMissing = false
                        }
                    }

                    boolean isSkillDifferent = !isSkillIdMissing && isToProj && attachment.skillId != attachmentReq.originalSkillId
                    boolean onlyDestSkillId = !isSkillIdMissing && attachmentReq.originalSkillId && (!attachmentReq.projectId && !attachmentReq.quizId)
                    boolean isOnlyDestSkillIdDifferent = onlyDestSkillId && (attachment.quizId || attachment.projectId || (attachment.skillId && !attachment.skillId?.equalsIgnoreCase(attachmentReq.originalSkillId)))

                    String quizIdToCompare = attachmentReq.originalQuizId ?: attachmentReq.quizId
                    boolean isQuizDifferent = isFromQuiz && isToQuiz && quizIdToCompare != attachment.quizId
                    if (!isBetweenDomains && !isQuizDifferent && isToQuiz) {
                        isQuizDifferent = attachmentRepo.isAttachmentUsedInAnotherQuestion(attachment.uuid, attachmentReq.questionId)
                           || ((attachmentReq.questionId > -1 || attachmentReq.attemptId > -1) && attachmentRepo.isAttachmentInQuizDescription(attachment.uuid))
                            || attachmentRepo.isAttachmentInAnotherQuizTextInputAnswer(attachment.uuid, attachmentReq.answerAttemptId)
                    }

                    boolean isAttemptDifferent = attachment.quizAttemptId != null && attachment.quizAttemptId != destinationAttemptId
                    if (isBetweenDomains || isProjDifferent || isQuizDifferent || isSkillDifferent || isOnlyDestSkillIdDifferent || isAttemptDifferent) {
                        // skill id will be updated later in the stack
                        // cannot set it here as skill was not saved yet
                        Attachment newAttachment = copyAttachmentWithNewUuid(attachment, attachmentReq.projectId, attachmentReq.quizId, newSkillId, destinationAttemptId)
                        res.markdown = res.markdown.replace("(/api/download/${attachment.uuid})", "(/api/download/${newAttachment.uuid})")
                        res.updated = true
                    } else if (attachment.quizAttemptId != null) {
                        authorizeQuizAnswerAttachment(attachment, userInfoService.currentUser)
                    }

                    // only override if skill is not already set
                    // this can happen if user copy-and-pasted description
                    if (isSkillIdMissing) {
                        attachment.setSkillId(newSkillId)
                        persistAttachment(attachment)
                    }
                } else {
                    log.warn("updateAttachmentsAttrsBasedOnUuidsInMarkdown: failed to find attachment with uuid=[${uuid}], attachmentReq=[${attachmentReq}]")
                }
            }
        }

        return res
    }

    List<String> findAttachmentUuids(String description) {
        if (description) {
            return UUID_PATTERN.matcher(description).findAll().collect { it[1] }.unique()
        }
        return []
    }

    CustomValidationResult validateIfAttachmentsAreAllowedToBeCopied(String description, String projectId, String quizId, String globalBadgeId) {
        if (projectId && quizId) {
            throw new IllegalStateException("must not supply both projectId[${projectId}] and quizId[${quizId}]")
        }

        if (userCommunityService.isUserCommunityConfigured() && description && (projectId || quizId || globalBadgeId)) {
            def matcher = UUID_PATTERN.matcher(description)

            boolean foundMatch = matcher.find()
            if (foundMatch) {
                Boolean isDestProjNotUC = projectId ? !userCommunityService.isUserCommunityOnlyProject(projectId) : false
                Boolean isDestQuizNotUC = quizId ? !userCommunityService.isUserCommunityOnlyQuiz(quizId) : false
                Boolean isDestGbNotUC = globalBadgeId ? !userCommunityService.isUserCommunityOnlyGlobalBadge(globalBadgeId) : false
                boolean destinationIsNonUC = (isDestProjNotUC || isDestQuizNotUC || isDestGbNotUC)

                if (destinationIsNonUC) {
                    do {
                        String fullMatch = matcher.group(0)
                        String uuid = matcher.group(1)

                        Attachment attachment = attachmentRepo.findByUuid(uuid)
                        if (attachment?.projectId && userCommunityService.isUserCommunityOnlyProject(attachment.projectId)) {
                            return createLinkNotAllowedValidationRes(fullMatch)
                        }
                        if (attachment?.quizId && userCommunityService.isUserCommunityOnlyQuiz(attachment.quizId)) {
                            return createLinkNotAllowedValidationRes(fullMatch)
                        }
                        if (attachment?.skillId && !attachment?.projectId && !attachment?.quizId && userCommunityService.isUserCommunityOnlyGlobalBadge(attachment.skillId)) {
                            return createLinkNotAllowedValidationRes(fullMatch)
                        }
                        foundMatch = matcher.find()
                    } while( foundMatch)
                }
            }
        }
        // Return valid result as placeholder - implement your actual validation
        return CustomValidationResult.valid()
    }

    private CustomValidationResult createLinkNotAllowedValidationRes(String fullMatch) {
        String linkName = extractNameFromDownloadLink(fullMatch)
        return new CustomValidationResult(valid: false, msg: "Attachment [$linkName] is not allowed to be copied")
    }

    private String extractNameFromDownloadLink(String downloadLink) {
        // Extract the link name by removing the markdown link syntax
        // Format: [<name>](/api/download/<uuid>)
        String linkName = downloadLink.replaceFirst(/\[/, "").replaceFirst(/\](.*)/, "")
        return linkName
    }

    void persistAttachment(Attachment attachment) {
        attachmentRepo.save(attachment)
    }

    boolean doesAttachmentExistInProjectAndLinkedToASkillId(String attachmentUuid, String projectId) {
        return attachmentRepo.existsByUuidAndProjectIdIgnoreCaseAndSkillIdNotNull(attachmentUuid, projectId)
    }

    int updateGlobalBadgeId(String oldGlobalBadgeId, String newGlobalBadgeId) {
        return attachmentRepo.updateAttachmentsSkillIdWhereProjectIsNull(oldGlobalBadgeId, newGlobalBadgeId)
    }
}
