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
package skills.services

import groovy.transform.CompileStatic
import org.apache.commons.lang3.StringUtils
import skills.controller.exceptions.ErrorCode
import skills.controller.exceptions.SkillException
import skills.controller.exceptions.SkillsValidator

import java.util.regex.Pattern

@CompileStatic
class IdFormatValidator {
    private static final Pattern ASCII_ID = Pattern.compile('[A-Za-z0-9_]+')

    static void validateAsciiId(String id, String label, String projectId = null) {
        SkillsValidator.isTrue(id != null && ASCII_ID.matcher(id).matches() && !id.equalsIgnoreCase('undefined'),
                "${label} must contain only ASCII letters, digits, and underscores and must not be 'undefined'.", projectId)
    }

    static void validate(String id, Boolean allowPercent=false) {
        if (id?.equalsIgnoreCase("undefined")) {
            throw new SkillException("Bad Id [$id] - this is not an allowed value.", null, null, ErrorCode.BadParam)
        }
        if (!isAlphanumericOrUnderscoreOrPercent(id, allowPercent)) {
            throw new SkillException("Bad Id [$id] - must be alpha numeric - no spaces or special characters.")
        }
    }

    private static boolean isAlphanumericOrUnderscoreOrPercent(final CharSequence cs, final Boolean allowPercent) {
        if (StringUtils.isEmpty(cs)) {
            return false;
        }
        final int sz = cs.length();
        for (int i = 0; i < sz; i++) {
            char checkMe = cs.charAt(i)
            if (!Character.isLetterOrDigit(checkMe) && checkMe != '_' && (!allowPercent || checkMe != '%')) {
                return false;
            }
        }
        return true;
    }
}
