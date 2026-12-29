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
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextImpl
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken
import org.springframework.security.oauth2.core.oidc.OidcIdToken
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser
import org.springframework.security.oauth2.core.user.DefaultOAuth2User
import org.springframework.security.web.FilterChainProxy
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.WebApplicationContext
import skills.auth.UserAuthService
import skills.auth.UserInfo
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.RestTemplateWrapper
import skills.intTests.utils.SkillsService
import skills.storage.model.auth.User
import skills.storage.repos.UserRepo
import spock.lang.IgnoreIf

import java.time.Instant

import static org.springframework.security.web.context.HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

@IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
class OAuthAccountSecuritySpecs extends DefaultIntSpec {

    @Autowired
    WebApplicationContext webContext

    @Autowired
    FilterChainProxy springSecurityFilterChain

    @Autowired
    UserRepo userRepo

    @Autowired
    UserAuthService userAuthService

    @Autowired
    PasswordEncoder passwordEncoder

    MockMvc mvc

    def setup() {
        mvc = MockMvcBuilders.webAppContextSetup(webContext).addFilters(springSecurityFilterChain).build()
    }

    def '#endpoint rejects a local user ID with the reserved suffix #suffix'() {
        String email = getRandomUsers(1).first()
        String userId = "${email}-${suffix}"
        Map<String, String> signup = [firstName: 'Local', lastName: 'Learner', password: 'local-password',
                                      email: useUsername ? email : userId]
        if (useUsername) {
            signup.username = userId
        }

        when:
        ResponseEntity<String> response = skillsService.wsHelper.restTemplateWrapper.putForEntity(
                "http://localhost:${localPort}/${endpoint}", signup)

        then:
        response.statusCode == HttpStatus.BAD_REQUEST
        response.body.contains('User ID ends with a suffix reserved for OAuth sign-in')
        !userRepo.existsByUserIdIgnoreCase(userId)

        where:
        endpoint            | useUsername | suffix
        'createAccount'     | true        | 'google'
        'createAccount'     | true        | 'github'
        'createAccount'     | true        | 'GITLAB'
        'createAccount'     | true        | 'g\u0131tlab'
        'createAccount'     | false       | 'g\u0131thub'
        'createAccount'     | false       | 'auth0'
        'createAccount'     | false       | 'keycloak'
        'createAccount'     | true        | 'azure'
        'createAccount'     | true        | 'hydra'
        'createRootAccount' | true        | 'gitlab'
        'createRootAccount' | true        | 'g\u0131tlab'
    }

    def 'signup retry is a no-op for a legacy local account identified by #idField'() {
        String email = getRandomUsers(1).first().toLowerCase(Locale.ROOT)
        String userId = "${email}-gitlab"
        String originalPassword = passwordEncoder.encode('local-password')
        userAuthService.createUser(new UserInfo(username: userId, firstName: 'Local', lastName: 'Learner',
                email: idField == 'username' ? email : userId, password: originalPassword))
        String requestedUserId = userId.toUpperCase(Locale.ROOT)
        Map<String, String> signup = [firstName: 'Changed', lastName: 'Name', password: 'changed-password',
                                      email: requestedUserId]
        if (idField == 'username') {
            signup.email = email
            signup.username = requestedUserId
        }

        when:
        ResponseEntity<String> response = new RestTemplateWrapper().putForEntity(
                "http://localhost:${localPort}/createAccount", signup)

        then:
        response.statusCode == HttpStatus.OK
        userRepo.findByUserId(userId).password == originalPassword

        and:
        SkillsService localUser = createService(userId, 'local-password', 'Local', 'Learner')
        localUser.getCurrentUser().userId == userId
        localUser.getCurrentUser().first == 'Local'

        where:
        idField << ['username', 'email']
    }

    def 'an OIDC account keeps its ID when the provider updates profile claims'() {
        when:
        Map original = getUserInfo(oidcSession('hydra', 'learner-one', 'learner@example.org'))
        Map updated = getUserInfo(oidcSession('hydra', 'learner-one', 'new-address@example.org'))
        Map other = getUserInfo(oidcSession('hydra', 'learner-two', 'learner@example.net'))

        then:
        original.userIdForDisplay == 'learner'
        updated.userIdForDisplay == 'new-address'
        other.userIdForDisplay == 'learner'
        original.userId == updated.userId
        original.userId != other.userId
        userRepo.findByUserId(original.userId as String).oidcIdentity == original.userId
    }

