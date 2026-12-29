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

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Conditional
import org.springframework.web.bind.annotation.*
import skills.auth.SecurityMode
import skills.controller.result.model.RequestResult
import skills.services.VerifiedFormSignupService

@Conditional(SecurityMode.FormAuth)
@RestController()
@RequestMapping("/")
class EmailVerificationController {

    @Autowired
    VerifiedFormSignupService verifiedFormSignupService

    // used to send a secondary email after the initial account creation email verification was sent
    @PostMapping("resendEmailVerification/{userId}")
    RequestResult resendEmailVerification(@PathVariable("userId") String userId) {
        verifiedFormSignupService.sendSignupLink(userId)
        return RequestResult.success()
    }

    @PostMapping("verifyEmail")
    RequestResult verifyEmail(@RequestBody EmailVerification emailVerification) {
        verifiedFormSignupService.completeSignup(emailVerification)
        return RequestResult.success()
    }
}
