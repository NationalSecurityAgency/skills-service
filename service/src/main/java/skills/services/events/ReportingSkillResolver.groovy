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
package skills.services.events

import groovy.transform.CompileStatic
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component
import skills.storage.model.SkillDef
import skills.storage.model.SkillDefMin
import skills.storage.model.SkillDefParent
import skills.storage.repos.SkillEventsSupportRepo

import java.util.function.Function

@Component
@CompileStatic
class ReportingSkillResolver {

    @Autowired
    SkillEventsSupportRepo skillEventsSupportRepo

    SkillDefMin resolve(SkillDefMin skill) {
        if (skill?.selfReportingType && skill.copiedFrom != null) {
            return resolveSource(skill.copiedFrom, skillEventsSupportRepo::findBySkillRefId)
        }
        return skill
    }

    Map<Integer, String> resolveApprovalProjectIds(List<? extends SkillDefParent> skills) {
        List<? extends SkillDefParent> approvalSkills = skills.findAll { SkillDefParent skill ->
            skill.selfReportingType == SkillDef.SelfReportingType.Approval &&
                    (skill.enabled == null || Boolean.valueOf(skill.enabled))
        }

        // A skill reused within the importing project can point to the catalog copy first.
        // Fetch each level of the source chain together rather than looking up each skill separately.
        Map<Integer, SkillDefMin> sourcesById = [:]
        Set<Integer> sourceIds = approvalSkills.collect { it.copiedFrom }.findAll { it != null }.toSet()
        while (sourceIds) {
            List<SkillDefMin> sources = skillEventsSupportRepo.findBySkillRefIds(sourceIds)
            sources.each { SkillDefMin source -> sourcesById[source.id] = source }
            sourceIds = sources.collect { it.copiedFrom }.findAll { it != null && !sourcesById.containsKey(it) }.toSet()
        }

        Map<Integer, String> projectIdsBySkill = [:]
        approvalSkills.each { SkillDefParent skill ->
            if (skill.copiedFrom == null) {
                projectIdsBySkill[skill.id] = skill.projectId
            } else {
                SkillDefMin source = resolveSource(skill.copiedFrom, sourcesById::get)
                if (source?.selfReportingType == SkillDef.SelfReportingType.Approval) {
                    projectIdsBySkill[skill.id] = source.projectId
                }
            }
        }
        return projectIdsBySkill
    }

    private static SkillDefMin resolveSource(Integer sourceId, Function<Integer, SkillDefMin> findSource) {
        SkillDefMin source = findSource.apply(sourceId)
        while (source?.copiedFrom != null) {
            source = findSource.apply(source.copiedFrom)
        }
        return source
    }
}
