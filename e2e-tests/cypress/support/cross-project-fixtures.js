/*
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

export const createCrossProjectContext = () => {
    cy.request('POST', '/app/projects/proj1', {
        projectId: 'proj1',
        name: 'Project 1'
    });
    cy.request('POST', '/admin/projects/proj1/subjects/subj1', {
        projectId: 'proj1',
        subjectId: 'subj1',
        name: 'Interesting Subject 1',
    });

    cy.request('POST', `/admin/projects/proj1/subjects/subj1/skills/skill1`, {
        projectId: 'proj1',
        subjectId: 'subj1',
        skillId: `skill1`,
        name: `Very Great Skill # 1`,
        pointIncrement: '1500',
        numPerformToCompletion: '10',
    });

    cy.request('POST', '/app/projects/proj2', {
        projectId: 'proj2',
        name: 'Project 2'
    });
};

export const createSharedSkills = () => {
    cy.createProject(1, { name: 'Project 1' });
    cy.createProject(2, { name: 'Project 2' });
    cy.createSubject(1, 1);
    cy.createSubject(2, 1);
    for (let skill = 1; skill <= 6; skill += 1) {
        cy.createSkill(1, 1, skill, { name: `Shared Skill ${skill}` });
        cy.request('PUT', `/admin/projects/proj1/skills/skill${skill}/shared/projects/proj2`);
    }
    cy.createSkill(2, 1, 1, { name: 'Local destination skill' });
};

export const visitLearningPath = (project = 1, savedSorts = {}) => {
    cy.visit(`/administrator/projects/proj${project}/learning-path`, {
        onBeforeLoad(win) {
            win.localStorage.setItem('sharedSkillsTable-pageSize', '5');
            win.localStorage.setItem('sharedWithMeSkillsTable-pageSize', '5');
            Object.entries(savedSorts).forEach(([key, value]) => {
                win.localStorage.setItem(key, JSON.stringify(value));
            });
        },
    });
};
