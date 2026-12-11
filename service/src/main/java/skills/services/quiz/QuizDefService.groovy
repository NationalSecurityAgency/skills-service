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
package skills.services.quiz

import callStack.profiler.Profile
import tools.jackson.databind.ObjectMapper
import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import groovy.util.logging.Slf4j
import org.apache.commons.lang3.StringUtils
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import skills.PublicProps
import skills.auth.UserInfo
import skills.auth.UserInfoService
import skills.controller.PublicPropsBasedValidator
import skills.controller.exceptions.ErrorCode
import skills.controller.exceptions.QuizValidator
import skills.controller.exceptions.SkillException
import skills.controller.exceptions.SkillQuizException
import skills.controller.request.model.*
import skills.controller.result.model.*
import skills.metrics.UserTagMetricsValidator
import skills.quizLoading.QuizAssociatedSkillsService
import skills.quizLoading.QuizSettings
import skills.services.*
import skills.services.admin.DataIntegrityExceptionHandlers
import skills.services.admin.ServiceValidatorHelper
import skills.services.admin.UserCommunityService
import skills.services.attributes.QuestionAttrs
import skills.services.attributes.QuizAttrs
import skills.services.attributes.SkillVideoAttrs
import skills.services.attributes.SlidesAttrs
import skills.services.slides.QuizAttrsStore
import skills.services.userActions.DashboardAction
import skills.services.userActions.DashboardItem
import skills.services.userActions.UserActionInfo
import skills.services.userActions.UserActionsHistoryService
import skills.services.video.QuizVideoService
import skills.storage.model.*
import skills.storage.model.auth.RoleName
import skills.storage.repos.*
import skills.tasks.config.TaskConfig
import skills.utils.InputSanitizer
import skills.utils.Props

import static org.springframework.data.domain.Sort.Direction.DESC

@Service
@Slf4j
class QuizDefService {

    @Value('${skills.config.ui.usersTableAdditionalUserTagKey:""}')
    String usersTableAdditionalUserTagKey

    @Autowired
    UserTagMetricsValidator userTagMetricsValidator

    @Autowired
    UserInfoService userInfoService

    @Autowired
    QuizDefRepo quizDefRepo

    @Autowired
    QuizQuestionDefRepo quizQuestionRepo

    @Autowired
    UserQuizAttemptRepo userQuizAttemptRepo

    @Autowired
    UserQuizQuestionAttemptRepo userQuizQuestionAttemptRepo

    @Autowired
    UserQuizAnswerAttemptRepo userQuizAnswerAttemptRepo

    @Autowired
    UserQuizAnswerGradedRepo userQuizAnswerGradedRepo

    @Autowired
    QuizAnswerDefRepo quizAnswerRepo

    @Autowired
    QuizSettingsRepo quizSettingsRepo

    @Autowired
    QuizSettingsService quizSettingsService

    @Autowired
    LockingService lockingService

    @Autowired
    CustomValidator customValidator

    @Autowired
    QuizDefWithDescRepo quizDefWithDescRepo

    @Autowired
    QuizDefWithDescAndAttrsRepo quizDefWithDescAndAttrsRepo

    @Autowired
    ServiceValidatorHelper serviceValidatorHelper

    @Autowired
    CreatedResourceLimitsValidator createdResourceLimitsValidator

    @Autowired
    AccessSettingsStorageService accessSettingsStorageService

    @Autowired
    PublicPropsBasedValidator propsBasedValidator

    @Autowired
    PublicProps publicProps

    @Autowired
    UserAttrsRepo userAttrsRepo

    @Autowired
    UserTagRepo userTagRepo

    @Autowired
    QuizToSkillDefRepo quizToSkillDefRepo

    @Autowired
    SkillEventAdminService skillEventAdminService

    @Autowired
    UserPerformedSkillRepo userPerformedSkillRepo

    @Autowired
    AttachmentService attachmentService

    @Autowired
    QuizAttrsStore quizAttrsStore

    @Autowired
    UserActionsHistoryService userActionsHistoryService

    @Autowired
    UserCommunityService userCommunityService

    @Autowired
    QuizAssociatedSkillsService quizAssociatedSkillsService

    @Autowired
    QuizVideoService quizVideoService

    @Autowired
    TaskConfig taskConfig

    JsonSlurper jsonSlurper = new JsonSlurper()

    @Transactional(readOnly = true)
    List<QuizDefResult> getCurrentUsersQuizDefs() {
        UserInfo userInfo = userInfoService.currentUser
        Boolean isCommunityMember = userCommunityService.isUserCommunityMember(userInfo.username);
        String userId = userInfo.username?.toLowerCase()
        List<QuizDefResult> res = []

        List<QuizDefRepo.QuizDefBasicResult> fromDb = quizDefRepo.getQuizDefSummariesByUser(userId)
        if (fromDb) {
            if (!isCommunityMember) {
                fromDb = fromDb.findAll { !Boolean.valueOf(it.userCommunityEnabled) }
            }
            fromDb = fromDb.sort { a, b -> b.created <=> a.created }
            res.addAll(fromDb.collect { convert(it, isCommunityMember) })
        }
        return res
    }

    @Transactional(readOnly = true)
    QuizDefResult getQuizDef(String quizId) {
        assert quizId
        QuizDefWithDescription quizDefWithDescription = quizDefWithDescRepo.findByQuizIdIgnoreCase(quizId)
        return convert(quizDefWithDescription)
    }

    @Profile
    private UserQuizAttempt findUserQuizAttempt(int quizAttemptId) {
        Optional<UserQuizAttempt> optionalUserQuizAttempt = userQuizAttemptRepo.findById(quizAttemptId)
        if (!optionalUserQuizAttempt.isPresent()) {
            throw new SkillQuizException("Provided quiz attempt id [${quizAttemptId}] does not exist", ErrorCode.BadParam)
        }
        return optionalUserQuizAttempt.get()
    }

    @Transactional(readOnly = true)
    QuizDefSummaryResult getQuizDefSummary(String quizId) {
        assert quizId
        QuizDefRepo.QuizDefSummaryRes dbRes = quizDefRepo.getQuizDefSummary(quizId)
        UserInfo userInfo = userInfoService.currentUser
        Boolean isCommunityMember = userCommunityService.isUserCommunityMember(userInfo.username);
        String quizName = InputSanitizer.unsanitizeName(dbRes.getName())
        return new QuizDefSummaryResult(
                quizId: quizId,
                name: quizName,
                created: dbRes.getCreated(),
                type: QuizDefParent.QuizType.valueOf(dbRes.getQuizType()),
                numQuestions: dbRes.getNumQuestions(),
                userCommunity: isCommunityMember ? userCommunityService.getQuizUserCommunity(quizId) : null
        )
    }

    @Transactional()
    QuizDefResult copyQuiz(String originalQuizId, String newQuizId, QuizDefRequest quizDefRequest, String userIdParam = null) {
        validateQuizDefRequest(newQuizId, quizDefRequest)

        newQuizId = InputSanitizer.sanitize(newQuizId)
        quizDefRequest.name = InputSanitizer.sanitize(quizDefRequest.name)?.trim()
        quizDefRequest.description = StringUtils.trimToNull(InputSanitizer.sanitizeDescription(quizDefRequest.description))

        lockingService.lockQuizDefs()

        Boolean enableProtectedUserCommunity = userCommunityService.isUserCommunityOnlyQuiz(originalQuizId) ?: quizDefRequest.enableProtectedUserCommunity
        QuizDefWithDescAndAttrs quizDefWithDescription = copyQuizDef(originalQuizId, newQuizId, quizDefRequest, enableProtectedUserCommunity)
        validateUserCommunityProps(quizDefRequest.quizId, quizDefWithDescription, enableProtectedUserCommunity)

        log.debug("Copied [{}]", quizDefWithDescription)
        userActionsHistoryService.saveUserAction(new UserActionInfo(
                action: DashboardAction.Create,
                item: DashboardItem.Quiz,
                actionAttributes: quizDefWithDescription,
                itemId: quizDefWithDescription.quizId,
                itemRefId: quizDefWithDescription.id,
                quizId: quizDefWithDescription.quizId,
        ))

        copyQuestions(originalQuizId, newQuizId)

        // QuizSettings.UserCommunityOnlyQuiz setting, if needed, was copied in copyQuizDef method
        quizSettingsService.copySettings(originalQuizId, newQuizId, [QuizSettings.UserCommunityOnlyQuiz])
        String userId = userIdParam ?: userInfoService.getCurrentUserId()
        accessSettingsStorageService.addQuizDefUserRoleForUser(userId, newQuizId, RoleName.ROLE_QUIZ_ADMIN)

        CustomValidationResult customValidationResult = customValidator.validate(quizDefRequest)
        if (!customValidationResult.valid) {
            throw new SkillException(customValidationResult.msg)
        }

        QuizDef updatedDef = quizDefRepo.findByQuizIdIgnoreCase(quizDefWithDescription.quizId)
        return convert(updatedDef)
    }

    QuizDefWithDescAndAttrs copyQuizDef(String originalQuizId, String newQuizId, QuizDefRequest quizDefRequest, Boolean enableProtectedUserCommunity) {
        QuizDefWithDescAndAttrs quizDefWithDescription = retrieveAndValidateQuizDefWithAttrs(originalQuizId, newQuizId, quizDefRequest)

        Map slidesAttachmentRes = handleSlideAttachment(quizDefWithDescription, newQuizId)

        quizDefWithDescription = new QuizDefWithDescAndAttrs(quizId: newQuizId, name: quizDefRequest.name,
                description: quizDefRequest.description, type: QuizDefParent.QuizType.valueOf(quizDefRequest.type), attributes: slidesAttachmentRes.quizAttributesAsStr)
        log.debug("Created quiz [{}]", quizDefWithDescription)

        DataIntegrityExceptionHandlers.dataIntegrityViolationExceptionHandler.handle(null, null, quizDefWithDescription.quizId) {
            quizDefWithDescription = quizDefWithDescAndAttrsRepo.save(quizDefWithDescription)
        }
        if (enableProtectedUserCommunity) {
            quizSettingsService.saveSettings(quizDefWithDescription.quizId, [
                    new QuizSettingsRequest(value: Boolean.TRUE.toString(), setting: QuizSettings.UserCommunityOnlyQuiz.setting)
            ], false)
        }
        AttachmentService.CopyAttachmentReq copyAttachmentReq = new AttachmentService.CopyAttachmentReq(markdown: quizDefRequest.description, quizId: quizDefWithDescription.quizId)
        AttachmentService.CopyAttachmentRes copyRes = attachmentService.updateAttachmentsAttrsBasedOnUuidsInMarkdown(copyAttachmentReq)
        if (copyRes.updated) {
            quizDefWithDescRepo.updateDescription(quizDefWithDescription.quizId, copyRes.markdown)
            quizDefWithDescription.description = copyRes.markdown
            log.debug("Updated description to [{}]", copyRes.markdown)
        }
        if (slidesAttachmentRes.attachment) {
            Attachment slidesAttachment = slidesAttachmentRes.attachment
            slidesAttachment.quizId = quizDefWithDescription.quizId
            attachmentService.persistAttachment(slidesAttachment)
        }

        return quizDefWithDescription
    }

