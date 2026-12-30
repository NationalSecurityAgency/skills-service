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
package skills.auth.form.oauth2

import org.apache.commons.lang3.StringUtils
import org.apache.commons.lang3.Strings
import org.springframework.context.annotation.Conditional
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.oidc.IdTokenClaimNames
import org.springframework.security.oauth2.core.oidc.user.OidcUser
import org.springframework.security.oauth2.core.user.OAuth2User
import org.springframework.stereotype.Component
import skills.auth.SecurityMode
import skills.auth.UserInfo

import jakarta.annotation.Resource
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

@Component
@Conditional(SecurityMode.FormAuth)
class OAuth2UserConverterService {

    @Resource(name='oauth2UserConverters')
    Map<String, OAuth2UserConverter> lookup = [:]

    boolean hasReservedUserIdSuffix(String userId) {
        // PostgreSQL can match dotless i to ASCII i in case-insensitive lookups.
        return lookup.keySet().any { String providerId ->
            Strings.CI.endsWith(userId, "-${providerId}")
        }
    }

    @Resource
    ClientRegistrationRepository clientRegistrationRepository

    UserInfo convert(String registrationId, OAuth2User user) {
        String providerId = registrationId.toLowerCase(Locale.ROOT)
        OAuth2UserConverter converter = lookup.get(providerId)
        if (!converter) {
            throw invalidProfile("No OAuth2 user converter configured for ${registrationId}")
        }
        String identity = resolveIdentity(registrationId, providerId, user)
        UserInfo userInfo = converter.convert(user)
        userInfo.username = identity
        userInfo.usernameForDisplay = userInfo.usernameForDisplay ?: identity
        return userInfo
    }

    private String resolveIdentity(String registrationId, String providerId, OAuth2User user) {
        if (user instanceof OidcUser) {
            // Use the validated ID token, since profile claims and the configured name attribute can change.
            String issuer = user.idToken.getClaimAsString(IdTokenClaimNames.ISS)
            String subject = user.idToken.subject
            return identityKey('oidc', providerId, issuer, subject)
        }
        if (!(providerId in ['github', 'gitlab'])) {
            throw invalidProfile("OpenID Connect sign-in is required for ${providerId}")
        }

        // OAuth-only GitHub and GitLab user info exposes a stable numeric ID. Scope it to the
        // configured endpoint so self-hosted instances under the same registration do not share IDs.
        String endpoint = clientRegistrationRepository.findByRegistrationId(registrationId)?.providerDetails?.userInfoEndpoint?.uri
        Object id = user.attributes.get('id')
        String subject = id?.toString()
        if (!(id instanceof CharSequence || id instanceof Number) || !(subject ==~ /[1-9][0-9]*/)) {
            throw invalidProfile("The ${providerId} profile must contain a numeric account ID")
        }
        return identityKey('oauth', providerId, endpoint, subject)
    }

    private static String identityKey(String protocol, String providerId, String namespace, String subject) {
        if (StringUtils.isAnyBlank(namespace, subject) || namespace.contains('\n')) {
            throw invalidProfile("The ${providerId} sign-in must identify the provider and account")
        }

        // Keep the existing encoding for accounts already bound to an OIDC identity.
        byte[] identity = (namespace + '\n' + subject).getBytes(StandardCharsets.UTF_8)
        String digest = MessageDigest.getInstance('SHA-256').digest(identity).encodeHex().toString()
        return "${protocol}-${digest}-${providerId}"
    }

    private static OAuth2AuthenticationException invalidProfile(String message) {
        return new OAuth2AuthenticationException(new OAuth2Error('invalid_user_info_response', message, null))
    }

    static interface OAuth2UserConverter {
        UserInfo convert(OAuth2User oAuth2User)
    }

    static class GitHubUserConverter implements OAuth2UserConverter {
        static final String NAME = 'name'
        static final String EMAIL = 'email'
        static final String LOGIN = 'login'

        @Override
        UserInfo convert(OAuth2User oAuth2User) {
            String email =  oAuth2User.attributes.get(EMAIL)
            if (!email) {
                throw invalidProfile('Email must be available in your public GitHub profile')
            }
            String name = oAuth2User.attributes.get(NAME)
            if (!name) {
                throw invalidProfile('Name must be available in your public GitHub profile')
            }
            String firstName = name?.tokenize()?.first()
            List tokens = name?.tokenize()
            tokens?.pop()
            String lastName = tokens?.join(' ')
            String login = oAuth2User.attributes.get(LOGIN)
            return new UserInfo(
                    usernameForDisplay: login,
                    email:email,
                    firstName: firstName,
                    lastName: lastName,
            )
        }
    }

    static class GoogleUserConverter implements OAuth2UserConverter {
        static final String FIRST_NAME = 'given_name'
        static final String LAST_NAME = 'family_name'
        static final String EMAIL = 'email'

