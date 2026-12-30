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

import groovy.json.JsonSlurper
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.QuizDefFactory
import skills.intTests.utils.SkillsClientException
import skills.intTests.utils.SkillsFactory
import skills.intTests.utils.SkillsService
import skills.quizLoading.QuizSettings
import skills.services.userActions.DashboardAction
import skills.services.userActions.DashboardItem
import skills.storage.model.AdminGroupDef
import skills.storage.model.ProjDef
import skills.storage.model.QuizDef
import skills.storage.model.SkillDef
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
        verifyAuditAccessDenied(error)
    }

    def 'quiz history scopes lists, filters and details for #requestedId'() {
        SkillsService owner = createService(getRandomUsers(1).first())
        Map quiz = QuizDefFactory.createQuiz()
        owner.createQuizDef(quiz)
        QuizDef storedQuiz = quizDefRepo.findByQuizIdIgnoreCase(quiz.quizId)
        storedQuiz.quizId = storedId
        quizDefRepo.save(storedQuiz)
        owner.createQuizDef(quiz + [quizId: storedId, name: 'Updated quiz'], storedId)

        Map edit = owner.getUserActionsForQuiz(requestedId).data.first()
        UserActionsHistory recorded = userActionsHistoryRepo.save(new UserActionsHistory(
                quizId: historicalId, action: DashboardAction.Create, item: DashboardItem.Question,
                itemId: 'question', userId: edit.userId, actionAttributes: '{"question":"Archived question"}'))
        UserActionsHistory archived = userActionsHistoryRepo.save(new UserActionsHistory(
                quizId: archivedId, action: DashboardAction.Delete, item: DashboardItem.Settings,
                itemId: 'setting', userId: edit.userId, actionAttributes: '{"setting":"example"}'))

        expect:
        owner.getUserActionsForQuiz(requestedId).data*.id.collect { it as Long }.sort() == [edit.id as Long, recorded.id].sort()
        owner.getQuizUserActionAttributes(requestedId, edit.id as Long).newName == 'Updated quiz'
        owner.getQuizUserActionAttributes(requestedId, recorded.id).question == 'Archived question'
        Map filters = owner.getUserActionFilterOptionsForQuiz(requestedId)
        filters.actionFilterOptions.sort() == ['Create', 'Edit']
        filters.itemFilterOptions.sort() == ['Question', 'Quiz']

        when:
        owner.getQuizUserActionAttributes(requestedId, archived.id)

        then:
        SkillsClientException error = thrown()
        verifyAuditAccessDenied(error)

        where:
        storedId        | requestedId     | historicalId    | archivedId
        'CafeQuiz'      | 'cafequiz'      | 'CAFEQUIZ'      | 'Caf\u00e9Quiz'
        'Caf\u00e9Quiz' | 'Caf\u00e9Quiz' | 'Caf\u00e9Quiz' | 'CAF\u00c9QUIZ'
    }

    def 'separately owned legacy projects keep their summaries, settings and audit history isolated'() {
        List<SkillsService> admins = getRandomUserServices(2)
        List<String> projectIds = ['Caf\u00e9Project', 'Caf\u00e8Project']
        List<String> displayNames = ['First label', 'Second label']
        String settingName = 'project.displayName'
        admins.eachWithIndex { SkillsService admin, int index ->
            int number = index + 1
            Map project = SkillsFactory.createProject(number)
            admin.createProjectAndSubjectAndSkills(project, SkillsFactory.createSubject(number, 1), SkillsFactory.createSkills(number, number))
            ProjDef storedProject = projDefRepo.findByProjectId(project.projectId)
            storedProject.projectId = projectIds[index]
            projDefRepo.save(storedProject)
            admin.addOrUpdateProjectSetting(projectIds[index], settingName, displayNames[index])
        }

        expect:
        admins[0].getProject(projectIds[0]).numSkills == 1
        admins[1].getProject(projectIds[1]).numSkills == 2
        admins[0].getProjectSettings(projectIds[0]).find { it.setting == settingName }?.value == 'First label'
        admins[1].getProjectSettings(projectIds[1]).find { it.setting == settingName }?.value == 'Second label'
        projectIds.eachWithIndex { String projectId, int index ->
            SkillsService otherAdmin = admins[1 - index]
            assert otherAdmin.wsHelper.rawGet("admin/projects/${projectId}", [:]).statusCode == HttpStatus.FORBIDDEN
            assert otherAdmin.wsHelper.rawRequest(HttpMethod.POST, "admin/projects/${projectId}/settings",
                    [[projectId: projectId, setting: settingName, value: '']]).statusCode == HttpStatus.FORBIDDEN
        }

        when:
        admins[0].addOrUpdateProjectSetting(projectIds[0], settingName, '')

        then:
        !admins[0].getProjectSettings(projectIds[0]).find { it.setting == settingName }
        admins[1].getProjectSettings(projectIds[1]).find { it.setting == settingName }?.value == 'Second label'
        List<Map> firstHistory = admins[0].getUserActionsForProject(projectIds[0]).data
        List<Map> secondHistory = admins[1].getUserActionsForProject(projectIds[1]).data
        firstHistory*.projectId.unique() == [projectIds[0]]
        secondHistory*.projectId.unique() == [projectIds[1]]
        Map deletedSetting = firstHistory.find { it.action == 'Delete' && it.item == 'Settings' }
        Map secondSetting = secondHistory.find { it.action == 'Create' && it.item == 'Settings' }
        admins[0].getProjectUserActionAttributes(projectIds[0], deletedSetting.id).setting == settingName
        admins[1].getProjectUserActionAttributes(projectIds[1], secondSetting.id).value == 'Second label'
        admins[0].getUserActionFilterOptionsForProject(projectIds[0]).actionFilterOptions.contains('Delete')
        !admins[1].getUserActionFilterOptionsForProject(projectIds[1]).actionFilterOptions.contains('Delete')

        when:
        admins[1].getProjectUserActionAttributes(projectIds[1], deletedSetting.id)

        then:
        SkillsClientException error = thrown()
        verifyAuditAccessDenied(error)

        when:
        admins[0].getProjectUserActionAttributes(projectIds[0], secondSetting.id)

        then:
        SkillsClientException otherError = thrown()
        verifyAuditAccessDenied(otherError)
    }

    def 'separately owned legacy quizzes keep their question counts, settings and audit history isolated'() {
        List<SkillsService> admins = getRandomUserServices(2)
        List<String> quizIds = ['Caf\u00e9Quiz', 'Caf\u00e8Quiz']
        List<Map> quizzes = (1..2).collect { int number -> QuizDefFactory.createQuiz(number) }
        String setting = QuizSettings.MaxNumAttempts.setting
        admins.eachWithIndex { SkillsService admin, int index ->
            Map quiz = quizzes[index]
            admin.createQuizDef(quiz)
            admin.createQuizQuestionDefs(QuizDefFactory.createChoiceQuestions(index + 1, index + 1))
            admin.saveQuizSettings(quiz.quizId, [[setting: setting, value: (index + 2).toString()]])
            QuizDef storedQuiz = quizDefRepo.findByQuizIdIgnoreCase(quiz.quizId)
            storedQuiz.quizId = quizIds[index]
            quizDefRepo.save(storedQuiz)
        }

        expect:
        admins[0].getQuizDefSummary(quizIds[0]).numQuestions == 1
        admins[1].getQuizDefSummary(quizIds[1]).numQuestions == 2
        admins[0].getQuizSettings(quizIds[0]).find { it.setting == setting }?.value == '2'
        admins[1].getQuizSettings(quizIds[1]).find { it.setting == setting }?.value == '3'
        quizIds.eachWithIndex { String quizId, int index ->
            SkillsService otherAdmin = admins[1 - index]
            assert otherAdmin.wsHelper.rawGet("admin/quiz-definitions/${quizId}", [:]).statusCode == HttpStatus.FORBIDDEN
            assert otherAdmin.wsHelper.rawRequest(HttpMethod.POST, "admin/quiz-definitions/${quizId}",
                    quizzes[index] + [quizId: quizId, name: 'Different quiz']).statusCode == HttpStatus.FORBIDDEN
        }
        admins[0].getQuizDef(quizIds[0]).name == quizzes[0].name
        admins[1].getQuizDef(quizIds[1]).name == quizzes[1].name

        when:
        admins[0].createQuizDef(quizzes[0] + [quizId: quizIds[0], name: 'Renamed quiz'], quizIds[0])
        String timeLimit = QuizSettings.QuizTimeLimit.setting
        admins[1].saveQuizSettings(quizIds[1], [[setting: timeLimit, value: '300']])

        then:
        List<Map> firstHistory = admins[0].getUserActionsForQuiz(quizIds[0]).data
        List<Map> secondHistory = admins[1].getUserActionsForQuiz(quizIds[1]).data
        firstHistory*.quizId == [quizIds[0]]
        secondHistory*.quizId == [quizIds[1]]
        Long renameActionId = firstHistory.first().id as Long
        Long settingActionId = secondHistory.first().id as Long
        admins[0].getQuizUserActionAttributes(quizIds[0], renameActionId).newName == 'Renamed quiz'
        admins[1].getQuizUserActionAttributes(quizIds[1], settingActionId) == [setting: timeLimit, value: '300']
        admins[0].getUserActionFilterOptionsForQuiz(quizIds[0]).itemFilterOptions == ['Quiz']
        admins[1].getUserActionFilterOptionsForQuiz(quizIds[1]).itemFilterOptions == ['Settings']

        when:
        admins[0].getQuizUserActionAttributes(quizIds[0], settingActionId)

        then:
        SkillsClientException error = thrown()
        verifyAuditAccessDenied(error)

        when:
        admins[1].getQuizUserActionAttributes(quizIds[1], renameActionId)

        then:
        SkillsClientException otherError = thrown()
        verifyAuditAccessDenied(otherError)
    }

    def 'project admins can view only the legacy quiz linked to their project'() {
        List<SkillsService> projectAdmins = getRandomUserServices(2)
        List<String> quizIds = ['Caf\u00e9Quiz', 'Caf\u00e8Quiz']
        quizIds.eachWithIndex { String quizId, int index ->
            int number = index + 1
            Map quiz = QuizDefFactory.createQuiz(number)
            skillsService.createQuizDef(quiz)
            skillsService.createQuizQuestionDefs(QuizDefFactory.createChoiceQuestions(number, number))

            Map project = SkillsFactory.createProject(number)
            Map skill = SkillsFactory.createSkill(number) + [selfReportingType: SkillDef.SelfReportingType.Quiz, quizId: quiz.quizId]
            skillsService.createProjectAndSubjectAndSkills(project, SkillsFactory.createSubject(number, 1), [skill])
            skillsService.addProjectAdmin(project.projectId, projectAdmins[index].userName)

            QuizDef storedQuiz = quizDefRepo.findByQuizIdIgnoreCase(quiz.quizId)
            storedQuiz.quizId = quizId
            quizDefRepo.save(storedQuiz)
        }

        expect:
        projectAdmins[0].getQuizDefSummary(quizIds[0]).numQuestions == 1
        projectAdmins[1].getQuizDefSummary(quizIds[1]).numQuestions == 2
        projectAdmins[0].wsHelper.rawGet("admin/quiz-definitions/${quizIds[1]}/summary", [:]).statusCode == HttpStatus.FORBIDDEN
        projectAdmins[1].wsHelper.rawGet("admin/quiz-definitions/${quizIds[0]}/summary", [:]).statusCode == HttpStatus.FORBIDDEN
    }

    def 'owners can edit a legacy admin group name but cannot change its ID'() {
        List<SkillsService> owners = getRandomUserServices(2)
        List<String> groupIds = ['Caf\u00e9Group', 'Caf\u00e8Group']
        owners.eachWithIndex { SkillsService owner, int index ->
            String originalId = "Group${index}"
            String name = "Admin group ${index}"
            owner.createAdminGroupDef([adminGroupId: originalId, name: name])
            AdminGroupDef group = adminGroupDefRepo.findByAdminGroupIdIgnoreCase(originalId)
            group.adminGroupId = groupIds[index]
            adminGroupDefRepo.save(group)
        }

        when:
        owners[0].updateAdminGroupDef([adminGroupId: groupIds[0], name: 'Updated group'])

        then:
        owners[0].getAdminGroupDef(groupIds[0]).name == 'Updated group'
        owners[1].getAdminGroupDef(groupIds[1]).name == 'Admin group 1'
        groupIds.eachWithIndex { String groupId, int index ->
            SkillsService otherOwner = owners[1 - index]
            assert otherOwner.wsHelper.rawGet("admin/admin-group-definitions/${groupId}", [:]).statusCode == HttpStatus.FORBIDDEN
            assert otherOwner.wsHelper.rawRequest(HttpMethod.POST, "admin/admin-group-definitions/${groupId}",
                    [adminGroupId: groupId, name: 'Different group']).statusCode == HttpStatus.FORBIDDEN
        }
        owners[0].wsHelper.rawRequest(HttpMethod.PUT, "admin/admin-group-definitions/${groupIds[0]}",
                [adminGroupId: 'ReplacementGroup', name: 'Updated group']).statusCode == HttpStatus.BAD_REQUEST
        owners[0].getAdminGroupDefs()*.adminGroupId == [groupIds[0]]
    }

    private static void verifyAuditAccessDenied(SkillsClientException error) {
        assert error.httpStatus == HttpStatus.BAD_REQUEST
        assert new JsonSlurper().parseText(error.resBody).errorCode == 'AccessDenied'
    }

    private static void verifyIdError(SkillsClientException error, String resourceName) {
        assert error.httpStatus == HttpStatus.BAD_REQUEST
        assert error.res.body.errorCode == 'BadParam'
        assert error.res.body.explanation.contains("${resourceName} ID must contain only ASCII letters, digits, and underscores")
    }
}
