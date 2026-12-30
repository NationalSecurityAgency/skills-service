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
import com.nimbusds.jose.JOSEObjectType
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import groovy.json.JsonOutput
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.client.ClientHttpRequestFactory
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.oauth2.client.registration.ClientRegistration
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
import org.springframework.test.context.DynamicPropertyRegistrar
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.util.MultiValueMap
import org.springframework.web.util.UriComponentsBuilder
import org.springframework.web.util.UriUtils
import skills.auth.UserAuthService
import skills.auth.UserInfo
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.RestTemplateWrapper
import skills.intTests.utils.SkillsService
import skills.storage.model.auth.User
import skills.storage.repos.UserRepo
import spock.lang.IgnoreIf
import spock.util.concurrent.PollingConditions

import java.net.http.HttpClient
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor
import static com.github.tomakehurst.wiremock.client.WireMock.okJson
import static com.github.tomakehurst.wiremock.client.WireMock.post
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig
import static java.nio.charset.StandardCharsets.UTF_8
import static org.mockito.Mockito.doReturn

@IgnoreIf({ env['SPRING_PROFILES_ACTIVE'] == 'pki' })
@Import(ProviderConfig)
@TestPropertySource(properties = [
        'spring.autoconfigure.exclude=',
        'spring.session.jdbc.initialize-schema=always',
        'spring.security.oauth2.client.registration.gitlab.client-id=skilltree-test',
        'spring.security.oauth2.client.registration.gitlab.client-secret=test-secret',
        'spring.security.oauth2.client.registration.gitlab.authorization-grant-type=authorization_code',
        'spring.security.oauth2.client.registration.gitlab.redirect-uri={baseUrl}/login/oauth2/code/{registrationId}',
        'spring.security.oauth2.client.registration.gitlab.scope=read_user',
        'spring.security.oauth2.client.provider.gitlab.authorization-uri=${test.oauth-provider-url}/authorize',
        'spring.security.oauth2.client.provider.gitlab.token-uri=${test.oauth-provider-url}/token',
        'spring.security.oauth2.client.provider.gitlab.user-info-uri=${test.oauth-provider-url}/user',
        'spring.security.oauth2.client.provider.gitlab.user-name-attribute=username',
        'spring.security.oauth2.client.registration.github.client-id=skilltree-test',
        'spring.security.oauth2.client.registration.github.client-secret=test-secret',
        'spring.security.oauth2.client.provider.github.authorization-uri=${test.oauth-provider-url}/authorize',
        'spring.security.oauth2.client.provider.github.token-uri=${test.oauth-provider-url}/token',
        'spring.security.oauth2.client.provider.github.user-info-uri=${test.oauth-provider-url}/github/user',
        'spring.security.oauth2.client.provider.github.user-name-attribute=login',
        'spring.security.oauth2.client.registration.auth0.client-id=skilltree-test-auth0',
        'spring.security.oauth2.client.registration.auth0.client-secret=test-secret',
        'spring.security.oauth2.client.registration.auth0.scope=openid,profile,email',
        'spring.security.oauth2.client.provider.auth0.issuer-uri=${test.oauth-provider-url}/auth0',
        'spring.security.oauth2.client.registration.google.client-id=skilltree-test-google',
        'spring.security.oauth2.client.registration.google.client-secret=test-secret',
        'spring.security.oauth2.client.registration.google.scope=openid,profile,email',
        'spring.security.oauth2.client.provider.google.issuer-uri=${test.oauth-provider-url}/google',
        'spring.security.oauth2.client.registration.keycloak.client-id=skilltree-test-keycloak',
        'spring.security.oauth2.client.registration.keycloak.client-secret=test-secret',
        'spring.security.oauth2.client.registration.keycloak.scope=openid,profile,email',
        'spring.security.oauth2.client.provider.keycloak.issuer-uri=${test.oauth-provider-url}/keycloak',
        'spring.security.oauth2.client.provider.keycloak.user-name-attribute=preferred_username',
])
class OAuthLoginCallbackIT extends DefaultIntSpec {

