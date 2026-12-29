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
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.web.FilterChainProxy
import org.springframework.test.context.DynamicPropertyRegistrar
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.WebApplicationContext
import org.springframework.web.util.UriComponentsBuilder
import org.springframework.web.util.UriUtils
import skills.auth.UserAuthService
import skills.auth.UserInfo
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.SkillsService
import skills.storage.repos.UserRepo
import spock.lang.IgnoreIf

import java.security.MessageDigest

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor
import static com.github.tomakehurst.wiremock.client.WireMock.okJson
import static com.github.tomakehurst.wiremock.client.WireMock.post
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig
import static java.nio.charset.StandardCharsets.UTF_8
import static org.springframework.security.web.context.HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

@IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
@Import(ProviderConfig)
@TestPropertySource(properties = [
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
class OAuthLoginCallbackIT extends DefaultIntSpec {

    @Autowired
    WebApplicationContext webContext

    @Autowired
    FilterChainProxy springSecurityFilterChain

    @Autowired
    WireMockServer oauthProvider

    @Autowired
    UserAuthService userAuthService

    @Autowired
    PasswordEncoder passwordEncoder

    @Autowired
    UserRepo userRepo

    MockMvc mvc

    def setup() {
        mvc = MockMvcBuilders.webAppContextSetup(webContext).addFilters(springSecurityFilterChain).build()
        oauthProvider.resetAll()
        oauthProvider.stubFor(post(urlEqualTo('/token')).willReturn(okJson('''
            {"access_token":"provider-access-token","token_type":"Bearer","expires_in":300}
        ''')))
    }

    def 'a conflicting OAuth callback rejects sign-in before saving an authenticated session'() {
        String providerUsername = getRandomUsers(1, false).first().toLowerCase(Locale.ROOT)
        String digest = MessageDigest.getInstance('SHA-256')
                .digest("${oauthProvider.baseUrl()}/user\n123".getBytes(UTF_8)).encodeHex().toString()
        String localUserId = "oauth-${digest}-gitlab"
        userAuthService.createUser(new UserInfo(username: localUserId, firstName: 'Local', lastName: 'Learner',
                email: "${providerUsername}@example.org", password: passwordEncoder.encode('local-password')))
        SkillsService localUser = createService(localUserId, 'local-password', 'Local', 'Learner')
        stubProfile([id: 123, username: providerUsername, email: 'provider@example.org', name: 'Provider Learner'])

        when:
        MvcResult callback = signIn()

        then:
        oauthProvider.verify(1, getRequestedFor(urlEqualTo('/user')))
        callback.response.status == 401
        callback.request.getSession(false)?.getAttribute(SPRING_SECURITY_CONTEXT_KEY) == null
        localUser.getCurrentUser().first == 'Local'
    }

    def 'GitLab sign-in keeps the account when its profile changes'() {
        stubProfile([id: 123, username: 'example-learner', email: 'example@example.org', name: 'Example Learner'])

        when:
        MvcResult firstLogin = signIn()
        Map original = getUserInfo(firstLogin)
        stubProfile([id: 123, username: 'updated-learner', email: 'updated@example.org', name: 'Updated Learner'])
        MvcResult secondLogin = signIn()
        Map updated = getUserInfo(secondLogin)

        then:
        firstLogin.response.status == 302
        secondLogin.response.status == 302
        original.userIdForDisplay == 'example-learner'
        updated.userIdForDisplay == 'updated-learner'
        updated.first == 'Updated'
        updated.userId == original.userId
        getUserInfo(firstLogin).userId == original.userId
        userRepo.findByUserId(original.userId as String).oauthIdentity == original.userId
    }

    def 'GitLab sign-in requires an immutable account ID'() {
        stubProfile([username: 'example-learner', email: 'example@example.org', name: 'Example Learner'])

        when:
        MvcResult callback = signIn()

        then:
        oauthProvider.verify(1, getRequestedFor(urlEqualTo('/user')))
        callback.response.status == 401
        callback.request.getSession(false)?.getAttribute(SPRING_SECURITY_CONTEXT_KEY) == null
    }

    private void stubProfile(Map<String, Object> profile) {
        oauthProvider.stubFor(WireMock.get(urlEqualTo('/user'))
                .withHeader('Authorization', equalTo('Bearer provider-access-token'))
                .willReturn(okJson(JsonOutput.toJson(profile))))
    }

    private MvcResult signIn() {
        MvcResult authorization = mvc.perform(get('/oauth2/authorization/gitlab'))
                .andExpect(status().is3xxRedirection()).andReturn()
        String encodedState = UriComponentsBuilder.fromUriString(authorization.response.redirectedUrl)
                .build().queryParams.getFirst('state')
        String state = UriUtils.decode(encodedState, UTF_8)
        MockHttpSession session = authorization.request.getSession(false) as MockHttpSession

        return mvc.perform(get('/login/oauth2/code/gitlab').session(session)
                .param('code', 'provider-code').param('state', state)).andReturn()
    }

    private Map getUserInfo(MvcResult login) {
        MockHttpSession session = login.request.getSession(false) as MockHttpSession
        String body = mvc.perform(get('/app/userInfo').session(session))
                .andExpect(status().isOk()).andReturn().response.contentAsString
        return new JsonSlurper().parseText(body) as Map
    }

    @TestConfiguration
    static class ProviderConfig {
        @Bean(initMethod = 'start', destroyMethod = 'stop')
        WireMockServer oauthProvider() {
            return new WireMockServer(wireMockConfig().dynamicPort())
        }

        @Bean
        DynamicPropertyRegistrar oauthProviderUrl(WireMockServer oauthProvider) {
            return { DynamicPropertyRegistry registry ->
                registry.add('test.oauth-provider-url', { oauthProvider.baseUrl() })
            }
        }
    }
}
