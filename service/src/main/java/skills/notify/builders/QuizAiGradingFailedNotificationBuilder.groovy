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
package skills.notify.builders

import groovy.json.JsonSlurper
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component
import org.thymeleaf.context.Context
import org.thymeleaf.spring6.SpringTemplateEngine
import skills.UIConfigProperties
import skills.storage.model.Notification

@Component
class QuizAiGradingFailedNotificationBuilder implements NotificationEmailBuilder {

    JsonSlurper jsonSlurper = new JsonSlurper()

    @Autowired
    UIConfigProperties uiConfigProperties

    @Autowired
    SpringTemplateEngine thymeleafTemplateEngine;

    @Override
    String getId() {
        return Notification.Type.TextInputAiGradingFailed.toString()
    }

    @Override
    Res build(Notification notification, Formatting formatting) {
        def parsed = jsonSlurper.parseText(notification.encodedParams)
        String aiLabel = uiConfigProperties.aiLabel
        Context context = buildThymeleafContext(parsed, formatting, aiLabel)
        String htmlBody = thymeleafTemplateEngine.process("quiz_ai_grading_failed.html", context)
        String plainText = buildPlainText(parsed, formatting, aiLabel)
        return new Res(
                subject: "SkillTree Quiz ${aiLabel} Grading Failed!",
                html: htmlBody,
                plainText: plainText,
                replyToEmail: parsed.replyTo,
        )
    }
    private static Context buildThymeleafContext(Object parsed, Formatting formatting, String aiLabel) {
        Context templateContext = new Context()
        templateContext.setVariable("aiLabel", aiLabel)
        templateContext.setVariable("userRequesting", parsed.userRequesting)
        templateContext.setVariable("quizId", parsed.quizId)
        templateContext.setVariable("quizName", parsed.quizName)
        templateContext.setVariable("gradingUrl", parsed.gradingUrl)
        templateContext.setVariable("publicUrl", parsed.publicUrl)
        templateContext.setVariable("htmlHeader", formatting.htmlHeader)
        templateContext.setVariable("htmlFooter", formatting.htmlFooter)

        return templateContext
    }

    private static String buildPlainText(Object parsed, Formatting formatting, String aiLabel) {
        String pt = "SkillTree Quiz ${aiLabel} Grading Failed!\n\n" +
                "The automated ${aiLabel} grading system for the [${parsed.quizName}] quiz encountered an error and could not complete the evaluation. This quiz now requires manual grading intervention. As a quiz administrator, please review the submitted responses and determine whether the user should pass or fail this quiz attempt.\n\n" +
                "Grading URL: ${parsed.gradingUrl}" +
                "\n\n" +
                "\nAlways yours," +
                "\nSkillTree Bot"

        if (formatting.plaintextHeader) {
            pt = "${formatting.plaintextHeader}\n${pt}"
        }
        if (formatting.plaintextFooter) {
            pt = "${pt}\n${formatting.plaintextFooter}"
        }

        return pt
    }

}
