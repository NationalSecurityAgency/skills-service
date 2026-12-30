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
package skills.auth.form

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import groovy.util.logging.Slf4j
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionOutcome
import org.springframework.boot.autoconfigure.condition.SpringBootCondition
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.bind.Bindable
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.context.annotation.ConditionContext
import org.springframework.context.annotation.Conditional
import org.springframework.context.annotation.Configuration
import org.springframework.core.type.AnnotatedTypeMetadata
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.oauth2.client.registration.ClientRegistration
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
import org.springframework.stereotype.Component
import org.springframework.web.bind.annotation.*
import skills.PublicProps
import skills.auth.AuthMode
import skills.auth.AutoLoginService
import skills.auth.SecurityMode
import skills.auth.UserAuthService
import skills.auth.UserInfo
import skills.auth.form.oauth2.OAuth2UserConverterService
import skills.controller.PublicPropsBasedValidator
import skills.controller.exceptions.ErrorCode
import skills.controller.exceptions.SkillException
import skills.controller.exceptions.SkillsValidator
import skills.controller.result.model.OAuth2Provider
import skills.controller.result.model.RequestResult
import skills.services.VerifiedFormSignupService

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse

import static skills.auth.AuthUtils.normalizeLocalUserId

//@Conditional(SecurityConfiguration.FormAuth)
@RestController
@RequestMapping("/")
@Slf4j
class CreateAccountController {

    @Autowired
    UserAuthService userAuthService

    @Autowired
    PasswordEncoder passwordEncoder

    @Autowired(required = false)  // only for SecurityMode.FormAuth
    AutoLoginService autoLoginService

    @Autowired(required = false)  // only for SecurityMode.FormAuth
    OAuth2UserConverterService oauth2UserConverterService

    @Autowired
    private ClientRegistrationRepository clientRegistrationRepository

    @Autowired(required = false)
    OAuth2ProviderProperties oAuth2ProviderProperties

    @Autowired
    PublicPropsBasedValidator propsBasedValidator

    @Value('${skills.authorization.authMode:#{T(skills.auth.AuthMode).DEFAULT_AUTH_MODE}}')
    AuthMode authMode

    @Value('#{"${skills.authorization.oAuthOnly:false}"}')
    Boolean oAuthOnly

    @Value('#{"${skills.authorization.verifyEmailAddresses:false}"}')
    Boolean verifyEmailAddresses

    @Autowired(required = false) // not required for PKI_AUTH
    VerifiedFormSignupService verifiedFormSignupService

    @Conditional(SecurityMode.FormAuth)
    @PutMapping("createAccount")
    RequestResult createAppUser(@RequestBody SignupRequest signup) {
        requirePasswordSignupAllowed()
        if (verifyEmailAddresses) {
            SkillsValidator.isTrue(VerifiedFormSignupService.isSignupEmail(signup.email),
                    'A single valid email address is required for signup')
            String email = normalizeLocalUserId(signup.email)
            // Validate before looking up an account so a rejected signup does not reveal whether the ID exists.
            SkillsValidator.isTrue(signup.username == null || normalizeLocalUserId(signup.username) == email,
                    'The user ID must match the signup email address')
            SkillsValidator.isTrue(!oauth2UserConverterService?.hasReservedUserIdSuffix(email),
                    'User ID ends with a suffix reserved for OAuth sign-in')
            verifiedFormSignupService.sendSignupLink(signup.email)
            return RequestResult.success()
        }
        UserInfo userInfo = toUserInfo(signup)
        if (userAuthService.userExists(normalizeLocalUserId(userInfo.username))) {
            log.info("ignoring account creation request for an existing user")
            return RequestResult.success()
        }
        try {
            createUser(userInfo)
        } catch (SkillException e) {
            if (e.errorCode == ErrorCode.UserAlreadyExists) {
                log.info("ignoring concurrent account creation request for an existing user")
                return RequestResult.success()
            }
            throw e
        }

        return RequestResult.success()
    }

    @Conditional(SecurityMode.FormAuth)
    @PutMapping("createRootAccount")
    void createRootUser(@RequestBody SignupRequest signup, HttpServletRequest request, HttpServletResponse response) {
        requirePasswordSignupAllowed()
        UserInfo userInfo = toUserInfo(signup)
        prepareUser(userInfo)
        userInfo = userAuthService.createFirstRoot(userInfo)
        autoLoginService.autologin(userInfo, signup.password, request, response)
    }

