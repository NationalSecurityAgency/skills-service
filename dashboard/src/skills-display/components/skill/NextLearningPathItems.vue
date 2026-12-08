/*
Copyright 2026 SkillTree

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    https://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/
<script setup>
import { computed } from 'vue'
import { useDependencyNavigation } from '@/common-components/dependency/UseDependencyNavigation.js'

const props = defineProps({
  nextAvailableItem: { type: Object, default: null },
})
const navigation = useDependencyNavigation()
const nextItem = computed(() => props.nextAvailableItem?.achieved ? null : props.nextAvailableItem)
</script>

<template>
  <nav v-if="nextItem"
       aria-label="Learning path shortcuts"
       class="min-w-0 py-1 text-left"
       data-cy="nextLearningPathHint">
    <div class="flex items-center gap-2">
      <span class="flex size-12 shrink-0 items-center justify-center rounded-lg bg-violet-100 dark:bg-violet-950 text-violet-700 dark:text-violet-300" aria-hidden="true">
        <i class="fas fa-route text-2xl" />
      </span>
      <div class="min-w-0">
        <span class="block font-semibold sd-theme-primary-color">Up Next</span>
        <router-link :to="navigation.getRoute(nextItem, true)"
                      class="mt-0.5 flex items-center gap-2 rounded-sm text-sm sd-theme-primary-color no-underline! focus-visible:outline-2 focus-visible:outline-offset-2"
                     :aria-label="`Next in learning path, ${nextItem.type === 'Badge' ? 'badge' : 'skill'}: ${nextItem.name}`"
                     :data-cy="`nextLearningPathHintItem_${nextItem.skillId}`">
          <span class="min-w-0 break-words underline underline-offset-2">{{ nextItem.name }}</span>
          <i class="fas fa-arrow-right shrink-0" aria-hidden="true" />
        </router-link>
      </div>
    </div>
  </nav>
</template>
