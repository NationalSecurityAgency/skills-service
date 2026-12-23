/**
 * Copyright 2026 SkillTree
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
package skills.auth

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import skills.skillLoading.SharedSkillAccessService
import skills.storage.repos.AttachmentRepo

@Component
class ProjectProxyAttachmentAccess {

    enum Scope {
        PROJECT, QUIZ, DENIED
    }

    @Autowired
    AttachmentRepo attachmentRepo

    @Autowired
    ProjectQuizAccess projectQuizAccess

    @Autowired
    SharedSkillAccessService sharedSkillAccessService

    Scope resolveScope(UserInfo user, String uuid) {
        String projectId = user.proxyingSystemId
        if (!projectId) {
            return Scope.DENIED
        }

        // Catalog imports share the linked skill's configured media. Source access checks still apply.
        if (attachmentRepo.existsByUuidAndProjectId(uuid, projectId) ||
                attachmentRepo.existsByUuidForImportedSkillMedia(uuid, projectId)) {
            return Scope.PROJECT
        }

        // A learning path or global badge exposes only the configured slides for a shared skill.
        Integer slideSkillRefId = attachmentRepo.findSkillRefIdForConfiguredSlides(uuid)
        if (slideSkillRefId != null && sharedSkillAccessService.canReadSharedSkillSlides(projectId, user.username, slideSkillRefId)) {
            return Scope.PROJECT
        }

        // Resolve legacy tokens too so the download route can ask the caller to renew.
        if ((user.canUseLinkedQuizzes() || user.legacyProjectToken) &&
                projectQuizAccess.isQuizInScope(user, attachmentRepo.findQuizIdForAttachment(uuid))) {
            return Scope.QUIZ
        }

        return Scope.DENIED
    }

    boolean canReadSource(UserInfo user, String uuid) {
        Scope scope = resolveScope(user, uuid)
        return scope == Scope.PROJECT || (scope == Scope.QUIZ && !user.legacyProjectToken)
    }

    @Transactional(readOnly = true)
    boolean canDownloadSharedSkillAttachment(UserInfo user, String uuid) {
        // A download can expose learning content without making it a source for a copy operation.
        List<Integer> skillRefIds = attachmentRepo.findSkillsShowingAttachment(uuid)
        return skillRefIds && sharedSkillAccessService.canReadSharedSkillAttachments(user.proxyingSystemId, user.username, skillRefIds)
    }
}
