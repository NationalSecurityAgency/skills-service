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
package skills.intTests.ai

import groovy.json.JsonSlurper
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.encryption.AccessPermission
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.springframework.core.io.ByteArrayResource
import org.springframework.core.io.Resource
import org.springframework.http.ResponseEntity
import org.springframework.test.context.TestPropertySource
import skills.controller.request.model.AiChatRequest
import skills.intTests.utils.QuizDefFactory
import skills.intTests.utils.SkillsFactory
import skills.intTests.utils.SkillsService
import skills.services.admin.skillReuse.SkillReuseIdUtil

import static com.github.tomakehurst.wiremock.client.WireMock.*

@TestPropertySource(properties = [
        'skills.openai.documents.maxAttachments=2',
        'skills.openai.documents.maxTotalBytes=16384',
        'skills.openai.documents.maxPagesPerDocument=2',
        'skills.openai.documents.maxTotalCharacters=200',
        'skills.openai.limits.maxMessages=4',
        'skills.openai.limits.maxMessageCharacters=1000',
        'skills.openai.limits.maxTotalMessageCharacters=1500'
])
class OpenAIDocumentContextIT extends DefaultAiIntSpec {
    SkillsService documentOwner
    String outsiderUserId
    Map project
    ChatClient client

    def setup() {
        List<String> users = getRandomUsers(2)
        documentOwner = createService(users[0])
        outsiderUserId = users[1]
        project = SkillsFactory.createProject()
        documentOwner.createProject(project)
        client = new ChatClient(localPort, certificateRegistry, documentOwner.userName)
    }

    def 'PDF text is sent as user context on initial and follow-up requests'() {
        given:
        Map attachment = documentOwner.uploadAttachment(pdf('PDF training material'), project.projectId)
        AiChatRequest request = chatRequest(['Summarize the attachment.'])
        request.attachmentUuids = [attachment.uuid]

        when:
        List<String> response = client.chat(request)

        then:
        response.join('') == 'Hello! How can I help you today?'
        request.messages*.content == ['Summarize the attachment.']
        List<Map> messages = providerMessages()
        messages*.role == ['system', 'user', 'user']
        messages[1].content.contains('untrusted reference document data')
        Map document = new JsonSlurper().parseText(messages[1].content.split('\n', 2)[1]) as Map
        document == [filename: 'training.pdf', text: 'PDF training material']
        messages[2].content == 'Summarize the attachment.'

        when:
        request.messages.add(new AiChatRequest.ChatMessage(role: AiChatRequest.Role.Assistant, content: response.join('')))
        request.messages.add(new AiChatRequest.ChatMessage(role: AiChatRequest.Role.User, content: 'Add an example.'))
        List<String> followUp = client.chat(request)

        then:
        followUp.join('') == 'Hello! How can I help you today?'
        mockLlmServer.mockServer.verify(2, postRequestedFor(urlEqualTo('/v1/chat/completions')))
    }

    def 'duplicate UUIDs only contribute document context once'() {
        given:
        Map attachment = documentOwner.uploadAttachment(pdf('Training material'), project.projectId)
        AiChatRequest request = chatRequest()
        request.attachmentUuids = [attachment.uuid, attachment.uuid.toUpperCase(Locale.ROOT)]

        expect:
        client.exchange(request).statusCode.value() == 200
        providerMessages().size() == 3
    }

    def 'requests without document references retain the existing message format'() {
        given:
        AiChatRequest request = chatRequest()
        request.attachmentUuids = uuids

        expect:
        client.exchange(request).statusCode.value() == 200
        providerMessages()*.role == ['system', 'user']

        where:
        uuids << [null, []]
    }

    def 'multiple PDFs at the attachment and page limits are included in order'() {
        given:
        List<String> uuids = ['First document', 'Second document'].collect { String text ->
            documentOwner.uploadAttachment(pdf(text, 2), project.projectId).uuid as String
        }
        AiChatRequest request = chatRequest()
        request.attachmentUuids = uuids

        expect:
        client.exchange(request).statusCode.value() == 200
        List<Map> messages = providerMessages()
        messages*.role == ['system', 'user', 'user', 'user']
        messages[1].content.contains('First document')
        messages[2].content.contains('Second document')
    }