    Map handleSlideAttachment(QuizDefWithDescAndAttrs quizDefWithDescription, String newQuizId) {
        String quizAttributesAsStr = quizDefWithDescription.attributes
        Attachment slidesAttachment = null
        if (quizAttributesAsStr) {
            QuizAttrs quizAttrs = quizAttrsStore.getQuizAttrsFromString(quizAttributesAsStr)
            SlidesAttrs slidesAttrs = quizAttrs.slidesAttrs
            if (slidesAttrs && slidesAttrs.internallyHostedAttachmentUuid) {
                Attachment attachment = attachmentService.getAttachment(slidesAttrs.internallyHostedAttachmentUuid)
                // Access to the source quiz is enforced by the copy endpoint. Slides are owned by that quiz,
                // so constructing their replacement directly avoids redundant attachment-level authorization.
                Attachment newAttachment = attachmentService.constructNewAttachmentWithNewUuid(attachment, null, newQuizId)
                slidesAttrs.url = slidesAttrs.url.replaceAll(attachment.uuid, newAttachment.uuid)
                slidesAttrs.internallyHostedAttachmentUuid = newAttachment.uuid

                quizAttrs.slidesAttrs = slidesAttrs
                quizAttributesAsStr = quizAttrsStore.convertQuizAttrsToString(quizAttrs)

                slidesAttachment = newAttachment
            }
        }

        return [quizAttributesAsStr: quizAttributesAsStr, attachment: slidesAttachment]
    }

    @Transactional
    void copyQuestions(String originalQuizId, String newQuizId, List<Integer> questionIdsToCopy = null) {
        if (questionIdsToCopy != null) {
            QuizValidator.isTrue(!questionIdsToCopy.isEmpty(), "At least one question id must be provided", originalQuizId)
        }
        QuizDef originalQuizDef = findQuizDef(originalQuizId)
        QuizDef newQuizDef = findQuizDef(newQuizId)

        // Use stored IDs for subsequent queries, attachment copying, and inserts.
        originalQuizId = originalQuizDef.quizId
        newQuizId = newQuizDef.quizId

        List<String> quizIdsToLock = [originalQuizDef.quizId, newQuizDef.quizId].unique().sort()
        quizIdsToLock.each { String quizId ->
            lockingService.lockQuizDef(quizId)
        }

        if(questionIdsToCopy?.size() > 0) {
            Integer questions = quizQuestionRepo.countByQuizId(newQuizId)
            Integer totalQuestions = questions + questionIdsToCopy.size()
            Integer maxQuestions = publicProps.getInt(PublicProps.UiProp.maxQuestionsPerQuiz)

            if(totalQuestions > maxQuestions) {
                throw new SkillQuizException("Questions would exceed the maximum number of questions [${maxQuestions}] in [${newQuizId}]", ErrorCode.BadParam)
            }
        }

        if(originalQuizDef.type !== newQuizDef.type) {
            throw new SkillQuizException("Can not copy questions between quizzes and surveys - [${originalQuizId}], [${newQuizId}]", ErrorCode.BadParam)
        }
        CopyValidationRes copyValidation = validateCopyQuestionsToAnotherQuiz(originalQuizDef.quizId, newQuizDef.quizId, questionIdsToCopy?.size())
        if (!copyValidation.isAllowed) {
            throw new SkillQuizException(copyValidation.validationErrors.join(' '), newQuizDef.quizId, ErrorCode.AccessDenied)
        }

        List<QuizQuestionDef> originalQuestions
        if(questionIdsToCopy != null) {
            originalQuestions = quizQuestionRepo.findAllByQuizIdAndIds(originalQuizId, questionIdsToCopy)
            Set<Integer> foundQuestionIds = originalQuestions.collect { it.id }.toSet()
            List<Integer> missingQuestionIds = questionIdsToCopy.findAll { !foundQuestionIds.contains(it) }
            QuizValidator.isTrue(missingQuestionIds.isEmpty(), "Question ids ${missingQuestionIds} do not belong to quiz [${originalQuizDef.quizId}]", originalQuizDef.quizId)
        } else {
            originalQuestions = quizQuestionRepo.findAllByQuizIdIgnoreCase(originalQuizId)
        }

        // validate questions
        validateQuestions(originalQuestions, newQuizDef.quizId)

        Integer nextDisplayOrder = quizQuestionRepo.getMaxQuestionDisplayOrderByQuizId(newQuizDef.quizId)
        nextDisplayOrder = nextDisplayOrder != null ? nextDisplayOrder + 1 : 0

        originalQuestions.sort { it.displayOrder }.each { QuizQuestionDef fromQuestionDef ->
            QuestionAttrs questionAttrs = copyQuestionAttrs(fromQuestionDef, newQuizDef)

            String updatedQuestion = attachmentService.copyAttachmentsForIncomingDescription(fromQuestionDef.question, null, null, newQuizId)
            QuizQuestionDef savedQuestion = quizQuestionRepo.saveAndFlush(new QuizQuestionDef(
                    quizId: newQuizId,
                    question: updatedQuestion,
                    answerHint: fromQuestionDef.answerHint,
                    type: fromQuestionDef.type,
                    displayOrder: nextDisplayOrder++,
                    attributes: questionAttrs ? mapper.writeValueAsString(questionAttrs) : null
            ))

            List<QuizAnswerDef> answers = quizAnswerRepo.findAllByQuestionRefId(fromQuestionDef.id)

            List<QuizAnswerDef> newAnswersDefTmp = answers.collect { QuizAnswerDef fromAnswerDef ->
                return new QuizAnswerDef(
                        quizId: savedQuestion.quizId,
                        questionRefId: savedQuestion.id,
                        answer: fromAnswerDef.answer,
                        isCorrectAnswer: fromAnswerDef.isCorrectAnswer,
                        allowCustomText: newQuizDef.type == QuizDefParent.QuizType.Survey && fromAnswerDef.allowCustomText,
                        displayOrder: fromAnswerDef.displayOrder,
                        multiPartAnswer: fromAnswerDef.multiPartAnswer,
                )
            }
            List<QuizAnswerDef> savedAnswers = quizAnswerRepo.saveAllAndFlush(newAnswersDefTmp)
            addSavedQuestionUserAction(newQuizDef.quizId, savedQuestion, savedAnswers)
        }
    }

    private QuestionAttrs copyQuestionAttrs(QuizQuestionDef fromQuestionDef, QuizDef newQuizDef) {
        QuestionAttrs questionAttrs
        if (fromQuestionDef.attributes) {
            questionAttrs = mapper.readValue(fromQuestionDef.attributes, QuestionAttrs.class)
            SkillVideoAttrs videoAttrs = questionAttrs?.videoConf
            String transcript = videoAttrs?.transcript
            if (StringUtils.isNotBlank(transcript)) {
                CustomValidationResult validationResult = customValidator.validateDescription(new CustomValidator.ValidateDescReq(description: transcript, quizId: newQuizDef.quizId))
                if (!validationResult.valid) {
                    String msg = "Video transcript validation failed for questionId=[${fromQuestionDef.id}], fullMessage=[${validationResult.msg}]"
                    throw new SkillQuizException(msg, null, newQuizDef.quizId, fromQuestionDef.id, ErrorCode.ParagraphValidationFailed)
                }
            }

            String internallyHostedAttachmentUuid = videoAttrs?.internallyHostedAttachmentUuid
            if (internallyHostedAttachmentUuid) {
                Attachment attachment = attachmentService.getAttachment(internallyHostedAttachmentUuid)
                if (!attachment) {
                    String msg = "Cannot copy question [${fromQuestionDef.id}] from quiz " +
                            "[${fromQuestionDef.quizId}]: video attachment " +
                            "[${internallyHostedAttachmentUuid}] does not exist"
                    throw new SkillQuizException(msg, null, newQuizDef.quizId,
                            fromQuestionDef.id, ErrorCode.BadParam)
                }

                Attachment newAttachment = attachmentService.copyAttachmentWithNewUuid(attachment, null, newQuizDef.quizId)
                videoAttrs.videoUrl = "/api/download/${newAttachment.uuid}".toString()
                videoAttrs.internallyHostedAttachmentUuid = newAttachment.uuid
                questionAttrs.videoConf = videoAttrs
            }
        }
        return questionAttrs
    }

    private validateQuestions(List<QuizQuestionDef> questionDefList, String destinationQuizId) {
        questionDefList.forEach { QuizQuestionDef question ->
            CustomValidationResult validationResult = customValidator.validateDescription(new CustomValidator.ValidateDescReq(description: question.question, quizId: destinationQuizId))
            if (validationResult.valid && StringUtils.isNotBlank(question.answerHint)) {
                validationResult = customValidator.validateDescription(new CustomValidator.ValidateDescReq(description: question.answerHint, quizId: destinationQuizId))
            }
            if (!validationResult.valid) {
                String msg = "Validation failed for questionId=[${question.id}], fullMessage=[${validationResult.msg}]"
                throw new SkillQuizException(msg, null, destinationQuizId, question.id, ErrorCode.ParagraphValidationFailed)
            }
        }
    }

    QuizDefWithDescription retrieveAndValidateQuizDef(String originalQuizId, String newQuizId, QuizDefRequest quizDefRequest) {
        QuizDefWithDescription quizDefWithDescription = originalQuizId ? quizDefWithDescRepo.findByQuizIdIgnoreCase(originalQuizId) : null
        validateQuizDef(originalQuizId, newQuizId, quizDefRequest, quizDefWithDescription)
        return quizDefWithDescription
    }

    QuizDefWithDescAndAttrs retrieveAndValidateQuizDefWithAttrs(String originalQuizId, String newQuizId, QuizDefRequest quizDefRequest) {
        QuizDefWithDescAndAttrs quizDefWithDescription = originalQuizId ? quizDefWithDescAndAttrsRepo.findByQuizIdIgnoreCase(originalQuizId) : null
        validateQuizDef(originalQuizId, newQuizId, quizDefRequest, quizDefWithDescription)
        return quizDefWithDescription
    }

    QuizDefParent validateQuizDef(String originalQuizId, String newQuizId, QuizDefRequest quizDefRequest, QuizDefParent quizDef) {
        if (!quizDef || !quizDef.quizId.equalsIgnoreCase(originalQuizId)) {
            serviceValidatorHelper.validateQuizIdDoesNotExist(newQuizId)
        }
        if (!quizDef || !quizDef.name.equalsIgnoreCase(quizDef.name)) {
            serviceValidatorHelper.validateQuizNameDoesNotExist(quizDefRequest.name, newQuizId)
        }
        return quizDef
    }

