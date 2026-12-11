/*
 * Copyright 2024 SkillTree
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
import { useRoute, useRouter } from 'vue-router'
import { useSkillsDisplayInfo } from '@/skills-display/UseSkillsDisplayInfo.js'
import SkillType from '@/common-components/utilities/SkillType.js'
import { useDependencyNavigation } from '@/common-components/dependency/UseDependencyNavigation.js'

export const useNavToSkillUtil = () => {

  const route = useRoute()
  const router = useRouter()
  const displayInfo = useSkillsDisplayInfo()
  const dependencyNavigation = useDependencyNavigation()

  const getRoute = (item) => {
    if (!item?.skillId || item.isThisSkill || item.isThisBadge) return null
    if (!SkillType.isSkill(item.type) || !item.isCrossProject) {
      return dependencyNavigation.getRoute(item, true)
    }

    const { badgeId, subjectId, skillId } = route.params
    return {
      name: displayInfo.getContextSpecificRouteName(badgeId ? 'crossProjectSkillDetailsUnderBadge' : 'crossProjectSkillDetails'),
      params: {
        ...(badgeId ? { badgeId } : { subjectId, skillId }),
        crossProjectId: item.projectId,
        dependentSkillId: item.skillId,
      },
    }
  }

  const navigateToSkill = (item) => {
    const destination = getRoute(item)
    if (destination) return router.push(destination)
  }

  return { getRoute, navigateToSkill }
}
