/**
 * Copyright 2022 SkillTree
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
package skills.intTests.inviteOnly

import com.google.common.collect.Sets
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpStatus
import skills.intTests.utils.EmailUtils
import skills.intTests.utils.SkillsClientException
import skills.intTests.utils.SkillsFactory
import skills.intTests.utils.SkillsService
import skills.services.settings.Settings
import skills.storage.repos.UserRoleRepo
import skills.utils.WaitFor
import spock.lang.IgnoreRest

class InviteGenerationSpec extends InviteOnlyBaseSpec {

    @Autowired
    UserRoleRepo userRoleRepo

    def "Can generate more than one invite at once"() {
        def proj = SkillsFactory.createProject(99)
        def subj = SkillsFactory.createSubject(99)
        def skill = SkillsFactory.createSkill(99, 1)
        skill.pointIncrement = 200

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkill(skill)
        skillsService.changeSetting(proj.projectId, "invite_only", [projectId: proj.projectId, setting: "invite_only", value: "true"])

        when:
        skillsService.inviteUsersToProject(proj.projectId, [validityDuration: "PT5M", recipients: ["someemail@email.foo", "numbertwo@email.bar", "numberone@email.baz"]])
        WaitFor.wait { greenMail.getReceivedMessages().length > 2 }

        Set<String> inviteCodes = Sets.newHashSet()

        then:
        greenMail.getReceivedMessages().find { it.getAllRecipients()[0].toString() == "someemail@email.foo" }
        greenMail.getReceivedMessages().find { it.getAllRecipients()[0].toString() == "numbertwo@email.bar" }
        greenMail.getReceivedMessages().find{ it.getAllRecipients()[0].toString() == "numberone@email.baz"}
        EmailUtils.getEmail(greenMail).each {
            String inviteCode = extractInviteFromEmail(it.html)
            assert !inviteCodes.contains(inviteCode), "non-unique invite code was generated"
            inviteCodes.add(inviteCode)
        }
    }

    def "Invalid recipient addresses are rejected, valid recipients are sent"() {
        def proj = SkillsFactory.createProject(99)
        def subj = SkillsFactory.createSubject(99)
        def skill = SkillsFactory.createSkill(99, 1)
        skill.pointIncrement = 200

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkill(skill)
        skillsService.changeSetting(proj.projectId, "invite_only", [projectId: proj.projectId, setting: "invite_only", value: "true"])

        when:

        def result = skillsService.inviteUsersToProject(proj.projectId, [validityDuration: "PT5M", recipients: ["someemail@email.foo", "numbertwo", "@email.baz"]])
        WaitFor.wait { greenMail.getReceivedMessages().length > 0 }

        def emails = EmailUtils.getEmails(greenMail)

        then:
        emails.size() == 1
        emails[0].recipients[0].toString() == "someemail@email.foo"
        result.projectId == proj.projectId
        result.successful.size() == 1
        result.successful[0] == "someemail@email.foo"
        result.unsuccessful.size() == 2
        result.unsuccessful.sort() == ["numbertwo", "@email.baz"].sort()
        result.unsuccessfulErrors.sort() == ["numbertwo is not a valid email", "@email.baz is not a valid email"].sort()
    }

    def "invite expiration is configurable"() {
        def proj = SkillsFactory.createProject(99)
        def subj = SkillsFactory.createSubject(99)
        def skill = SkillsFactory.createSkill(99, 1)
        skill.pointIncrement = 200

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkill(skill)
        skillsService.changeSetting(proj.projectId, "invite_only", [projectId: proj.projectId, setting: "invite_only", value: "true"])

        when:

        def user = getRandomUsers(1, true)[0]
        def userService = createService(user)

        skillsService.inviteUsersToProject(proj.projectId, [validityDuration: "PT1S", recipients: ["someemail@email.foo"]])
        WaitFor.wait { greenMail.getReceivedMessages().length > 0 }

        def email = EmailUtils.getEmail(greenMail, 0)
        String expiredCode = extractInviteFromEmail(email.html)
        Thread.currentThread().sleep(1200)
        userService.joinProject(proj.projectId, expiredCode)

        then:
        def err = thrown(SkillsClientException)
        err.httpStatus == HttpStatus.BAD_REQUEST
        err.getMessage().contains("Invitation Code has expired")
        err.getMessage().contains("errorCode:ExpiredInvitationCode")
    }

    def "invite can only be used once"() {
        def proj = SkillsFactory.createProject(99)
        def subj = SkillsFactory.createSubject(99)
        def skill = SkillsFactory.createSkill(99, 1)
        skill.pointIncrement = 200

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkill(skill)
        skillsService.changeSetting(proj.projectId, "invite_only", [projectId: proj.projectId, setting: "invite_only", value: "true"])

        def users = getRandomUsers(2, true)
        def userService = createService(users[0])

        skillsService.inviteUsersToProject(proj.projectId, [validityDuration: "PT5M", recipients: ["someemail@email.foo"]])
        WaitFor.wait { greenMail.getReceivedMessages().length > 0 }

        def email = EmailUtils.getEmail(greenMail, 0)
        String inviteCode = extractInviteFromEmail(email.html)
        userService.joinProject(proj.projectId, inviteCode)

        when:
        def user2Service = createService(users[1])
        user2Service.joinProject(proj.projectId, inviteCode)

        then:
        def err = thrown(SkillsClientException)
        err.message.contains("explanation:Invitation Code does not exist for Project")
        err.message.contains("errorCode:InvalidInvitationCode")
    }

    def "can invite a user again after revocation"() {
        def proj = SkillsFactory.createProject(99)
        def subj = SkillsFactory.createSubject(99)
        def skill = SkillsFactory.createSkill(99, 1)
        skill.pointIncrement = 200

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkill(skill)
        skillsService.changeSetting(proj.projectId, "invite_only", [projectId: proj.projectId, setting: "invite_only", value: "true"])

        String userId = getRandomUsers(1, true).first()
        String userEmail = EmailUtils.generateEmaillAddressFor(userId)
        SkillsService createAcctService = createService(userId)

        skillsService.inviteUsersToProject(proj.projectId, [validityDuration: "PT5M", recipients: [userEmail]])
        WaitFor.wait { greenMail.getReceivedMessages().length > 0 }

        def email = EmailUtils.getEmail(greenMail, 0)
        String inviteCode = extractInviteFromEmail(email.html)
        createAcctService.joinProject(proj.projectId, inviteCode)

        skillsService.revokeInviteOnlyProjectAccess(proj.projectId, userId)

        when:
        def result = skillsService.inviteUsersToProject(proj.projectId, [validityDuration: "PT5M", recipients: [userEmail]])

        then:
        result
        result.projectId == proj.projectId
        result.successful.size() == 1
        result.successful[0] == userEmail
    }

    def "invitation email includes full HTML and plain text content with the default signature"() {
        Map project = SkillsFactory.createProject(1)
        project.name = "InvitationProject"
        skillsService.createProject(project)
        skillsService.configuredProjectAsInviteOnly(project.projectId)

        String userId = getRandomUsers(1)[0]
        String userEmail = EmailUtils.generateEmaillAddressFor(userId)

        when:
        skillsService.inviteUsersToProject(project.projectId, [validityDuration: "PT5M", recipients: [userEmail]])
        WaitFor.wait { greenMail.getReceivedMessages().length > 0 }

        List<EmailUtils.EmailRes> messages = EmailUtils.getEmails(greenMail)

        then:
        messages.size() == 1
        EmailUtils.EmailRes message = messages[0]
        String inviteCode = extractInviteFromEmail(message.html)
        String inviteUrl = "http://localhost:${localPort}/join-project/TestProject1/${inviteCode}?pn=InvitationProject"
        message.recipients == [userEmail]
        message.subj == "SkillTree Project Invitation"
        message.html.replaceAll('\r\n', '\n') == '''<!--
Copyright 2020 SkillTree

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    https://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
-->
<!DOCTYPE html>
<html
        xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
        xsi:schemaLocation="http://www.thymeleaf.org http://www.thymeleaf.org">
<head>
    <meta http-equiv="Content-Type" content="text/html; charset=UTF-8" />
</head>
<body>

<p>You have been invited to join the InvitationProject project. Please use the link below to accept the invitation. The link will be valid for 5 minutes.</p>
<p><a href="''' + inviteUrl + '''">Join InvitationProject</a></p>
<p>
    Always yours, <br/> -SkillTree Bot
</p>


</body>
</html>'''.replaceAll('\r\n', '\n')

        message.plainText.replaceAll('\r\n', '\n') == "\n" +
                "You have been invited to join the InvitationProject project. Please use the link below to accept the invitation. The link will be valid for 5 minutes.\n" +
                "\n" +
                "${inviteUrl}\n" +
                "\n" +
                "Always yours,\n" +
                "SkillTree Bot"
    }

    def "invitation emails use each project's saved signature in HTML and plain text - [#lineEnding]"() {
        List<String> users = getRandomUsers(2)
        List<String> recipients = users.collect { String userId -> EmailUtils.generateEmaillAddressFor(userId) }
        List<String> signatures = ["Best regards,${lineEnding}${lineEnding}Training & Support <team>${lineEnding}".toString(), 'Thank you, Project Two Team']
        String settingName = Settings.PROJECT_INVITATION_SIGNATURE.settingName
        List<Map> projects = [SkillsFactory.createProject(1), SkillsFactory.createProject(2)]
        projects.eachWithIndex { Map project, int index ->
            skillsService.createProject(project)
            skillsService.configuredProjectAsInviteOnly(project.projectId)
            skillsService.changeSetting(project.projectId, settingName,
                    [projectId: project.projectId, setting: settingName, value: signatures[index]])
        }

        when:
        projects.eachWithIndex { Map project, int index ->
            skillsService.inviteUsersToProject(project.projectId, [validityDuration: 'PT5M', recipients: [recipients[index]]])
        }
        WaitFor.wait { greenMail.getReceivedMessages().length == 2 }
        List<EmailUtils.EmailRes> messages = EmailUtils.getEmails(greenMail)

        then:
        projects.eachWithIndex { Map project, int index ->
            assert skillsService.getProjectSettings(project.projectId).find { it.setting == settingName }.value == signatures[index]
            EmailUtils.EmailRes message = messages.find { EmailUtils.EmailRes email -> email.recipients == [recipients[index]] }
            assert message != null
            assert message.plainText.replaceAll('\r\n?', '\n').contains(signatures[index].replaceAll('\r\n?', '\n').stripTrailing())
            assert !message.plainText.contains('SkillTree Bot')
            assert !message.html.contains('SkillTree Bot')
            assert !message.plainText.contains(signatures[1 - index])
        }
        EmailUtils.EmailRes firstMessage = messages.find { EmailUtils.EmailRes email -> email.recipients == [recipients[0]] }
        firstMessage.html.contains('<p>Best regards,<br/><br/>Training &amp; Support &lt;team&gt;<br/></p>')
        !firstMessage.html.contains('<team>')
        EmailUtils.EmailRes secondMessage = messages.find { EmailUtils.EmailRes email -> email.recipients == [recipients[1]] }
        secondMessage.html.contains('<p>Thank you, Project Two Team</p>')

        where:
        lineEnding << ['\n', '\r\n', '\r']
    }

    def "clearing a project's invitation signature restores the default - [#clearedValue]"() {
        Map project = SkillsFactory.createProject(1)
        skillsService.createProject(project)
        skillsService.configuredProjectAsInviteOnly(project.projectId)
        String settingName = Settings.PROJECT_INVITATION_SIGNATURE.settingName
        skillsService.changeSetting(project.projectId, settingName,
                [projectId: project.projectId, setting: settingName, value: 'Custom Training Team'])
        String userEmail = EmailUtils.generateEmaillAddressFor(getRandomUsers(1)[0])

        when:
        skillsService.changeSetting(project.projectId, settingName,
                [projectId: project.projectId, setting: settingName, value: clearedValue])
        skillsService.inviteUsersToProject(project.projectId, [validityDuration: 'PT5M', recipients: [userEmail]])
        WaitFor.wait { greenMail.getReceivedMessages().length == 1 }
        EmailUtils.EmailRes message = EmailUtils.getEmail(greenMail)

        then:
        !skillsService.getProjectSettings(project.projectId).find { it.setting == settingName }
        message.html.contains('Always yours, <br/> -SkillTree Bot')
        message.plainText.replaceAll('\r\n', '\n').contains('Always yours,\nSkillTree Bot')
        !message.html.contains('Custom Training Team')
        !message.plainText.contains('Custom Training Team')

        where:
        clearedValue << ['', ' \t\n']
    }

    def "when configured headers and footer is included in the invite user email"() {
        SkillsService rootSkillsService = createRootSkillService()
        rootSkillsService.saveEmailHeaderAndFooterSettings(
                '<p>Header attention {{ community.descriptor }} Members</p>',
                '<p>Footer attention {{ community.descriptor }} Members</p>',
                'Plain Text Header Attention {{ community.descriptor }} Members',
                'Plain Text Footer Attention {{ community.descriptor }} Members')

        def proj = SkillsFactory.createProject(99)
        skillsService.createProject(proj)
        skillsService.changeSetting(proj.projectId, "invite_only", [projectId: proj.projectId, setting: "invite_only", value: "true"])

        String userId = getRandomUsers(1, true).first()
        String userEmail = EmailUtils.generateEmaillAddressFor(userId)
        SkillsService otherUser = createService(userId)

        skillsService.inviteUsersToProject(proj.projectId, [validityDuration: "PT5M", recipients: [userEmail]])
        WaitFor.wait { greenMail.getReceivedMessages().length > 0 }

        when:
        def emailRes = EmailUtils.getEmail(greenMail)
        then:
        greenMail.getReceivedMessages().length == 1
        emailRes.recipients == [userEmail]
        emailRes.subj == "SkillTree Project Invitation"
        emailRes.html.contains("<p>You have been invited to join the ${proj.name} project. Please use the link below to accept the invitation. The link will be valid for 5 minutes.</p>")
        emailRes.plainText.contains("You have been invited to join the ${proj.name} project. Please use the link below to accept the invitation. The link will be valid for 5 minutes.")

        emailRes.plainText.startsWith("Plain Text Header Attention All Dragons Members")
        emailRes.plainText.endsWith("Plain Text Footer Attention All Dragons Members")

        emailRes.html.contains("<body>\r\n<p>Header attention All Dragons Members</p>\r\n<p>You have been invited to join the")
        emailRes.html.contains("<p>Footer attention All Dragons Members</p>\r\n</body>")
    }

    def "invalid invite cannot be used"() {
        def proj = SkillsFactory.createProject(99)
        def subj = SkillsFactory.createSubject(99)
        def skill = SkillsFactory.createSkill(99, 1)
        skill.pointIncrement = 200

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkill(skill)
        skillsService.changeSetting(proj.projectId, "invite_only", [projectId: proj.projectId, setting: "invite_only", value: "true"])

        def users = getRandomUsers(2, true)
        def userService = createService(users[0])

        skillsService.inviteUsersToProject(proj.projectId, [validityDuration: "PT5M", recipients: ["someemail@email.foo"]])
        WaitFor.wait { greenMail.getReceivedMessages().length > 0 }

        def email = EmailUtils.getEmail(greenMail, 0)
        String inviteCode = extractInviteFromEmail(email.html)
        userService.joinProject(proj.projectId, inviteCode)

        when:
        def user2Service = createService(users[1])
        user2Service.joinProject(proj.projectId, inviteCode)

        then:
        def err = thrown(SkillsClientException)
        err.message.contains("explanation:Invitation Code does not exist for Project")
        err.message.contains("errorCode:InvalidInvitationCode")
    }

    def "cannot use invite for a different project"() {
        def proj = SkillsFactory.createProject(99)
        def subj = SkillsFactory.createSubject(99)
        def skill = SkillsFactory.createSkill(99, 1)
        skill.pointIncrement = 200

        def proj2 = SkillsFactory.createProject(101)

        skillsService.createProject(proj)
        skillsService.createProject(proj2)
        skillsService.createSubject(subj)
        skillsService.createSkill(skill)
        skillsService.changeSetting(proj.projectId, "invite_only", [projectId: proj.projectId, setting: "invite_only", value: "true"])
        skillsService.changeSetting(proj2.projectId, "invite_only", [projectId: proj2.projectId, setting: "invite_only", value: "true"])

        def users = getRandomUsers(2, true)
        def userService = createService(users[0])

        skillsService.inviteUsersToProject(proj.projectId, [validityDuration: "PT5M", recipients: ["someemail@email.foo"]])
        WaitFor.wait { greenMail.getReceivedMessages().length > 0 }

        def email = EmailUtils.getEmail(greenMail, 0)
        String inviteCode = extractInviteFromEmail(email.html)

        when:
        userService.joinProject(proj2.projectId, inviteCode)

        then:
        def err = thrown(SkillsClientException)
        err.message.contains("explanation:Invitation Code does not exist for Project")
        err.message.contains("errorCode:InvalidInvitationCode")
    }

    def "invites cannot be sent if email is not configured"() {
        SkillsService rootSkillsService = createRootSkillService()
        rootSkillsService.getWsHelper().rootPost("/saveEmailSettings", [
                "host"       : "",
                "port"       : -1,
                "protocol"   : "",
                "authEnabled": "",
                "tlsEnabled" : "",
                "publicUrl" : "",
                "fromEmail" : "",
                "authEnabled": false,
                "tlsEnabled": false
        ])

        def proj = SkillsFactory.createProject(99)
        def subj = SkillsFactory.createSubject(99)
        def skill = SkillsFactory.createSkill(99, 1)
        skill.pointIncrement = 200

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkill(skill)
        skillsService.changeSetting(proj.projectId, "invite_only", [projectId: proj.projectId, setting: "invite_only", value: "true"])

        when:
        skillsService.inviteUsersToProject(proj.projectId, [validityDuration: "PT5M", recipients: ["someemail@email.foo"]])

        then:
        def err = thrown(SkillsClientException)
        err.message.contains('explanation:Project Invites can only be used if email has been configured for this instance')

    }

    def "Can CC users on invites"() {
        def proj = SkillsFactory.createProject(99)
        def subj = SkillsFactory.createSubject(99)
        def skill = SkillsFactory.createSkill(99, 1)
        skill.pointIncrement = 200

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkill(skill)
        skillsService.changeSetting(proj.projectId, "invite_only", [projectId: proj.projectId, setting: "invite_only", value: "true"])

        def ccRecipients = ["ccRecipient1@test.foo", "ccRecipient2@email.bar"]

        when:
        skillsService.inviteUsersToProject(proj.projectId, [validityDuration: "PT5M", recipients: ["someemail@email.foo", "numbertwo@email.bar", "numberone@email.baz"], ccRecipients: ccRecipients])
        WaitFor.wait { greenMail.getReceivedMessages().length > 2 }

        then:

        EmailUtils.getEmail(greenMail).each {
            it.ccRecipients?.contains(ccRecipients[0])
            it.ccRecipients?.contains(ccRecipients[1])
        }
    }

    def "Invalid CC addresses are logged and removed"() {
        def proj = SkillsFactory.createProject(99)
        def subj = SkillsFactory.createSubject(99)
        def skill = SkillsFactory.createSkill(99, 1)
        skill.pointIncrement = 200

        skillsService.createProject(proj)
        skillsService.createSubject(subj)
        skillsService.createSkill(skill)
        skillsService.changeSetting(proj.projectId, "invite_only", [projectId: proj.projectId, setting: "invite_only", value: "true"])

        def ccRecipients = ["ccRecipient1", "testguy@test.com", "@email.bar"]

        when:

        def result = skillsService.inviteUsersToProject(proj.projectId, [validityDuration: "PT5M", recipients: ["someemail@email.foo"], ccRecipients: ccRecipients])
        WaitFor.wait { greenMail.getReceivedMessages().length > 0 }

        then:
        result.projectId == proj.projectId
        result.successful.size() == 1
        result.unsuccessful.size() == 2
        result.unsuccessful.sort() == ["ccRecipient1", "@email.bar"].sort()
        result.unsuccessfulErrors.sort() == ["ccRecipient1 is not a valid email", "@email.bar is not a valid email"].sort()
        EmailUtils.getEmail(greenMail).each {
            it.ccRecipients?.size() == 1
            it.ccRecipients?[0] == "testguy@test.com"
        }
    }
}
