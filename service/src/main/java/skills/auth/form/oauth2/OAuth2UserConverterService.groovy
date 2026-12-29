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
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.oidc.IdTokenClaimNames
import org.springframework.security.oauth2.core.oidc.user.OidcUser
import org.springframework.security.oauth2.core.user.OAuth2User
import org.springframework.stereotype.Component
import skills.auth.SecurityMode
import skills.auth.SkillsAuthorizationException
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

    UserInfo convert(String providerId, OAuth2User oAuth2User) {
        UserInfo userInfo
        OAuth2UserConverter converter = lookup.get(providerId.toLowerCase())
        if (converter) {
            userInfo = converter.convert(providerId, oAuth2User)
            if (!userInfo.usernameForDisplay) {
                userInfo.usernameForDisplay = StringUtils.substringBeforeLast(userInfo.username, '-')
            }
        } else {
            throw new SkillsAuthorizationException("No OAuth2UserConverter configured for providerId [${providerId}]")
        }
        return userInfo
    }

    static boolean usesOidcIdentity(String providerId) {
        return 'azure'.equalsIgnoreCase(providerId) || 'hydra'.equalsIgnoreCase(providerId)
    }

    static String oidcIdentity(String providerId, OAuth2User user) {
        // Use the validated ID token, since profile claims and the configured name attribute can change.
        if (!(user instanceof OidcUser)) {
            throw invalidOidcProfile("OpenID Connect sign-in is required for ${providerId}")
        }
        String issuer = user.idToken.getClaimAsString(IdTokenClaimNames.ISS)
        String subject = user.idToken.subject
        if (StringUtils.isAnyBlank(issuer, subject) || issuer.contains('\n')) {
            throw invalidOidcProfile("The ${providerId} ID token must contain a valid issuer and subject")
        }

        // The issuer cannot contain a newline, making this encoding unambiguous.
        byte[] identity = (issuer + '\n' + subject).getBytes(StandardCharsets.UTF_8)
        String digest = MessageDigest.getInstance('SHA-256').digest(identity).encodeHex().toString()
        return "oidc-${digest}-${providerId.toLowerCase(Locale.ROOT)}"
    }

    private static OAuth2AuthenticationException invalidOidcProfile(String message) {
        return new OAuth2AuthenticationException(new OAuth2Error('invalid_user_info_response', message, null))
    }

    static interface OAuth2UserConverter {
        String getProviderId()
        UserInfo convert(String providerId, OAuth2User oAuth2User)
    }

    static class GitHubUserConverter implements OAuth2UserConverter {
        static final String NAME = 'name'
        static final String EMAIL = 'email'
        static final String LOGIN = 'login'

        String providerId = 'github'

        @Override
        UserInfo convert(String providerId, OAuth2User oAuth2User) {
            String username = oAuth2User.getName()
            assert username, "Error getting name attribute of oAuth2User [${oAuth2User}] from providerId [$providerId]"
            String email =  oAuth2User.attributes.get(EMAIL)
            if (!email) {
                throw new SkillsAuthorizationException("Email must be available in your public Github profile")
            }
            String name = oAuth2User.attributes.get(NAME)
            if (!name) {
                throw new SkillsAuthorizationException("Name must be available in your public Github profile")
            }
            String firstName = name?.tokenize()?.first()
            List tokens = name?.tokenize()
            tokens?.pop()
            String lastName = tokens?.join(' ')
            String login = oAuth2User.attributes.get(LOGIN)
            return new UserInfo(
                    username: "${username}-${providerId}",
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

        String providerId = 'google'

        @Override
        UserInfo convert(String providerId, OAuth2User oAuth2User) {
            String username = oAuth2User.getName()
            assert username, "Error getting name attribute of oAuth2User [${oAuth2User}] from providerId [$providerId]"
            String firstName =  oAuth2User.attributes.get(FIRST_NAME)
            String lastName =  oAuth2User.attributes.get(LAST_NAME)
            String email =  oAuth2User.attributes.get(EMAIL)
            String usernameForDisplay = StringUtils.substringBeforeLast(email, '@')
            assert firstName && lastName && email, "First Name [$firstName], Last Name [$lastName], and email [$email] must be available in your public Google profile"

            return new UserInfo(
                    username: "${username}-${providerId}",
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

        String providerId = 'gitlab'

        @Override
        UserInfo convert(String providerId, OAuth2User oAuth2User) {
            String username = oAuth2User.getName()
            assert username, "Error getting name attribute of oAuth2User [${oAuth2User}] from providerId [$providerId]"
            String email =  oAuth2User.attributes.get(EMAIL)
            if (!email) {
                throw new SkillsAuthorizationException("Email must be available in your public GitLab profile")
            }
            String name = oAuth2User.attributes.get(NAME)
            if (!name?.trim()) {
                throw new SkillsAuthorizationException("Name must be available in your public GitLab profile")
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
                    username: "${username}-${providerId}",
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

        String providerId = 'auth0'

        @Override
        UserInfo convert(String providerId, OAuth2User oAuth2User) {
            String username = oAuth2User.attributes.get(USERNAME)
            assert username, "Error getting name attribute of oAuth2User [${oAuth2User}] from providerId [$providerId]"
            String email =  oAuth2User.attributes.get(EMAIL)
            if (!email) {
                throw new SkillsAuthorizationException("Email must be available in your public profile")
            }
            String name = oAuth2User.attributes.get(NAME)
            if (!name) {
                throw new SkillsAuthorizationException("Name must be available in your public profile")
            }
            String firstName = name?.tokenize()?.first()
            List tokens = name?.tokenize()
            tokens?.pop()
            tokens?.remove(username)
            String lastName = tokens?.join(' ')

            return new UserInfo(
                    username: "${username}-${providerId}",
                    email:email,
                    firstName: firstName,
                    lastName: lastName,
            )
        }
    }

    static class HydraUserConverter implements OAuth2UserConverter {
        String providerId = 'hydra'
        @Override
        UserInfo convert(String providerId, OAuth2User oAuth2User) {
            String identity = oidcIdentity(providerId, oAuth2User)
            String email = oAuth2User.attributes.get('email')
            // Some Hydra installations supply an email as the principal name rather than an email claim.
            if (!email && oAuth2User.name.contains('@')) {
                email = oAuth2User.name
            }
            String displayName = oAuth2User.attributes.get('preferred_username') ?: StringUtils.substringBefore(email, '@')
            String firstName = oAuth2User.attributes.get('given_name') ?: displayName
            String lastName = oAuth2User.attributes.get('family_name') ?: StringUtils.substringBeforeLast(StringUtils.substringAfter(email, '@'), '.')
            return new UserInfo(
                    username: identity,
                    usernameForDisplay: displayName ?: identity,
                    email:email,
                    firstName: firstName,
                    lastName: lastName,
            )
        }
    }

    static class KeycloakUserConverter implements OAuth2UserConverter {
        static final String USERNAME = 'preferred_username'
        static final String NAME = 'name'
        static final String FIRST_NAME = 'given_name'
        static final String LAST_NAME = 'family_name'
        static final String EMAIL = 'email'

        String providerId = 'keycloak'

        @Override
        UserInfo convert(String providerId, OAuth2User oAuth2User) {
            String username = oAuth2User.getName()
            assert username, "Error getting name attribute of oAuth2User [${oAuth2User}] from providerId [$providerId]"

            String firstName =  oAuth2User.attributes.get(FIRST_NAME)
            String lastName =  oAuth2User.attributes.get(LAST_NAME)
            String email =  oAuth2User.attributes.get(EMAIL)
            if (!(firstName && lastName && email)) {
                throw new SkillsAuthorizationException("First Name [$firstName], Last Name [$lastName], and email [$email] must be configured in Keycloak")
            }

            return new UserInfo(
                    username: "${username}-${providerId}",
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

        String providerId = 'azure'
        @Override
        UserInfo convert(String providerId, OAuth2User oAuth2User) {
            String identity = oidcIdentity(providerId, oAuth2User)
            String firstName =  oAuth2User.attributes.get(FIRST_NAME)
            String lastName =  oAuth2User.attributes.get(LAST_NAME)
            String email =  oAuth2User.attributes.get(EMAIL)
            if (StringUtils.isAnyBlank(firstName, lastName, email)) {
                throw invalidOidcProfile('First name, last name, and email must be available in your Azure profile')
            }

            return new UserInfo(
                    username: identity,
                    usernameForDisplay: StringUtils.substringBefore(email, '@'),
                    email:email,
                    firstName: firstName,
                    lastName: lastName,
            )
        }
    }
}
