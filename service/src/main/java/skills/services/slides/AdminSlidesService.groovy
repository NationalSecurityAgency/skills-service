/**
 * Copyright 2025 SkillTree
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
package skills.services.slides

import groovy.util.logging.Slf4j
import org.apache.commons.lang3.StringUtils
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.MediaType
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.util.unit.DataSize
import org.springframework.web.multipart.MultipartFile
import skills.auth.UserInfoService
import skills.controller.exceptions.SkillException
import skills.services.LockingService
import skills.services.attributes.SkillAttributeService
import skills.services.attributes.SlidesAttrs
import skills.services.userActions.DashboardAction
import skills.services.userActions.DashboardItem
import skills.services.userActions.UserActionInfo
import skills.services.userActions.UserActionsHistoryService
import skills.storage.model.Attachment
import skills.storage.repos.AttachmentRepo

@Service
@Slf4j
class AdminSlidesService {

    @Value('#{"${skills.config.ui.maxSlidesUploadSize:250MB}"}')
    DataSize maxAttachmentSize;

    @Value('#{"${skills.config.allowedSlidesUploadMimeTypes}"}')
    List<MediaType> allowedSlidesUploadMimeTypes;

    @Autowired
    AttachmentRepo attachmentRepo

    @Autowired
    SkillAttributeService skillAttributeService

    @Autowired
    UserActionsHistoryService userActionsHistoryService

    @Autowired
    UserInfoService userInfoService

    @Autowired
    SlidesHelper slidesHelper

    @Autowired LockingService lockingService

    @Transactional
    SlidesAttrs saveSlides(String projectId, String skillId, Boolean isAlreadyHosted,
                              MultipartFile file, String slidesUrl, Double width) {
        lockingService.lockProject(projectId)
        skillAttributeService.requireWritableSkill(projectId, skillId, "Cannot set slide attributes of read-only skill")

        SlidesAttrs existingAttributes = skillAttributeService.getSlidesAttrs(projectId, skillId)
        final boolean isEdit = existingAttributes?.url

        SlidesAttrs resAttributes = new SlidesAttrs()
        if (isAlreadyHosted) {
            slidesHelper.updateSlideAttrsWhenAlreadyHosted(resAttributes, existingAttributes)
        } else  {
            if (StringUtils.isBlank(slidesUrl) && !file) {
                throw new SkillException("Either url or file must be supplied", projectId, skillId)
            }

            if (existingAttributes?.internallyHostedAttachmentUuid) {
                attachmentRepo.deleteByUuidAndProjectIdAndSkillId(existingAttributes.internallyHostedAttachmentUuid, projectId, skillId)
            }

            resAttributes = validateAndSave(slidesUrl, projectId, skillId, file, resAttributes)
        }

        resAttributes.width = width

        skillAttributeService.saveSlidesAttrs(projectId, skillId, resAttributes)

        userActionsHistoryService.saveUserAction(new UserActionInfo(
                action: isEdit ? DashboardAction.Edit : DashboardAction.Create,
                item: DashboardItem.SlidesSettings,
                itemId: skillId,
                projectId: projectId,
                actionAttributes: resAttributes
        ))

        return resAttributes
    }

    SlidesAttrs validateAndSave(String slidesUrl, String projId, String skillId, MultipartFile file, SlidesAttrs slidesAttrs) {
        if (file) {
            slidesHelper.validate(slidesUrl, file)
            Attachment attachment = slidesHelper.constructAttachment(file)
            attachment.projectId = projId
            attachment.skillId = skillId
            attachmentRepo.save(attachment)

            slidesHelper.updateSlideAttrsWithAttachment(attachment, slidesAttrs)
        } else {
            slidesAttrs.isInternallyHosted = false
            slidesAttrs.url = slidesUrl
        }

        return slidesAttrs
    }

}