    private static final String AUTH0_SUBJECT = 'auth0|legacy-learner'
    private static final Map<String, String> OIDC_SUBJECTS = [
            auth0: AUTH0_SUBJECT,
            google: '106720264812340820640',
            keycloak: 'd4b94ad6-9c20-4984-a4e1-28c88e39d7c9',
    ]
    private static final int OAUTH_ACCOUNT_ID = 123

    @Autowired
    WireMockServer oauthProvider

    @Autowired
    UserAuthService userAuthService

    @Autowired
    PasswordEncoder passwordEncoder

    @Autowired
    UserRepo userRepo

    @MockitoSpyBean
    ClientRegistrationRepository clientRegistrations

    def setup() {
        oauthProvider.resetAll()
        stubOAuthToken('/token')
    }

    def 'a conflicting OAuth callback rejects sign-in before saving an authenticated session'() {
        String providerUsername = getRandomUsers(1, false).first().toLowerCase(Locale.ROOT)
        String localUserId = migrationBinding('gitlab', '/user')
        userAuthService.createUser(new UserInfo(username: localUserId, firstName: 'Local', lastName: 'Learner',
                email: "${providerUsername}@example.org", password: passwordEncoder.encode('local-password')))
        SkillsService localUser = createService(localUserId, 'local-password', 'Local', 'Learner')
        stubProfile([id: OAUTH_ACCOUNT_ID, username: providerUsername, email: 'provider@example.org', name: 'Provider Learner'])
        RestTemplateWrapper session = newBrowserSession()

        when:
        ResponseEntity<String> callback = signIn(session)

        then:
        oauthProvider.verify(1, getRequestedFor(urlEqualTo('/user')))
        callback.statusCode == HttpStatus.UNAUTHORIZED
        getUserInfo(session) == null
        localUser.getCurrentUser().first == 'Local'
    }

    def 'GitLab sign-in keeps the account when its profile changes'() {
        stubProfile([id: OAUTH_ACCOUNT_ID, username: 'example-learner', email: 'example@example.org', name: 'Example Learner'])
        RestTemplateWrapper firstSession = newBrowserSession()
        RestTemplateWrapper secondSession = newBrowserSession()

        when:
        ResponseEntity<String> firstLogin = signIn(firstSession)
        Map original = getUserInfo(firstSession)
        stubProfile([id: OAUTH_ACCOUNT_ID, username: 'updated-learner', email: 'updated@example.org', name: 'Updated Learner'])
        ResponseEntity<String> secondLogin = signIn(secondSession)
        Map updated = getUserInfo(secondSession)

        then:
        firstLogin.statusCode == HttpStatus.FOUND
        secondLogin.statusCode == HttpStatus.FOUND
        original.userIdForDisplay == 'example-learner'
        updated.userIdForDisplay == 'updated-learner'
        updated.first == 'Updated'
        updated.userId == original.userId
        getUserInfo(firstSession).userId == original.userId
        userRepo.findByUserId(original.userId as String).oauthIdentity == original.userId
    }

