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
package skills.intTests

import groovy.json.JsonSlurper
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.io.ClassPathResource
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import skills.intTests.utils.DefaultIntSpec
import skills.intTests.utils.SkillsService
import skills.storage.model.CustomIcon
import skills.storage.repos.CustomIconRepo

import javax.imageio.ImageIO
import java.awt.image.BufferedImage
import java.nio.charset.StandardCharsets

class CustomIconSecuritySpecs extends DefaultIntSpec {

    @Autowired
    CustomIconRepo customIconRepo

    def 'canonicalizes MIME parameters for global badge=#globalBadge via #method: #contentType'() {
        Map owner = createOwner(globalBadge)
        byte[] image = png()
        String expectedUri = "data:image/png;base64,${Base64.encoder.encodeToString(image)}"
        SkillsService viewer = createService(getRandomUsers(1)[0])

        when:
        ResponseEntity<String> response = skillsService.uploadIconWithContentType(owner, image, contentType, method)

        then:
        response.statusCode == HttpStatus.OK
        Map uploaded = (Map) new JsonSlurper().parseText(response.body)
        uploaded.cssDefinition.contains("background-image: url(\"${expectedUri}\")")
        !uploaded.cssDefinition.contains('outline')
        String css = stylesheet(viewer, owner)
        css.contains("background-image: url(\"${expectedUri}\")")
        !css.contains('outline')
        List<CustomIcon> icons = storedIcons(owner)
        icons.size() == 1
        icons[0].contentType == 'image/png'
        icons[0].dataUri == expectedUri

        where:
        [globalBadge, method, contentType] << [[false, true], [HttpMethod.POST, HttpMethod.PUT], [
                'image/png',
                'IMAGE/PNG; charset=UTF-8',
                'image/png; note=");}body{outline:7px solid red}/*"',
        ]].combinations()
    }

    def 'rejects unsafe MIME for global badge=#globalBadge via #method: #contentType'() {
        Map owner = createOwner(globalBadge)

        when:
        ResponseEntity<String> response = skillsService.uploadIconWithContentType(owner, png(), contentType, method)

        then:
        response.statusCode == HttpStatus.BAD_REQUEST
        stylesheet(skillsService, owner) == ''
        storedIcons(owner).empty

        where:
        [globalBadge, method, contentType] << [[false, true], [HttpMethod.POST, HttpMethod.PUT], [
                'image/png;x=");}body{outline:7px solid red}/*',
                'image/png");}body{outline:7px solid red}/*',
                'image/svg+xml',
                'image/avif',
                'image/*',
                'text/plain',
                'not-a-mime-type',
                '',
                null,
        ]].combinations()
    }

    def 'supported raster #format uploads for global badge=#globalBadge via #method'() {
        Map owner = createOwner(globalBadge)
        ByteArrayOutputStream output = new ByteArrayOutputStream()
        assert ImageIO.write(new BufferedImage(2, 3, BufferedImage.TYPE_INT_RGB), format, output)
        byte[] image = output.toByteArray()
        String expectedUri = "data:image/${format};base64,${Base64.encoder.encodeToString(image)}"

        when:
        ResponseEntity<String> response = skillsService.uploadIconWithContentType(owner, image, "image/${format}", method)

        then:
        response.statusCode == HttpStatus.OK
        String css = stylesheet(skillsService, owner)
        css.contains("background-image: url(\"${expectedUri}\")")
        css.contains('width: 2px;')
        css.contains('height: 3px;')

        where:
        [globalBadge, method, format] << [[false, true], [HttpMethod.POST, HttpMethod.PUT], ['png', 'jpeg', 'gif', 'bmp']].combinations()
    }

    def 'rejects #scenario for global badge=#globalBadge via #method'() {
        Map owner = createOwner(globalBadge)
        byte[] image
        switch (scenario) {
            case 'mismatched image type':
                image = png()
                break
            case 'truncated image':
                image = Arrays.copyOf(png(), 40)
                break
            case 'empty image':
                image = new byte[0]
                break
            default:
                image = 'not an image'.getBytes(StandardCharsets.UTF_8)
        }

        when:
        ResponseEntity<String> response = skillsService.uploadIconWithContentType(owner, image, contentType, method)

        then:
        response.statusCode == HttpStatus.BAD_REQUEST
        stylesheet(skillsService, owner) == ''
        storedIcons(owner).empty

        where:
        [globalBadge, method, scenario, contentType] << [
                [false, true], [HttpMethod.POST, HttpMethod.PUT],
                [['mismatched image type', 'image/jpeg'], ['invalid image bytes', 'image/png'],
                 ['truncated image', 'image/png'], ['empty image', 'image/png']],
        ].combinations().collect { List values -> [values[0], values[1], values[2][0], values[2][1]] }
    }

    def 'legacy malicious records are omitted without hiding valid icons for global badge=#globalBadge'() {
        Map owner = createOwner(globalBadge)
        String payload = 'image/png;x=");}body{outline:7px solid red}/*'
        CustomIcon malicious = new CustomIcon(projectId: owner.projectId, globalBadgeId: owner.badgeId,
                filename: 'malicious.png', contentType: payload, width: 48, height: 48,
                dataUri: "data:${payload};base64,${Base64.encoder.encodeToString(png())}")
        if (owner.projectId) {
            malicious.projRefId = projDefRepo.findByProjectId(owner.projectId).id
        }
        customIconRepo.save(malicious)
        SkillsService viewer = createService(getRandomUsers(1)[0])

        expect:
        stylesheet(viewer, owner) == ''

        when:
        ResponseEntity<String> response = skillsService.uploadIconWithContentType(owner, png(), 'image/png')
        String css = stylesheet(viewer, owner)

        then:
        response.statusCode == HttpStatus.OK
        css.contains(".${owner.projectId ?: owner.badgeId}-dotpng {")
        css.contains('background-image: url("data:image/png;base64,')
        !css.contains('malicious')
        !css.contains('outline')
        !css.contains('body{')

        where:
        globalBadge << [false, true]
    }

    private Map createOwner(boolean globalBadge) {
        if (globalBadge) {
            Map badge = [badgeId: 'securityBadge', name: 'Security Badge']
            skillsService.createGlobalBadge(badge)
            return badge
        }
        Map project = [projectId: 'securityProject', name: 'Security Project']
        skillsService.createProject(project)
        return project
    }

    private List<CustomIcon> storedIcons(Map owner) {
        return owner.projectId ? customIconRepo.findAllByProjectId(owner.projectId) : customIconRepo.findAllByGlobalBadgeId(owner.badgeId)
    }

    private String stylesheet(SkillsService viewer, Map owner) {
        String css = owner.projectId ? viewer.getCustomIconCssForProject(owner.projectId) : viewer.getCustomIconCssForGlobalBadge(owner.badgeId)
        return css ?: ''
    }

    private byte[] png() {
        return new ClassPathResource('/dot.png').inputStream.withCloseable { InputStream input -> input.readAllBytes() }
    }
}