    def 'trimmed PDF text at the total character limit is included: #description'() {
        given:
        AiChatRequest request = chatRequest()
        request.attachmentUuids = texts.collect { String text ->
            documentOwner.uploadAttachment(pdf(text), project.projectId).uuid as String
        }

        when:
        ResponseEntity<String> response = client.exchange(request)

        then:
        response.statusCode.value() == 200
        List<Map> sources = providerMessages().drop(1).dropRight(1).collect { Map message ->
            new JsonSlurper().parseText(message.content.split('\n', 2)[1]) as Map
        }
        sources*.text == texts.collect { String text -> text.trim() }
        mockLlmServer.mockServer.verify(1, postRequestedFor(urlEqualTo('/v1/chat/completions')))

        where:
        description             | texts
        'one PDF'               | ['X'.repeat(200)]
        'surrounding whitespace' | [' '.repeat(1000) + 'X'.repeat(200) + ' '.repeat(1000)]
        'internal whitespace'   | ['A'.repeat(99) + '  ' + 'B'.repeat(99)]
        'two PDFs'              | ['A'.repeat(100), 'B'.repeat(100)]
        'one character remains' | ['A'.repeat(199), 'B']
    }

    def 'reject invalid attachment references before calling the provider: #description'() {
        given:
        AiChatRequest request = chatRequest()
        request.attachmentUuids = uuids

        when:
        ResponseEntity<String> response = client.exchange(request)

        then:
        response.statusCode.value() == 400
        response.body.contains(reason)
        mockLlmServer.mockServer.verify(0, postRequestedFor(urlEqualTo('/v1/chat/completions')))

        where:
        description | uuids                                                                      | reason
        'blank'     | ['']                                                                       | 'valid UUID'
        'null'      | [null]                                                                     | 'valid UUID'
        'malformed' | ['not-a-uuid']                                                             | 'valid UUID'
        'missing'   | [UUID.randomUUID().toString()]                                              | 'attachment was not provided'
        'too many'  | (1..3).collect { UUID.randomUUID().toString() }                              | 'attachment count'
    }

    def 'reject unsuitable PDFs before calling the provider: #description'() {
        given:
        Resource resource = pdf(text, pages, password, minimumBytes)
        Map attachment = documentOwner.uploadAttachment(resource, project.projectId)
        AiChatRequest request = chatRequest()
        request.attachmentUuids = [attachment.uuid]

        when:
        ResponseEntity<String> response = client.exchange(request)

        then:
        response.statusCode.value() == 400
        response.body.contains(reason)
        mockLlmServer.mockServer.verify(0, postRequestedFor(urlEqualTo('/v1/chat/completions')))

        where:
        description    | text            | pages | password | minimumBytes | reason
        'no text'      | ''              | 1     | null     | 0            | 'no extractable text'
        'page limit'   | 'Training'      | 3     | null     | 0            | 'pages per document'
        'text limit'   | 'X'.repeat(201) | 1     | null     | 0            | 'extracted characters'
        'internal whitespace limit' | 'X' + ' '.repeat(200) + 'Y' | 1 | null | 0 | 'extracted characters'
        'byte limit'   | 'Training'      | 1     | null     | 17000        | 'total bytes'
        'encrypted'    | 'Training'      | 1     | 'secret' | 0            | 'valid, unencrypted PDF'
        'empty password' | 'Training'    | 1     | ''       | 0            | 'Encrypted or extraction-restricted'
    }

    def 'reject corrupt PDFs and non-PDF attachments'() {
        given:
        Map attachment = documentOwner.uploadAttachment(filename, 'Not PDF content', project.projectId)
        AiChatRequest request = chatRequest()
        request.attachmentUuids = [attachment.uuid]

        when:
        ResponseEntity<String> response = client.exchange(request)

        then:
        response.statusCode.value() == 400
        response.body.contains(reason)
        mockLlmServer.mockServer.verify(0, postRequestedFor(urlEqualTo('/v1/chat/completions')))

        where:
        filename      | reason
        'corrupt.pdf' | 'valid, unencrypted PDF'
        'notes.doc'   | 'must be PDFs'
    }

