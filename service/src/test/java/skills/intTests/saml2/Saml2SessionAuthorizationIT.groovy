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
package skills.intTests.saml2

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContext
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.core.context.SecurityContextImpl
import org.springframework.security.saml2.provider.service.authentication.DefaultSaml2AuthenticatedPrincipal
import org.springframework.security.saml2.provider.service.authentication.Saml2Authentication
import org.springframework.security.web.FilterChainProxy
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.WebApplicationContext
import skills.auth.UserAuthService
import skills.auth.UserInfo
import skills.controller.request.model.ProjectRequest
import skills.intTests.utils.DefaultIntSpec
import skills.services.AccessSettingsStorageService
import skills.services.admin.ProjAdminService
import skills.services.settings.Settings
import skills.storage.model.Setting
import spock.lang.IgnoreIf

import static org.springframework.security.web.context.HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

@IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
@TestPropertySource(properties = [
        'skills.authorization.authMode=SAML2',
        'spring.security.saml2.registrationId=test-idp',
        'spring.security.saml2.metadata-location=classpath:keycloak/test-saml-metadata.xml',
])
class Saml2SessionAuthorizationIT extends DefaultIntSpec {

    @Autowired
    WebApplicationContext webContext

    @Autowired
    FilterChainProxy springSecurityFilterChain

    @Autowired
    UserAuthService userAuthService

    @Autowired
    AccessSettingsStorageService accessSettingsStorageService

    @Autowired
    ProjAdminService projAdminService

    @Override
    Object doSetup() {
        dataResetHelper.resetData()
        return null
    }

    def 'revoking a root role takes effect on the next request on both SAML session filter chains'() {
        List<String> users = getRandomUsers(2)
        String rootId = users[0].toLowerCase(Locale.ROOT)
        String ownerId = users[1].toLowerCase(Locale.ROOT)
        userAuthService.createUser(new UserInfo(username: rootId, email: users[0], firstName: 'Test', lastName: 'Root'))
        userAuthService.createUser(new UserInfo(username: ownerId, email: users[1], firstName: 'Project', lastName: 'Owner'))
        String projectId = 'privateProject'
        asUser(ownerId) {
            accessSettingsStorageService.addRoot(ownerId)
            accessSettingsStorageService.addRoot(rootId)
            projAdminService.saveProject(null, new ProjectRequest(projectId: projectId, name: 'Private Project'), ownerId)
        }
        settingRepo.save(new Setting(type: Setting.SettingType.Project, projectId: projectId,
                setting: Settings.INVITE_ONLY_PROJECT.settingName, value: 'true'))

        // Model a session already created by SAML sign-in, including its original authority snapshot.
        UserInfo signedInUser = userAuthService.loadByUserId(rootId)
        DefaultSaml2AuthenticatedPrincipal principal = new DefaultSaml2AuthenticatedPrincipal(rootId, [:])
        principal.relyingPartyRegistrationId = 'test-idp'
        Saml2Authentication authentication = new Saml2Authentication(principal, 'session fixture', signedInUser.authorities)
        MockHttpSession session = new MockHttpSession(webContext.servletContext)
        session.setAttribute(SPRING_SECURITY_CONTEXT_KEY, new SecurityContextImpl(authentication))
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(webContext).addFilters(springSecurityFilterChain).build()
        String projectApi = "/api/projects/${projectId}/summary"
        mvc.perform(get('/root/rootUsers').session(session)).andExpect(status().isOk())
        mvc.perform(get(projectApi).servletPath(projectApi).session(session)).andExpect(status().isOk())

        when:
        asUser(ownerId) {
            accessSettingsStorageService.deleteRoot(rootId)
        }

        then:
        mvc.perform(get('/root/rootUsers').session(session)).andExpect(status().isForbidden())
        mvc.perform(get(projectApi).servletPath(projectApi).session(session)).andExpect(status().isForbidden())
        mvc.perform(get('/app/userInfo').session(session))
                .andExpect(status().isOk()).andExpect(jsonPath('$.userId').value(rootId))
    }

    private void asUser(String userId, Closure<?> operation) {
        UserInfo actor = userAuthService.loadByUserId(userId)
        SecurityContext previous = SecurityContextHolder.context
        SecurityContextHolder.context = new SecurityContextImpl(
                UsernamePasswordAuthenticationToken.authenticated(actor, null, actor.authorities))
        try {
            operation.call()
        } finally {
            SecurityContextHolder.context = previous
        }
    }
}
