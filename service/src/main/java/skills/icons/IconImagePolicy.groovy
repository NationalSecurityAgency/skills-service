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
            'image/apng': 'png',
            'image/jpeg': 'jpeg',
            'image/gif': 'gif',
            'image/webp': 'webp',
            'image/bmp': 'bmp',
            'image/tiff': 'tiff',
            'image/vnd.wap.wbmp': 'wbmp',
            'image/x-icon': 'ico',
            'image/vnd.microsoft.icon': 'ico',
    ].asImmutable()

    private static final Map<String, String> MIME_ALIASES = [
            'image/x-png': 'image/png',
            'image/vnd.mozilla.apng': 'image/apng',
            'image/jpg': 'image/jpeg',
            'image/pjpeg': 'image/jpeg',
            'image/x-bmp': 'image/bmp',
            'image/x-ms-bmp': 'image/bmp',
            'image/tif': 'image/tiff',
            'image/x-tif': 'image/tiff',
            'image/x-tiff': 'image/tiff',
            'image/wbmp': 'image/vnd.wap.wbmp',
    ].asImmutable()

    // Possessive repetition avoids recursive regex backtracking over large image payloads.
    private static final Pattern BASE64_PAYLOAD = Pattern.compile(
            '\\A(?:[A-Za-z0-9+/]{4})*+(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?\\z')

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
        canonical = MIME_ALIASES.get(canonical) ?: canonical
        if (!RASTER_FORMATS.containsKey(canonical)) {
            throw new InvalidContentTypeException('Unsupported image content-type')
        }
        return canonical
    }

    static boolean matchesImageFormat(String canonicalContentType, String formatName) {
        // The JDK TIFF reader reports "tif"; other readers may report "tiff".
        String canonicalFormat = formatName?.equalsIgnoreCase('tif') ? 'tiff' : formatName
        return canonicalFormat != null && canonicalFormat.equalsIgnoreCase(RASTER_FORMATS.get(canonicalContentType))
    }

    static String canonicalDataUri(String dataUri) {
        if (!dataUri?.startsWith('data:')) {
            return null
        }
        int separator = dataUri.lastIndexOf(';base64,')
        if (separator < 5) {
            return null
        }
        String payload = dataUri.substring(separator + ';base64,'.length())
        if (payload.isEmpty() || !BASE64_PAYLOAD.matcher(payload).matches()) {
            return null
        }
        try {
            // Legacy records retain the original MIME header. Rebuild it rather than emitting it.
            String contentType = canonicalContentType(dataUri.substring(5, separator))
            return "data:${contentType};base64,${payload}"
        } catch (InvalidContentTypeException ignored) {
            return null
        }
    }
}