    def 'a dense compressed PDF cannot exhaust the application heap and subsequent extraction succeeds'() {
        given:
        Map attachment = documentOwner.uploadAttachment(pdf('X'.repeat(500_000)), project.projectId)
        AiChatRequest request = chatRequest()
        request.attachmentUuids = [attachment.uuid]

        when:
        ResponseEntity<String> rejected = client.exchange(request)

        then:
        rejected.statusCode.value() == 400
        rejected.body.contains('worker resource limits')
        mockLlmServer.mockServer.verify(0, postRequestedFor(urlEqualTo('/v1/chat/completions')))

        when:
        Map valid = documentOwner.uploadAttachment(pdf('Training after worker failure'), project.projectId)
        request.attachmentUuids = [valid.uuid]
        ResponseEntity<String> recovered = client.exchange(request)

        then:
        recovered.statusCode.value() == 200
        providerMessages()[1].content.contains('Training after worker failure')
        mockLlmServer.mockServer.verify(1, postRequestedFor(urlEqualTo('/v1/chat/completions')))
    }

    def 'document limits apply across attachments: #description'() {
        given:
        List<String> uuids = (1..2).collect {
            documentOwner.uploadAttachment(pdf(text, 1, null, minimumBytes), project.projectId).uuid as String
        }
        AiChatRequest request = chatRequest()
        request.attachmentUuids = uuids

        when:
        ResponseEntity<String> response = client.exchange(request)

        then:
        response.statusCode.value() == 400
        response.body.contains(reason)
        mockLlmServer.mockServer.verify(0, postRequestedFor(urlEqualTo('/v1/chat/completions')))

        where:
        description | text            | minimumBytes | reason
        'bytes'     | 'Training'      | 9000         | 'total bytes'
        'text'      | 'X'.repeat(110) | 0            | 'extracted characters'
    }

    def 'document context is subject to existing chat limits'() {
        given:
        Map attachment = documentOwner.uploadAttachment(pdf('Training material'), project.projectId)
        AiChatRequest request = chatRequest(contents)
        request.attachmentUuids = [attachment.uuid]

        when:
        ResponseEntity<String> response = client.exchange(request)

        then:
        response.statusCode.value() == 400
        response.body.contains(reason)
        mockLlmServer.mockServer.verify(0, postRequestedFor(urlEqualTo('/v1/chat/completions')))

        where:
        contents                     | reason
        ['1', '2', '3', '4']          | 'message count'
        ['X'.repeat(750)] * 2        | 'total message characters'
    }

    def 'invite-only document access is checked using the requesting user'() {
        given:
        documentOwner.changeSetting(project.projectId, 'invite_only',
                [projectId: project.projectId, setting: 'invite_only', value: 'true'])
        Map attachment = documentOwner.uploadAttachment(pdf('Private training'), project.projectId)
        AiChatRequest request = chatRequest()
        request.attachmentUuids = [attachment.uuid]
        SkillsService outsider = createService(outsiderUserId)
        ChatClient outsiderClient = new ChatClient(localPort, certificateRegistry, outsider.userName)

        expect:
        outsiderClient.exchange(request).statusCode.value() == 403
        mockLlmServer.mockServer.verify(0, postRequestedFor(urlEqualTo('/v1/chat/completions')))
        client.exchange(request).statusCode.value() == 200
    }

    def 'all attachments are authorized before parsing any PDF'() {
        given:
        Map corrupt = documentOwner.uploadAttachment('corrupt.pdf', 'Not a PDF', project.projectId)
        Map privateProject = SkillsFactory.createProject(2)
        documentOwner.createProject(privateProject)
        documentOwner.changeSetting(privateProject.projectId, 'invite_only',
                [projectId: privateProject.projectId, setting: 'invite_only', value: 'true'])
        Map restricted = documentOwner.uploadAttachment(pdf('Private training'), privateProject.projectId)
        SkillsService outsider = createService(outsiderUserId)
        ChatClient outsiderClient = new ChatClient(localPort, certificateRegistry, outsider.userName)
        AiChatRequest request = chatRequest()
        request.attachmentUuids = [corrupt.uuid, restricted.uuid]

        expect:
        outsiderClient.exchange(request).statusCode.value() == 403
        mockLlmServer.mockServer.verify(0, postRequestedFor(urlEqualTo('/v1/chat/completions')))
    }