    private void requirePasswordSignupAllowed() {
        if (oAuthOnly || authMode == AuthMode.PKI) {
            throw new SkillException("Username/Password account creation is disabled for this installation of the SkillTree", null, null, ErrorCode.AccessDenied)
        }
    }

    private UserInfo toUserInfo(SignupRequest signup) {
        return new UserInfo(
                firstName: signup.firstName,
                lastName: signup.lastName,
                nickname: signup.nickname,
                email: signup.email,
                username: signup.username ?: signup.email,
                usernameForDisplay: signup.usernameForDisplay,
                password: signup.password,
        )
    }

    private UserInfo createUser(UserInfo userInfo) {
        prepareUser(userInfo)
        return userAuthService.createUser(userInfo)
    }

    private void prepareUser(UserInfo userInfo) {
        SkillsValidator.isTrue(!oauth2UserConverterService?.hasReservedUserIdSuffix(userInfo.username),
                'User ID ends with a suffix reserved for OAuth sign-in')
        String password = userInfo.password
        propsBasedValidator.validateMinStrLength(PublicProps.UiProp.minPasswordLength, "password", password)
        propsBasedValidator.validateMaxStrLength(PublicProps.UiProp.maxPasswordLength, "password", password)

        userInfo.password = passwordEncoder.encode(password)
        if (!userInfo.nickname) {
            userInfo.nickname = "${userInfo.firstName} ${userInfo.lastName}".toString()
        }
        if (!userInfo.usernameForDisplay) {
            userInfo.usernameForDisplay = userInfo.username
        }
        userInfo.username = normalizeLocalUserId(userInfo.username)
    }

    // Used for first-root setup after OAuth, SAML, or PKI authentication.
    @RequestMapping(value = "/grantFirstRoot", method = [RequestMethod.POST, RequestMethod.PUT])
    void grantFirstRoot(HttpServletRequest request) {
        SkillsValidator.isNotNull(request.getUserPrincipal(), 'Granting the first root user requires an authenticated account.')
        userAuthService.grantFirstRoot(request.getUserPrincipal().name)
    }

    @Conditional(SecurityMode.FormAuth)
    @GetMapping("/app/oAuthProviders")
    List<OAuth2Provider> getOAuthProviders() {
        List<OAuth2Provider> providers = []
        if (clientRegistrationRepository && oAuth2ProviderProperties?.registration) {
            clientRegistrationRepository.iterator().each { ClientRegistration clientRegistration ->
                OAuth2Provider oAuth2Provider = oAuth2ProviderProperties.registration.get(clientRegistration.registrationId)
                oAuth2Provider.registrationId = oAuth2Provider.registrationId ?: clientRegistration.registrationId
                oAuth2Provider.clientName = oAuth2Provider.clientName ?: clientRegistration.clientName
                providers.add(oAuth2Provider)
            }
        }
        return providers
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    static class SignupRequest {
        String firstName
        String lastName
        String nickname
        String email
        String username
        String usernameForDisplay
        String password
    }

    @Component
    @Configuration
    @ConfigurationProperties(prefix = "spring.security.oauth2.client")
    @Conditional(SecurityMode.FormAuth)
    static class OAuth2ProviderProperties {
        final Map<String, OAuth2Provider> registration = new HashMap<>()
    }

    @Component
    @Configuration
    @Conditional(NoClientsConfiguredCondition)
    /*
      EmptyOauth2ClientRegistrationRepository will only be created if there are no OAuth2 clients configured (i.e.
      when there are no security.oauth2.client.registration.XXX properties configured)
     */
    static class EmptyOauth2ClientRegistrationRepository implements ClientRegistrationRepository, Iterable<ClientRegistration> {

        @Override
        Iterator<ClientRegistration> iterator() {
            return Collections.emptyIterator()
        }

        @Override
        ClientRegistration findByRegistrationId(String registrationId) {
            return null
        }
    }
}

class NoClientsConfiguredCondition extends SpringBootCondition {

    private static final String PREFIX = "spring.security.oauth2.client.registration"

    @Override
    ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
        Map<String, Object> properties = Binder.get(context.environment)
                .bind(PREFIX, Bindable.mapOf(String, Object))
                .orElse(Collections.emptyMap())

        if (properties.isEmpty()) {
            return ConditionOutcome.match("No OAuth2 client registrations configured. Creating placeholder repository.")
        }
        return ConditionOutcome.noMatch("OAuth2 client registrations were detected.")
    }
}
