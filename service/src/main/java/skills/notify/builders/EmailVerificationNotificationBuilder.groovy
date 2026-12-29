/**
 * Copyright 2021 SkillTree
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
import skills.storage.model.Notification

@Component
class EmailVerificationNotificationBuilder implements NotificationEmailBuilder {

    private static final String VERIFY_EMAIL_TEMPLATE = "verify_email.html"

    JsonSlurper jsonSlurper = new JsonSlurper()

    @Autowired
    SpringTemplateEngine thymeleafTemplateEngine;

    @Override
    String getId() {
        Notification.Type.VerifyEmail.toString()
    }

    @Override
    Res build(Notification notification, Formatting formatParams) {
        def parsed = jsonSlurper.parseText(notification.encodedParams)
        String verificationUrl = "${parsed.publicUrl}verify-email#${parsed.token}"
        Context context = buildThymeleafContext(parsed, formatParams, verificationUrl)
        try {
            String htmlBody = thymeleafTemplateEngine.process(VERIFY_EMAIL_TEMPLATE, context)
            String plainText = buildPlainText(parsed, formatParams, verificationUrl)
            return new Res(
                    subject: "Please verify your email address",
                    html: htmlBody,
                    plainText: plainText,
                    userIdsAreEmailAdresses: true,
            )
        } catch(Exception e) {
            e.printStackTrace()
            throw e
        }
    }

    private Context buildThymeleafContext(Object parsed, Formatting formatting, String verificationUrl) {
        Context templateContext = new Context()
        templateContext.setVariable("verificationUrl", verificationUrl)
        templateContext.setVariable("validTime", parsed.validTime)
        templateContext.setVariable("senderName", parsed.senderName)
        templateContext.setVariable("htmlHeader", formatting.htmlHeader)
        templateContext.setVariable("htmlFooter", formatting.htmlFooter)

        return templateContext
    }

    private String buildPlainText(Object parsed, Formatting formatting, String verificationUrl) {

        String pt = "Hi,\n" +
                "\n" +
                "\nUse the link below to confirm your email address and choose a password for your SkillTree account. The link will be valid for ${parsed.validTime}.\n" +
                "\n${verificationUrl}" +
                "\n\n" +
                "\nRegards," +
                "\n${parsed.senderName} at SkillTree"

        if (formatting.plaintextHeader) {
            pt = "${formatting.plaintextHeader}\n${pt}"
        }
        if (formatting.plaintextFooter) {
            pt = "${pt}\n${formatting.plaintextFooter}"
        }

        return pt

    }
}