    def 'concurrent first GitLab callbacks sign in to one account'() {
        stubProfile([id: OAUTH_ACCOUNT_ID, username: 'example-learner', email: 'example@example.org', name: 'Example Learner'])
        String identity = migrationBinding('gitlab', '/user')
        assert userRepo.findByOauthIdentity(identity) == null
        long originalUserCount = userRepo.count()
        RestTemplateWrapper firstSession = newBrowserSession()
        RestTemplateWrapper secondSession = newBrowserSession()
        ExecutorService executor = Executors.newFixedThreadPool(2)
        Future<ResponseEntity<String>> firstCallback
        Future<ResponseEntity<String>> secondCallback

        when:
        runInTransaction {
            lockingService.lockForUserCreateOrUpdate(identity)
            int lockHolderPid = jdbcTemplate.queryForObject('select pg_backend_pid()', Integer)
            firstCallback = executor.submit({ -> signIn(firstSession) } as Callable<ResponseEntity<String>>)
            secondCallback = executor.submit({ -> signIn(secondSession) } as Callable<ResponseEntity<String>>)
            // Both callbacks must reach the identity lock before either can create the account.
            // A callback may wait behind the other callback rather than directly on this transaction.
            new PollingConditions(timeout: 15).eventually {
                assert jdbcTemplate.queryForObject('''
                    with recursive blocked(pid) as (
                        select pid from pg_locks where not granted and ? = any(pg_blocking_pids(pid))
                        union
                        select locks.pid from pg_locks locks
                            join blocked on blocked.pid = any(pg_blocking_pids(locks.pid))
                        where not locks.granted
                    )
                    select count(*) from blocked
                ''', Integer, lockHolderPid) == 2
            }
            return null
        }

        then:
        firstCallback.get(20, TimeUnit.SECONDS).statusCode == HttpStatus.FOUND
        secondCallback.get(20, TimeUnit.SECONDS).statusCode == HttpStatus.FOUND
        getUserInfo(firstSession).userId == identity
        getUserInfo(secondSession).userId == identity
        userRepo.findByOauthIdentity(identity).userId == identity
        userRepo.count() == originalUserCount + 1

        cleanup:
        executor?.shutdown()
        assert executor == null || executor.awaitTermination(30, TimeUnit.SECONDS)
    }

    def 'GitLab rejects a #idCase account ID without persisting an account or authenticated session'() {
        stubProfile([username: 'example-learner', email: 'example@example.org', name: 'Example Learner'] + idAttribute)
        RestTemplateWrapper session = newBrowserSession()
        long originalUserCount = userRepo.count()
        long originalProfileCount = userAttrsRepo.count()

        when:
        ResponseEntity<String> callback = signIn(session)

        then:
        oauthProvider.verify(1, getRequestedFor(urlEqualTo('/user')))
        callback.statusCode == HttpStatus.UNAUTHORIZED
        getUserInfo(session) == null
        session.getForEntity(serviceUri('/app/projects'), String).statusCode == HttpStatus.UNAUTHORIZED
        userRepo.count() == originalUserCount
        userAttrsRepo.count() == originalProfileCount

        where:
        idCase      | idAttribute
        'missing'   | [:]
        'malformed' | [id: '123abc']
    }

    def 'Auth0 without OpenID Connect cannot persist an account or authenticated session'() {
        ClientRegistration plainOAuth = ClientRegistration.withClientRegistration(clientRegistrations.findByRegistrationId('auth0'))
                .scope('profile', 'email')
                .build()
        doReturn(plainOAuth).when(clientRegistrations).findByRegistrationId('auth0')
        stubOAuthToken('/auth0/token')
        stubProfile([sub: AUTH0_SUBJECT, nickname: 'provider-learner', email: 'provider@example.org', name: 'Provider Learner'], '/auth0/user')
        RestTemplateWrapper session = newBrowserSession()
        long originalUserCount = userRepo.count()
        long originalProfileCount = userAttrsRepo.count()

        when:
        ResponseEntity<String> callback = signIn(session, 'auth0')

        then:
        oauthProvider.verify(1, postRequestedFor(urlEqualTo('/auth0/token')))
        oauthProvider.verify(1, getRequestedFor(urlEqualTo('/auth0/user')))
        callback.statusCode == HttpStatus.UNAUTHORIZED
        getUserInfo(session) == null
        session.getForEntity(serviceUri('/app/projects'), String).statusCode == HttpStatus.UNAUTHORIZED
        userRepo.count() == originalUserCount
        userAttrsRepo.count() == originalProfileCount
    }