    @Transactional()
    QuizDefResult saveQuizDef(String originalQuizId, String newQuizId, QuizDefRequest quizDefRequest, String userIdParam = null) {
        validateQuizDefRequest(newQuizId, quizDefRequest)

        newQuizId = InputSanitizer.sanitize(newQuizId)
        quizDefRequest.name = InputSanitizer.sanitize(quizDefRequest.name)?.trim()
        quizDefRequest.description = StringUtils.trimToNull(InputSanitizer.sanitizeDescription(quizDefRequest.description))

        lockingService.lockQuizDefs()

        QuizDefWithDescription quizDefWithDescription = retrieveAndValidateQuizDef(originalQuizId, newQuizId, quizDefRequest)
        validateUserCommunityProps(quizDefWithDescription?.quizId ?: quizDefRequest.quizId, quizDefWithDescription, quizDefRequest.enableProtectedUserCommunity)
        final boolean isEdit = quizDefWithDescription
        String previousQuizId = quizDefWithDescription?.quizId
        String previousQuizName = quizDefWithDescription?.name
        if (quizDefWithDescription) {
            QuizDefParent.QuizType incomingType = QuizDefParent.QuizType.valueOf(quizDefRequest.type)
            QuizValidator.isTrue(quizDefWithDescription.type == incomingType, "Existing quiz type cannot be changed", quizDefWithDescription.quizId)
            Props.copy(quizDefRequest, quizDefWithDescription)
            log.debug("Updating [{}]", quizDefWithDescription)

            DataIntegrityExceptionHandlers.dataIntegrityViolationExceptionHandler.handle(null, null, quizDefWithDescription.quizId) {
                quizDefWithDescription = quizDefWithDescRepo.save(quizDefWithDescription)
            }
            log.debug("Saved [{}]", quizDefWithDescription)
        } else {
            if (quizDefRequest.description && attachmentService.findAttachmentUuids(quizDefRequest.description)) {
                throw new SkillQuizException("Attachments in the description are not allowed when creating a new quiz", newQuizId, ErrorCode.BadParam)
            }

            quizDefWithDescription = new QuizDefWithDescription(quizId: newQuizId, name: quizDefRequest.name,
                    description: quizDefRequest.description, type: QuizDefParent.QuizType.valueOf(quizDefRequest.type))
            log.debug("Created project [{}]", quizDefWithDescription)

            String userId = userIdParam ?: userInfoService.getCurrentUserId()

            if (!userInfoService.isCurrentUserASuperDuperUser()) {
                createdResourceLimitsValidator.validateNumQuizDefsCreated(userId)
            }

            DataIntegrityExceptionHandlers.dataIntegrityViolationExceptionHandler.handle(null, null, quizDefWithDescription.quizId) {
                quizDefWithDescription = quizDefWithDescRepo.save(quizDefWithDescription)
            }

            log.debug("Saved [{}]", quizDefWithDescription)

            accessSettingsStorageService.addQuizDefUserRoleForUser(userId, newQuizId, RoleName.ROLE_QUIZ_ADMIN)
        }
        AttachmentService.CopyAttachmentReq copyAttachmentReq = new AttachmentService.CopyAttachmentReq(markdown: quizDefRequest.description, quizId: quizDefWithDescription.quizId, originalQuizId: originalQuizId)
        AttachmentService.CopyAttachmentRes copyRes = attachmentService.updateAttachmentsAttrsBasedOnUuidsInMarkdown(copyAttachmentReq)
        if (copyRes.updated) {
            quizDefWithDescRepo.updateDescription(quizDefWithDescription.quizId, copyRes.markdown)
            quizDefWithDescription.description = copyRes.markdown
        }

        if (quizDefRequest.enableProtectedUserCommunity) {
            quizSettingsService.saveSettings(quizDefWithDescription.quizId, [new QuizSettingsRequest(setting: QuizSettings.UserCommunityOnlyQuiz.setting, value: Boolean.TRUE.toString())], false)
        }

        Map actionAttributes
        if (isEdit) {
            actionAttributes = [
                    id         : quizDefWithDescription.id,
                    description: quizDefWithDescription.description
            ]
            if (previousQuizId != quizDefWithDescription.quizId) {
                actionAttributes.previousQuizId = previousQuizId
                actionAttributes.newQuizId = quizDefWithDescription.quizId
                userActionsHistoryService.handleQuizIdChange(previousQuizId, quizDefWithDescription.quizId)
            } else {
                actionAttributes.quizId = quizDefWithDescription.quizId
            }
            if (previousQuizName != quizDefWithDescription.name) {
                actionAttributes.newName = quizDefWithDescription.name
                actionAttributes.previousName = previousQuizName
            } else {
                actionAttributes.name = quizDefWithDescription.name
            }
        } else {
            actionAttributes = [
                    id         : quizDefWithDescription.id,
                    name       : quizDefWithDescription.name,
                    quizId     : quizDefWithDescription.quizId,
                    description: quizDefWithDescription.description,
                    quizType   : quizDefWithDescription.type
            ]
        }
        userActionsHistoryService.saveUserAction(new UserActionInfo(
                action: isEdit ? DashboardAction.Edit : DashboardAction.Create,
                item: DashboardItem.Quiz,
                actionAttributes: actionAttributes,
                itemId: previousQuizId ?: quizDefWithDescription.quizId,
                itemRefId: quizDefWithDescription.id,
                quizId: quizDefWithDescription.quizId,
        ))

        CustomValidationResult customValidationResult = customValidator.validate(quizDefRequest)
        if (!customValidationResult.valid) {
            throw new SkillQuizException(customValidationResult.msg, quizDefWithDescription.quizId, ErrorCode.ParagraphValidationFailed)
        }

        QuizDefWithDescription updatedDef = quizDefWithDescRepo.findByQuizIdIgnoreCase(quizDefWithDescription.quizId)
        return convert(updatedDef)
    }

    @Transactional(readOnly = true)
    EnableUserCommunityValidationRes validateQuizForEnablingCommunity(String quizId) {
        return userCommunityService.validateQuizForCommunity(quizId)
    }

    @Transactional()
    void deleteQuestion(String quizId, Integer quizQuestionDefId) {
        QuizDef quizDef = findQuizDef(quizId)

        lockingService.lockQuizDef(quizDef.quizId)

        QuizQuestionDef quizQuestionDef = quizQuestionRepo.getById(quizQuestionDefId)
        QuizValidator.isNotNull(quizQuestionDef, "Question Definition ID", quizDef.quizId)
        if (quizQuestionDef.quizId != quizDef.quizId) {
            throw new SkillQuizException("Provided Question Definition ID [${quizQuestionDefId}] does not belong to the quiz [${quizDef.quizId}]", quizDef.quizId, ErrorCode.BadParam)
        }

        updateQuizSetting(quizDef.id, quizDef.quizId, QuizSettings.MinNumQuestionsToPass.setting)
        updateQuizSetting(quizDef.id, quizDef.quizId, QuizSettings.QuizLength.setting)

        userActionsHistoryService.saveUserAction(new UserActionInfo(
                action: DashboardAction.Delete,
                item: DashboardItem.Question,
                itemId: quizDef.quizId,
                quizId: quizDef.quizId,
                actionAttributes: [
                        question    : quizQuestionDef.question?.toString(),
                        questionType: quizQuestionDef.type?.toString()
                ],
        ))

        quizAnswerRepo.delete(quizQuestionDef)
    }

    void updateQuizSetting(Integer quizId, String quizDefQuizId, String setting) {
        QuizSetting retrievedSetting = quizSettingsRepo.findBySettingAndQuizRefId(setting, quizId)
        if (retrievedSetting) {
            Integer quizLength = Integer.valueOf(retrievedSetting.value)
            int numTotalQuestions = quizQuestionRepo.countByQuizId(quizDefQuizId) - 1
            if (numTotalQuestions == 0) {
                quizSettingsRepo.delete(retrievedSetting);
            } else if (numTotalQuestions < quizLength) {
                retrievedSetting.value = "${numTotalQuestions}"
                quizSettingsRepo.save(retrievedSetting)
            }
        }
    }

    @Transactional()
    QuizQuestionDefResult saveQuestion(String quizId, QuizQuestionDefRequest questionDefRequest, Integer existingQuestionId = null) {
        QuizDef quizDef = findQuizDef(quizId)
        lockingService.lockQuizDef(quizDef.quizId)
        validate(quizDef, questionDefRequest)

        QuizQuestionDef savedQuestion
        List<QuizAnswerDef> savedAnswers

        boolean isEdit = existingQuestionId != null

        if (isEdit) {
            def existingQuestion = getQuestionDef(quizId, existingQuestionId)
            if (existingQuestion.questionType == QuizQuestionType.TextInput && questionDefRequest.questionType !== existingQuestion.questionType) {
                // find questions awaiting grading
                boolean hasOutstandingGrades = hasUngradedQuestions(existingQuestion.id)
                if (hasOutstandingGrades) {
                    throw new SkillQuizException("Not allowed to change a question's QuestionType when there are attempts awaiting grading", quizDef.quizId, ErrorCode.InternalError)
                }
            }
            savedQuestion = updateQuizQuestionDef(quizId, existingQuestionId, questionDefRequest)
            savedAnswers = updateQuizQuestionAnswerDefs(savedQuestion, questionDefRequest)
        } else {
            savedQuestion = createQuizQuestionDef(quizDef, questionDefRequest)
            savedAnswers = createQuizQuestionAnswerDefs(questionDefRequest, savedQuestion)
        }

        addSavedQuestionUserAction(quizDef.quizId, savedQuestion, savedAnswers, isEdit)

        AttachmentService.CopyAttachmentReq copyAttachmentReq = new AttachmentService.CopyAttachmentReq(markdown: savedQuestion.question, quizId: quizDef.quizId, questionId: savedQuestion.id)
        AttachmentService.CopyAttachmentRes copyRes = attachmentService.updateAttachmentsAttrsBasedOnUuidsInMarkdown(copyAttachmentReq)
        if (copyRes.updated) {
            quizQuestionRepo.updateQuestion(savedQuestion.id, copyRes.markdown)
            savedQuestion.question = copyRes.markdown
        }

        return convert(savedQuestion, savedAnswers)
    }

    boolean hasUngradedQuestions(Integer questionId) {
        return userQuizAnswerAttemptRepo.hasUngradedQuestions(questionId)
    }

    void addSavedQuestionUserAction(String quizId, QuizQuestionDef savedQuestion, List<QuizAnswerDef> savedAnswers, boolean isEdit = false) {
        Map actionAttributes = [
                question    : savedQuestion.question,
                questionType: savedQuestion.type,
        ]

        savedAnswers.sort(false, { it.displayOrder }).eachWithIndex { QuizAnswerDef q, Integer index ->
            actionAttributes["Answer${index + 1}:text"] = q.answer
            actionAttributes["Answer${index + 1}:isCorrectAnswer"] = q.isCorrectAnswer
        }

        userActionsHistoryService.saveUserAction(new UserActionInfo(
                action: isEdit ? DashboardAction.Edit : DashboardAction.Create,
                item: DashboardItem.Question,
                itemId: quizId,
                quizId: quizId,
                actionAttributes: actionAttributes
        ))
    }

    @Profile
    private List<QuizAnswerDef> createQuizQuestionAnswerDefs(QuizQuestionDefRequest questionDefRequest, QuizQuestionDef savedQuestion) {
        List<QuizAnswerDef> answerDefs
        boolean isTextInputQuestion = questionDefRequest.questionType == QuizQuestionType.TextInput
        boolean isRatingsQuestion = questionDefRequest.questionType == QuizQuestionType.Rating
        boolean isMatchingQuestion = questionDefRequest.questionType == QuizQuestionType.Matching
        if (isTextInputQuestion) {
            answerDefs = [
                    new QuizAnswerDef(
                            quizId: savedQuestion.quizId,
                            questionRefId: savedQuestion.id,
                            answer: null,
                            isCorrectAnswer: false,
                            displayOrder: 1,
                            multiPartAnswer: null,
                    )
            ]
        } else if (isRatingsQuestion) {
            answerDefs = (1..questionDefRequest.questionScale).collect { it ->
                new QuizAnswerDef(
                        quizId: savedQuestion.quizId,
                        questionRefId: savedQuestion.id,
                        answer: it,
                        isCorrectAnswer: false,
                        displayOrder: it,
                        multiPartAnswer: null
                )
            }
        } else if (isMatchingQuestion) {
            answerDefs = questionDefRequest.answers.withIndex().collect { QuizAnswerDefRequest answerDefRequest, int index ->

                QuizMultiPartAnswer multiPartAnswer = new QuizMultiPartAnswer(
                        term: InputSanitizer.sanitize(answerDefRequest.multiPartAnswer?.term),
                        value: InputSanitizer.sanitize(answerDefRequest.multiPartAnswer?.value)
                )
                new QuizAnswerDef(
                        quizId: savedQuestion.quizId,
                        questionRefId: savedQuestion.id,
                        answer: null,
                        isCorrectAnswer: true,
                        displayOrder: index + 1,
                        multiPartAnswer: JsonOutput.toJson(multiPartAnswer),
                )
            }
        } else {
            answerDefs = questionDefRequest.answers.withIndex().collect { QuizAnswerDefRequest answerDefRequest, int index ->
                new QuizAnswerDef(
                        quizId: savedQuestion.quizId,
                        questionRefId: savedQuestion.id,
                        answer: InputSanitizer.sanitize(answerDefRequest.answer),
                        isCorrectAnswer: answerDefRequest.isCorrect,
                        allowCustomText: answerDefRequest.allowCustomText == true,
                        displayOrder: index + 1,
                        multiPartAnswer: null,
                )
            }
        }
        List<QuizAnswerDef> savedAnswers = quizAnswerRepo.saveAllAndFlush(answerDefs)
        return savedAnswers
    }