    def 'an explicit OIDC binding preserves a legacy user ID and its projects'() {
        String legacyUserId = getRandomUsers(1, false).first().toLowerCase(Locale.ROOT)
        SkillsService legacyUser = createService(legacyUserId)
        legacyUser.createProject([projectId: 'legacyProject', name: 'Legacy Project'])
        User legacy = userRepo.findByUserId(legacyUserId)
        legacy.password = null
        // The documented migration computes this key from the verified issuer and subject.
        legacy.oidcIdentity = 'oidc-264cde9fb03b73d154bdf622d67e6a38da2779325d363de30ddffdb9f4d78344-azure'
        userRepo.save(legacy)

        when:
        MockHttpSession session = oidcSession('azure', 'learner-one', 'learner@example.org')
        Map userInfo = getUserInfo(session)
        List projects = getJson('/app/projects', session) as List

        then:
        userInfo.userId == legacyUserId
        projects*.projectId == ['legacyProject']
    }

    def 'an upgraded session cannot keep an account without its OIDC binding'() {
        String legacyUserId = getRandomUsers(1, false).first().toLowerCase(Locale.ROOT)
        createService(legacyUserId)
        MockHttpSession session = oidcSession('azure', 'learner-one', 'learner@example.org')
        useStoredSkillTreePrincipal(session, legacyUserId)

        expect:
        getJson('/app/userInfo', session) == null
        session.invalid
    }

    def 'a #sessionKind GitLab session cannot access a password-backed account'() {
        String providerUsername = getRandomUsers(1, false).first().toLowerCase(Locale.ROOT)
        String localUserId = "${providerUsername}-gitlab"
        userAuthService.createUser(new UserInfo(username: localUserId, firstName: 'Local', lastName: 'Learner',
                email: "${providerUsername}@example.org", password: passwordEncoder.encode('local-password')))
        SkillsService localUser = createService(localUserId, 'local-password', 'Local', 'Learner')
        String originalPassword = userRepo.findByUserId(localUserId).password
        MockHttpSession session = gitLabSession(providerUsername.toUpperCase(Locale.ROOT))
        if (converted) {
            useStoredSkillTreePrincipal(session, localUserId)
        }

        expect:
        getUserInfo(session) == null
        session.invalid
        localUser.getCurrentUser().userId == localUserId
        localUser.getCurrentUser().first == 'Local'
        userRepo.findByUserId(localUserId).password == originalPassword

        where:
        sessionKind      | converted
        'raw'            | false
        'converted'      | true
    }

    def 'a passwordless GitLab account keeps its existing SkillTree ID'() {
        String providerUsername = getRandomUsers(1, false).first().toLowerCase(Locale.ROOT)
        String expectedUserId = "${providerUsername}-gitlab"

        when:
        Map original = getUserInfo(gitLabSession(providerUsername))
        MockHttpSession updatedSession = gitLabSession(providerUsername, 'Updated Learner')
        Map updated = getUserInfo(updatedSession)
        useStoredSkillTreePrincipal(updatedSession, expectedUserId)

        then:
        original.userId == expectedUserId
        updated.userId == expectedUserId
        original.first == 'Provider'
        updated.first == 'Updated'
        getUserInfo(updatedSession).userId == expectedUserId
        userRepo.findByUserId(expectedUserId).password == null
    }

    private Map getUserInfo(MockHttpSession session) {
        return getJson('/app/userInfo', session) as Map
    }

    private Object getJson(String path, MockHttpSession session) {
        String body = mvc.perform(get(path).session(session))
                .andExpect(status().isOk()).andReturn().response.contentAsString
        return new JsonSlurper().parseText(body)
    }

    private MockHttpSession oidcSession(String registrationId, String subject, String email) {
        Instant now = Instant.now()
        OidcIdToken idToken = new OidcIdToken('test-id-token', now, now.plusSeconds(60), [
                iss: 'https://accounts.example.org', sub: subject, email: email,
                given_name: 'Example', family_name: 'Learner',
        ])
        List<SimpleGrantedAuthority> authorities = [new SimpleGrantedAuthority('OIDC_USER')]
        DefaultOidcUser user = new DefaultOidcUser(authorities, idToken)
        return oauthSession(new OAuth2AuthenticationToken(user, authorities, registrationId))
    }

    private MockHttpSession gitLabSession(String username, String name = 'Provider Learner') {
        List<SimpleGrantedAuthority> authorities = [new SimpleGrantedAuthority('OAUTH2_USER')]
        DefaultOAuth2User user = new DefaultOAuth2User(authorities,
                [username: username, email: 'provider@example.org', name: name], 'username')
        return oauthSession(new OAuth2AuthenticationToken(user, authorities, 'gitlab'))
    }

    private MockHttpSession oauthSession(OAuth2AuthenticationToken authentication) {
        MockHttpSession session = new MockHttpSession(webContext.servletContext)
        session.setAttribute(SPRING_SECURITY_CONTEXT_KEY, new SecurityContextImpl(authentication))
        return session
    }

    private void useStoredSkillTreePrincipal(MockHttpSession session, String userId) {
        SecurityContextImpl context = session.getAttribute(SPRING_SECURITY_CONTEXT_KEY) as SecurityContextImpl
        UserInfo principal = new UserInfo(username: userId, authorities: [])
        context.authentication = new UsernamePasswordAuthenticationToken(principal, context.authentication, [])
    }
}