        @Override
        UserInfo convert(OAuth2User oAuth2User) {
            String firstName =  oAuth2User.attributes.get(FIRST_NAME)
            String lastName =  oAuth2User.attributes.get(LAST_NAME)
            String email =  oAuth2User.attributes.get(EMAIL)
            String usernameForDisplay = StringUtils.substringBeforeLast(email, '@')
            if (StringUtils.isAnyBlank(firstName, lastName, email)) {
                throw invalidProfile('First name, last name, and email must be available in your Google profile')
            }

            return new UserInfo(
                    usernameForDisplay: usernameForDisplay,
                    email:email,
                    firstName: firstName,
                    lastName: lastName,
            )
        }
    }

    static class GitLabUserConverter implements OAuth2UserConverter {
        static final String NAME = 'name'
        static final String EMAIL = 'email'

        @Override
        UserInfo convert(OAuth2User oAuth2User) {
            String username = oAuth2User.attributes.get('username') ?: oAuth2User.attributes.get('preferred_username')
            String email =  oAuth2User.attributes.get(EMAIL)
            if (!email) {
                throw invalidProfile('Email must be available in your public GitLab profile')
            }
            String name = oAuth2User.attributes.get(NAME)
            if (!name?.trim()) {
                throw invalidProfile('Name must be available in your public GitLab profile')
            }
            String firstName = name?.tokenize()?.first()
            List tokens = name?.tokenize()
            tokens?.pop()
            tokens?.remove(username)
            String lastName = tokens?.join(' ')

            if (!lastName) {
                lastName = 'UNKNOWN'
            }

            return new UserInfo(
                    usernameForDisplay: username ?: StringUtils.substringBeforeLast(email, '@'),
                    email:email,
                    firstName: firstName,
                    lastName: lastName,
            )
        }
    }

    static class Auth0UserConverter implements OAuth2UserConverter {
        static final String USERNAME = 'nickname'
        static final String NAME = 'name'
        static final String EMAIL = 'email'

        @Override
        UserInfo convert(OAuth2User oAuth2User) {
            String username = oAuth2User.attributes.get(USERNAME)
            String email =  oAuth2User.attributes.get(EMAIL)
            if (!email) {
                throw invalidProfile('Email must be available in your public Auth0 profile')
            }
            String name = oAuth2User.attributes.get(NAME)
            if (!name) {
                throw invalidProfile('Name must be available in your public Auth0 profile')
            }
            String firstName = name?.tokenize()?.first()
            List tokens = name?.tokenize()
            tokens?.pop()
            tokens?.remove(username)
            String lastName = tokens?.join(' ')

            return new UserInfo(
                    usernameForDisplay: username ?: StringUtils.substringBeforeLast(email, '@'),
                    email:email,
                    firstName: firstName,
                    lastName: lastName,
            )
        }
    }

    static class HydraUserConverter implements OAuth2UserConverter {
        @Override
        UserInfo convert(OAuth2User oAuth2User) {
            String email = oAuth2User.attributes.get('email')
            // Some Hydra installations supply an email as the principal name rather than an email claim.
            if (!email && oAuth2User.name.contains('@')) {
                email = oAuth2User.name
            }
            String displayName = oAuth2User.attributes.get('preferred_username') ?: StringUtils.substringBefore(email, '@')
            String firstName = oAuth2User.attributes.get('given_name') ?: displayName
            String lastName = oAuth2User.attributes.get('family_name') ?: StringUtils.substringBeforeLast(StringUtils.substringAfter(email, '@'), '.')
            return new UserInfo(
                    usernameForDisplay: displayName,
                    email:email,
                    firstName: firstName,
                    lastName: lastName,
            )
        }
    }

    static class KeycloakUserConverter implements OAuth2UserConverter {
        static final String USERNAME = 'preferred_username'
        static final String FIRST_NAME = 'given_name'
        static final String LAST_NAME = 'family_name'
        static final String EMAIL = 'email'

        @Override
        UserInfo convert(OAuth2User oAuth2User) {
            String username = oAuth2User.attributes.get(USERNAME)
            String firstName =  oAuth2User.attributes.get(FIRST_NAME)
            String lastName =  oAuth2User.attributes.get(LAST_NAME)
            String email =  oAuth2User.attributes.get(EMAIL)
            if (!(firstName && lastName && email)) {
                throw invalidProfile('First name, last name, and email must be configured in Keycloak')
            }

            return new UserInfo(
                    usernameForDisplay: username ?: StringUtils.substringBeforeLast(email, '@'),
                    email: email,
                    firstName: firstName,
                    lastName: lastName,
            )
        }
    }

    static class AzureConverter implements OAuth2UserConverter {

        static final String FIRST_NAME = 'given_name'
        static final String LAST_NAME = 'family_name'
        static final String EMAIL = 'email'

        @Override
        UserInfo convert(OAuth2User oAuth2User) {
            String firstName =  oAuth2User.attributes.get(FIRST_NAME)
            String lastName =  oAuth2User.attributes.get(LAST_NAME)
            String email =  oAuth2User.attributes.get(EMAIL)
            if (StringUtils.isAnyBlank(firstName, lastName, email)) {
                throw invalidProfile('First name, last name, and email must be available in your Azure profile')
            }

            return new UserInfo(
                    usernameForDisplay: StringUtils.substringBefore(email, '@'),
                    email:email,
                    firstName: firstName,
                    lastName: lastName,
            )
        }
    }
}
