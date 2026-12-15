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
package skills.icons

import spock.lang.Specification
import skills.storage.model.CustomIcon

import javax.imageio.ImageIO
import javax.imageio.ImageReader

class CssGeneratorSpec extends Specification {

    def "generates css"(){

        String mockDataUri1 = "data:image/png;base64,YQ=="
        String mockDataUri2 = "data:image/jpeg;base64,YWI="

        CustomIcon icon1 = new CustomIcon(projectId: "proj", width: 48, height: 48, dataUri: mockDataUri1, filename: "file.png", id:  1)
        CustomIcon icon2 = new CustomIcon(projectId: "proj", width: 48, height: 48, dataUri: mockDataUri2, filename: "file2.jpg", id:  2)

        def icons = [icon1, icon2]

        when:
        String css = new CssGenerator().cssify(icons)

        then:
        css == '''.proj-filepng {\tbackground-image: url("''' + mockDataUri1 + '''");\tbackground-repeat: no-repeat;\tbackground-size: contain;\twidth: 48px;\theight: 48px;\tdisplay: inline-block;}.proj-file2jpg {\tbackground-image: url("''' + mockDataUri2 + '''");\tbackground-repeat: no-repeat;\tbackground-size: contain;\twidth: 48px;\theight: 48px;\tdisplay: inline-block;}'''
    }

    def "generates css no host"(){

        String mockDataUri1 = "data:image/png;base64,YQ=="
        String mockDataUri2 = "data:image/jpeg;base64,YWI="

        CustomIcon icon1 = new CustomIcon(projectId: "proj", width: 48, height: 48, dataUri: mockDataUri1, filename: "file.png", id:  1)
        CustomIcon icon2 = new CustomIcon(projectId: "proj", width: 48, height: 48, dataUri: mockDataUri2, filename: "file2.jpg", id:  2)

        def icons = [icon1, icon2]

        when:
        String css = new CssGenerator().cssify(icons)

        then:
        css == '''.proj-filepng {\tbackground-image: url("''' + mockDataUri1 + '''");\tbackground-repeat: no-repeat;\tbackground-size: contain;\twidth: 48px;\theight: 48px;\tdisplay: inline-block;}.proj-file2jpg {\tbackground-image: url("''' + mockDataUri2 + '''");\tbackground-repeat: no-repeat;\tbackground-size: contain;\twidth: 48px;\theight: 48px;\tdisplay: inline-block;}'''
    }

    def "generates empty css when empty icons"(){

        def icons = []

        when:
        String css = new CssGenerator().cssify(icons)

        then:
        css == ""
    }

    def 'omits unsafe stored URI #dataUri without suppressing valid icons'() {
        CustomIcon unsafe = new CustomIcon(projectId: 'proj', filename: 'unsafe.png', width: 48, height: 48, dataUri: dataUri)
        CustomIcon safe = new CustomIcon(projectId: 'proj', filename: 'safe.png', width: 48, height: 48, dataUri: 'data:image/png;base64,YQ==')

        expect:
        new CssGenerator().cssify([unsafe]) == ''
        new CssGenerator().cssify([unsafe, safe, unsafe]) == new CssGenerator().cssify([safe])

        where:
        dataUri << [
                null, '',
                'data:image/png;x=");}body{color:red}/*;base64,YQ==',
                'data:image/png;note="safe";base64,YQ=="',
                'data:image/png;charset=UTF-8;base64,Y Q==',
                'data:IMAGE/PNG;base64,YQ==");}body{color:red}/*',
                'data:image/png,YQ==',
                'data:;base64,YQ==',
                'data:image/png;note="safe";base64,',
                'data:image/svg+xml;base64,YQ==',
                'data:text/html;base64,YQ==',
                'https://example.com/image.png',
                'data:image/png;base64,',
                'data:image/png;base64,YQ',
                'data:image/png;base64,YQ===',
                'data:image/png;base64,Y=Q=',
                'data:image/png;base64,YQ==\n',
                'data:image/png;base64,Y Q==',
                'data:image/png;base64,YQ==");}body{color:red}/*',
                'data:image/png;base64,YQ==\\',
        ]
    }

