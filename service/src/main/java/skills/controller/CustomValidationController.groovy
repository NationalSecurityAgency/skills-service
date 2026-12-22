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
package skills.controller

import groovy.util.logging.Slf4j
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.security.access.AccessDeniedException
import org.springframework.web.bind.annotation.*
import skills.auth.UserInfo
import skills.auth.UserInfoService
import skills.auth.userCommunity.UserCommunityAuthorizationManager
import skills.controller.exceptions.SkillsValidator
import skills.controller.result.model.ModifiedDescription
import skills.controller.result.model.ValidationResult
import skills.dbupgrade.DBUpgradeSafe
import skills.profile.EnableCallStackProf
import skills.services.CustomValidationResult
import skills.services.CustomValidator
import skills.storage.repos.QuizToSkillDefRepo
import skills.utils.InputSanitizer

@RestController
@RequestMapping("/api")
@Slf4j
@EnableCallStackProf
class CustomValidationController {

    @Autowired
    CustomValidator customValidator

    @Autowired
    UserInfoService userInfoService

    @Autowired
    UserCommunityAuthorizationManager userCommunityAuthorizationManager

    @Autowired
    QuizToSkillDefRepo quizToSkillDefRepo

    @DBUpgradeSafe
    @RequestMapping(value = "/validation/description", method = RequestMethod.POST, produces = "application/json")
    @ResponseBody
    ValidationResult validateDescription(@RequestBody Map<String,String> body){
        authorizeUnscopedValidation(body)
        return validateDescriptionBody(body)
    }

    private ValidationResult validateDescriptionBody(Map<String, String> body) {
        String dMsg = "validateDescription: projId=[{}], quizId=[{}], Description:\n-----------------\n{}\n-----------------"
        log.debug(dMsg, body.projectId, body.quizId, body.value)

        CustomValidator.ValidateDescReq validateDescReq = new CustomValidator.ValidateDescReq(description:body.value,
                projectId: body.projectId,
                quizId: body.quizId,
                globalBadgeId: body.globalBadgeId,
                utilizeUserCommunityParagraphPatternByDefault: shouldUseProtectedCommunityValidator(body)
        )
        CustomValidationResult vr = customValidator.validateDescription(validateDescReq)
        ValidationResult validationResult = new ValidationResult(vr.valid, vr.msg, vr.validationFailedDetails)
        return validationResult
    }


    @DBUpgradeSafe
    @RequestMapping(value = "/validation/addPrefixToInvalidParagraphs", method = RequestMethod.POST, produces = "application/json")
    @ResponseBody
    ModifiedDescription addPrefixToInvalidParagraphs(@RequestBody Map<String,String> body){
        authorizeUnscopedValidation(body)
        return addPrefixToDescriptionBody(body)
    }

    private ModifiedDescription addPrefixToDescriptionBody(Map<String, String> body) {
        return customValidator.addPrefixToInvalidParagraphs(body.value, body.prefix, body.projectId, shouldUseProtectedCommunityValidator(body), body.quizId, body.globalBadgeId)
    }

    private void authorizeUnscopedValidation(Map<String, String> body) {
        UserInfo caller = userInfoService.currentUser
        if (caller?.proxied) {
            if (!caller.canUseLinkedQuizzes() || !body.quizId?.trim() || body.projectId || body.globalBadgeId || shouldUseProtectedCommunityValidator(body)) {
                throw new AccessDeniedException('Learner tokens may only use this endpoint for quiz validation')
            }
            if (!quizToSkillDefRepo.isQuizLinkedToEnabledSkillInProject(body.quizId, caller.proxyingSystemId)) {
                throw new AccessDeniedException('The quiz is not linked to the project that issued the learner token')
            }
            userCommunityAuthorizationManager.authorizeUserForResources(caller.username, null, body.quizId)
        }
    }

    @RequestMapping(value = "/projects/{projectId}/validation/description", method = RequestMethod.POST, produces = "application/json")
    ValidationResult validateProjectDescription(@PathVariable String projectId, @RequestBody Map<String, String> body) {
        return validateDescriptionBody(projectValidationBody(projectId, body))
    }

    @RequestMapping(value = "/projects/{projectId}/validation/addPrefixToInvalidParagraphs", method = RequestMethod.POST, produces = "application/json")
    ModifiedDescription addPrefixToInvalidProjectParagraphs(@PathVariable String projectId, @RequestBody Map<String, String> body) {
        SkillsValidator.isNotBlank(body.prefix, 'prefix', projectId)
        return addPrefixToDescriptionBody(projectValidationBody(projectId, body))
    }

    private static Map<String, String> projectValidationBody(String projectId, Map<String, String> body) {
        SkillsValidator.isTrue(!body.projectId || body.projectId == projectId,
                'Project ID in the request must match the URL', projectId)
        SkillsValidator.isTrue(!body.quizId && !body.globalBadgeId,
                'Project validation does not support quiz or global badge context', projectId)
        SkillsValidator.isTrue(!Boolean.valueOf(body.useProtectedCommunityValidator),
                'Project validation uses the project community configuration', projectId)
        // Resolve validation rules from the authorized path, not caller-selected context.
        return [value: body.value, prefix: body.prefix, projectId: projectId]
    }

    private static Boolean shouldUseProtectedCommunityValidator(Map<String,String> body) {
        Boolean useProtectedCommunityValidator = body.useProtectedCommunityValidator ? Boolean.valueOf(body.useProtectedCommunityValidator) : false
        return useProtectedCommunityValidator
    }

    @DBUpgradeSafe
    @RequestMapping(value = "/validation/name", method = RequestMethod.POST, produces = "application/json")
    @ResponseBody
    ValidationResult validateName(@RequestBody Map<String,String> body){
        CustomValidationResult vr = customValidator.validateName(body.value)
        ValidationResult validationResult = new ValidationResult(vr.valid, vr.msg)
        return validationResult
    }

    @DBUpgradeSafe
    @RequestMapping(value="/validation/url", method = RequestMethod.POST, produces = "application/json")
    @ResponseBody
    ValidationResult validateUrl(@RequestBody Map<String, String> body) {
        ValidationResult validationResult = new ValidationResult()
        try {
            InputSanitizer.sanitizeUrl(body.value)
            validationResult.valid = true
        } catch (Exception e) {
            validationResult.msg = e.getMessage();
            validationResult.valid = false
        }

        return validationResult
    }

}