    @Profile
    private List<QuizAnswerDef> updateQuizQuestionAnswerDefs(QuizQuestionDef savedQuestion, QuizQuestionDefRequest questionDefRequest) {
        boolean isTextInputQuestion = questionDefRequest.questionType == QuizQuestionType.TextInput
        boolean isRating = questionDefRequest.questionType == QuizQuestionType.Rating
        boolean isMatchingQuestion = questionDefRequest.questionType == QuizQuestionType.Matching
        boolean isChoiceQuestion = questionDefRequest.questionType in [QuizQuestionType.SingleChoice, QuizQuestionType.MultipleChoice]
        List<QuizAnswerDef> savedAnswers
        List<QuizAnswerDef> existingAnswerDefs = quizAnswerRepo.findAllByQuestionRefId(savedQuestion.id).sort { it.displayOrder }
        if (isTextInputQuestion) {
            QuizAnswerDef qToUpdate = existingAnswerDefs[0]
            qToUpdate.answer = null
            qToUpdate.isCorrectAnswer = false
            // text responses are only for choice questions; the reused answer may have allowed one
            qToUpdate.allowCustomText = false
            savedAnswers = [quizAnswerRepo.saveAndFlush(qToUpdate)]
            if (existingAnswerDefs.size() > 1) {
                List<Integer> idsToRemove = existingAnswerDefs.subList(1, existingAnswerDefs.size()).collect { it.id }
                quizAnswerRepo.deleteAllById(idsToRemove)
            }
        } else if (isRating) {
            if (existingAnswerDefs.size() > 0) {
                List<Integer> idsToRemove = existingAnswerDefs.collect { it.id }
                quizAnswerRepo.deleteAllById(idsToRemove)
            }
            List<QuizAnswerDef> answerDefs = (1..questionDefRequest.questionScale).collect { it ->
                new QuizAnswerDef(
                        quizId: savedQuestion.quizId,
                        questionRefId: savedQuestion.id,
                        answer: it,
                        isCorrectAnswer: false,
                        displayOrder: it
                )
            }
            savedAnswers = quizAnswerRepo.saveAllAndFlush(answerDefs)
        } else if (isMatchingQuestion) {
            if (existingAnswerDefs.size() > 0) {
                List<Integer> requestedIds = questionDefRequest.answers.collect { it.id }
                List<Integer> existingIds = existingAnswerDefs.collect { it.id }
                List<Integer> idsToRemove = existingIds - requestedIds
                quizAnswerRepo.deleteAllById(idsToRemove)
            }
            List<QuizAnswerDef> answerDefs = questionDefRequest.answers.withIndex().collect { QuizAnswerDefRequest answerDefRequest, int index ->
                QuizMultiPartAnswer multiPartAnswer = new QuizMultiPartAnswer(
                        term: InputSanitizer.sanitize(answerDefRequest.multiPartAnswer?.term),
                        value: InputSanitizer.sanitize(answerDefRequest.multiPartAnswer?.value)
                )
                QuizAnswerDef answerDef = existingAnswerDefs.find { it.id == answerDefRequest.id }
                if (answerDef) {
                    answerDef.multiPartAnswer = JsonOutput.toJson(multiPartAnswer)
                    answerDef.displayOrder = index + 1
                    answerDef.allowCustomText = false
                    return answerDef
                } else {
                    return new QuizAnswerDef(
                            quizId: savedQuestion.quizId,
                            questionRefId: savedQuestion.id,
                            answer: null,
                            isCorrectAnswer: true,
                            displayOrder: index + 1,
                            multiPartAnswer: JsonOutput.toJson(multiPartAnswer),
                    )
                }
            }
            savedAnswers = quizAnswerRepo.saveAllAndFlush(answerDefs)
        } else {
            List<QuizAnswerDef> answerDefs = questionDefRequest.answers.withIndex().collect { QuizAnswerDefRequest answerDefRequest, Integer index ->
                QuizAnswerDef answerDef = existingAnswerDefs.find { it.id == answerDefRequest.id }
                if (answerDef) {
                    answerDef.answer = InputSanitizer.sanitize(answerDefRequest.answer)
                    answerDef.isCorrectAnswer = answerDefRequest.isCorrect
                    answerDef.allowCustomText = isChoiceQuestion && answerDefRequest.allowCustomText == true
                    answerDef.displayOrder = index + 1
                } else {
                    answerDef = new QuizAnswerDef(
                            quizId: savedQuestion.quizId,
                            questionRefId: savedQuestion.id,
                            answer: InputSanitizer.sanitize(answerDefRequest.answer),
                            isCorrectAnswer: answerDefRequest.isCorrect,
                            allowCustomText: isChoiceQuestion && answerDefRequest.allowCustomText == true,
                            displayOrder: index + 1,
                    )
                }
                return answerDef
            }
            List<Integer> idsToRemove = existingAnswerDefs.findAll { QuizAnswerDef existingQ ->
                !answerDefs.find { QuizAnswerDef newQ -> existingQ.id == newQ.id }
            }.collect { it.id }
            if (idsToRemove) {
                quizAnswerRepo.deleteAllById(idsToRemove)
            }
            savedAnswers = quizAnswerRepo.saveAllAndFlush(answerDefs)
        }
        return savedAnswers
    }

    @Profile
    private QuizQuestionDef createQuizQuestionDef(QuizDef quizDef, QuizQuestionDefRequest questionDefRequest) {
        Integer maxExistingDisplayOrder = quizQuestionRepo.getMaxQuestionDisplayOrderByQuizId(quizDef.quizId)
        int displayOrder = maxExistingDisplayOrder != null ? maxExistingDisplayOrder + 1 : 0

        QuizQuestionDef questionDef = new QuizQuestionDef(
                quizId: quizDef.quizId,
                question: InputSanitizer.sanitizeDescription(questionDefRequest.question),
                answerHint: InputSanitizer.sanitize(questionDefRequest.answerHint),
                type: questionDefRequest.questionType,
                displayOrder: displayOrder,
        )
        QuizQuestionDef savedQuestion = quizQuestionRepo.saveAndFlush(questionDef)
        return savedQuestion
    }

    @Profile
    private QuizQuestionDef updateQuizQuestionDef(String quizId, int existingQuestionId, QuizQuestionDefRequest questionDefRequest) {
        QuizQuestionDef existing = getQuestingDef(quizId, existingQuestionId)
        existing.question = InputSanitizer.sanitizeDescription(questionDefRequest.question)
        existing.answerHint = questionDefRequest.answerHint
        existing.type = questionDefRequest.questionType
        QuizQuestionDef savedQuestion = quizQuestionRepo.saveAndFlush(existing)
        return savedQuestion
    }

    @Transactional
    void setDisplayOrder(String quizId, Integer questionId, ActionPatchRequest patchRequest) {
        QuizDef quizDef = findQuizDef(quizId)
        lockingService.lockQuizDef(quizDef.quizId)
        if (ActionPatchRequest.ActionType.NewDisplayOrderIndex == patchRequest.action) {
            List<QuizQuestionDefRepo.DisplayOrder> currentDisplayOrder = quizQuestionRepo.getQuestionsDisplayOrder(quizDef.quizId)
            QuizQuestionDefRepo.DisplayOrder theItemToMove = currentDisplayOrder.find { it.getId() == questionId }
            QuizValidator.isTrue(theItemToMove != null, "Provide question id [${questionId}] is not valid", quizId)
            List<QuizQuestionDefRepo.DisplayOrder> mutableDisplayOrder = currentDisplayOrder.findAll { it.getId() != questionId }.sort { it.getDisplayOrder() }

            int newIndex = Math.min(patchRequest.newDisplayOrderIndex, currentDisplayOrder.size() - 1)
            mutableDisplayOrder.add(newIndex, theItemToMove)

            mutableDisplayOrder.eachWithIndex { QuizQuestionDefRepo.DisplayOrder entry, int i ->
                quizQuestionRepo.updateDisplayOrder(entry.getId(), i)
            }
        }
    }

    void deleteVideoAttrs(String quizId, Integer questionId) {
        quizQuestionRepo.deleteVideoAttrs(quizId, questionId)
    }

    @Transactional
    SkillVideoAttrs getVideoAttributesForQuestion(String quizId, Integer questionId) {
        String attributes = quizQuestionRepo.getVideoAttributes(quizId, questionId)
        if (attributes) {
            SkillVideoAttrs res = mapper.readValue(attributes, SkillVideoAttrs.class)
            return res
        }
        return null
    }

    static final ObjectMapper mapper = new ObjectMapper()

    @Transactional
    void saveVideoAttributesForQuestion(String quizId, Integer questionId, SkillVideoAttrs videoAttrs) {
        quizQuestionRepo.saveVideoAttributes(quizId, questionId, mapper.writeValueAsString(videoAttrs))
    }

    @Transactional
    QuizQuestionsResult getQuestionDefs(String quizId) {
        QuizDef quizDef = findQuizDef(quizId)
        List<QuizQuestionDef> dbQuestionDefs = quizQuestionRepo.findAllByQuizIdIgnoreCase(quizId)
        if (!dbQuestionDefs) {
            return new QuizQuestionsResult(quizType: quizDef.type, questions: [])
        }

        List<QuizAnswerDef> dbAnswersDef = quizAnswerRepo.findAllByQuizIdIgnoreCase(quizId)
        Map<Integer, List<QuizAnswerDef>> byQuizId = dbAnswersDef.groupBy { it.questionRefId }

        List<QuizQuestionDefResult> questions = dbQuestionDefs.collect { QuizQuestionDef quizQuestionDef ->
            List<QuizAnswerDef> quizAnswerDefs = byQuizId[quizQuestionDef.id]
            convert(quizQuestionDef, quizAnswerDefs)
        }.sort({ it.displayOrder })

        return new QuizQuestionsResult(quizType: quizDef.type, questions: questions)
    }

    @Transactional
    @Profile
    QuizQuestionDefResult getQuestionDef(String quizId, Integer questionId) {
        QuizQuestionDef questionDef = getQuestingDef(quizId, questionId)
        List<QuizAnswerDef> answerDefs = quizAnswerRepo.findAllByQuestionRefId(questionDef.id)
        QuizQuestionDefResult res = convert(questionDef, answerDefs)
        return res
    }

    @Profile
    private QuizQuestionDef getQuestingDef(String quizId, int questionId) {
        QuizDef quizDef = findQuizDef(quizId)
        Optional<QuizQuestionDef> questionRes = quizQuestionRepo.findById(questionId)
        if (questionRes.isEmpty()) {
            throw new SkillQuizException("Provided question id [${questionId}] does not exist", quizId);
        }
        QuizQuestionDef questionDef = questionRes.get()
        if (quizDef.quizId != questionDef.quizId) {
            throw new SkillQuizException("Provided question id [${questionId}] does not exist in quiz [${quizId}]", quizId)
        }
        return questionDef
    }

