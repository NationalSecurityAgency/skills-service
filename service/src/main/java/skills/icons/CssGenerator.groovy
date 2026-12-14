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

import groovy.transform.CompileStatic
import org.springframework.stereotype.Component
import skills.storage.model.CustomIcon

@Component
@CompileStatic
class CssGenerator {
    String cssify(Collection<CustomIcon> customIcons) {
        String css = ""

        customIcons?.each{
            // Stored icons predate upload validation; only interpolate a rebuilt, validated URI.
            String dataUri = IconImagePolicy.canonicalDataUri(it.dataUri)
            if (dataUri == null) {
                return
            }
            String cssClassName = IconCssNameUtil.getCssClass(it.projectId ?: it.globalBadgeId, it.filename)
            List<String> lines = []
            String cssClass = ".${cssClassName} {"
            lines.add(cssClass)
            lines.add("\tbackground-image: url(\"${dataUri}\");".toString())
            lines.add("\tbackground-repeat: no-repeat;")
            lines.add("\tbackground-size: contain;")
            lines.add("\twidth: ${it.width}px;".toString())
            lines.add("\theight: ${it.height}px;".toString())
            lines.add("\tdisplay: inline-block;")
            lines.add("}".toString())
            css += "${lines.join('')}"
        }

        return css
    }
}
