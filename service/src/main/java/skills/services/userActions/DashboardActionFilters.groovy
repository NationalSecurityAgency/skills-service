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
package skills.services.userActions

import groovy.transform.CompileStatic
import skills.controller.exceptions.QuizValidator
import skills.controller.exceptions.SkillsValidator

@CompileStatic
class DashboardActionFilters {

    static DashboardItem parseItemFilter(String itemFilter, String projectId = null) {
        return parse(DashboardItem, itemFilter, "itemFilter", projectId, null)
    }

    static DashboardAction parseActionFilter(String actionFilter, String projectId = null) {
        return parse(DashboardAction, actionFilter, "actionFilter", projectId, null)
    }

    static DashboardItem parseQuizItemFilter(String itemFilter, String quizId) {
        return parse(DashboardItem, itemFilter, "itemFilter", null, quizId)
    }

    static DashboardAction parseQuizActionFilter(String actionFilter, String quizId) {
        return parse(DashboardAction, actionFilter, "actionFilter", null, quizId)
    }

    private static <T extends Enum<T>> T parse(Class<T> type, String value, String paramName, String projectId, String quizId) {
        if (!value) {
            return null
        }
        T res = type.enumConstants.find { it.name() == value }
        String msg = "Unsupported ${paramName} value, provided=[${value}]"
        if (quizId) {
            QuizValidator.isTrue(res != null, msg, quizId)
        } else {
            SkillsValidator.isTrue(res != null, msg, projectId)
        }
        return res
    }
}
