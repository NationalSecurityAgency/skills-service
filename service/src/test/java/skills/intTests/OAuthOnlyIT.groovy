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

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock
import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextImpl
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.WebApplicationContext
import org.springframework.web.util.UriComponentsBuilder
import org.springframework.web.util.UriUtils
import skills.auth.UserAuthService
import skills.auth.UserInfo
import skills.auth.form.oauth2.OAuthUtils.AccountBinding
import skills.intTests.utils.DefaultIntSpec
import skills.storage.model.auth.User
import skills.storage.repos.UserRepo
import spock.lang.IgnoreIf

import static com.github.tomakehurst.wiremock.client.WireMock.okJson
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import static java.nio.charset.StandardCharsets.UTF_8
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity
import static org.springframework.security.web.context.HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*

@IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
@Import(OAuthLoginCallbackIT.ProviderConfig)
@TestPropertySource(properties = [
        'skills.authorization.oAuthOnly=true',
        'spring.security.oauth2.client.registration.gitlab.client-id=skilltree-test',
        'spring.security.oauth2.client.registration.gitlab.client-secret=test-secret',
        'spring.security.oauth2.client.registration.gitlab.authorization-grant-type=authorization_code',
        'spring.security.oauth2.client.registration.gitlab.redirect-uri={baseUrl}/login/oauth2/code/{registrationId}',
        'spring.security.oauth2.client.registration.gitlab.scope=read_user',
        'spring.security.oauth2.client.provider.gitlab.authorization-uri=${test.oauth-provider-url}/authorize',
        'spring.security.oauth2.client.provider.gitlab.token-uri=${test.oauth-provider-url}/token',
        'spring.security.oauth2.client.provider.gitlab.user-info-uri=${test.oauth-provider-url}/user',
        'spring.security.oauth2.client.provider.gitlab.user-name-attribute=username',
])
class OAuthOnlyIT extends DefaultIntSpec {

    @Autowired
    WebApplicationContext webContext

    @Autowired
    WireMockServer oauthProvider

    @Autowired
    UserAuthService userAuthService

    @Autowired
    UserRepo userRepo

    @Autowired
    PasswordEncoder passwordEncoder

    MockMvc mvc

    @Override
    def doSetup() {
        // The default test client signs in with a password.
        dataResetHelper.resetData()
        mvc = MockMvcBuilders.webAppContextSetup(webContext).apply(springSecurity()).build()
    }

    def 'OAuth-only mode rejects password login even for an existing local account'() {
        String username = getRandomUsers(1, false).first().concat('@example.org')
        String password = 'local-password'
        userAuthService.createUser(new UserInfo(username: username, email: username,
                firstName: 'Local', lastName: 'Learner', password: passwordEncoder.encode(password)))

        expect:
        MvcResult login = mvc.perform(post('/performLogin').with(csrf())
                .param('username', username).param('password', password))
                .andExpect(status().isUnauthorized()).andReturn()
        mvc.perform(get('/root/isRoot').session(login.request.getSession(false) as MockHttpSession))
                .andExpect(status().isUnauthorized())
    }

    def 'OAuth-only mode invalidates a password session from before the switch on #path'() {
        String username = getRandomUsers(1, false).first().concat('@example.org')
        UserInfo user = userAuthService.createUser(new UserInfo(username: username, email: username,
                firstName: 'Local', lastName: 'Learner', password: passwordEncoder.encode('local-password')))
        MockHttpSession session = new MockHttpSession(webContext.servletContext)
        session.setAttribute(SPRING_SECURITY_CONTEXT_KEY, new SecurityContextImpl(
                UsernamePasswordAuthenticationToken.authenticated(user, null, user.authorities)))

        expect:
        mvc.perform(get(path).session(session)).andExpect(status().isUnauthorized())
        session.invalid

        where:
        path << ['/root/isRoot', '/api/webNotifications']
    }

    def 'OAuth-only mode rejects password account creation, including first-root setup'() {
        String username = getRandomUsers(1, false).first().concat('@example.org')
        String signup = JsonOutput.toJson([email: username, firstName: 'Local', lastName: 'Learner', password: 'local-password'])

        expect:
        mvc.perform(put(path).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(signup))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath('$.errorCode').value('AccessDenied'))
        mvc.perform(get('/app/users/validExistingDashboardUserId/{userId}', username))
                .andExpect(status().isOk()).andExpect(content().string('false'))
        mvc.perform(get('/public/config')).andExpect(jsonPath('$.needToBootstrap').value(true))