    def '#registrationId callback preserves a linked legacy account and its project admin role'() {
        String legacyUserId = "${getRandomUsers(1, false).first().toLowerCase(Locale.ROOT)}-${registrationId}"
        String projectId = 'legacyProject'
        userAuthService.createUser(new UserInfo(username: legacyUserId, firstName: 'Legacy', lastName: 'Learner',
                email: "${legacyUserId}@example.org", password: passwordEncoder.encode('local-password')))
        SkillsService legacyUser = createService(legacyUserId, 'local-password', 'Legacy', 'Learner')
        legacyUser.createProject([projectId: projectId, name: 'Legacy Project'])
        User legacyAccount = userRepo.findByUserId(legacyUserId)
        legacyAccount.password = null
        legacyAccount.oauthIdentity = migrationBinding(registrationId, namespacePath)
        userRepo.save(legacyAccount)
        stubProfile([id: OAUTH_ACCOUNT_ID, sub: AUTH0_SUBJECT, username: 'provider-learner', login: 'provider-learner',
                     nickname: 'provider-learner', email: 'provider@example.org', name: 'Provider Learner'], profilePath)
        RestTemplateWrapper session = newBrowserSession()

        when:
        ResponseEntity<String> callback = signIn(session, registrationId)

        then:
        callback.statusCode == HttpStatus.FOUND
        oauthProvider.verify(1, getRequestedFor(urlEqualTo(profilePath)))
        if (registrationId == 'auth0') {
            oauthProvider.verify(1, postRequestedFor(urlEqualTo('/auth0/token')))
            oauthProvider.verify(1, getRequestedFor(urlEqualTo('/auth0/jwks')))
        }
        Map currentUser = getUserInfo(session)
        currentUser.userId == legacyUserId
        currentUser.userIdForDisplay == 'provider-learner'
        getJson(session, '/app/projects', List)*.projectId == [projectId]
        List<Map> roles = getJson(session, "/admin/projects/${projectId}/users/${legacyUserId}/roles", List)
        roles*.userId == [legacyUserId]
        roles*.roleName == ['ROLE_PROJECT_ADMIN']

        where:
        registrationId | namespacePath   | profilePath
        'gitlab'       | '/user'         | '/user'
        'github'       | '/github/user'  | '/github/user'
        'auth0'        | '/auth0'        | '/auth0/user'
    }

    def 'editing an OAuth profile keeps the session tied to the account binding'() {
        stubProfile([id: OAUTH_ACCOUNT_ID, username: 'example-learner', email: 'example@example.org', name: 'Example Learner'])
        RestTemplateWrapper session = newBrowserSession()
        assert signIn(session).statusCode == HttpStatus.FOUND
        String userId = getUserInfo(session).userId

        when:
        ResponseEntity<Map> profileUpdate = session.postForEntity(serviceUri('/app/userInfo').toString(),
                [first: 'Edited', last: 'Learner', nickname: 'Updated nickname'], Map)

        then:
        profileUpdate.statusCode == HttpStatus.OK
        profileUpdate.body.success
        Map editedProfile = getUserInfo(session)
        editedProfile.userId == userId
        editedProfile.first == 'Edited'
        editedProfile.nickname == 'Updated nickname'

        when:
        User account = userRepo.findByUserId(userId)
        account.oauthIdentity = null
        userRepo.save(account)

        then:
        getUserInfo(session) == null
        session.getForEntity(serviceUri('/app/projects'), String).statusCode == HttpStatus.UNAUTHORIZED
    }

