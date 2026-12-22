/*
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
import axios from 'axios';
import { useRoute } from 'vue-router';
import { useSkillsDisplayAttributesState } from '@/skills-display/stores/UseSkillsDisplayAttributesState.js'
import SkillsClientPath from '@/router/SkillsClientPath.js'

export const useDescriptionValidatorService = () => {

  const route = useRoute()
  const displayAttributes = useSkillsDisplayAttributesState()

    const validationPath = (operation, body) => {
        // The iframe uses a memory router; its document path identifies the embedded client.
        if (SkillsClientPath.isSkillsClientPath() && !body.quizId) {
            body.projectId = body.projectId || displayAttributes.projectId
            return `/api/projects/${encodeURIComponent(displayAttributes.projectId)}/validation/${operation}`
        }
        return `/api/validation/${operation}`
    }

    const getBody = (description, enableProjectIdParam = true, useProtectedCommunityValidator = null, enableQuizIdParam = true) => {
        return {
            value: description,
            projectId: enableProjectIdParam ? route.params.projectId : null,
            useProtectedCommunityValidator,
            quizId: enableQuizIdParam ? route.params.quizId : null
        };
    }

    const validateDescription = (description, enableProjectIdParam = true, useProtectedCommunityValidator = null, enableQuizIdParam = true) => {
        const body = getBody(description, enableProjectIdParam, useProtectedCommunityValidator, enableQuizIdParam)
        return axios.post(validationPath('description', body), body).then((result) => result.data);
    }

    const validateDescriptionWithIdsProvided = (description, projectId = null, quizId = null, useProtectedCommunityValidator = null, globalBadgeId = null) => {
        const body = {
            value: description,
            projectId,
            useProtectedCommunityValidator,
            quizId,
            globalBadgeId
        }
        return axios.post(validationPath('description', body), body).then((result) => result.data);
    }

    const addPrefixToInvalidParagraphs = (description, prefix, enableProjectIdParam = true, useProtectedCommunityValidator = null, enableQuizIdParam = true) => {
        const body = getBody(description, enableProjectIdParam, useProtectedCommunityValidator, enableQuizIdParam)
        body.prefix = prefix
        return axios.post(validationPath('addPrefixToInvalidParagraphs', body), body).then((result) => result.data);
    }

    const attachmentsNotAllowed = (value) => {
        if (!value) {
            return true
        }
        const markdownLinkRegex = /\[[^\]]*\]\(([^)]+)\)/g
        let match
        while ((match = markdownLinkRegex.exec(value)) !== null) {
            const link = match[1].trim()
            if (link.startsWith('/api/download')) {
                return false
            }
        }
        return true
    }

    return {
        validateDescription,
        validateDescriptionWithIdsProvided,
        attachmentsNotAllowed,
        addPrefixToInvalidParagraphs
    }
};