    @Transactional
    TableResult getQuizRuns(List<String> quizIds, String userQuery, String userIdFilter, String nameQuery, UserQuizAttempt.QuizAttemptStatus quizAttemptStatus, PageRequest pageRequest, Date startDate, Date endDate) {
        userQuery = userQuery ?: ''
        Page<UserQuizAttemptRepo.QuizRun> quizRunsPage = userQuizAttemptRepo.findQuizRuns(quizIds, userQuery, userIdFilter ?: '', nameQuery, usersTableAdditionalUserTagKey, quizAttemptStatus?.toString(), startDate, endDate, pageRequest)
        long count = quizRunsPage.getTotalElements()
        List<UserQuizAttemptRepo.QuizRun> quizRuns = quizRunsPage.getContent()

        List<Integer> quizAttemptIds = quizRuns.collect { it.attemptId }
        List<UserQuizAnswerAttemptRepo.QuestionAIGradingStatus> qAIGradingStatusList = userQuizAnswerAttemptRepo.findQuestionAiGradingStatus(quizAttemptIds)
        Map<Integer, List<UserQuizAnswerAttemptRepo.QuestionAIGradingStatus>> qGradingByAttemptId = qAIGradingStatusList?.groupBy { it.quizAttemptId }
        List<QuizRunResult> quizRunResultList = quizRuns.collect {
            List<UserQuizAnswerAttemptRepo.QuestionAIGradingStatus> qGradingList = qGradingByAttemptId.get(it.attemptId)
            List<QuizRunResult.QuestionAiGradingStatus> aiGradingStatus = !qGradingList ? null : qGradingList.collect { UserQuizAnswerAttemptRepo.QuestionAIGradingStatus qGrading ->
                Integer attemptCount = qGrading.getAiGradingAttemptCount() ?: 0
                AiGradingStatusResult aiGradingStatusResult = createAiGradingStatusResult(qGrading.getStatus(), attemptCount)
                return new QuizRunResult.QuestionAiGradingStatus(
                        questionId: qGrading.getQuestionId(),
                        attemptCount: aiGradingStatusResult.attemptCount,
                        attemptsLeft: aiGradingStatusResult.attemptsLeft,
                        hasFailedAttempts: aiGradingStatusResult.hasFailedAttempts,
                        failed: aiGradingStatusResult.failed,
                )
            }

            return new QuizRunResult(
                    attemptId: it.attemptId,
                    userId: it.userId,
                    userIdForDisplay: it.userIdForDisplay,
                    started: it.started,
                    completed: it.completed,
                    status: it.status,
                    userTag: it.userTag,
                    firstName: it.firstName,
                    lastName: it.lastName,
                    quizType: it.quizType,
                    quizId: it.quizId,
                    quizName: it.quizName,
                    numberCorrect: it.numberCorrect,
                    totalAnswers: it.totalAnswers,
                    aiGradingStatus: aiGradingStatus
            )
        }

        return new TableResult(totalCount: count, data: quizRunResultList, count: count)
    }

    @Transactional
    TableResult getUserQuestionAnswers(String quizId, Integer answerDefId, PageRequest pageRequest, Date startDate, Date endDate) {
        Optional<QuizAnswerDef> optionalQuizAnswerDef = quizAnswerRepo.findById(answerDefId)

        if (!optionalQuizAnswerDef.isPresent()) {
            throw new SkillQuizException("Provided answer id [${answerDefId}] does not exist", ErrorCode.BadParam)
        }
        QuizAnswerDef quizAnswerDef = optionalQuizAnswerDef.get()
        if (quizAnswerDef.quizId != quizId) {
            throw new SkillQuizException("Provided answer id [${answerDefId}] does not belong to quiz [${quizId}]", ErrorCode.BadParam)
        }

        Page<UserQuizAnswer> answerAttemptsPage = userQuizAnswerAttemptRepo.findUserAnswers(answerDefId, usersTableAdditionalUserTagKey, startDate, endDate, pageRequest)
        long count = answerAttemptsPage.getTotalElements()
        List answerAttempts = answerAttemptsPage.getContent()
        QuizQuestionType questionType = quizQuestionRepo.findById(quizAnswerDef.questionRefId).map({ it.type }).orElse(null)
        if (questionType in [QuizQuestionType.SingleChoice, QuizQuestionType.MultipleChoice]) {
            // choice answers store sanitized text responses
            answerAttempts = answerAttempts.collect { UserQuizAnswer answer ->
                [updated          : answer.updated, answerTxt: InputSanitizer.unsanitizeEscapedHtml(answer.answerTxt),
                 status           : answer.status, userId: answer.userId, userIdForDisplay: answer.userIdForDisplay,
                 userQuizAttemptId: answer.userQuizAttemptId, userTag: answer.userTag,
                 firstName        : answer.firstName, lastName: answer.lastName]
            }
        }
        return new TableResult(totalCount: count, data: answerAttempts, count: count)
    }

    @Transactional
    void deleteQuizRun(String quizId, Integer attemptId) {
        lockingService.lockEventCompaction()
        QuizDef quizDef1 = findQuizDef(quizId)
        String userId = userQuizAttemptRepo.findUserIdByAttemptIdAndQuizDefinitionRefId(attemptId, quizDef1.id)
        if (userId == null) {
            if (userQuizAttemptRepo.existsById(attemptId)) {
                throw new SkillQuizException("Provided attempt id [${attemptId}] does not belong to quiz [${quizId}]", quizId, ErrorCode.BadParam)
            }
            throw new SkillQuizException("Quiz attempt with id [${attemptId}] does not exist", ErrorCode.BadParam)
        }
        lockingService.lockUserQuizAttempt(attemptId)
        lockingService.lockForLearnerProgress(userId)
        Optional<UserQuizAttempt> optionalUserQuizAttempt = userQuizAttemptRepo.findById(attemptId)
        if (!optionalUserQuizAttempt.isPresent()) {
            throw new SkillQuizException("Quiz attempt with id [${attemptId}] does not exist", ErrorCode.BadParam)
        }
        UserQuizAttempt userQuizAttempt = optionalUserQuizAttempt.get()
        if (quizDef1.id != userQuizAttempt.quizDefinitionRefId) {
            throw new SkillQuizException("Provided attempt id [${attemptId}] does not belong to quiz [${quizId}]", quizId, ErrorCode.BadParam)
        }

        userActionsHistoryService.saveUserAction(new UserActionInfo(
                action: DashboardAction.Delete, item: DashboardItem.QuizAttempt,
                itemId: userQuizAttempt.id.toString(), quizId: quizDef1.quizId,
                actionAttributes: [
                        attemptId       : userQuizAttempt.id,
                        userId          : userQuizAttempt.userId,
                        attemptStarted  : userQuizAttempt.started,
                        attemptCompleted: userQuizAttempt.completed,
                        status          : userQuizAttempt.status,
                ]
        ))
        userQuizAttemptRepo.delete(userQuizAttempt)
        log.info("Removed [{}]", userQuizAttempt.toString())
        if (userQuizAttempt.status == UserQuizAttempt.QuizAttemptStatus.PASSED) {
            List<QuizToSkillDefRepo.ProjectIdAndSkillId> linkedSkills = quizToSkillDefRepo.getSkillsForQuiz(quizDef1.id)
            linkedSkills.each {
                List<UserPerformedSkill> userPerformedSkills = userPerformedSkillRepo.findAllBySkillRefIdAndUserId(it.skillRefId, userQuizAttempt.userId)
                if (userPerformedSkills) {
                    // since this is a quiz-based skill should never be more than 1
                    userPerformedSkills.each {
                        skillEventAdminService.removePerformedSkillEvent(it)
                    }
                }
            }
        }
    }

    @Transactional
    QuizMetrics getMetrics(String quizId, Date startDate, Date endDate) {
        QuizDef quiz = findQuizDef(quizId)
        boolean isSurvey = quiz.type == QuizDefParent.QuizType.Survey

        List<UserQuizAttemptRepo.QuizCounts> quizCounts = userQuizAttemptRepo.getUserQuizAttemptCounts(quizId, startDate, endDate)

        int totalNumAttempts = quizCounts ? quizCounts.collect { it.getNumAttempts() }.sum() : 0
        UserQuizAttemptRepo.QuizCounts passedQuizCounts = quizCounts.find {
            UserQuizAttempt.QuizAttemptStatus.PASSED == it.getStatus()
        }
        UserQuizAttemptRepo.QuizCounts failedQuizCounts = quizCounts.find {
            UserQuizAttempt.QuizAttemptStatus.FAILED == it.getStatus()
        }
        int numAttemptsPassed = passedQuizCounts ? passedQuizCounts.getNumAttempts() : 0
        int numAttemptsFailed = failedQuizCounts ? failedQuizCounts.getNumAttempts() : 0

        Integer totalNumDistinctUsers = isSurvey ? totalNumAttempts : userQuizAttemptRepo.getDistinctNumUsersByQuizId(quizId, startDate, endDate)
        int numDistinctUsersPassed = passedQuizCounts ? passedQuizCounts.getNumDistinctUsers() : 0
        int numDistinctUsersFailed = failedQuizCounts ? failedQuizCounts.getNumDistinctUsers() : 0

        Integer averageRuntimeInMs = userQuizAttemptRepo.getAverageMsRuntimeForQuiz(quizId, startDate, endDate)?.intValue()

        QuizQuestionsResult quizQuestionsResult = getQuestionDefs(quizId)
        List<QuizQuestionDefResult> questionDefResults = quizQuestionsResult?.questions
        List<UserQuizQuestionAttemptRepo.IdAndStatusCount> questionIdAndStatusCounts = userQuizQuestionAttemptRepo.getUserQuizQuestionAttemptCounts(quizId, startDate, endDate)
        List<UserQuizQuestionAttemptRepo.IdAndStatusCount> answerIdAndStatusCounts = userQuizQuestionAttemptRepo.getUserQuizAnswerAttemptCounts(quizId, startDate, endDate)

        Map<Integer, List<UserQuizQuestionAttemptRepo.IdAndStatusCount>> byQuestionId = questionIdAndStatusCounts.groupBy { it.getId() }
        Map<Integer, List<UserQuizQuestionAttemptRepo.IdAndStatusCount>> byAnswerId = answerIdAndStatusCounts.groupBy { it.getId() }

        List<QuizQuestionMetricsResult> questions = questionDefResults.collect { QuizQuestionDefResult questionDefResult ->
            List<UserQuizQuestionAttemptRepo.IdAndStatusCount> questionStatusCounts = byQuestionId[questionDefResult.id]
            UserQuizQuestionAttemptRepo.IdAndStatusCount questionCorrectCounts = questionStatusCounts?.find { it.getStatus() == UserQuizQuestionAttempt.QuizQuestionStatus.CORRECT.toString() }
            UserQuizQuestionAttemptRepo.IdAndStatusCount questionWrongCounts = questionStatusCounts?.find { it.getStatus() == UserQuizQuestionAttempt.QuizQuestionStatus.WRONG.toString() }
            return new QuizQuestionMetricsResult(
                    id: questionDefResult.id,
                    question: questionDefResult.question,
                    questionType: questionDefResult.questionType,
                    numAnsweredCorrect: questionCorrectCounts?.getCount() ?: 0,
                    numAnsweredWrong: questionWrongCounts?.getCount() ?: 0,

                    answers: questionDefResult.answers.collect { QuizAnswerDefResult quizAnswerDefResult ->
                        List<UserQuizQuestionAttemptRepo.IdAndStatusCount> answerStatusCounts = byAnswerId[quizAnswerDefResult.id]
                        UserQuizQuestionAttemptRepo.IdAndStatusCount answerCorrectCount = answerStatusCounts?.find { it.getStatus() == UserQuizAnswerAttempt.QuizAnswerStatus.CORRECT.toString() }
                        UserQuizQuestionAttemptRepo.IdAndStatusCount answerWrongCount = answerStatusCounts?.find { it.getStatus() == UserQuizAnswerAttempt.QuizAnswerStatus.WRONG.toString() }
                        int numAnswered = answerStatusCounts ? answerStatusCounts.collect { it.getCount() }.sum() : 0
                        new QuizAnswerMetricsResult(
                                id: quizAnswerDefResult.id,
                                answer: quizAnswerDefResult.answer,
                                multiPartAnswer: quizAnswerDefResult.multiPartAnswer,
                                isCorrect: isSurvey ? true : quizAnswerDefResult.isCorrect,
                                numAnswered: numAnswered,
                                numAnsweredCorrect: isSurvey ? numAnswered : (answerCorrectCount?.getCount() ?: 0),
                                numAnsweredWrong: isSurvey ? 0 : (answerWrongCount?.getCount() ?: 0),
                                allowCustomText: quizAnswerDefResult.allowCustomText,
                        )
                    }
            )
        }

        return new QuizMetrics(
                quizType: quiz.type,
                numTaken: totalNumAttempts,
                numPassed: numAttemptsPassed,
                numFailed: numAttemptsFailed,
                numTakenDistinctUsers: totalNumDistinctUsers,
                numPassedDistinctUsers: numDistinctUsersPassed,
                numFailedDistinctUsers: numDistinctUsersFailed,
                avgAttemptRuntimeInMs: averageRuntimeInMs,
                questions: questions,
        )
    }