    def 'changing the GitLab endpoint leaves an existing session bound until its binding is #change'() {
        Map<String, Object> profile = [id: OAUTH_ACCOUNT_ID, username: 'example-learner',
                                       email: 'example@example.org', name: 'Example Learner']
        stubProfile(profile)
        RestTemplateWrapper existingSession = newBrowserSession()
        RestTemplateWrapper freshSession = newBrowserSession()
        assert signIn(existingSession).statusCode == HttpStatus.FOUND
        String existingUserId = migrationBinding('gitlab', '/user')
        assert getUserInfo(existingSession).userId == existingUserId

        when:
        ClientRegistration updatedRegistration = ClientRegistration.withClientRegistration(clientRegistrations.findByRegistrationId('gitlab'))
                .userInfoUri("${oauthProvider.baseUrl()}/new-user")
                .build()
        doReturn(updatedRegistration).when(clientRegistrations).findByRegistrationId('gitlab')
        stubProfile(profile, '/new-user')
        ResponseEntity<String> callback = signIn(freshSession)

        then:
        callback.statusCode == HttpStatus.FOUND
        getUserInfo(freshSession).userId == migrationBinding('gitlab', '/new-user')
        getUserInfo(existingSession).userId == existingUserId

        when:
        User originalAccount = userRepo.findByUserId(existingUserId)
        originalAccount.oauthIdentity = replacementPath ? migrationBinding('gitlab', replacementPath) : null
        userRepo.save(originalAccount)

        then:
        getUserInfo(existingSession) == null
        existingSession.getForEntity(serviceUri('/app/projects'), String).statusCode == HttpStatus.UNAUTHORIZED
        getUserInfo(freshSession).userId == migrationBinding('gitlab', '/new-user')

        where:
        change     | replacementPath
        'removed'  | null
        'replaced' | '/retired-user'
    }

    def '#registrationId completes an OIDC callback and persists the subject-based session'() {
        stubProfile([sub: OIDC_SUBJECTS[registrationId], preferred_username: 'provider-learner',
                     given_name: 'Provider', family_name: 'Learner', email: 'learner@example.org'], "/${registrationId}/user")
        RestTemplateWrapper session = newBrowserSession()

        when:
        ResponseEntity<String> callback = signIn(session, registrationId)

        then:
        callback.statusCode == HttpStatus.FOUND
        oauthProvider.verify(1, postRequestedFor(urlEqualTo("/${registrationId}/token")))
        oauthProvider.verify(1, getRequestedFor(urlEqualTo("/${registrationId}/jwks")))
        oauthProvider.verify(1, getRequestedFor(urlEqualTo("/${registrationId}/user")))
        Map currentUser = getUserInfo(session)
        currentUser.userId == migrationBinding(registrationId, "/${registrationId}")
        currentUser.userIdForDisplay == displayName
        currentUser.first == 'Provider'
        currentUser.last == 'Learner'
        userRepo.findByUserId(currentUser.userId as String).oauthIdentity == currentUser.userId

        where:
        registrationId | displayName
        'google'       | 'learner'
        'keycloak'     | 'provider-learner'
    }

    private void stubProfile(Map<String, Object> profile, String path = '/user') {
        oauthProvider.stubFor(WireMock.get(urlEqualTo(path))
                .withHeader('Authorization', equalTo('Bearer provider-access-token'))
                .willReturn(okJson(JsonOutput.toJson(profile))))
    }

    private void stubOAuthToken(String tokenPath) {
        oauthProvider.stubFor(post(urlEqualTo(tokenPath)).willReturn(okJson('''
            {"access_token":"provider-access-token","token_type":"Bearer","expires_in":300}
        ''')))
    }

    private String migrationBinding(String registrationId, String namespacePath) {
        // Use the same inputs an administrator supplies in the migration guide.
        boolean oidc = OIDC_SUBJECTS.containsKey(registrationId)
        String subject = oidc ? OIDC_SUBJECTS[registrationId] : OAUTH_ACCOUNT_ID.toString()
        String digest = MessageDigest.getInstance('SHA-256')
                .digest("${oauthProvider.baseUrl()}${namespacePath}\n${subject}".getBytes(UTF_8)).encodeHex().toString()
        return "${oidc ? 'oidc' : 'oauth'}-${digest}-${registrationId}"
    }