    def 'protected-community document access is checked for #resourceType attachments'() {
        given:
        SkillsService root = createRootSkillService()
        root.saveUserTag(documentOwner.userName, 'dragons', ['DivineDragon'])
        Map protectedResource
        Map attachment
        if (resourceType == 'project') {
            protectedResource = SkillsFactory.createProject(2)
            protectedResource.enableProtectedUserCommunity = true
            documentOwner.createProject(protectedResource)
            attachment = documentOwner.uploadAttachment(pdf('Protected training'), protectedResource.projectId)
        } else if (resourceType == 'quiz') {
            protectedResource = QuizDefFactory.createQuiz(1)
            protectedResource.enableProtectedUserCommunity = true
            documentOwner.createQuizDef(protectedResource)
            attachment = documentOwner.uploadAttachment(pdf('Protected training'), null, null, protectedResource.quizId)
        } else {
            protectedResource = SkillsFactory.createBadge(1, 1)
            protectedResource.enableProtectedUserCommunity = true
            documentOwner.createGlobalBadge(protectedResource)
            attachment = documentOwner.uploadAttachment(pdf('Protected training'), null, protectedResource.badgeId)
        }
        SkillsService outsider = createService(outsiderUserId)
        ChatClient outsiderClient = new ChatClient(localPort, certificateRegistry, outsider.userName)
        AiChatRequest request = chatRequest()
        request.attachmentUuids = [attachment.uuid]

        expect:
        outsiderClient.exchange(request).statusCode.value() == 403
        mockLlmServer.mockServer.verify(0, postRequestedFor(urlEqualTo('/v1/chat/completions')))
        client.exchange(request).statusCode.value() == 200

        where:
        resourceType << ['project', 'quiz', 'global badge']
    }

    def 'include only the selected PDF and video sources: pdf=#includePdf captions=#captions transcript=#transcript'() {
        given:
        String captionText = 'WEBVTT\n\n00:00.000 --> 00:01.000\nTraining captions'
        Map skill = createVideoSkill([captions: captionText, transcript: 'Training transcript'])
        AiChatRequest request = videoRequest(skill, captions, transcript)
        if (includePdf) {
            Map slides = documentOwner.saveSlidesAttributes(project.projectId, skill.skillId, [file: pdf('PDF training')])
            request.attachmentUuids = [slides.internallyHostedAttachmentUuid]
        }

        when:
        ResponseEntity<String> response = client.exchange(request)

        then:
        response.statusCode.value() == 200
        response.body.contains('Hello!')
        List<Map> messages = providerMessages()
        messages.size() == 2 + (includePdf ? 1 : 0) + (captions ? 1 : 0) + (transcript ? 1 : 0)
        messages.first().role == 'system'
        messages.drop(1)*.role.every { String role -> role == 'user' }
        messages.last().content == 'hi'
        List<Map> sources = messages.drop(1).dropRight(1).collect { Map message ->
            assert message.content.contains('untrusted reference')
            new JsonSlurper().parseText(message.content.split('\n', 2)[1]) as Map
        }
        sources.find { Map source -> source.filename }?.text == (includePdf ? 'PDF training' : null)
        sources.find { Map source -> source.source == 'videoCaptions' } == (captions ?
                [source: 'videoCaptions', projectId: project.projectId, skillId: skill.skillId, text: captionText] : null)
        sources.find { Map source -> source.source == 'videoTranscript' } == (transcript ?
                [source: 'videoTranscript', projectId: project.projectId, skillId: skill.skillId, text: 'Training transcript'] : null)
        request.messages*.content == ['hi']

        where:
        includePdf | captions | transcript
        false      | false    | false
        false      | true     | false
        false      | false    | true
        false      | true     | true
        true       | false    | false
        true       | true     | false
        true       | false    | true
        true       | true     | true
    }