        where:
        path << ['/createAccount', '/createRootAccount']
    }

    def 'OAuth sign-in supports first-root setup in OAuth-only mode'() {
        String providerUsername = getRandomUsers(1, false).first().toLowerCase(Locale.ROOT)

        when:
        MockHttpSession session = signInWithOAuth(providerUsername)
        String userId = getBoundUserId(session, providerUsername)

        then:
        userId ==~ /oauth-[0-9a-f]{64}-gitlab/

        when:
        mvc.perform(post('/grantFirstRoot').session(session).with(csrf())).andExpect(status().isOk())

        then:
        mvc.perform(get('/root/isRoot').session(session))
                .andExpect(status().isOk()).andExpect(content().string('true'))
        mvc.perform(get('/public/config')).andExpect(jsonPath('$.needToBootstrap').value(false))

        when: 'a profile update stores the converted OAuth session'
        mvc.perform(put('/app/userInfo').session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(JsonOutput.toJson([first: 'Updated'])))
                .andExpect(status().isOk()).andExpect(jsonPath('$.success').value(true))
        SecurityContextImpl storedContext = session.getAttribute(SPRING_SECURITY_CONTEXT_KEY) as SecurityContextImpl

        then: 'the converted session still authenticates as the same OAuth user'
        storedContext.authentication instanceof UsernamePasswordAuthenticationToken
        storedContext.authentication.credentials instanceof AccountBinding
        ((AccountBinding) storedContext.authentication.credentials).identity == userId
        mvc.perform(get('/app/userInfo').session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath('$.userId').value(userId))
                .andExpect(jsonPath('$.first').value('Updated'))

        when: 'the stored account binding is removed'
        User account = userRepo.findByUserId(userId)
        account.oauthIdentity = null
        userRepo.save(account)

        then: 'the existing OAuth-only session is no longer accepted'
        mvc.perform(get('/root/isRoot').session(session)).andExpect(status().isUnauthorized())
        session.invalid
    }

    def 'project client-credentials and learner-session tokens can access a project in OAuth-only mode'() {
        String providerUsername = getRandomUsers(1, false).first().toLowerCase(Locale.ROOT)
        MockHttpSession session = signInWithOAuth(providerUsername)
        String userId = getBoundUserId(session, providerUsername)
        String projectId = 'TokenProject'
        String projectName = 'Token Project'
        mvc.perform(put('/app/projects/{id}', projectId).session(session).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(JsonOutput.toJson([name: projectName])))
                .andExpect(status().isOk()).andExpect(jsonPath('$.success').value(true))
        String clientSecret = mvc.perform(get('/admin/projects/{id}/clientSecret', projectId).session(session))
                .andExpect(status().isOk()).andReturn().response.contentAsString

        when:
        MvcResult projectGrant = mvc.perform(post('/oauth/token').with(httpBasic(projectId, clientSecret))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).param('grant_type', 'client_credentials')
                .param('proxy_user', userId))
                .andExpect(status().isOk()).andReturn()
        MvcResult learnerGrant = mvc.perform(get('/api/projects/{id}/token', projectId).session(session))
                .andExpect(status().isOk()).andReturn()

        then:
        [projectGrant, learnerGrant].each { MvcResult grant ->
            Map response = new JsonSlurper().parseText(grant.response.contentAsString) as Map
            assert response.access_token
            mvc.perform(get('/api/projects/{id}/summary', projectId)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer ${response.access_token}"))
                    .andExpect(status().isOk()).andExpect(jsonPath('$.projectId').value(projectId))
                    .andExpect(jsonPath('$.projectName').value(projectName))
        }
    }

    private String getBoundUserId(MockHttpSession session, String providerUsername) {
        MvcResult userInfo = mvc.perform(get('/app/userInfo').session(session))
                .andExpect(status().isOk()).andExpect(jsonPath('$.userIdForDisplay').value(providerUsername)).andReturn()
        Map profile = new JsonSlurper().parseText(userInfo.response.contentAsString) as Map
        return profile.userId as String
    }

    private MockHttpSession signInWithOAuth(String providerUsername) {
        oauthProvider.stubFor(WireMock.post(urlEqualTo('/token')).willReturn(okJson('''
            {"access_token":"provider-access-token","token_type":"Bearer","expires_in":300}
        ''')))
        oauthProvider.stubFor(WireMock.get(urlEqualTo('/user')).willReturn(okJson(JsonOutput.toJson([
                id: 4215, username: providerUsername, email: "${providerUsername}@example.org", name: 'Provider Learner',
        ]))))
        MvcResult authorization = mvc.perform(get('/oauth2/authorization/gitlab'))
                .andExpect(status().is3xxRedirection()).andReturn()
        String encodedState = UriComponentsBuilder.fromUriString(authorization.response.redirectedUrl)
                .build().queryParams.getFirst('state')
        MockHttpSession session = authorization.request.getSession(false) as MockHttpSession
        MvcResult callback = mvc.perform(get('/login/oauth2/code/gitlab').session(session)
                .param('code', 'provider-code').param('state', UriUtils.decode(encodedState, UTF_8)))
                .andExpect(status().is3xxRedirection()).andReturn()
        return callback.request.getSession(false) as MockHttpSession
    }
}
