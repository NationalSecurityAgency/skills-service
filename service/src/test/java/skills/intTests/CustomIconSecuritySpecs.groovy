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

    def 'supported raster #format with MIME #contentType uploads and renders legacy records for global badge=#globalBadge via #method'() {
        Map owner = createOwner(globalBadge)
        byte[] image
        if (format == 'apng') {
            image = apng()
        } else {
            ByteArrayOutputStream output = new ByteArrayOutputStream()
            int imageType = format == 'wbmp' ? BufferedImage.TYPE_BYTE_BINARY : BufferedImage.TYPE_INT_RGB
            assert ImageIO.write(new BufferedImage(2, 3, imageType), format, output)
            image = output.toByteArray()
        }
        String base64 = Base64.encoder.encodeToString(image)
        String expectedUri = "data:${canonicalContentType};base64,${base64}"
        String originalUri = "data:${contentType};base64,${base64}"
        CustomIcon legacy = new CustomIcon(projectId: owner.projectId, globalBadgeId: owner.badgeId,
                filename: "legacy.${format}", contentType: contentType, width: 2, height: 3, dataUri: originalUri)
        if (owner.projectId) {
            legacy.projRefId = projDefRepo.findByProjectId(owner.projectId).id
        }
        customIconRepo.save(legacy)

        expect:
        stylesheet(skillsService, owner).contains("background-image: url(\"${expectedUri}\")")

        when:
        ResponseEntity<String> response = skillsService.uploadIconWithContentType(owner, image, contentType, method)

        then:
        response.statusCode == HttpStatus.OK
        Map uploaded = (Map) new JsonSlurper().parseText(response.body)
        uploaded.cssDefinition.contains("background-image: url(\"${expectedUri}\")")
        String css = stylesheet(skillsService, owner)
        css.contains("background-image: url(\"${expectedUri}\")")
        !css.contains('note=')
        !css.contains('charset=')
        !css.contains('outline')
        css.contains('width: 2px;')
        css.contains('height: 3px;')
        List<CustomIcon> stored = storedIcons(owner)
        stored.size() == 2
        CustomIcon storedLegacy = stored.find { CustomIcon icon -> icon.filename == "legacy.${format}" }
        storedLegacy.dataUri == originalUri
        storedLegacy.contentType == contentType
        CustomIcon storedUpload = stored.find { CustomIcon icon -> icon.filename == 'dot.png' }
        storedUpload.contentType == canonicalContentType
        storedUpload.dataUri == expectedUri

        where:
        [globalBadge, method, format, contentType, canonicalContentType] << [
                [false, true], [HttpMethod.POST, HttpMethod.PUT], [
                        ['png', 'image/png', 'image/png'],
                        ['png', 'IMAGE/X-PNG; note=");}body{outline:7px solid red}/*"', 'image/png'],
                        ['apng', 'image/apng', 'image/apng'],
                        ['apng', 'IMAGE/APNG; charset=UTF-8', 'image/apng'],
                        ['apng', 'image/vnd.mozilla.apng', 'image/apng'],
                        ['apng', 'IMAGE/VND.MOZILLA.APNG; note="safe"', 'image/apng'],
                        ['jpeg', 'image/jpeg', 'image/jpeg'],
                        ['jpeg', 'image/jpg', 'image/jpeg'],
                        ['jpeg', 'image/pjpeg', 'image/jpeg'],
                        ['gif', 'image/gif', 'image/gif'],
                        ['bmp', 'image/bmp', 'image/bmp'],
                        ['bmp', 'image/x-bmp', 'image/bmp'],
                        ['bmp', 'image/x-ms-bmp', 'image/bmp'],
                        ['tiff', 'image/tiff', 'image/tiff'],
                        ['tiff', 'image/tif', 'image/tiff'],
                        ['tiff', 'image/x-tif', 'image/tiff'],
                        ['tiff', 'IMAGE/X-TIFF; charset=UTF-8', 'image/tiff'],
                        ['wbmp', 'image/vnd.wap.wbmp', 'image/vnd.wap.wbmp'],
                        ['wbmp', 'image/wbmp', 'image/vnd.wap.wbmp'],
                ],
        ].combinations().collect { List values -> [values[0], values[1], values[2][0], values[2][1], values[2][2]] }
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
                [['mismatched image type', 'image/jpeg'], ['mismatched image type', 'image/jpg'],
                 ['mismatched image type', 'image/x-tiff'], ['mismatched image type', 'image/vnd.wap.wbmp'],
                 ['invalid image bytes', 'image/png'],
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

    def 'legacy MIME headers render safely without rewriting records for global badge=#globalBadge: #contentType'() {
        Map owner = createOwner(globalBadge)
        String base64 = Base64.encoder.encodeToString(png())
        String originalUri = "data:${contentType};base64,${base64}"
        CustomIcon icon = new CustomIcon(projectId: owner.projectId, globalBadgeId: owner.badgeId,
                filename: 'legacy.png', contentType: contentType, width: 48, height: 48, dataUri: originalUri)
        if (owner.projectId) {
            icon.projRefId = projDefRepo.findByProjectId(owner.projectId).id
        }
        customIconRepo.save(icon)
        SkillsService viewer = createService(getRandomUsers(1)[0])

        when:
        String css = stylesheet(viewer, owner)

        then:
        css.contains(".${owner.projectId ?: owner.badgeId}-legacypng {")
        css.contains("background-image: url(\"data:image/png;base64,${base64}\")")
        !css.contains('note=')
        !css.contains('charset=')
        !css.contains('outline')
        List<CustomIcon> stored = storedIcons(owner)
        stored.size() == 1
        stored[0].dataUri == originalUri
        stored[0].contentType == contentType

        where:
        [globalBadge, contentType] << [[false, true], [
                'IMAGE/PNG',
                'image/png;charset=UTF-8',
                'IMAGE/PNG; charset=UTF-8; note="safe, value"',
                'image/png; note=");}body{outline:7px solid red}/*"',
        ]].combinations()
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

    private byte[] apng() {
        // Two 2x3 RGB frames (red, then blue), including acTL, fcTL, and fdAT animation chunks.
        return Base64.decoder.decode('iVBORw0KGgoAAAANSUhEUgAAAAIAAAADCAIAAAA2iEnWAAAACGFjVEwAAAACAAAAAPONk3AAAAAaZmNUTAAAAAAAAAACAAAAAwAAAAAAAAAAAAEAAQAAXfroCQAAABBJREFUeJxj+M/AAEQMKBQARNAF+6TP3oAAAAAaZmNUTAAAAAEAAAACAAAAAwAAAAAAAAAAAAEAAQAAxokC3QAAABNmZEFUAAAAAnicY2Bg+A9GyBQAONwF+45S6KAAAAAASUVORK5CYII=')
    }
}