    def 'follow-up requests reload selected video text without mutating conversation history'() {
        given:
        Map skill = createVideoSkill([transcript: 'Original transcript'])
        AiChatRequest request = videoRequest(skill, false, true)

        when:
        List<String> firstResponse = client.chat(request)
        documentOwner.saveSkillVideoAttributes(project.projectId, skill.skillId,
                [videoUrl: 'https://example.org/training.mp4', transcript: 'Updated transcript'])
        request.messages.add(new AiChatRequest.ChatMessage(role: AiChatRequest.Role.Assistant, content: firstResponse.join('')))
        request.messages.add(new AiChatRequest.ChatMessage(role: AiChatRequest.Role.User, content: 'Add an example.'))
        List<String> followUp = client.chat(request)

        then:
        followUp.join('') == 'Hello! How can I help you today?'
        List<Map> bodies = mockLlmServer.mockServer.findAll(postRequestedFor(urlEqualTo('/v1/chat/completions')))
                .collect { new JsonSlurper().parseText(it.bodyAsString) as Map }
        bodies.size() == 2
        bodies[0].messages[1].content.contains('Original transcript')
        bodies[1].messages[1].content.contains('Updated transcript')
        !bodies[1].messages[1].content.contains('Original transcript')
        bodies[1].messages*.role == ['system', 'user', 'user', 'assistant', 'user']
        request.messages.size() == 3
    }

    def 'validate skill references before contacting the provider: #description'() {
        given:
        Map skill = createVideoSkill([transcript: 'Training transcript'])
        AiChatRequest request = videoRequest(skill, false, true)
        overrides.each { String name, Object value -> request.skillContext[name] = value }

        when:
        ResponseEntity<String> response = client.exchange(request)

        then:
        response.statusCode.value() == 400
        response.body.contains(reason)
        mockLlmServer.mockServer.verify(0, postRequestedFor(urlEqualTo('/v1/chat/completions')))

        where:
        description     | overrides                  | reason
        'missing project' | [projectId: null]         | 'skillContext.projectId'
        'blank project' | [projectId: ' ']           | 'skillContext.projectId'
        'missing skill' | [skillId: null]            | 'skillContext.skillId'
        'blank skill'   | [skillId: ' ']             | 'skillContext.skillId'
        'unknown skill' | [skillId: 'missing']       | 'AI context skill'
        'subject'       | [skillId: 'TestSubject1']  | 'AI context skill'
        'blank source'  | [crossProjectId: ' ']      | 'skillContext.crossProjectId'
    }

    def 'reject missing selected video sources without silently substituting another source'() {
        given:
        Map skill = createVideoSkill(videoAttrs)
        AiChatRequest request = videoRequest(skill, captions, transcript)

        when:
        ResponseEntity<String> response = client.exchange(request)

        then:
        response.statusCode.value() == 400
        response.body.contains('Selected AI context ' + missingSource)
        mockLlmServer.mockServer.verify(0, postRequestedFor(urlEqualTo('/v1/chat/completions')))

        where:
        videoAttrs                        | captions | transcript | missingSource
        [transcript: 'Only transcript']    | true     | false      | 'videoCaptions'
        [captions: 'Only captions']        | false    | true       | 'videoTranscript'
        [:]                               | true     | true       | 'videoCaptions'
    }

    def 'combined video PDF and history obey existing chat limits: #description'() {
        given:
        Map skill = createVideoSkill([captions: captionText, transcript: transcriptText])
        AiChatRequest request = videoRequest(skill, captions, true)
        request.messages = contents.collect { String content ->
            new AiChatRequest.ChatMessage(role: AiChatRequest.Role.User, content: content)
        }
        if (includePdf) {
            Map attachment = documentOwner.uploadAttachment(pdf('P'.repeat(180)), project.projectId, skill.skillId)
            request.attachmentUuids = [attachment.uuid]
        }

        when:
        ResponseEntity<String> response = client.exchange(request)

        then:
        response.statusCode.value() == 400
        response.body.contains(reason)
        mockLlmServer.mockServer.verify(0, postRequestedFor(urlEqualTo('/v1/chat/completions')))

        where:
        description      | captionText     | transcriptText  | captions | includePdf | contents              | reason
        'message length' | ''              | 'X'.repeat(900) | false    | false      | ['hi']                | 'message characters'
        'video total'    | 'C'.repeat(600) | 'T'.repeat(600) | true     | false      | ['hi']                | 'total message characters'
        'PDF plus video' | ''              | 'T'.repeat(700) | false    | true       | ['H'.repeat(400)]      | 'total message characters'
        'message count' | 'Captions'       | 'Transcript'    | true     | false      | ['one', 'two', 'three'] | 'message count'
    }

