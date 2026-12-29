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
package skills.intTests

import org.springframework.http.HttpStatus
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.QuizDefFactory
import skills.intTests.utils.SkillsClientException
import skills.intTests.utils.SkillsService
import skills.services.userActions.DashboardAction
import skills.services.userActions.DashboardItem
import skills.storage.model.ProjDef
import skills.storage.model.QuizDef
import skills.storage.model.UserActionsHistory

class ResourceIdValidationSpecs extends DefaultIntSpec {

    def 'project creation, copy, and rename reject non-ASCII IDs'() {
        SkillsService owner = createService(getRandomUsers(1).first())
        Map project = [projectId: 'Course_1', name: 'Original project']
        Map newProject = [projectId: 'Caf\u00e9Project', name: 'New project']
        owner.createProject(project)

        when:
        owner.createProject(newProject)

        then:
        SkillsClientException creationError = thrown()
        verifyIdError(creationError, 'Project')

        when:
        owner.copyProject(project.projectId, newProject)

        then:
        SkillsClientException copyError = thrown()
        verifyIdError(copyError, 'Project')

        when:
        owner.updateProject(newProject, project.projectId)

        then:
        SkillsClientException renameError = thrown()
        verifyIdError(renameError, 'Project')
        owner.getProjects()*.projectId == ['Course_1']
    }

    def 'quiz creation, copy, and rename reject non-ASCII IDs'() {
        SkillsService owner = createService(getRandomUsers(1).first())
        Map quiz = QuizDefFactory.createQuiz(1)
        Map newQuiz = QuizDefFactory.createQuiz(2) + [quizId: 'Caf\u00e9Quiz']
        owner.createQuizDef(quiz)

        when:
        owner.createQuizDef(newQuiz)

        then:
        SkillsClientException creationError = thrown()
        verifyIdError(creationError, 'Quiz')

        when:
        owner.copyQuiz(quiz.quizId, newQuiz)

        then:
        SkillsClientException copyError = thrown()
        verifyIdError(copyError, 'Quiz')

        when:
        owner.createQuizDef(newQuiz, quiz.quizId)

        then:
        SkillsClientException renameError = thrown()
        verifyIdError(renameError, 'Quiz')
        owner.getQuizDefs()*.quizId == ['TestQuiz1']
    }

    def 'admin group creation and global badge creation and rename reject non-ASCII IDs'() {
        SkillsService owner = createService(getRandomUsers(1).first())
        Map badge = [badgeId: 'CourseBadge', name: 'Original global badge']
        Map newBadge = [badgeId: 'Caf\u00e9Badge', name: 'New global badge']
        owner.createGlobalBadge(badge)

        when:
        owner.createAdminGroupDef([adminGroupId: 'Caf\u00e9Group', name: 'New admin group'])

        then:
        SkillsClientException groupError = thrown()
        verifyIdError(groupError, 'Admin Group')

        when:
        owner.createGlobalBadge(newBadge)

        then:
        SkillsClientException badgeError = thrown()
        verifyIdError(badgeError, 'Global Badge')

        when:
        owner.updateGlobalBadge(newBadge, badge.badgeId)

        then:
        SkillsClientException renameError = thrown()
        verifyIdError(renameError, 'Global Badge')
        owner.getGlobalBadge(badge.badgeId).name == 'Original global badge'
    }

    def 'owners can still edit projects and quizzes that have stored Unicode IDs'() {
        SkillsService owner = createService(getRandomUsers(1).first())
        Map project = [projectId: 'Course_1', name: 'Original project']
        Map quiz = QuizDefFactory.createQuiz(1)
        owner.createProject(project)
        owner.createQuizDef(quiz)
        String secret = owner.getClientSecret('course_1')

        // Seed IDs of the kind that could be stored before the ASCII validation.
        ProjDef legacyProject = projDefRepo.findByProjectId(project.projectId)
        legacyProject.projectId = 'Caf\u00e9Project'
        projDefRepo.save(legacyProject)
        QuizDef legacyQuiz = quizDefRepo.findByQuizIdIgnoreCase(quiz.quizId)
        legacyQuiz.quizId = 'Caf\u00e9Quiz'
        quizDefRepo.save(legacyQuiz)

        when:
        owner.updateProject([projectId: legacyProject.projectId, name: 'Updated project'])
        owner.createQuizDef(quiz + [quizId: legacyQuiz.quizId, name: 'Updated quiz'], legacyQuiz.quizId)

        then:
        owner.getClientSecret(legacyProject.projectId) == secret
        owner.getProjects().find { it.projectId == legacyProject.projectId }.name == 'Updated project'
        owner.getQuizDef(legacyQuiz.quizId).name == 'Updated quiz'

        when:
        owner.getClientSecret(legacyProject.projectId.toUpperCase(Locale.ROOT))

        then:
        SkillsClientException projectError = thrown()
        projectError.httpStatus == HttpStatus.FORBIDDEN

        when:
        owner.getQuizDef(legacyQuiz.quizId.toUpperCase(Locale.ROOT))

        then:
        SkillsClientException quizError = thrown()
        quizError.httpStatus == HttpStatus.FORBIDDEN
    }

    def 'dashboard history keeps legacy Unicode IDs distinct'() {
        SkillsService owner = createService(getRandomUsers(1).first())
        owner.createProject([projectId: 'Course_1', name: 'Original project'])
        ProjDef project = projDefRepo.findByProjectId('Course_1')
        project.projectId = 'Caf\u00e9Project'
        projDefRepo.save(project)
        owner.updateProject([projectId: project.projectId, name: 'Updated project'])

        Map history = owner.getUserActionsForProject(project.projectId)
        UserActionsHistory archived = userActionsHistoryRepo.save(new UserActionsHistory(
                projectId: 'CAF\u00c9PROJECT', action: DashboardAction.Delete, item: DashboardItem.Settings,
                itemId: 'setting', userId: history.data.first().userId, actionAttributes: '{"setting":"example"}'))

        expect:
        owner.getUserActionsForProject(project.projectId).data*.projectId == ['Caf\u00e9Project']
        owner.getProjectUserActionAttributes(project.projectId, history.data.first().id).newName == 'Updated project'
        !owner.getUserActionFilterOptionsForProject(project.projectId).itemFilterOptions.contains('Settings')

        when:
        owner.getProjectUserActionAttributes(project.projectId, archived.id)

        then:
        SkillsClientException error = thrown()
        error.resBody.contains('AccessDenied')
    }

    private static void verifyIdError(SkillsClientException error, String resourceName) {
        assert error.httpStatus == HttpStatus.BAD_REQUEST
        assert error.res.body.errorCode == 'BadParam'
        assert error.res.body.explanation.contains("${resourceName} ID must contain only ASCII letters, digits, and underscores")
    }
}
