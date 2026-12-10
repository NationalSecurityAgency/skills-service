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
package skills.skillLoading.model

import com.fasterxml.jackson.annotation.JsonIgnore
import skills.controller.result.model.SkillDefGraphRes

class SkillDependencyInfo {

    List<SkillRelationship> dependencies
    List<SkillDefGraphRes> nextItems = []
    SkillDefGraphRes nextAvailableItem

    static class SkillRelationshipItem {
        @JsonIgnore
        Integer skillRefId
        String projectId
        String projectName
        String skillId
        String groupId
        String skillName
        String subjectId
        String type
    }

    static class SkillRelationship {
        @JsonIgnore
        boolean requiresNative
        SkillRelationshipItem skill
        SkillRelationshipItem dependsOn
        Boolean achieved
        Boolean crossProject = false
    }
}
