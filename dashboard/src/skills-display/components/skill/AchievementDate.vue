/*
Copyright 2024 SkillTree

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
import dayjs from 'dayjs'
import { useTimeUtils } from '@/common-components/utilities/UseTimeUtils.js'

const props = defineProps({
  date: { type: [String, Number, Date], required: true },
  mostRecentlyPerformedOn: { type: [String, Number, Date], default: null },
})
const timeUtils = useTimeUtils()
const showRetention = computed(() => props.mostRecentlyPerformedOn != null && dayjs(props.mostRecentlyPerformedOn).isAfter(dayjs(props.date)))
</script>

<template>
  <div class="" data-cy="achievementDate">
    <div class="">
      <div class="flex">
        <Avatar icon="fa fa-medal" class="mr-2" size="large" :pt="{icon: { class: 'text-green-600!' }}"/>
        <div class="">
          <div>
            <span v-if="showRetention"><strong>Initially Achieved</strong> on </span>
            <span v-else>Achieved on </span>
            <Tag severity="secondary" data-cy="achievementOn">{{ timeUtils.formatDate(date, 'MMMM Do YYYY') }}</Tag>
            <span class="text-muted-color text-sm skills-theme-secondary-color"
                  :class="showRetention ? 'ml-2 inline-block' : 'block'" data-cy="timePassed">
              {{ timeUtils.relativeTime(date) }}
            </span>
          </div>
          <div v-if="showRetention" class="mt-1">
            <span><strong>Retained</strong> on </span>
            <Tag severity="secondary" data-cy="retainedOn">{{ timeUtils.formatDate(mostRecentlyPerformedOn, 'MMMM Do YYYY') }}</Tag>
            <span class="ml-2 inline-block text-muted-color text-sm skills-theme-secondary-color" data-cy="retainedTimePassed">
              {{ timeUtils.relativeTime(mostRecentlyPerformedOn) }}
            </span>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>

</style>