    private QuizQuestionDefResult convert(QuizQuestionDef savedQuestion, List<QuizAnswerDef> savedAnswers) {
        QuestionAttrs qAttrs = savedQuestion.attributes ? mapper.readValue(savedQuestion.attributes, QuestionAttrs.class) : null
        new QuizQuestionDefResult(
                id: savedQuestion.id,
                question: InputSanitizer.unsanitizeForMarkdown(savedQuestion.question),
                answerHint: savedQuestion.answerHint,
                questionType: savedQuestion.type,
                answers: savedAnswers.collect { convert(it) }.sort { it.displayOrder },
                displayOrder: savedQuestion.displayOrder,
                attributes: qAttrs,
        )
    }

    private QuizAnswerDefResult convert(QuizAnswerDef savedAnswer) {
        JsonSlurper jsonSlurper = new JsonSlurper()
        def multiPartAnswer = savedAnswer.multiPartAnswer ? jsonSlurper.parseText(savedAnswer.multiPartAnswer) : null
        new QuizAnswerDefResult(
                id: savedAnswer.id,
                answer: savedAnswer.answer,
                isCorrect: Boolean.valueOf(savedAnswer.isCorrectAnswer),
                allowCustomText: savedAnswer.allowCustomText,
                displayOrder: savedAnswer.displayOrder,
                multiPartAnswer: new QuizMultiPartAnswer(term: multiPartAnswer?.term, value: multiPartAnswer?.value)
        )
    }

    @Transactional(readOnly = true)
    UserGradedQuizQuestionsResult getUsersGradedResult(String quizId, Integer quizAttemptId) {
        QuizDef quizDef = findQuizDef(quizId)
        UserQuizAttempt userQuizAttempt = findUserQuizAttempt(quizAttemptId)
        if (userQuizAttempt.quizDefinitionRefId != quizDef.id) {
            throw new SkillQuizException("Provided quiz attempt id [${quizAttemptId}] is not for [${quizId}] quiz", ErrorCode.BadParam)
        }
        return getAttemptGradedResult(quizDef, userQuizAttempt)
    }

    @Transactional(readOnly = true)
    UserGradedQuizQuestionsResult getCurrentUserAttemptGradedResult(Integer quizAttemptId) {
        UserInfo currentUser = userInfoService.currentUser
        UserQuizAttempt userQuizAttempt = findUserQuizAttempt(quizAttemptId)
        if (!currentUser.username.equalsIgnoreCase(userQuizAttempt.userId)) {
            throw new SkillQuizException("Provided quiz attempt id [${quizAttemptId}] is not for [${currentUser.username}] user", ErrorCode.BadParam)
        }
        QuizDef quizDef = quizDefRepo.findById(userQuizAttempt.quizDefinitionRefId).get()
        if (userCommunityService.isUserCommunityOnlyQuiz(quizDef.id) && !userCommunityService.isUserCommunityMember(currentUser.username)) {
            throw new SkillQuizException("User [${currentUser.username}] does not have access to quiz [${quizAttemptId}]", quizDef.quizId, ErrorCode.AccessDenied)
        }

        UserGradedQuizQuestionsResult res = getAttemptGradedResult(quizDef, userQuizAttempt, false)
        res.associatedSkills = quizAssociatedSkillsService.getAssociatedSkills([quizDef.quizId])
        return res
    }


    private AiGradingStatusResult createAiGradingStatusResult(UserQuizAnswerAttempt.QuizAnswerStatus answerStatus, Integer aiGradingAttemptCount) {
        Boolean needsGrading = answerStatus == UserQuizAnswerAttempt.QuizAnswerStatus.NEEDS_GRADING
        Integer aiGradingAttemptsLeft = (taskConfig.aiGraderMaxRetries + 1) - aiGradingAttemptCount
        Boolean aiGradingHasFailedAttempts = aiGradingAttemptCount > 1 || (needsGrading && aiGradingAttemptCount == 1)
        Boolean aiGradingHasFailed = aiGradingAttemptsLeft <= 0

        return new AiGradingStatusResult(
                attemptCount: aiGradingAttemptCount,
                attemptsLeft: aiGradingAttemptsLeft,
                hasFailedAttempts: aiGradingHasFailedAttempts,
                failed: aiGradingHasFailed,
        )
    }

    UserGradedQuizQuestionsResult getAttemptGradedResult(QuizDef quizDef, UserQuizAttempt userQuizAttempt, boolean alwaysReturnQuestions = true) {
        String quizId = quizDef.quizId
        boolean isSurvey = quizDef.type == QuizDefParent.QuizType.Survey
        UserAttrs userAttrs = userAttrsRepo.findByUserIdIgnoreCase(userQuizAttempt.userId)
        List<UserQuizAnswerAttemptRepo.AnswerIdAndAnswerText> alreadySelected = userQuizAnswerAttemptRepo.getSelectedAnswerIdsAndText(userQuizAttempt.id)
        List<UserQuizAnswerGradedRepo.GradedInfo> manuallyGradedAnswers = userQuizAnswerGradedRepo.getGradedAnswersForQuizAttemptId(userQuizAttempt.id)
        boolean shouldHideQuestions = quizSettingsRepo.findBySettingAndQuizRefId(QuizSettings.HideCorrectAnswersOnCompletedQuiz.setting, quizDef.id)?.isEnabled()

        List<QuizQuestionDef> dbQuestionDefs = quizQuestionRepo.findQuestionDefsForSpecificQuizAttempt(userQuizAttempt.id)
        List<QuizAnswerDef> dbAnswersDef = quizAnswerRepo.findAllByQuestionRefIdIn(dbQuestionDefs.collect({ it.id }))
        List<UserQuizQuestionAttempt> questionAttempts = userQuizQuestionAttemptRepo.findAllByUserQuizAttemptRefId(userQuizAttempt.id)
        Map<Integer, UserQuizQuestionAttempt> questionAttemptsByQuestionId = questionAttempts.collectEntries { UserQuizQuestionAttempt attempt ->
            [(attempt.quizQuestionDefinitionRefId): attempt]
        }
        Map<Integer, List<QuizAnswerDef>> byQuestionId = dbAnswersDef.groupBy { it.questionRefId }
        Map<Integer, List<UserQuizAnswerGradedRepo.GradedInfo>> manuallyGradedAnswersByAnswerAttemptId = manuallyGradedAnswers.groupBy { it.answerAttemptId }

        List<UserGradedQuizQuestionResult> questions = dbQuestionDefs
                // Preserve the learner's question order, with a fallback for legacy attempts.
                .sort { QuizQuestionDef questionDef -> questionAttemptsByQuestionId[questionDef.id]?.displayOrder ?: questionDef.displayOrder }
                .withIndex()
                .collect { QuizQuestionDef questionDef, int index ->
                    QuestionAttrs questionAttrs = questionDef.attributes ? mapper.readValue(questionDef.attributes, QuestionAttrs.class) : null
                    // Answer order is not stored per attempt; history uses configured answer order.
                    List<QuizAnswerDef> quizAnswerDefs = byQuestionId[questionDef.id].sort { QuizAnswerDef answer -> answer.displayOrder }

                    boolean isTextInput = questionDef.type == QuizQuestionType.TextInput
                    boolean isRating = questionDef.type == QuizQuestionType.Rating
                    boolean isMatching = questionDef.type == QuizQuestionType.Matching
                    boolean isFillInTheBlank = questionDef.type == QuizQuestionType.FillInTheBlank

                    List<UserGradedQuizAnswerResult> answers = quizAnswerDefs.collect { QuizAnswerDef answerDef ->
                        UserQuizAnswerAttemptRepo.AnswerIdAndAnswerText foundSelected = alreadySelected.find { it.answerId == answerDef.id }

                        AnswerGradingResult gradingResult = null
                        if (isTextInput && foundSelected) {
                            UserQuizAnswerGradedRepo.GradedInfo gradedInfo = manuallyGradedAnswersByAnswerAttemptId[foundSelected.answerAttemptId]?.first()
                            if (gradedInfo) {
                                gradingResult = new AnswerGradingResult(
                                        graderUserId: gradedInfo.getGraderUserId(),
                                        graderUserIdForDisplay: gradedInfo.getGraderUserIdForDisplay(),
                                        graderFirstname: gradedInfo.getGraderFirstname(),
                                        graderLastname: gradedInfo.getGraderLastname(),
                                        feedback: gradedInfo.getFeedback(),
                                        aiConfidenceLevel: gradedInfo.getAiConfidenceLevel(),
                                        gradedOn: gradedInfo.getGradedOn(),
                                )
                            }
                        }

                        def answer
                        def isSelected = foundSelected != null
                        if (isTextInput) {
                            answer = foundSelected?.answerText
                        } else if (isMatching) {
                            def originalAnswer = jsonSlurper.parseText(answerDef.multiPartAnswer)
                            originalAnswer.answer = originalAnswer.value
                            originalAnswer.value = foundSelected?.answerText
                            isSelected = originalAnswer.value == originalAnswer.answer
                            answer = new UserGradedQuizAnswerResult.MatchingAnswer(
                                    term: originalAnswer.term,
                                    selectedMatch: InputSanitizer.unsanitizeEscapedHtml(originalAnswer.value),
                                    correctMatch: InputSanitizer.unsanitizeEscapedHtml(originalAnswer.answer)
                            )
                        } else if(isFillInTheBlank) {
                            answer = [
                                    answerText: foundSelected?.answerText,
                                    isCorrect: foundSelected?.answerStatus
                            ]
                        } else {
                            answer = InputSanitizer.unsanitizeEscapedHtml(answerDef.answer)
                            // saved text is shown even if the answer no longer allows text
                            if (foundSelected?.answerText) {
                                answer = "${answer}: ${InputSanitizer.unsanitizeEscapedHtml(foundSelected.answerText)}".toString()
                            }
                        }
                        Boolean needsGrading = foundSelected && foundSelected.answerStatus == UserQuizAnswerAttempt.QuizAnswerStatus.NEEDS_GRADING
                        AiGradingStatusResult aiGradingStatus = createAiGradingStatusResult(foundSelected?.answerStatus, foundSelected?.aiGradingAttemptCount ?: 0)
                        return new UserGradedQuizAnswerResult(
                                id: answerDef.id,
                                answer: answer,
                                isConfiguredCorrect: Boolean.valueOf(answerDef.isCorrectAnswer),
                                isSelected: isSelected,
                                needsGrading: needsGrading,
                                gradingResult: gradingResult,
                                aiGradingStatus: aiGradingStatus,
                        )
                    }

                    UserQuizQuestionAttempt userQuizQuestionAttempt = questionAttemptsByQuestionId[questionDef.id]
                    boolean isCorrect = false
                    if (isSurvey) {
                        isCorrect = true
                    } else {
                        if (questionDef.type == QuizQuestionType.Matching) {
                            isCorrect = (!answers.find { it.answer.correctMatch != it.answer.selectedMatch }) as Boolean
                        } else if (questionDef.type == QuizQuestionType.TextInput || questionDef.type == QuizQuestionType.FillInTheBlank) {
                            isCorrect = userQuizQuestionAttempt?.status == UserQuizQuestionAttempt.QuizQuestionStatus.CORRECT
                        } else {
                            isCorrect = !answers.find { it.isConfiguredCorrect != it.isSelected }
                        }
                    }

                    boolean needsGrading = answers.find { it.needsGrading } != null
                    return new UserGradedQuizQuestionResult(
                            id: questionDef.id,
                            questionNum: userQuizQuestionAttempt?.displayOrder ?: index + 1,
                            question: InputSanitizer.unsanitizeForMarkdown(questionDef.question),
                            questionType: questionDef.type,
                            answers: answers,
                            isCorrect: isCorrect,
                            needsGrading: needsGrading,
                            aiGradingConfigured: questionAttrs?.textInputAiGradingConf?.enabled
                    )
                }

        Integer numQuestionsToPass = userQuizAttempt.numQuestionsToPass
        if (userQuizAttempt.status == UserQuizAttempt.QuizAttemptStatus.INPROGRESS) {
            Integer confNumQuestionsPass = getMinNumQuestionsToPassSetting(quizDef.id)
            if (confNumQuestionsPass > 0) {
                numQuestionsToPass = confNumQuestionsPass
            }
        }

        String userTag
        if (StringUtils.isNotBlank(usersTableAdditionalUserTagKey)) {
            List<UserTag> userTags = userTagRepo.findAllByUserIdAndKeyIn(userAttrs.userId, [usersTableAdditionalUserTagKey.toLowerCase()].toSet())
            userTag = userTags ? userTags.first()?.value : null
        }

        boolean isPassed = userQuizAttempt.status == UserQuizAttempt.QuizAttemptStatus.PASSED
        boolean isFailed = userQuizAttempt.status == UserQuizAttempt.QuizAttemptStatus.FAILED
        boolean shouldReturnAllQuestions = (alwaysReturnQuestions || isPassed) ?: quizSettingsRepo.findBySettingAndQuizRefId(QuizSettings.AlwaysShowCorrectAnswers.setting, quizDef.id)
        List<UserGradedQuizQuestionResult> questionsToReturn = questions
        if (!shouldReturnAllQuestions) {
            if (userQuizAttempt.status == UserQuizAttempt.QuizAttemptStatus.NEEDS_GRADING) {
                questionsToReturn = []
            } else {
                questionsToReturn = questions.findAll { it.questionType == QuizQuestionType.TextInput }
            }
        }
        Integer numQuestionsPassed = questions.count { it.isCorrect }

        UserGradedQuizQuestionsResult res = new UserGradedQuizQuestionsResult(
                quizId: quizDef.quizId,
                quizType: quizDef.type,
                quizName: quizDef.name,
                userId: userAttrs.userId,
                userIdForDisplay: userAttrs.userIdForDisplay,
                status: userQuizAttempt.status,
                questions: shouldHideQuestions && !alwaysReturnQuestions ? [] : (questionsToReturn ?: null),
                allQuestionsReturned: questionsToReturn.size() == questions.size(),
                numQuestions: questions.size(),
                numQuestionsToPass: numQuestionsToPass,
                numQuestionsPassed: numQuestionsPassed,
                started: userQuizAttempt.started,
                completed: userQuizAttempt.completed,
                userTag: userTag,
                questionsHidden: shouldHideQuestions
        )
        QuizSetting maxNumAttemptsSetting = quizSettingsRepo.findBySettingAndQuizRefId(QuizSettings.MaxNumAttempts.setting, quizDef.id)
        QuizSetting multipleTakes = quizSettingsRepo.findBySettingAndQuizRefId(QuizSettings.MultipleTakes.setting, quizDef.id)
        UserQuizAttemptRepo.UserQuizAttemptStats userAttemptsStats = userQuizAttemptRepo.getUserAttemptsStats(userQuizAttempt.userId, quizDef.id, UserQuizAttempt.QuizAttemptStatus.INPROGRESS, UserQuizAttempt.QuizAttemptStatus.PASSED)
        res.isAttemptAlreadyInProgress = userAttemptsStats?.getIsAttemptAlreadyInProgress() ?: false
        res.userNumPreviousQuizAttempts = userAttemptsStats?.getUserNumPreviousQuizAttempts() ?: 0
        res.userQuizPassed = userAttemptsStats?.getUserQuizPassed() ?: false
        res.userLastQuizAttemptDate = userAttemptsStats?.getUserLastQuizAttemptCompleted() ?: null
        res.maxAttemptsAllowed = maxNumAttemptsSetting ? Integer.valueOf(maxNumAttemptsSetting.value) : -1
        res.multipleTakes = multipleTakes ? Boolean.valueOf(multipleTakes.value) : false
        return res
    }

