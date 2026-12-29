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
package skills.services

import groovy.util.logging.Slf4j
import org.apache.commons.lang3.StringUtils
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Conditional
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import skills.UIConfigProperties
import skills.auth.SecurityMode
import skills.controller.exceptions.SkillException
import skills.controller.result.model.SettingsResult
import skills.notify.EmailNotifier
import skills.notify.Notifier
import skills.services.settings.Settings
import skills.services.settings.SettingsService
import skills.storage.model.Notification
import skills.storage.model.UserAttrs
import skills.storage.model.auth.User
import skills.storage.model.auth.UserToken
import skills.storage.repos.PasswordResetTokenRepo
import skills.storage.repos.UserAttrsRepo
import skills.utils.Expiration
import skills.utils.ExpirationUtils

@Slf4j
@Component
@Conditional(SecurityMode.FormAuth)
class PasswordManagementService {

    public static final String DEFAULT_TOKEN_EXPIRATION = "PT2H"

    public static final String RESET_PW_TOKEN_TYPE = 'reset-password'

    @Autowired
    PasswordResetTokenRepo tokenRepo

    @Autowired
    UserAttrsService attrsService

    @Autowired
    UserAttrsRepo userAttrsRepo

    @Autowired
    FeatureService featureService

    @Autowired
    SettingsService settingsService

    @Autowired
    EmailNotifier notifier

    @Autowired
    UIConfigProperties uiConfigProperties

    @Transactional(readOnly = true)
    UserToken loadToken(String token) {
        return tokenRepo.findByToken(token)
    }

    @Transactional()
    void createResetPasswordTokenAndNotifyUser(User user) {
        attrsService.lockUser(user.userId)
        UserAttrs attrs = userAttrsRepo.findUserAttrsByUserTableRefId(user.id)
        UserToken token = tokenRepo.findByUserIdAndType(user.userId, RESET_PW_TOKEN_TYPE)
        Expiration expiration = getTokenExpiration()
        if (!token) {
            token = new UserToken(user: user, type: RESET_PW_TOKEN_TYPE)
        }

        token.setToken(UUID.randomUUID().toString())
        token.setExpires(expiration.expiresOn)
        tokenRepo.save(token)

        if (StringUtils.isEmpty(attrs?.email)) {
            throw new SkillException("User [${user.userId}] has no email configured, unable to create reset token")
        }
        sendTokenNotification(attrs.email, "${attrs.firstName} ${attrs.lastName}", Notification.Type.PasswordReset.toString(),
                token.token, expiration.validFor)
    }

    Expiration getTokenExpiration() {
        SettingsResult setting = settingsService.getGlobalSetting(Settings.GLOBAL_RESET_TOKEN_EXPIRATION.settingName)
        return ExpirationUtils.getExpiration(setting ? setting.value : DEFAULT_TOKEN_EXPIRATION)
    }

    void sendTokenNotification(String email, String name, String notificationType, String token, String validFor) {
        String publicUrl = featureService.getPublicUrl()
        if (!publicUrl) {
            throw new SkillException("No public URL is configured for the system, unable to send [${notificationType}] email")
        }

        Notifier.NotificationRequest request = new Notifier.NotificationRequest(
                userIds: [email],
                userIdsAreEmailAddresses: true,
                type: notificationType,
                keyValParams: [
                    recipientName            : name,
                    email                    : email,
                    senderName               : "The team",
                     validTime                : validFor,
                    publicUrl                : publicUrl,
                     token                    : token,
                    communityHeaderDescriptor: uiConfigProperties.ui.defaultCommunityDescriptor
                ],
        )
        notifier.sendNotification(request)
    }

    @Transactional(readOnly = true)
    boolean isTokenForUserId(String token, String userId) {
        tokenRepo.findByTokenAndUserId(token, userId) != null
    }

    @Transactional
    void deleteToken(String token) {
        tokenRepo.deleteByToken(token)
    }

    @Transactional
    void deleteTokensForUser(Integer userId, String tokenType) {
        tokenRepo.deleteByUserIdAndType(userId, tokenType)
    }

    @Transactional
    void deleteTokensOlderThan(Date date) {
        tokenRepo.deleteByExpiresBefore(date)
    }
}