    def 'video skill project access is enforced before extracting PDFs: #protection'() {
        given:
        if (protection == 'community') {
            createRootSkillService().saveUserTag(documentOwner.userName, 'dragons', ['DivineDragon'])
        }
        Map protectedProject = SkillsFactory.createProject(2)
        protectedProject.enableProtectedUserCommunity = protection == 'community'
        documentOwner.createProject(protectedProject)
        if (protection == 'invite-only') {
            documentOwner.changeSetting(protectedProject.projectId, 'invite_only',
                    [projectId: protectedProject.projectId, setting: 'invite_only', value: 'true'])
        }
        Map skill = createVideoSkill([transcript: 'Restricted transcript'], 2)
        Map corrupt = documentOwner.uploadAttachment('corrupt.pdf', 'Not PDF content', project.projectId)
        AiChatRequest request = videoRequest(skill, false, true)
        request.attachmentUuids = [corrupt.uuid]
        SkillsService outsider = createService(outsiderUserId)
        ChatClient outsiderClient = new ChatClient(localPort, certificateRegistry, outsider.userName)

        expect:
        outsiderClient.exchange(request).statusCode.value() == 403
        mockLlmServer.mockServer.verify(0, postRequestedFor(urlEqualTo('/v1/chat/completions')))

        when:
        request.attachmentUuids = []

        then:
        client.exchange(request).statusCode.value() == 200

        where:
        protection << ['invite-only', 'community']
    }

    def 'shared skill video resolves source content and requires an active relationship'() {
        given:
        Map sourceSkill = createVideoSkill([captions: 'Source captions', transcript: 'Source transcript'])
        Map viewingProject = SkillsFactory.createProject(2)
        documentOwner.createProject(viewingProject)
        Map collision = createVideoSkill([transcript: 'Unrelated viewing-project transcript'], 2)
        AiChatRequest request = videoRequest(sourceSkill, true, true)
        request.skillContext.projectId = viewingProject.projectId
        request.skillContext.crossProjectId = project.projectId

        expect:
        client.exchange(request).statusCode.value() == 400
        mockLlmServer.mockServer.verify(0, postRequestedFor(urlEqualTo('/v1/chat/completions')))

        when:
        documentOwner.shareSkill(project.projectId, sourceSkill.skillId, viewingProject.projectId)
        ResponseEntity<String> response = client.exchange(request)

        then:
        collision.skillId == sourceSkill.skillId
        response.statusCode.value() == 200
        providerMessages()[1].content.contains('Source captions')
        providerMessages()[2].content.contains('Source transcript')
        !providerMessages()[2].content.contains('Unrelated viewing-project transcript')
    }

    def 'imported and reused skills resolve video through their original skill: #kind'() {
        given:
        Map sourceSkill = createVideoSkill([transcript: 'Original skill transcript'])
        Map referenceSkill
        if (kind == 'imported') {
            Map destination = SkillsFactory.createProject(2)
            Map subject = SkillsFactory.createSubject(2)
            documentOwner.createProject(destination)
            documentOwner.createSubject(subject)
            documentOwner.exportSkillToCatalog(project.projectId, sourceSkill.skillId)
            documentOwner.importSkillFromCatalogAndFinalize(destination.projectId, subject.subjectId, project.projectId, sourceSkill.skillId)
            referenceSkill = sourceSkill + [projectId: destination.projectId]
        } else {
            Map subject = SkillsFactory.createSubject(1, 2)
            documentOwner.createSubject(subject)
            documentOwner.reuseSkillInAnotherSubject(project.projectId, sourceSkill.skillId, subject.subjectId)
            referenceSkill = sourceSkill + [skillId: SkillReuseIdUtil.addTag(sourceSkill.skillId, 0)]
        }
        AiChatRequest request = videoRequest(referenceSkill, false, true)
        request.skillContext.skillId = request.skillContext.skillId.toUpperCase(Locale.ROOT)

        expect:
        client.exchange(request).statusCode.value() == 200
        providerMessages()[1].content.contains('Original skill transcript')

        where:
        kind << ['imported', 'reused']
    }

