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
package skills.services

import org.apache.commons.lang3.StringUtils
import org.apache.commons.lang3.time.DurationFormatUtils
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Conditional
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import skills.PublicProps
import skills.auth.SecurityMode
import skills.auth.UserAuthService
import skills.auth.UserInfo
import skills.auth.form.EmailVerification
import skills.auth.form.oauth2.OAuth2UserConverterService
import skills.controller.PublicPropsBasedValidator
import skills.controller.exceptions.ErrorCode
import skills.controller.exceptions.SkillException
import skills.controller.exceptions.SkillsValidator
import skills.storage.model.Notification
import skills.storage.model.UserAttrs
import skills.storage.model.auth.PendingFormSignup
import skills.storage.model.auth.User
import skills.storage.repos.PendingFormSignupRepo
import skills.storage.repos.UserAttrsRepo
import skills.storage.repos.UserRepo
import skills.utils.Expiration
import skills.utils.InputSanitizer
import skills.utils.PatternsUtil

import java.time.Duration

import static skills.auth.AuthUtils.normalizeLocalUserId

@Component
@Conditional(SecurityMode.FormAuth)
class VerifiedFormSignupService {
    private static final Duration RESEND_INTERVAL = Duration.ofMinutes(1)

    @Autowired
    PendingFormSignupRepo pendingSignupRepo

    @Autowired
    UserRepo userRepo

    @Autowired
    UserAttrsRepo userAttrsRepo

    @Autowired
    UserAttrsService userAttrsService

    @Autowired
    UserAuthService userAuthService

    @Autowired
    FeatureService featureService

    @Autowired
    OAuth2UserConverterService oauth2UserConverterService

    @Autowired
    PasswordManagementService passwordManagementService

    @Autowired
    PasswordEncoder passwordEncoder

    @Autowired
    PublicPropsBasedValidator propsBasedValidator

    @Autowired
    UserInfoValidator userInfoValidator

    @Value('${skills.authorization.verifyEmailAddresses:false}')
    boolean verifyEmailAddresses

    @Value('${skills.authorization.oAuthOnly:false}')
    boolean oAuthOnly

    static boolean isSignupEmail(String email) {
        return email != null && email.length() <= 254 && PatternsUtil.isValidEmail(email)
    }

    @Transactional
    void sendSignupLink(String address) {
        if (!verifyEmailAddresses || oAuthOnly || !isSignupEmail(address)) {
            return
        }
        SkillsValidator.isTrue(featureService.isEmailVerificationFeatureEnabled(), 'Email verification is unavailable')
        String email = normalizeLocalUserId(address)
        User existing = userRepo.findByUserId(email)
        UserAttrs attrs = existing ? userAttrsRepo.findUserAttrsByUserTableRefId(existing.id) : null
        if (oauth2UserConverterService.hasReservedUserIdSuffix(email) || !canCompleteSignup(email, existing, attrs)) {
            return
        }

        Date now = new Date()
        Expiration expiration = passwordManagementService.getTokenExpiration()
        String newToken = UUID.randomUUID().toString()
        String recipient = existing ? attrs.email : address
        if (!pendingSignupRepo.reserveNotification(email, recipient, newToken, expiration.expiresOn, now,
                new Date(now.time - RESEND_INTERVAL.toMillis()), existing != null)) {
            return
        }
        PendingFormSignup signup = pendingSignupRepo.findById(email).orElseThrow()
        String validFor = signup.token == newToken ? expiration.validFor :
                DurationFormatUtils.formatDurationWords(signup.expires.time - now.time, true, true)
        passwordManagementService.sendTokenNotification(signup.recipient, null, Notification.Type.VerifyEmail.toString(), signup.token, validFor)
    }

    @Transactional
    void completeSignup(EmailVerification request) {
        SkillsValidator.isNotBlank(request.token, 'Email verification token')
        if (!verifyEmailAddresses || oAuthOnly || request.token.length() != 36) {
            throw invalidLink()
        }
        PendingFormSignup signup = pendingSignupRepo.findByToken(request.token)
        if (!signup || (request.email != null && signup.email != normalizeLocalUserId(request.email))) {
            throw invalidLink()
        }
        if (!signup.expires.after(new Date())) {
            throw new SkillException('Your email verification code has expired.', ErrorCode.UserTokenExpired)
        }

        String email = signup.email
        userAttrsService.lockUser(email)
        User existing = userRepo.findByUserId(email)
        UserAttrs attrs = existing ? userAttrsRepo.findUserAttrsByUserTableRefId(existing.id) : null
        String recipient = signup.recipient
        if (oauth2UserConverterService.hasReservedUserIdSuffix(email) || !canCompleteSignup(email, existing, attrs) ||
                (existing && attrs.email != recipient)) {
            throw invalidLink()
        }

        String firstName = request.firstName?.trim()
        String lastName = request.lastName?.trim()
        SkillsValidator.isNotBlank(firstName, 'First name')
        SkillsValidator.isNotBlank(lastName, 'Last name')
        propsBasedValidator.validateMinStrLength(PublicProps.UiProp.minPasswordLength, 'password', request.password)
        propsBasedValidator.validateMaxStrLength(PublicProps.UiProp.maxPasswordLength, 'password', request.password)
        UserInfo userInfo = new UserInfo(username: email, email: recipient, emailVerified: true,
                firstName: firstName, lastName: lastName,
                nickname: "${firstName} ${lastName}", password: passwordEncoder.encode(request.password))

        if (existing) {
            // Replace only signup data; keep the legacy account's roles, tags, and progress.
            userInfoValidator.validate(userInfo)
            existing.password = userInfo.password
            attrs.emailVerified = Boolean.TRUE.toString()
            attrs.firstName = InputSanitizer.sanitizeNoSafeList(firstName)
            attrs.lastName = InputSanitizer.sanitizeNoSafeList(lastName)
            attrs.nickname = InputSanitizer.sanitizeNoSafeList(userInfo.nickname)
            passwordManagementService.deleteTokensForUser(existing.id, PasswordManagementService.RESET_PW_TOKEN_TYPE)
        } else {
            userAuthService.createUser(userInfo)
        }
        pendingSignupRepo.delete(signup)
    }

    private boolean canCompleteSignup(String email, User existing, UserAttrs attrs) {
        if (!existing) {
            return !userRepo.existsByUserIdIgnoreCase(email)
        }
        return !existing.oauthIdentity && StringUtils.isNotBlank(existing.password) && attrs &&
                !Boolean.parseBoolean(attrs.emailVerified) && isSignupEmail(attrs.email) &&
                normalizeLocalUserId(attrs.email) == email
    }

    private static SkillException invalidLink() {
        return new SkillException('The supplied email verification token does not exist or is not for the specified user.',
                ErrorCode.InvalidEmailVerificationToken)
    }
}