    def 'allows canonical raster URI #mimeType with #base64'() {
        String uri = "data:${mimeType};base64,${base64}"
        CustomIcon icon = new CustomIcon(projectId: 'proj', filename: 'safe.png', width: 48, height: 48, dataUri: uri)

        expect:
        new CssGenerator().cssify([icon]).contains("background-image: url(\"${uri}\")")

        where:
        [mimeType, base64] << [['image/png', 'image/apng', 'image/jpeg', 'image/gif', 'image/webp', 'image/bmp', 'image/tiff',
                              'image/vnd.wap.wbmp', 'image/x-icon', 'image/vnd.microsoft.icon'],
                             ['YQ==', 'YWI=', 'YWJj', '+/8=']].combinations()
    }

    def 'normalizes legacy MIME header #contentType without changing the stored URI'() {
        String uri = "data:${contentType};base64,YQ=="
        CustomIcon icon = new CustomIcon(projectId: 'proj', filename: 'safe.png', width: 48, height: 48, dataUri: uri)
        CustomIcon canonical = new CustomIcon(projectId: 'proj', filename: 'safe.png', width: 48, height: 48,
                dataUri: 'data:image/png;base64,YQ==')

        expect:
        new CssGenerator().cssify([icon]) == new CssGenerator().cssify([canonical])
        icon.dataUri == uri

        where:
        contentType << [
                'IMAGE/PNG',
                'image/png;charset=UTF-8',
                'image/png;note="safe"',
                'IMAGE/PNG; charset=UTF-8; note="safe"',
                'image/png;note="safe, value"',
                'image/png;note=";base64,YQ=="',
                'image/png;note=");}body{color:red}/*"',
        ]
    }

    def 'supports MIME type #mimeType advertised by installed ImageIO readers'() {
        String canonicalContentType = IconImagePolicy.canonicalContentType(mimeType)
        CustomIcon icon = new CustomIcon(projectId: 'proj', filename: 'legacy', width: 48, height: 48,
                dataUri: "data:${mimeType};base64,YQ==")

        expect:
        new CssGenerator().cssify([icon]).contains("background-image: url(\"data:${canonicalContentType};base64,YQ==\")")
        ImageIO.getImageReadersByMIMEType(mimeType).every { ImageReader reader ->
            try {
                return IconImagePolicy.matchesImageFormat(canonicalContentType, reader.formatName)
            } finally {
                reader.dispose()
            }
        }

        where:
        mimeType << ImageIO.readerMIMETypes.toList().sort()
    }

    def 'normalizes legacy raster alias #contentType to #canonicalContentType'() {
        String uri = "data:${contentType};base64,YQ=="
        CustomIcon icon = new CustomIcon(projectId: 'proj', filename: 'safe', width: 48, height: 48, dataUri: uri)

        expect:
        new CssGenerator().cssify([icon]).contains("background-image: url(\"data:${canonicalContentType};base64,YQ==\")")
        icon.dataUri == uri

        where:
        contentType                               | canonicalContentType
        'image/x-png'                             | 'image/png'
        'IMAGE/X-PNG; note=");}body{color:red}/*"' | 'image/png'
        'IMAGE/APNG; charset=UTF-8'               | 'image/apng'
        'image/vnd.mozilla.apng'                 | 'image/apng'
        'IMAGE/VND.MOZILLA.APNG; note="safe"'     | 'image/apng'
        'image/jpg'                               | 'image/jpeg'
        'image/pjpeg'                             | 'image/jpeg'
        'image/x-bmp'                             | 'image/bmp'
        'image/x-ms-bmp'                          | 'image/bmp'
        'image/tif'                               | 'image/tiff'
        'image/x-tif'                             | 'image/tiff'
        'IMAGE/X-TIFF; charset=UTF-8'              | 'image/tiff'
        'image/wbmp'                              | 'image/vnd.wap.wbmp'
    }

    def 'handles large base64 payloads without regex stack overflow'() {
        String uri = "data:image/png;base64,${Base64.encoder.encodeToString(new byte[1024 * 1024])}"
        CustomIcon icon = new CustomIcon(projectId: 'proj', filename: 'large.png', width: 48, height: 48, dataUri: uri)

        expect:
        new CssGenerator().cssify([icon]).contains(uri)
        new CssGenerator().cssify([new CustomIcon(projectId: 'proj', filename: 'bad.png', dataUri: uri + '"')]) == ''
    }

    def 'handles null icon collection'() {
        expect:
        new CssGenerator().cssify(null) == ''
    }

}
