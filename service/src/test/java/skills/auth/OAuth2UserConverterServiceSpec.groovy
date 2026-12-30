/**
 * Copyright 2020 SkillTree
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

import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.oauth2.client.registration.ClientRegistration
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.oidc.OidcIdToken
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser
import org.springframework.security.oauth2.core.user.DefaultOAuth2User
import org.springframework.security.oauth2.core.user.OAuth2User
import skills.auth.form.FormSecurityConfiguration
import skills.auth.form.oauth2.OAuth2UserConverterService
import spock.lang.Specification

import java.time.Instant

class OAuth2UserConverterServiceSpec extends Specification {

    OAuth2UserConverterService service = new OAuth2UserConverterService()

    def setup() {
        service.lookup = new FormSecurityConfiguration().oAuth2UserConverterMap()
        service.clientRegistrationRepository = new InMemoryClientRegistrationRepository(
                oauthRegistration('github', 'https://api.github.com/user'),
                oauthRegistration('gitlab', 'https://gitlab.example.org/api/v4/user'))
    }

    def "Github OAuth Converter"() {
        final String providerId = 'github'
        final String userName = 'joeuser'
        final String firstName = 'Joe'
        final String lastName = 'User'
        final String fullName = "${firstName} ${lastName}"
        final String email = "${userName}@email.com"
        Map<String, Object> attributes = [
                id: 123,
                name: fullName,
                login: userName,
                email: email,
        ]

        when:
        UserInfo result = service.convert(providerId, createOAuth2User('login', attributes))

        then:
        result.username ==~ /oauth-[0-9a-f]{64}-github/
        result.usernameForDisplay == userName
        result.email == email
        result.firstName == firstName
        result.lastName == lastName
    }

    def "GitLab gets its display name from the profile even when the principal name is the numeric ID"() {
        when:
        UserInfo result = service.convert('gitlab', createOAuth2User('id', [
                id: 123, username: 'joeuser', name: fullName, email: 'joeuser@example.org',
        ]))

        then:
        result.username ==~ /oauth-[0-9a-f]{64}-gitlab/
        result.usernameForDisplay == 'joeuser'
        result.email == 'joeuser@example.org'
        result.firstName == 'Joe'
        result.lastName == lastName

        where:
        fullName           | lastName
        'Joe User joeuser' | 'User'
        'Joe'              | 'UNKNOWN'
    }

    def "#providerId OAuth identity uses the provider account ID and configured endpoint"() {
        Map<String, Object> attributes = [
                id: 123L, name: 'Example Learner', login: 'learner', username: 'learner', email: 'learner@example.org',
        ]

        when:
        UserInfo original = service.convert(providerId, createOAuth2User('email', attributes))
        UserInfo updated = service.convert(providerId, createOAuth2User('email', attributes + [id: '123', email: 'updated@example.org']))
        UserInfo otherAccount = service.convert(providerId, createOAuth2User('email', attributes + [id: 234, email: 'other@example.org']))
        service.clientRegistrationRepository = new InMemoryClientRegistrationRepository(
                oauthRegistration(providerId, 'https://another.example.org/api/user'))
        UserInfo anotherProvider = service.convert(providerId, createOAuth2User('email', attributes))

        then:
        original.username == updated.username
        [original.username, otherAccount.username, anotherProvider.username].toSet().size() == 3

        where:
        providerId << ['github', 'gitlab']
    }

    def "#providerId rejects malformed OAuth account ID [#accountId]"() {
        OAuth2User user = createOAuth2User('email', [
                id: accountId, name: 'Example Learner', login: 'learner', username: 'learner', email: 'learner@example.org',
        ])

        when:
        service.convert(providerId, user)

        then:
        OAuth2AuthenticationException exception = thrown()
        exception.error.errorCode == 'invalid_user_info_response'
        exception.error.description == "The ${providerId} profile must contain a numeric account ID"

        where:
        [providerId, accountId] << [['github', 'gitlab'], [
                false, [value: 123], 0, -1, 1.5, '', ' 123 ', '0123', '123abc',
        ]].combinations()
    }

    def "#providerId keeps profile claims separate from the OIDC account identifier"() {
        Map<String, Object> attributes = [
                iss: 'https://accounts.example.org',
                sub: 'SubjectA',
                name: 'Joe User',
                given_name: 'Joe',
                family_name: 'User',
                email: 'joeuser@example.org',
        ]

        when:
        UserInfo original = service.convert(providerId, createOidcUser(attributes))
        UserInfo updated = service.convert(providerId, createOidcUser(attributes + [
                email: 'joe.new@example.org', nickname: 'joe.new', preferred_username: 'joe.new', login: 'joe.new',
        ]))
        UserInfo differentSubject = service.convert(providerId, createOidcUser(attributes + [sub: 'subjecta']))
        UserInfo differentIssuer = service.convert(providerId, createOidcUser(attributes + [iss: 'https://sso.example.net']))

        then:
        original.username.startsWith('oidc-')
        original.username.endsWith("-${providerId}")
        original.email == 'joeuser@example.org'
        original.firstName == 'Joe'
        original.lastName == 'User'
        updated.username == original.username
        updated.usernameForDisplay == 'joe.new'
        updated.email == 'joe.new@example.org'
        [original.username, differentSubject.username, differentIssuer.username].toSet().size() == 3

        where:
        providerId << ['auth0', 'azure', 'github', 'gitlab', 'google', 'hydra', 'keycloak']
    }

    def "#providerId requires a validated ID token with issuer and subject"() {
        when:
        service.convert(providerId, user)

        then:
        thrown(OAuth2AuthenticationException)

        where:
        [providerId, user] << [['auth0', 'azure', 'google', 'hydra', 'keycloak'], [
                createOAuth2User('email', [email: 'profile@example.org']),
                createOidcUser([sub: 'SubjectA', email: 'profile@example.org']),
                createOidcUser([iss: 'https://accounts.example.org', email: 'profile@example.org']),
        ]].combinations()
    }

    private static OAuth2User createOidcUser(Map<String, Object> claims) {
        OidcIdToken token = new OidcIdToken('test-id-token', Instant.now(), Instant.now().plusSeconds(60), claims)
        return new DefaultOidcUser([], token, 'email')
    }

    private static OAuth2User createOAuth2User(String nameAttribute, Map<String, Object> attributes) {
        return new DefaultOAuth2User([new SimpleGrantedAuthority('OAUTH2_USER')], attributes, nameAttribute)
    }

    private static ClientRegistration oauthRegistration(String providerId, String userInfoUri) {
        return ClientRegistration.withRegistrationId(providerId)
                .clientId('test-client')
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri('{baseUrl}/login/oauth2/code/{registrationId}')
                .authorizationUri('https://accounts.example.org/authorize')
                .tokenUri('https://accounts.example.org/token')
                .userInfoUri(userInfoUri)
                .userNameAttributeName('email')
                .build()
    }
}