    @Profile
    private Integer getMinNumQuestionsToPassSetting(Integer quizRefId) {
        QuizSetting quizSetting = quizSettingsRepo.findBySettingAndQuizRefId(QuizSettings.MinNumQuestionsToPass.setting, quizRefId)
        return quizSetting ? Integer.valueOf(quizSetting.value) : -1
    }


    QuizDef findQuizDef(String quizId) {
        QuizDef updatedDef = quizDefRepo.findByQuizIdIgnoreCase(quizId)
        if (!updatedDef) {
            throw new SkillQuizException("Failed to find quiz id.", quizId, ErrorCode.BadParam)
        }
        return updatedDef
    }

    @Transactional
    CopyValidationRes validateCopyQuestionsToAnotherQuiz(String fromQuiz, String toQuiz, Integer numberOfQuestions) {
        QuizDef sourceQuiz = findQuizDef(fromQuiz)
        QuizDef destinationQuiz = findQuizDef(toQuiz)
        fromQuiz = sourceQuiz.quizId
        toQuiz = destinationQuiz.quizId

        if (numberOfQuestions != null) {
            QuizValidator.isTrue(numberOfQuestions > 0, "numberOfQuestions must be greater than 0", fromQuiz)
        }

        if (sourceQuiz.type !== destinationQuiz.type) {
            String errorMessage = "Can not copy questions between quizzes and surveys - [${fromQuiz}], [${toQuiz}]"
            return new CopyValidationRes(isAllowed: false, validationErrors: [errorMessage])
        }

        if(userCommunityService.isUserCommunityOnlyQuiz(fromQuiz) && !userCommunityService.isUserCommunityOnlyQuiz(toQuiz)) {
            String fromCommunity = userCommunityService.getQuizUserCommunity(fromQuiz)
            String toCommunity = userCommunityService.getQuizUserCommunity(toQuiz)

            String errorMessage = "Can not copy questions from ${fromCommunity} quizzes to ${toCommunity} quizzes."
            return new CopyValidationRes(isAllowed: false, validationErrors: [errorMessage])
        }

        // Internal whole-quiz copies omit the count; validate their actual size.
        Integer questionsToCopy = numberOfQuestions != null ? numberOfQuestions : quizQuestionRepo.countByQuizId(fromQuiz)
        Integer questions = quizQuestionRepo.countByQuizId(toQuiz)
        long totalQuestions = questions.longValue() + questionsToCopy.longValue()
        Integer maxQuestions = publicProps.getInt(PublicProps.UiProp.maxQuestionsPerQuiz)

        if (totalQuestions > maxQuestions) {
            String quizName = destinationQuiz.name
            String quizType = destinationQuiz.type.toString()
            String errorMessage = "A ${quizType} can not have more than ${maxQuestions} questions. ${quizName} currently has ${questions} questions"
            if (questions == maxQuestions) {
                errorMessage += " and can not accept additional questions."
            } else {
                errorMessage += " and can not accept all the selected questions. Please select fewer questions to copy."
            }
            return new CopyValidationRes(isAllowed: false, validationErrors: [errorMessage])
        }

        CopyValidationRes res = new CopyValidationRes(isAllowed: true, validationErrors: [])
        return res;
    }

    private void validate(QuizDef quizDef, QuizQuestionDefRequest questionDefRequest) {
        if (questionDefRequest.answers?.any { it?.allowCustomText }) {
            QuizValidator.isTrue(quizDef.type == QuizDefParent.QuizType.Survey &&
                    questionDefRequest.questionType in [QuizQuestionType.SingleChoice, QuizQuestionType.MultipleChoice],
                    'Custom text answers are only supported for choice-based survey questions', quizDef.quizId)
        }

        String quizId = quizDef.getQuizId()
        QuizValidator.isNotBlank(questionDefRequest.question, "question", quizId)
        QuizValidator.isNotNull(questionDefRequest.questionType, "questionType", quizId)

        propsBasedValidator.quizValidationMaxIntValue(PublicProps.UiProp.maxAnswersPerQuizQuestion, "Number of Answers", questionDefRequest.answers?.size() ?: 0, quizId)
        if (questionDefRequest.questionType == QuizQuestionType.Rating) {
            propsBasedValidator.quizValidationMaxIntValue(PublicProps.UiProp.maxAnswersPerQuizQuestion, "Number of Answers", questionDefRequest.questionScale, quizId)
        }

        propsBasedValidator.quizValidationMaxStrLength(PublicProps.UiProp.descriptionMaxLength, "Question", questionDefRequest.question, quizDef.quizId)
        propsBasedValidator.quizValidationMaxStrLength(PublicProps.UiProp.maxQuizAnswerHintLength, "Answer Hint", questionDefRequest.answerHint, quizDef.quizId)
        int numQuestions = quizQuestionRepo.countByQuizId(quizDef.quizId)
        propsBasedValidator.quizValidationMaxIntValue(PublicProps.UiProp.maxQuestionsPerQuiz, "Number of Questions", numQuestions + 1, quizDef.quizId)
        CustomValidationResult customValidationResult = customValidator.validateDescription(new CustomValidator.ValidateDescReq(description: questionDefRequest.question, quizId: quizDef.quizId))
        if (!customValidationResult.valid) {
            throw new SkillQuizException("Question: ${customValidationResult.msg}", quizId, ErrorCode.BadParam)
        }
        customValidationResult = customValidator.validateDescription(new CustomValidator.ValidateDescReq(description: questionDefRequest.answerHint, quizId: quizDef.quizId))
        if (!customValidationResult.valid) {
            throw new SkillQuizException("Answer Hint: ${customValidationResult.msg}", quizId, ErrorCode.BadParam)
        }

        if (questionDefRequest.questionType == QuizQuestionType.FillInTheBlank) {
            String unescapedQuestion = questionDefRequest.question.replaceAll(/\\_/, '_')
            int blankCount = (unescapedQuestion =~ /_{2,}/).count
            QuizValidator.isTrue(blankCount == questionDefRequest.answers?.size(), "FillInTheBlank questions require one answer for each blank", quizId)
            QuizValidator.isNotNull(questionDefRequest.answers, "answers", quizId)
            QuizValidator.isTrue(!questionDefRequest.answers.isEmpty(), "Must have at least 1 answer", quizId)
            questionDefRequest.answers.each { answer ->
                QuizValidator.isNotNull(answer, "answers entry", quizId)
                QuizValidator.isNotBlank(answer.answer, "answers.answer", quizId, true)
                propsBasedValidator.quizValidationMaxStrLength(PublicProps.UiProp.maxQuizTextAnswerLength, "Answer", answer.answer, quizId)

                // Allow an optional trailing delimiter, but still reject empty answer options.
                String answerOptions = answer.answer.replaceFirst(/;\s*$/, '')
                String normalizedAnswer = InputSanitizer.unsanitizeEscapedHtml(InputSanitizer.sanitize(answerOptions))
                QuizValidator.isTrue(normalizedAnswer.split(';', -1).every { it.trim() },
                        "Each acceptable answer option must contain text", quizId)
            }
        } else if (questionDefRequest.questionType != QuizQuestionType.TextInput && questionDefRequest.questionType != QuizQuestionType.Rating) {
            QuizValidator.isNotNull(questionDefRequest.answers, "answers", quizId)
            QuizValidator.isTrue(questionDefRequest.answers.size() >= 2, "Must have at least 2 answers", quizId)
            Set<String> matchingTerms = new HashSet<>()
            Set<String> matchingValues = new HashSet<>()
            questionDefRequest.answers.each {
                if (questionDefRequest.questionType != QuizQuestionType.Matching) {
                    QuizValidator.isNotBlank(it.answer, "answers.answer", quizId, true)
                    propsBasedValidator.quizValidationMaxStrLength(PublicProps.UiProp.maxQuizTextAnswerLength, "Answer", it.answer, quizDef.quizId)
                } else {
                    String term = it.multiPartAnswer?.term
                    QuizValidator.isNotBlank(term, "answers.multiPartAnswer.term", quizId, true)
                    propsBasedValidator.quizValidationMaxStrLength(PublicProps.UiProp.maxQuizTextAnswerLength, "answers.multiPartAnswer.term", term, quizDef.quizId)

                    String value = it.multiPartAnswer?.value
                    QuizValidator.isNotBlank(value, "answers.multiPartAnswer.value", quizId, true)
                    propsBasedValidator.quizValidationMaxStrLength(PublicProps.UiProp.maxQuizTextAnswerLength, "answers.multiPartAnswer.value", value, quizDef.quizId)

                    String normalizedTerm = InputSanitizer.normalizeForCaseInsensitiveComparison(term)
                    String normalizedValue = InputSanitizer.normalizeForCaseInsensitiveComparison(value)
                    QuizValidator.isNotBlank(normalizedTerm, "answers.multiPartAnswer.term", quizId, true)
                    QuizValidator.isNotBlank(normalizedValue, "answers.multiPartAnswer.value", quizId, true)
                    QuizValidator.isTrue(matchingTerms.add(normalizedTerm), "Answers can not contain duplicate terms or values", quizId)
                    QuizValidator.isTrue(matchingValues.add(normalizedValue), "Answers can not contain duplicate terms or values", quizId)
                }
            }
        }
        if (quizDef.type == QuizDefParent.QuizType.Quiz) {
            if (questionDefRequest.questionType == QuizQuestionType.MultipleChoice) {
                QuizValidator.isTrue(questionDefRequest.answers.count({ it.isCorrect }) >= 2, "For questionType=[${QuizQuestionType.MultipleChoice}] must provide >= 2 correct answers", quizId)
            } else if (questionDefRequest.questionType == QuizQuestionType.SingleChoice) {
                QuizValidator.isTrue(questionDefRequest.answers.count({ it.isCorrect }) == 1, "For questionType=[${QuizQuestionType.SingleChoice}] must provide exactly 1 correct answer", quizId)
            }
        } else {
            QuizValidator.isTrue(questionDefRequest.answers.find({ it.isCorrect }) == null, "All answers for a survey questions must set to isCorrect=false", quizId)
        }

        if (questionDefRequest.questionType == QuizQuestionType.TextInput || questionDefRequest.questionType == QuizQuestionType.Rating) {
            if (questionDefRequest.answers) {
                throw new SkillQuizException("Questions with type of ${QuizQuestionType.TextInput} must not provide an answer]", quizId, ErrorCode.BadParam)
            }
        }

    }

