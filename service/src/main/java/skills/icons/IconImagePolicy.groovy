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
package skills.icons

import groovy.transform.CompileStatic
import org.springframework.http.InvalidMediaTypeException
import org.springframework.http.MediaType
import skills.controller.exceptions.InvalidContentTypeException

import java.util.regex.Pattern

@CompileStatic
class IconImagePolicy {
    private static final Map<String, String> RASTER_FORMATS = [
            'image/png': 'png',
            'image/jpeg': 'jpeg',
            'image/gif': 'gif',
            'image/webp': 'webp',
            'image/bmp': 'bmp',
            'image/x-icon': 'ico',
            'image/vnd.microsoft.icon': 'ico',
    ].asImmutable()

    // Possessive repetition avoids recursive regex backtracking over large image payloads.
    private static final Pattern SAFE_DATA_URI = Pattern.compile('\\Adata:(?:' +
            RASTER_FORMATS.keySet().collect { String type -> Pattern.quote(type) }.join('|') +
            ');base64,(?:[A-Za-z0-9+/]{4})*+(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?\\z')

    static String canonicalContentType(String contentType) {
        if (!contentType) {
            throw new InvalidContentTypeException('An image content-type is required')
        }
        String canonical
        try {
            MediaType parsed = MediaType.parseMediaType(contentType)
            // Reconstruct the base MIME type; never carry client-supplied parameters into CSS.
            canonical = "${parsed.type}/${parsed.subtype}".toLowerCase(Locale.ROOT)
        } catch (InvalidMediaTypeException ignored) {
            throw new InvalidContentTypeException('Invalid image content-type')
        }
        if (!RASTER_FORMATS.containsKey(canonical)) {
            throw new InvalidContentTypeException('Unsupported image content-type')
        }
        return canonical
    }

    static boolean matchesImageFormat(String canonicalContentType, String formatName) {
        return formatName != null && formatName.equalsIgnoreCase(RASTER_FORMATS.get(canonicalContentType))
    }

    static boolean isSafeDataUri(String dataUri) {
        return dataUri != null && !dataUri.endsWith(';base64,') && SAFE_DATA_URI.matcher(dataUri).matches()
    }
}
