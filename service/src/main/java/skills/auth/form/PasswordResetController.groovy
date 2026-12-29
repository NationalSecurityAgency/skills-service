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

import groovy.util.logging.Slf4j
import org.apache.commons.lang3.StringUtils
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Conditional
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.bind.annotation.RestController
import skills.PublicProps
import skills.auth.SecurityMode
import skills.auth.UserAuthService
import skills.auth.UserInfo
import skills.controller.PublicPropsBasedValidator
import skills.controller.exceptions.SkillException
import skills.controller.result.model.RequestResult
import skills.services.PasswordManagementService
import skills.services.UserAttrsService
import skills.storage.model.auth.User
import skills.storage.model.auth.UserToken
import skills.storage.repos.UserAttrsRepo

@Conditional(SecurityMode.FormAuth)
@Slf4j
@RestController()
@RequestMapping("/")
class PasswordResetController {

    @Autowired
    PasswordManagementService resetService

    @Autowired
    UserAuthService userAuthService

    @Autowired
    PublicPropsBasedValidator propsBasedValidator

    @Autowired
    PasswordEncoder passwordEncoder

    @Autowired
    UserAttrsRepo userAttrsRepo

    @Autowired
    UserAttrsService userAttrsService

    @Value('${skills.authorization.verifyEmailAddresses:false}')
    boolean verifyEmailAddresses

    @PostMapping("resetPassword")
    RequestResult requestPasswordReset(@RequestPart("userId") String userId) {
        log.info("requesting password reset for [${userId}]")
        User user = userAuthService.getUserRepository().findByUserId(userId)
        if (canResetPassword(user)) {
            resetService.createResetPasswordTokenAndNotifyUser(user)
        }
        return RequestResult.success()
    }

    @PostMapping("performPasswordReset")
    @Transactional
    RequestResult resetPassword(@RequestBody PasswordReset reset) {
        UserToken token = resetService.loadToken(reset.resetToken)
        if (verifyEmailAddresses && token?.user?.userId == reset.userId && token?.type == PasswordManagementService.RESET_PW_TOKEN_TYPE) {
            // A legacy signup can remove its old reset tokens while choosing its initial verified password.
            userAttrsService.lockUser(token.user.userId)
            token = resetService.loadToken(reset.resetToken)
        }
        if (!token || !canResetPassword(token.user) || token.user.userId != reset.userId) {
            throw new SkillException("Supplied reset token is not for the specified user")
        }

        if (token.type != PasswordManagementService.RESET_PW_TOKEN_TYPE) {
            throw new SkillException("Supplied reset token has invalid token type [${token.type}]")
        }

        if (!token.isValid()) {
            throw new SkillException("Reset token has expired")
        }

        log.info("reseting password for user [${reset.userId}]")
        propsBasedValidator.validateMinStrLength(PublicProps.UiProp.minPasswordLength, "new_password", reset.password)
        propsBasedValidator.validateMaxStrLength(PublicProps.UiProp.maxPasswordLength, "new_password", reset.password)

        UserInfo userInfo = userAuthService.loadByUserId(token.user.userId)
        userInfo.password = passwordEncoder.encode(reset.password)
        // Resetting an account's password does not authenticate the requester as that account.
        userAuthService.createOrUpdateUser(userInfo, false)
        resetService.deleteToken(token.token)

        return RequestResult.success()
    }

    private boolean canResetPassword(User user) {
        return user != null && !user.oidcIdentity && StringUtils.isNotBlank(user.password) &&
                (!verifyEmailAddresses || Boolean.parseBoolean(userAttrsRepo.findUserAttrsByUserTableRefId(user.id)?.emailVerified))
    }
}
