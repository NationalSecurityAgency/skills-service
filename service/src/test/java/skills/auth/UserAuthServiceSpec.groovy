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

import org.springframework.dao.IncorrectResultSizeDataAccessException
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.security.core.GrantedAuthority
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes
import skills.storage.model.AdminGroupDef
import skills.storage.model.ProjDef
import skills.storage.model.QuizDef
import skills.storage.model.SkillDef
import skills.storage.model.auth.RoleName
import skills.storage.model.auth.UserRole
import skills.storage.repos.AdminGroupDefRepo
import skills.storage.repos.ProjDefRepo
import skills.storage.repos.QuizDefRepo
import skills.storage.repos.SkillDefRepo
import skills.storage.repos.UserRoleRepo
import spock.lang.Specification

class UserAuthServiceSpec extends Specification {

    def 'a #roleName authority applies only to the record resolved by storage'() {
        String firstId = 'Training1'
        String secondId = 'training1'
        UserRoleRepo roles = Stub(UserRoleRepo) {
            findAllByUserId('first') >> [new UserRole([(idField): firstId, roleName: roleName])]
            findAllByUserId('second') >> [new UserRole([(idField): secondId, roleName: roleName])]
        }
        // Model storage resolving each spelling to its own canonical record.
        UserAuthService service = new UserAuthService(
                userRoleRepo: roles,
                projDefRepo: Stub(ProjDefRepo) {
                    findByProjectIdIgnoreCase(_) >> { String id -> new ProjDef(projectId: id) }
                },
                quizDefRepo: Stub(QuizDefRepo) {
                    findByQuizIdIgnoreCase(_) >> { String id -> new QuizDef(quizId: id) }
                },
                adminGroupDefRepo: Stub(AdminGroupDefRepo) {
                    findByAdminGroupIdIgnoreCase(_) >> { String id -> new AdminGroupDef(adminGroupId: id) }
                },
                skillDefRepo: Stub(SkillDefRepo) {
                    findByProjectIdAndSkillIdIgnoreCaseAndType(null, _, SkillDef.ContainerType.GlobalBadge) >> {
                        String projectId, String id, SkillDef.ContainerType type -> new SkillDef(skillId: id)
                    }
                })

        expect:
        authoritiesFor(service, 'first', "${scopePath}/${firstId}") == [roleName.name()]
        authoritiesFor(service, 'second', "${scopePath}/${secondId}") == [roleName.name()]
        authoritiesFor(service, 'first', "${scopePath}/${secondId}").isEmpty()
        authoritiesFor(service, 'second', "${scopePath}/${firstId}").isEmpty()

        where:
        roleName                           | idField        | scopePath
        RoleName.ROLE_PROJECT_ADMIN        | 'projectId'    | '/admin/projects'
        RoleName.ROLE_PROJECT_APPROVER     | 'projectId'    | '/admin/projects'
        RoleName.ROLE_PRIVATE_PROJECT_USER | 'projectId'    | '/api/projects'
        RoleName.ROLE_QUIZ_ADMIN           | 'quizId'       | '/admin/quiz-definitions'
        RoleName.ROLE_ADMIN_GROUP_OWNER    | 'adminGroupId' | '/admin/admin-group-definitions'
        RoleName.ROLE_GLOBAL_BADGE_ADMIN   | 'globalBadgeId' | '/admin/badges'
    }

    def 'project role lookup accepts an alias for the same record and rejects missing or ambiguous records'() {
        given:
        UserAuthService service = new UserAuthService(projDefRepo: Stub(ProjDefRepo) {
            findByProjectIdIgnoreCase('training') >> new ProjDef(projectId: 'Training')
            findByProjectIdIgnoreCase('Missing') >> null
            findByProjectIdIgnoreCase('Ambiguous') >> { throw new IncorrectResultSizeDataAccessException(1, 2) }
        })

        expect:
        service.matchesProjectRole('training', 'Training')
        !service.matchesProjectRole('Missing', 'Missing')
        !service.matchesProjectRole('Ambiguous', 'Ambiguous')
    }

    private static List<String> authoritiesFor(UserAuthService service, String userId, String path) {
        MockHttpServletRequest request = new MockHttpServletRequest('GET', path)
        request.servletPath = path
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request))
        try {
            return service.loadAuthorities(new UserInfo(username: userId)).collect { GrantedAuthority authority -> authority.authority }
        } finally {
            RequestContextHolder.resetRequestAttributes()
        }
    }
}