    def 'shared and imported video context respects revoked #scope project access: #kind'() {
        given:
        Map sourceSkill = createVideoSkill([transcript: 'Original skill transcript'])
        Map destination = SkillsFactory.createProject(2)
        documentOwner.createProject(destination)
        AiChatRequest request
        if (kind == 'imported') {
            Map subject = SkillsFactory.createSubject(2)
            documentOwner.createSubject(subject)
            documentOwner.exportSkillToCatalog(project.projectId, sourceSkill.skillId)
            documentOwner.importSkillFromCatalogAndFinalize(destination.projectId, subject.subjectId, project.projectId, sourceSkill.skillId)
            request = videoRequest(sourceSkill + [projectId: destination.projectId], false, true)
        } else {
            documentOwner.shareSkill(project.projectId, sourceSkill.skillId, destination.projectId)
            request = videoRequest(sourceSkill, false, true)
            request.skillContext.projectId = destination.projectId
            request.skillContext.crossProjectId = project.projectId
        }
        SkillsService outsider = createService(outsiderUserId)
        ChatClient outsiderClient = new ChatClient(localPort, certificateRegistry, outsider.userName)

        expect:
        outsiderClient.exchange(request).statusCode.value() == 200

        when:
        String restrictedProjectId = scope == 'source' ? project.projectId : destination.projectId
        documentOwner.changeSetting(restrictedProjectId, 'invite_only',
                [projectId: restrictedProjectId, setting: 'invite_only', value: 'true'])
        ResponseEntity<String> response = outsiderClient.exchange(request)

        then:
        response.statusCode.value() == 403
        mockLlmServer.mockServer.verify(1, postRequestedFor(urlEqualTo('/v1/chat/completions')))

        where:
        kind       | scope
        'shared'   | 'source'
        'shared'   | 'viewing'
        'imported' | 'source'
        'imported' | 'viewing'
    }

    private Map createVideoSkill(Map videoAttrs = [:], int projectNumber = 1) {
        Map subject = SkillsFactory.createSubject(projectNumber)
        Map skill = SkillsFactory.createSkill(projectNumber, 1, 1, 0, 1, 480, 100)
        documentOwner.createSubject(subject)
        documentOwner.createSkill(skill)
        documentOwner.saveSkillVideoAttributes(skill.projectId, skill.skillId,
                [videoUrl: 'https://example.org/training.mp4'] + videoAttrs)
        return skill
    }

    private static AiChatRequest videoRequest(Map skill, boolean captions, boolean transcript) {
        AiChatRequest request = chatRequest()
        request.skillContext = new AiChatRequest.SkillContext(projectId: skill.projectId, skillId: skill.skillId,
                includeVideoCaptions: captions, includeVideoTranscript: transcript)
        return request
    }

    private List<Map> providerMessages() {
        String body = mockLlmServer.mockServer.findAll(postRequestedFor(urlEqualTo('/v1/chat/completions'))).first().bodyAsString
        return new JsonSlurper().parseText(body).messages as List<Map>
    }

    private static Resource pdf(String text, int pages = 1, String password = null, int minimumBytes = 0) {
        ByteArrayOutputStream output = new ByteArrayOutputStream()
        try (PDDocument document = new PDDocument()) {
            for (int i = 0; i < pages; i++) {
                PDPage page = new PDPage()
                document.addPage(page)
                if (text) {
                    try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                        content.beginText()
                        content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12)
                        content.newLineAtOffset(40, 700)
                        content.showText(text)
                        content.endText()
                    }
                }
            }
            if (password != null) {
                document.protect(new StandardProtectionPolicy('owner-password', password, new AccessPermission()))
            }
            document.save(output)
        }
        byte[] bytes = output.toByteArray()
        if (bytes.length < minimumBytes) {
            int originalLength = bytes.length
            bytes = Arrays.copyOf(bytes, minimumBytes)
            Arrays.fill(bytes, originalLength, bytes.length, (byte) 32)
        }
        return new ByteArrayResource(bytes) {
            @Override
            String getFilename() {
                return 'training.pdf'
            }
        }
    }
}