    private void stubOidcToken(String registrationId, String nonce) {
        RSAKey signingKey = new RSAKeyGenerator(2048).keyID("${registrationId}-test-key").generate()
        Instant now = Instant.now()
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer("${oauthProvider.baseUrl()}/${registrationId}")
                .subject(OIDC_SUBJECTS[registrationId])
                .audience("skilltree-test-${registrationId}")
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(300)))
                .claim('nonce', nonce)
                .build()
        SignedJWT token = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256)
                .keyID(signingKey.keyID).type(JOSEObjectType.JWT).build(), claims)
        token.sign(new RSASSASigner(signingKey))
        oauthProvider.stubFor(WireMock.get(urlEqualTo("/${registrationId}/jwks"))
                .willReturn(okJson(new JWKSet(signingKey.toPublicJWK()).toString())))
        oauthProvider.stubFor(post(urlEqualTo("/${registrationId}/token")).willReturn(okJson(JsonOutput.toJson([
                access_token: 'provider-access-token', token_type: 'Bearer', expires_in: 300,
                scope: 'openid profile email', id_token: token.serialize(),
        ]))))
    }

    private ResponseEntity<String> signIn(RestTemplateWrapper session, String registrationId = 'gitlab') {
        ResponseEntity<String> authorization = session.getForEntity(serviceUri("/oauth2/authorization/${registrationId}"), String)
        assert authorization.statusCode == HttpStatus.FOUND
        MultiValueMap<String, String> query = UriComponentsBuilder.fromUri(authorization.headers.location).build(true).queryParams
        String state = query.getFirst('state')
        assert state
        String nonce = query.getFirst('nonce')
        if (nonce) {
            stubOidcToken(registrationId, UriUtils.decode(nonce, UTF_8))
        }
        return session.getForEntity(serviceUri("/login/oauth2/code/${registrationId}?code=provider-code&state=${state}"), String)
    }

    private static RestTemplateWrapper newBrowserSession() {
        // Keep redirects visible while reusing the test client's cookie and CSRF handling.
        return new RestTemplateWrapper() {
            @Override
            ClientHttpRequestFactory getHttpRequestFactory() {
                return new JdkClientHttpRequestFactory(HttpClient.newHttpClient())
            }
        }
    }

    private Map getUserInfo(RestTemplateWrapper session) {
        return getJson(session, '/app/userInfo', Map)
    }

    private <T> T getJson(RestTemplateWrapper session, String path, Class<T> responseType) {
        ResponseEntity<T> response = session.getForEntity(serviceUri(path), responseType)
        assert response.statusCode == HttpStatus.OK
        return response.body
    }

    private URI serviceUri(String path) {
        return URI.create("http://localhost:${localPort}${path}")
    }

    @TestConfiguration
    static class ProviderConfig {
        @Bean(destroyMethod = 'stop')
        WireMockServer oauthProvider() {
            WireMockServer server = new WireMockServer(wireMockConfig().dynamicPort())
            server.start()
            OIDC_SUBJECTS.keySet().each { String registrationId ->
                String issuer = "${server.baseUrl()}/${registrationId}"
                server.stubFor(WireMock.get(urlEqualTo("/${registrationId}/.well-known/openid-configuration"))
                        .willReturn(okJson(JsonOutput.toJson([
                                issuer: issuer,
                                authorization_endpoint: "${issuer}/authorize",
                                token_endpoint: "${issuer}/token",
                                jwks_uri: "${issuer}/jwks",
                                userinfo_endpoint: "${issuer}/user",
                                response_types_supported: ['code'],
                                subject_types_supported: ['public'],
                                id_token_signing_alg_values_supported: ['RS256'],
                        ]))))
            }
            return server
        }

        @Bean
        DynamicPropertyRegistrar oauthProviderUrl(WireMockServer oauthProvider) {
            return { DynamicPropertyRegistry registry ->
                registry.add('test.oauth-provider-url', { oauthProvider.baseUrl() })
            }
        }
    }
}