    @Transactional(readOnly = true)
    List<LabelCountItem> getUserTagCounts(String quizId, String userTag, Date startDate, Date endDate) {
        userTagMetricsValidator.validateQuizMetricsKey(userTag, quizId)
        PageRequest pageRequest = PageRequest.of(0, 20, DESC, "tagCount")
        List<UserQuizAttemptRepo.TagValueCount> tagValueCounts = userQuizAttemptRepo.getUserTagCounts(quizId, userTag, startDate, endDate, pageRequest)
        return tagValueCounts?.collect { new LabelCountItem(value: it.tagValue, count: it.tagCount) }
    }

    @Transactional(readOnly = true)
    List<TimestampCountItem> getUsageOverTime(String quizId, Date startDate, Date endDate) {
        List<UserQuizAttemptRepo.DateCount> usageOverTime = userQuizAttemptRepo.getUsageOverTime(quizId, startDate, endDate)
        if (!usageOverTime) {
            return []
        }

        Date previousDate
        List<TimestampCountItem> res = usageOverTime.collect {
            List<TimestampCountItem> res = []
            Date currentDate = new Date(it.dateVal.getTime())
            if (previousDate) {
                List<DayCountItem> items = ZeroFillDayCountItemUtil.zeroFillDailyGaps(currentDate, previousDate, false)
                if (items) {
                    List<TimestampCountItem> timestampCountItems = items.collect {
                        new TimestampCountItem(value: it.day.time, count: it.count)
                    }.sort { it.value }
                    res.addAll(timestampCountItems)
                }
            }

            res.add(new TimestampCountItem(value: currentDate.getTime(), count: it.count))
            previousDate = currentDate
            return res
        }.flatten()

        Date now = StartDateUtil.computeStartDate(new Date(), EventType.DAILY)
        List<DayCountItem> items = ZeroFillDayCountItemUtil.zeroFillDailyGaps(now, previousDate, true)
        if (items) {
            items.forEach({ item ->
                if (item.day >= startDate && item.day <= endDate) {
                    res.add(new TimestampCountItem(value: item.day.time, count: item.count))
                }
            })
        }

        return res.sort { it.value }
    }

    @Transactional()
    void deleteQuiz(String quizId) {
        QuizDef quizDef = findQuizDef(quizId)
        if (quizToSkillDefRepo.countByQuizRefId(quizDef.id) > 0) {
            throw new SkillQuizException("Not allowed to remove quiz when assigned to at least 1 skill", quizDef.quizId, ErrorCode.InternalError)
        }
        int numRemoved = quizDefRepo.deleteByQuizIdIgnoreCase(quizDef.quizId)
        log.debug("Deleted project with id [{}]. Removed [{}] record", quizId, numRemoved)
        userActionsHistoryService.saveUserAction(new UserActionInfo(
                action: DashboardAction.Delete,
                item: DashboardItem.Quiz,
                itemId: quizDef.quizId,
                quizId: quizDef.quizId,
        ))
    }

    @Transactional()
    Integer countNumSkillsQuizAssignedTo(String quizId) {
        QuizDef quizDef = findQuizDef(quizId)
        return quizToSkillDefRepo.countByQuizRefId(quizDef.id);
    }

    @Transactional()
    List<QuizSkillResult> getSkillsForQuiz(String quizId) {
        UserInfo currentUser = userInfoService.currentUser
        QuizDef quizDef = findQuizDef(quizId)
        return quizToSkillDefRepo.getSkillsForQuizWithSubjects(quizDef.id, currentUser.username);
    }

    @Transactional(readOnly = true)
    boolean existsByQuizId(String quizId) {
        return quizDefRepo.existsByQuizIdIgnoreCase(quizId)
    }

    @Transactional(readOnly = true)
    boolean existsByQuizName(String quizName) {
        return quizDefRepo.existsByNameIgnoreCase(quizName)
    }


    Set<String> availableQuizTypes = QuizDefParent.QuizType.values().collect({ it.toString() }).toSet()

    private void validateQuizDefRequest(String quizId, QuizDefRequest quizDefRequest) {
        IdFormatValidator.validate(quizId)
        propsBasedValidator.quizValidationMaxStrLength(PublicProps.UiProp.maxIdLength, "QuizId", quizId, quizId)
        propsBasedValidator.quizValidationMinStrLength(PublicProps.UiProp.minIdLength, "QuizId", quizId, quizId)

        propsBasedValidator.quizValidationMaxStrLength(PublicProps.UiProp.maxQuizNameLength, "Quiz Name", quizDefRequest.name, quizId)
        propsBasedValidator.quizValidationMinStrLength(PublicProps.UiProp.minNameLength, "Quiz Name", quizDefRequest.name, quizId)

        if (quizDefRequest.description) {
            propsBasedValidator.quizValidationMaxStrLength(PublicProps.UiProp.descriptionMaxLength, "Quiz Description", quizDefRequest.description, quizId)
        }

        QuizValidator.isNotBlank(quizDefRequest.type, "Type")
        if (!availableQuizTypes.contains(quizDefRequest.type)) {
            throw new SkillQuizException("Not supported quiz type [${quizDefRequest.type}] please select one from ${availableQuizTypes}", quizId, ErrorCode.BadParam)
        }

        if (!quizDefRequest?.name) {
            throw new SkillQuizException("Quiz name was not provided.", quizId, ErrorCode.BadParam)
        }
    }


    @Profile
    private void validateUserCommunityProps(String quizId, QuizDefParent existingQuizDef, Boolean enableProtectedUserCommunity) {
        if (enableProtectedUserCommunity != null) {
            if (enableProtectedUserCommunity) {
                String userId = userInfoService.currentUserId
                if (!userCommunityService.isUserCommunityMember(userId)) {
                    throw new SkillQuizException("User [${userId}] is not allowed to set [enableProtectedUserCommunity] to true", quizId, ErrorCode.AccessDenied)
                }

                EnableUserCommunityValidationRes enableProjValidationRes = userCommunityService.validateQuizForCommunity(quizId)
                if (!enableProjValidationRes.isAllowed) {
                    String reasons = enableProjValidationRes.unmetRequirements.join("\n")
                    throw new SkillQuizException("Not Allowed to set [enableProtectedUserCommunity] to true. Reasons are:\n${reasons}", quizId, ErrorCode.AccessDenied)
                }
            } else if (existingQuizDef) {
                QuizValidator.isTrue(!userCommunityService.isUserCommunityOnlyQuiz(existingQuizDef.id), "Once quiz [enableProtectedUserCommunity=true] it cannot be flipped to false", quizId)
            }
        }
    }

    private QuizDefResult convert(QuizDefRepo.QuizDefBasicResult quizDefSummaryResult, Boolean isCommunityMember) {
        QuizDefResult result = Props.copy(quizDefSummaryResult, new QuizDefResult())
        result.type = QuizDefParent.QuizType.valueOf(quizDefSummaryResult.getQuizType())
        result.displayOrder = 0 // todo

        Boolean isUserCommunityEnableForThisQuiz = Boolean.valueOf(quizDefSummaryResult.userCommunityEnabled)
        result.userCommunity = isCommunityMember ? userCommunityService.getCommunityNameBasedOnConfAndItemStatus(isUserCommunityEnableForThisQuiz) : null
        result.name = InputSanitizer.unsanitizeName(result.name)
        return result
    }

    private QuizDefResult convert(QuizDef updatedDef) {
        QuizDefResult result = Props.copy(updatedDef, new QuizDefResult())
        result.displayOrder = 0 // todo

        UserInfo userInfo = userInfoService.currentUser
        Boolean isCommunityMember = userCommunityService.isUserCommunityMember(userInfo.username);
        result.userCommunity = isCommunityMember ? userCommunityService.getQuizUserCommunity(updatedDef.quizId) : null
        result.name = InputSanitizer.unsanitizeName(result.name)
        return result
    }

    private QuizDefResult convert(QuizDefWithDescription updatedDef) {
        QuizDefResult result = Props.copy(updatedDef, new QuizDefResult())
        result.description = InputSanitizer.unsanitizeForMarkdown(result.description)
        result.displayOrder = 0 // todo

        UserInfo userInfo = userInfoService.currentUser
        Boolean isCommunityMember = userCommunityService.isUserCommunityMember(userInfo.username);
        result.userCommunity = isCommunityMember ? userCommunityService.getQuizUserCommunity(updatedDef.quizId) : null
        result.name = InputSanitizer.unsanitizeName(result.name)
        return result
    }
}
