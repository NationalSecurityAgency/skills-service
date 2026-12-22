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
package skills.quizLoading

import groovy.util.logging.Slf4j
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import skills.auth.ProxyTokenAuthorizationService
import skills.auth.UserInfo
import skills.auth.UserInfoService
import skills.controller.result.model.QuizAttemptRowResult
import skills.services.admin.InviteOnlyProjectService
import skills.services.admin.UserCommunityService
import skills.storage.repos.QuizToSkillDefRepo

@Service
@Slf4j
class QuizAssociatedSkillsService {

    @Autowired
    UserInfoService userInfoService

    @Autowired
    ProxyTokenAuthorizationService proxyTokenAuthorizationService

    @Autowired
    QuizToSkillDefRepo quizToSkillDefRepo

    @Autowired
    UserCommunityService userCommunityService

    @Autowired
    InviteOnlyProjectService inviteOnlyProjectService

    boolean canViewInviteOnlyProject(String projectId, UserInfo requester) {
        // Quiz requests aren't scoped to a single project. Only direct sessions can use stored project roles.
        return requester?.username && !requester.proxied && inviteOnlyProjectService.canUserAccess(projectId, requester.username)
    }

    List<QuizAttemptRowResult.AssociatedSkill> getAssociatedSkills(List<String> quizIds) {
        UserInfo requester = userInfoService.currentUser
        List<QuizToSkillDefRepo.AssociatedSkill> associatedSkills = quizToSkillDefRepo.findAssociatedSkillsWhereQuizIdIn(quizIds)
        if (requester?.proxied) {
            associatedSkills = associatedSkills.findAll { QuizToSkillDefRepo.AssociatedSkill skill ->
                proxyTokenAuthorizationService.canAccessSharedSkill(requester, skill.projectId, skill.skillId)
            }
        }

        List<QuizAttemptRowResult.AssociatedSkill> res = null
        if (associatedSkills) {
            List<String> userCommunityProjects = associatedSkills.findAll { it.userCommunityProj }?.collect { it.projectId }?.unique()
            if (userCommunityProjects) {
                Boolean isUserCommunityMember = userCommunityService.isUserCommunityMember(requester?.username)
                if (!isUserCommunityMember) {
                    List<String> projectsUserCannotAccess = userCommunityProjects.findAll { userCommunityService.isUserCommunityOnlyProject(it) }
                    associatedSkills = associatedSkills.findAll { !projectsUserCannotAccess.contains(it.projectId) }
                }
            }

            List<String> inviteOnlyProjectIds = associatedSkills.findAll { it.inviteOnlyProj }.collect { it.projectId }.unique()
            if (inviteOnlyProjectIds) {
                List<String> projectsUserCannotAccess = inviteOnlyProjectIds.findAll { !canViewInviteOnlyProject(it, requester) }
                associatedSkills = associatedSkills.findAll { !projectsUserCannotAccess.contains(it.projectId) }
            }

            res = associatedSkills.collect {
                new QuizAttemptRowResult.AssociatedSkill(
                        quizId: it.quizId,
                        skillId: it.skillId,
                        skillName: it.skillName,
                        projectId: it.projectId,
                        projectName: it.projectName,
                        subjectId: it.subjectId
                )
            }?.sort { it.skillName }
        }

        return res
    }
}
