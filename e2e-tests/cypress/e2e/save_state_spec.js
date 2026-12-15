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
describe('Save State Tests', () => {
  const descriptionInput = '[data-cy="markdownEditorInput"] .toastui-editor-ww-container [contenteditable="true"]';
  const questionInput = `[data-cy="questionText"] ${descriptionInput}`;

  const pasteDescription = (description, input = descriptionInput) => {
    cy.get(input).should('be.visible').click().then(($editor) => {
      const editor = $editor[0];
      const win = editor.ownerDocument.defaultView;
      const clipboardData = new win.DataTransfer();
      clipboardData.setData('text/plain', description);
      editor.dispatchEvent(new win.ClipboardEvent('paste', { clipboardData, bubbles: true, cancelable: true }));
    });
  };

  const appendEditorText = (text, input = descriptionInput) => {
    cy.get(input).focus();
    cy.get(input).should('be.focused').type(`{moveToEnd}${text}`);
  };

  const waitForDraft = (draftId, expectedFields) => {
    // Form values can be visible before the complete draft reaches IndexedDB.
    const matchesDraft = (draft) => expectedFields === null
      ? draft === undefined
      : Cypress._.isMatch(draft, expectedFields);
    const errorMsg = expectedFields === null
      ? `Expected ${draftId} to be discarded`
      : `Expected ${draftId} to save ${Object.keys(expectedFields).join(', ')} before navigating`;
    cy.window().then((win) => {
      cy.waitUntil(() => new Cypress.Promise((resolve, reject) => {
        const open = win.indexedDB.open('keyval-store');
        open.onupgradeneeded = () => open.transaction.abort();
        open.onerror = () => open.error.name === 'AbortError' ? resolve(matchesDraft(undefined)) : reject(open.error);
        open.onsuccess = () => {
          const db = open.result;
          const read = db.transaction('keyval').objectStore('keyval').get(draftId);
          read.onerror = () => { db.close(); reject(read.error); };
          read.onsuccess = () => {
            db.close();
            resolve(matchesDraft(read.result));
          };
        };
      }), { errorMsg });
    });
  };

  beforeEach(() => {
    cy.createProject(1, { name: "proj1" })
    cy.createSubject(1, 1, { name: "Subject 1" })
  });

  it('Saves and discards new badge state', () => {
    cy.intercept('GET', '/admin/projects/proj1/badges').as('loadBadges');
    cy.visit('/administrator/projects/proj1/badges');
    cy.wait('@loadBadges');
    cy.get('[data-cy="btn_Badges"]').click()

    cy.get('[data-cy="name"]').type('New Badge');
    pasteDescription('test description');
    cy.get(descriptionInput).should('have.text', 'test description');
    waitForDraft('newBadgeDialog', { name: 'New Badge', description: 'test description' });

    cy.visit('/administrator/projects/proj1/badges');
    cy.wait('@loadBadges');
    cy.get('[data-cy="btn_Badges"]').click()

    cy.get('[data-cy="name"]').should('have.value', 'New Badge');
    cy.get(descriptionInput).should('have.text', 'test description');
    cy.get('[data-cy=closeDialogBtn]').click();
    cy.get('[data-cy=closeDialogBtn]').should('not.exist');
    waitForDraft('newBadgeDialog', null);

    cy.get('[data-cy="btn_Badges"]').click()

    cy.get('[data-cy="name"]').should('have.value', '');
    cy.get(descriptionInput).should('have.text', '');
  })

  it('Saves and discards edit badge state', () => {
    cy.createBadge(1, 1, { name: 'New Badge', description: 'test description' });
    cy.intercept('GET', '/admin/projects/proj1/badges').as('loadBadges');
    cy.visit('/administrator/projects/proj1/badges');
    cy.wait('@loadBadges');

    cy.get('[data-cy="editBtn"]').click()
    cy.get('[data-cy="name"]').should('have.value', 'New Badge');
    cy.get('[data-cy="name"]').type(' Edit');
    cy.get(descriptionInput).should('have.text', 'test description');
    appendEditorText(' edit');
    cy.get('[data-cy="name"]').should('have.value', 'New Badge Edit');
    cy.get(descriptionInput).should('have.text', 'test description edit');
    waitForDraft('badge1', { name: 'New Badge Edit', description: 'test description edit' });

    cy.visit('/administrator/projects/proj1/badges');
    cy.wait('@loadBadges');

    cy.get('[data-cy="editBtn"]').click()
    cy.get('[data-cy="name"]').should('have.value', 'New Badge Edit');
    cy.get(descriptionInput).should('have.text', 'test description edit');
    cy.get('[data-cy=closeDialogBtn]').click();
    cy.get('[data-cy=closeDialogBtn]').should('not.exist');
    waitForDraft('badge1', null);

    cy.get('[data-cy="editBtn"]').click()
    cy.get('[data-cy="name"]').should('have.value', 'New Badge');
    cy.get(descriptionInput).should('have.text', 'test description');
  })

  it('Saves and discards new project state', () => {
    const description = 'test description';
    cy.intercept('GET', '/app/projects')
       .as('loadProjects');
    cy.visit('/administrator/');
    cy.wait('@loadProjects');

    cy.get('[data-cy="newProjectButton"]').click();
    cy.get('[data-cy="projectName"]').type('Test Project')
    pasteDescription(description);
    cy.get(descriptionInput).should('have.text', description);
    waitForDraft('newProjectDialog', { projectName: 'Test Project', description });

    cy.visit('/administrator/');
    cy.wait('@loadProjects');

    cy.get('[data-cy="newProjectButton"]').click();
    cy.get('[data-cy="projectName"]').should('have.value', 'Test Project');
    cy.get(descriptionInput).should('have.text', description);
    cy.get('[data-cy=closeDialogBtn]').click();

    cy.get('[data-cy="newProjectButton"]').click();
    cy.get('[data-cy="projectName"]').should('have.value', '');
    cy.get(descriptionInput).should('have.text', '');
  })

  describe('New project draft with HTML in Markdown mode', () => {
    const description = [
      '<h1>(U//FOUO) Lorem Ipsum Reference Guide</h1>',
      '',
      '',
      '<h2>(U//FOUO) Table of Contents</h2>',
      ' <ul>',
      '   <li><a>(U//FOUO) Section 1: Lorem Ipsum Overview</a></li>',
      '   <li><a>(U//FOUO) Section 2: Historical Background</a></li>',
      '  <li><a>(U//FOUO) Section 3: Core COncepts</a></li>',
      '   <li><a>(U//FOUO) Section 4: Common Applications</a></li>',
      '   <li><a>(U//FOUO) Section 5: Implementation Guidance</a></li>',
      '   <li><a>(U//FOUO) Section 6: Additional Resources</a></li>',
      '</ul>',
      '', '', '', '', '',
      '<h2>(U//FOUO) Section 1: Lorem Ipsum Overview</h2>',
      '',
      ' <p>',
      '   (U//FOUO) Lorem ipsum dolor sit amet, consectetur adipiscing elit. Praesent',
      '   vestibulum, magna at faucibus tincidunt, neque sem interdum arcu, vitae',
      '   sodales mi lectus sit amet magna.',
      ' </p>',
      '',
      ' <p>',
      '  (U//FOUO) Curabitur suscipit, risus vel commodo pretium, neque lorem luctus enim,',
      '   vitae tincidunt mauris nisl non arcu. Integer tincidunt, massa sed feugiat',
      '   ullamcorper, justo tortor aliquam justo, at dignissim magna risus viae',
      '   libero.',
      ' </p>',
      '',
      ' <p>',
      '   (U//FOUO) Vivamus consequat lorem sed lorem placerat, vitae egestas lectus finibus.',
      '   Donec non urna sed libero porttitor volutpat. Suspendisse potenti.',
      ' </p>',
      '',
      ' <p><a>(U//FOUO) Back to top</a></p>',
    ].join('\n');
    const modeSwitch = '[data-cy="markdownEditorInput"] .toastui-editor-mode-switch .tab-item';
    const markdownInput = '[data-cy="markdownEditorInput"] .toastui-editor-md-container [contenteditable="true"]';

    const assertFormattedDescription = () => {
      cy.get(descriptionInput).should('be.visible');
      cy.contains(`${descriptionInput} h1`, '(U//FOUO) Lorem Ipsum Reference Guide').should('be.visible');
      cy.get(`${descriptionInput} li`).should('have.length', 6);
      cy.contains(`${descriptionInput} p`, '(U//FOUO) Back to top').should('be.visible');
    };

    beforeEach(() => {
      cy.visit('/administrator/');
      cy.get('[data-cy="newProjectButton"]').click();
      cy.get('[data-cy="projectName"]').type('HTML Draft');
      cy.contains(modeSwitch, 'Markdown').click();
      pasteDescription(description, markdownInput);
      cy.get(markdownInput).should('contain.text', '<p><a>(U//FOUO) Back to top</a></p>');
    });

    it('switches to WYSIWYG after pasting HTML into the new project description', () => {
      cy.contains(modeSwitch, 'WYSIWYG').click();
      assertFormattedDescription();
    });

    it('restores the pasted project description in WYSIWYG after a reload', () => {
      waitForDraft('newProjectDialog', { projectName: 'HTML Draft', description });
      cy.reload();
      cy.get('[data-cy="newProjectButton"]').click();
      cy.get('[data-cy="projectName"]').should('have.value', 'HTML Draft');
      assertFormattedDescription();
    });
  });

  it('Saves and discards edit project state', () => {
    cy.intercept('GET', '/app/projects')
       .as('loadProjects');
    cy.visit('/administrator/');
    cy.wait('@loadProjects');

    cy.get('[data-cy="editProjBtn"]').click();
    cy.get('[data-cy="projectName"]').type(' With Edits')
    pasteDescription('description with edits');
    cy.get(descriptionInput).should('have.text', 'description with edits');
    waitForDraft('editProjectDialog-proj1', { projectName: 'proj1 With Edits', description: 'description with edits' });

    cy.visit('/administrator/');
    cy.wait('@loadProjects');

    cy.get('[data-cy="editProjBtn"]').click();
    cy.get('[data-cy="projectName"]').should('have.value', 'proj1 With Edits');
    cy.get(descriptionInput).should('have.text', 'description with edits');
    cy.get('[data-cy=closeDialogBtn]').click();

    cy.get('[data-cy="editProjBtn"]').click();
    cy.get('[data-cy="projectName"]').should('have.value', 'proj1');
    cy.get(descriptionInput).should('have.text', '');
  })

  it('Saves and discards copy project state', () => {
    cy.intercept('GET', '/app/projects')
       .as('loadProjects');
    cy.visit('/administrator/');
    cy.wait('@loadProjects');

    cy.get('[data-cy="projectCard_proj1"] [data-cy="copyProjBtn"]').click();
    cy.get('[data-cy="projectName"]').type('Copy Proj With Edits')
    cy.get('[data-cy="projectName"]').should('have.value', 'Copy Proj With Edits');
    cy.get('[data-cy="markdownEditorInput"]').should('not.exist')
    waitForDraft('copyProjectModal', { projectName: 'Copy Proj With Edits' });

    cy.visit('/administrator/');
    cy.wait('@loadProjects');

    cy.get('[data-cy="projectCard_proj1"] [data-cy="copyProjBtn"]').click();
    cy.get('[data-cy="projectName"]').should('have.value', 'Copy Proj With Edits');
    cy.get('[data-cy="markdownEditorInput"]').should('not.exist')
    cy.get('[data-cy=closeDialogBtn]').click();

    cy.get('[data-cy="projectCard_proj1"] [data-cy="copyProjBtn"]').click();
    cy.get('[data-cy="projectName"]').should('have.value', '');
    cy.get('[data-cy="markdownEditorInput"]').should('not.exist')
  })

  it('Saves and discards new skill state', () => {
    cy.intercept({
      method: 'GET',
      url: '/admin/projects/proj1/subjects/subj1'
    }).as('loadSubject');

    cy.visit('/administrator/projects/proj1/subjects/subj1');
    cy.wait('@loadSubject');

    cy.openNewSkillDialog()
    cy.get('[data-cy="skillName"]').type('Skill One')
    cy.get(descriptionInput).type('test description');
    cy.get('[data-cy="pointIncrement"]').type('{selectall}11');
    cy.get('[data-cy="numPerformToCompletion"]').type('{selectall}11');
    cy.get('[data-cy="timeWindowInput"] [data-pc-section="togglebutton"]').click()
    cy.get('[data-cy=timeWindowCheckbox]').click()
    cy.get('[data-cy="pointIncrementIntervalHrs"] input').type('{selectall}11');
    cy.get('[data-cy="pointIncrementIntervalMins"] input').type('{selectall}11');
    cy.get('[data-cy="numPointIncrementMaxOccurrences"] input').type('{selectall}11');
    cy.get('[data-cy=selfReportEnableCheckbox]').click()
    waitForDraft('newSkillDialog', {
      skillName: 'Skill One', description: 'test description', pointIncrement: 11, numPerformToCompletion: 11,
      timeWindowEnabled: true, pointIncrementIntervalHrs: 11, pointIncrementIntervalMins: 11,
      numPointIncrementMaxOccurrences: 11, selfReportingEnabled: true,
    });

    cy.visit('/administrator/projects/proj1/subjects/subj1');
    cy.wait('@loadSubject');

    cy.openNewSkillDialog();
    cy.get('[data-cy="skillName"]').should('have.value', 'Skill One');
    cy.get(descriptionInput).should('have.text', 'test description');
    cy.get('[data-cy="pointIncrement"] [data-pc-name="pcinputtext"]').should('have.value', '11');
    cy.get('[data-cy="numPerformToCompletion"] [data-pc-name="pcinputtext"]').should('have.value', '11');
    cy.get('[data-cy="pointIncrementIntervalHrs"] [data-pc-name="pcinputtext"]').should('have.value', '11');
    cy.get('[data-cy="pointIncrementIntervalMins"] [data-pc-name="pcinputtext"]').should('have.value', '11');
    cy.get('[data-cy="numPointIncrementMaxOccurrences"] [data-pc-name="pcinputtext"]').should('have.value', '11');
    cy.get('[data-cy="selfReportEnableCheckbox"] input').should('be.checked');
    cy.get('[data-cy=closeDialogBtn]').click();

    cy.openNewSkillDialog();
    cy.get('[data-cy="skillName"]').should('have.value', '');
    cy.get(descriptionInput).should('have.text', '');
    cy.get('[data-cy="pointIncrement"] [data-pc-name="pcinputtext"]').should('have.value', '100');
    cy.get('[data-cy="numPerformToCompletion"] [data-pc-name="pcinputtext"]').should('have.value', '1');
    cy.get('[data-cy="pointIncrementIntervalHrs"] [data-pc-name="pcinputtext"]').should('have.value', '8');
    cy.get('[data-cy="pointIncrementIntervalMins"] [data-pc-name="pcinputtext"]').should('have.value', '0');
    cy.get('[data-cy="numPointIncrementMaxOccurrences"] [data-pc-name="pcinputtext"]').should('have.value', '1');
    cy.get('[data-cy="selfReportEnableCheckbox"]  input').should('not.be.checked');
  })

  it('Saves and discards edit skill state', () => {
    cy.createSkill(1, 1, 1, {
      skillId: 'SkillOneSkill', name: 'Skill One', description: 'test description', pointIncrement: 11,
      numPerformToCompletion: 11, pointIncrementInterval: 11 * 60 + 11,
      numMaxOccurrencesIncrementInterval: 11, selfReportingType: 'Approval',
    });
    cy.intercept({
      method: 'GET',
      url: '/admin/projects/proj1/subjects/subj1'
    }).as('loadSubject');

    cy.visit('/administrator/projects/proj1/subjects/subj1');
    cy.wait('@loadSubject');

    cy.get('[data-cy=editSkillButton_SkillOneSkill]').click();
    cy.get('[data-cy="skillName"]').should('have.value', 'Skill One');
    cy.get('[data-cy="skillName"]').type(' Two Three')
    cy.get(descriptionInput).should('have.text', 'test description');
    appendEditorText(' for storage');
    cy.get('[data-cy="pointIncrement"] input').type('22');
    cy.get('[data-cy="numPerformToCompletion"] input').type('22');
    cy.get('[data-cy="timeWindowInput"] [data-pc-section="togglebutton"]').click();
    cy.get('[data-cy="pointIncrementIntervalHrs"] input').type('22');
    cy.get('[data-cy="pointIncrementIntervalMins"] input').type('22');
    cy.get('[data-cy="numPointIncrementMaxOccurrences"] input').type('22');
    waitForDraft('editSkillDialog-proj1-SkillOneSkill', {
      skillName: 'Skill One Two Three', description: 'test description for storage', pointIncrement: 1122,
      numPerformToCompletion: 1122, pointIncrementIntervalHrs: 1122, pointIncrementIntervalMins: 1122,
      numPointIncrementMaxOccurrences: 1122,
    });

    cy.visit('/administrator/projects/proj1/subjects/subj1');
    cy.wait('@loadSubject');

    cy.get('[data-cy=editSkillButton_SkillOneSkill]').click();
    cy.get('[data-cy="skillName"]').should('have.value', 'Skill One Two Three');
    cy.get(descriptionInput).should('have.text', 'test description for storage');
    cy.get('[data-cy="pointIncrement"] input').should('have.value', '1,122');
    cy.get('[data-cy="numPerformToCompletion"] input').should('have.value', '1,122');
    cy.get('[data-cy="pointIncrementIntervalHrs"] input').should('have.value', '1,122');
    cy.get('[data-cy="pointIncrementIntervalMins"] input').should('have.value', '1,122');
    cy.get('[data-cy="numPointIncrementMaxOccurrences"] input').should('have.value', '1,122');

    cy.get('[data-cy=closeDialogBtn]').click();

    cy.get('[data-cy=editSkillButton_SkillOneSkill]').click();
    cy.get('[data-cy="skillName"]').should('have.value', 'Skill One');
    cy.get(descriptionInput).should('have.text', 'test description');
    cy.get('[data-cy="pointIncrement"] input').should('have.value', '11');
    cy.get('[data-cy="numPerformToCompletion"] input').should('have.value', '11');
    cy.get('[data-cy="pointIncrementIntervalHrs"] input').should('have.value', '11');
    cy.get('[data-cy="pointIncrementIntervalMins"] input').should('have.value', '11');
    cy.get('[data-cy="numPointIncrementMaxOccurrences"] input').should('have.value', '11');
  })

  it('Saves and discards copy skill state', () => {
    cy.createSkill(1, 1, 1, {
      skillId: 'SkillOneSkill', name: 'Skill One', description: 'test description', numPerformToCompletion: 1,
    });
    cy.intercept({
      method: 'GET',
      url: '/admin/projects/proj1/subjects/subj1'
    }).as('loadSubject');

    cy.visit('/administrator/projects/proj1/subjects/subj1');
    cy.wait('@loadSubject');

    cy.get('[data-cy=copySkillButton_SkillOneSkill]').click();
    cy.get('[data-cy="skillName"]').should('have.value', 'Copy of Skill One');
    cy.get('[data-cy="skillName"]').type(' Two Three')
    cy.get(descriptionInput).should('have.text', 'test description');
    appendEditorText(' for storage');
    cy.get(descriptionInput).should('have.text', 'test description for storage');
    waitForDraft('copySkillDialog-proj1-SkillOneSkill', {
      skillName: 'Copy of Skill One Two Three', description: 'test description for storage',
    });

    cy.visit('/administrator/projects/proj1/subjects/subj1');
    cy.wait('@loadSubject');

    cy.get('[data-cy=copySkillButton_SkillOneSkill]').click();
    cy.get('[data-cy="skillName"]').should('have.value', 'Copy of Skill One Two Three');
    cy.get(descriptionInput).should('have.text', 'test description for storage');

    cy.get('[data-cy=closeDialogBtn]').click();

    cy.get('[data-cy=copySkillButton_SkillOneSkill]').click();
    cy.get('[data-cy="skillName"]').should('have.value', 'Copy of Skill One');
    cy.get(descriptionInput).should('have.text', 'test description');
  })

  it('new skill state should not affect copy skill state', function () {
    cy.createQuizDef(1);
    cy.createSkill(1, 1, 1, { selfReportingType: 'Quiz', quizId: 'quiz1',  pointIncrement: '150', numPerformToCompletion: 1 });
    cy.visit('/administrator/projects/proj1/subjects/subj1');
    cy.openNewSkillDialog()
    const valToType = 'Yckd'
    cy.get('[data-cy="skillName"]').type(valToType)
    cy.get('[data-cy="skillName"]').should('have.value', valToType)
    waitForDraft('newSkillDialog', { skillName: valToType });

    cy.visit('/administrator/projects/proj1/subjects/subj1');
    cy.get('[data-cy="copySkillButton_skill1"]').click()
    cy.get('[data-cy="skillName"]').should('not.have.value', valToType)
    cy.get('[data-cy="quizSelected-quiz1"]')
  });

  it('Saves and discards new subject state', () => {
    const description = 'test description';
    cy.visit('/administrator/projects/proj1/');

    cy.get('[data-cy=btn_Subjects]').click();
    cy.get('[data-cy="subjectName"]').type('Subject One')
    pasteDescription(description);
    cy.get(descriptionInput).should('have.text', description);
    waitForDraft('newSubjectDialog', { subjectName: 'Subject One', description });

    cy.visit('/administrator/projects/proj1/');

    cy.get('[data-cy=btn_Subjects]').click();
    cy.get('[data-cy="subjectName"]').should('have.value', 'Subject One');
    cy.get(descriptionInput).should('have.text', description);
    cy.get('[data-cy=closeDialogBtn]').click();

    cy.get('[data-cy=btn_Subjects]').click();
    cy.get('[data-cy="subjectName"]').should('have.value', '');
    cy.get(descriptionInput).should('have.text', '');
  })

  it('Saves and discards edit subject state', () => {
    cy.intercept({
      method: 'GET',
      url: '/admin/projects/proj1/subjects/subj1'
    }).as('loadSubject');

    cy.visit('/administrator/projects/proj1/subjects/subj1');
    cy.wait('@loadSubject');

    cy.get('[data-cy=btn_edit-subject]').click();
    cy.get('[data-cy="subjectName"]').should('have.value', 'Subject 1');
    cy.get('[data-cy="subjectName"]').type(' Two Three')
    cy.get(descriptionInput).should('have.text', '');
    pasteDescription('test description for storage');
    cy.get(descriptionInput).should('have.text', 'test description for storage');
    waitForDraft('editSubjectDialog-proj1-subj1', {
      subjectName: 'Subject 1 Two Three', description: 'test description for storage',
    });

    cy.visit('/administrator/projects/proj1/subjects/subj1');
    cy.wait('@loadSubject');

    cy.get('[data-cy=btn_edit-subject]').click();
    cy.get('[data-cy="subjectName"]').should('have.value', 'Subject 1 Two Three');
    cy.get(descriptionInput).should('have.text', 'test description for storage');

    cy.get('[data-cy=closeDialogBtn]').click();

    cy.get('[data-cy=btn_edit-subject]').click();
    cy.get('[data-cy="subjectName"]').should('have.value', 'Subject 1');
    cy.get(descriptionInput).should('have.text', '');
  })

  it('Redirect to error page does not show discard popup', () => {
    const description = 'test description';
    cy.intercept('GET', '/app/projects')
       .as('loadProjects');
    cy.visit('/administrator/');
    cy.wait('@loadProjects');

    cy.get('[data-cy="newProjectButton"]').click();
    cy.get('[data-cy="projectName"]').type('Test Project')
    pasteDescription(description);
    cy.get(descriptionInput).should('have.text', description);
    waitForDraft('newProjectDialog', { projectName: 'Test Project', description });

    cy.visit('/administrator/');
    cy.wait('@loadProjects');

    cy.get('[data-cy="newProjectButton"]').click();
    cy.get('[data-cy="projectName"]').should('have.value', 'Test Project');
    cy.get(descriptionInput).should('have.text', description);
    cy.visit('/error');

    cy.get('[data-cy="errorPage"]').should('be.visible');
    cy.contains('Discard Unsaved Changes').should('not.exist');
  })

  it('Saves and discards new quiz state', () => {
    cy.visit('/administrator/quizzes/')
    cy.get('[data-cy="noQuizzesYet"]')

    cy.get('[data-cy="btn_Quizzes And Surveys"]').click()
    cy.get('[data-cy="quizName"]').type('My First Quiz')
    cy.get('[data-cy="idInputValue"]').should('have.value', 'MyFirstQuiz')

    pasteDescription('Some cool Description');
    cy.get(descriptionInput).should('have.text', 'Some cool Description')
    waitForDraft('newQuizDialog', { quizName: 'My First Quiz', quizId: 'MyFirstQuiz', description: 'Some cool Description' });

    cy.visit('/administrator/quizzes/')

    cy.get('[data-cy="btn_Quizzes And Surveys"]').click()

    cy.get('[data-cy="idInputValue"]').should('have.value', 'MyFirstQuiz')
    cy.get(descriptionInput).should('have.text', 'Some cool Description')

    cy.get('[data-cy="closeDialogBtn"]').click()
    cy.get('[data-cy="btn_Quizzes And Surveys"]').click()

    cy.get('[data-cy="idInputValue"]').should('have.value', '')
    cy.get(descriptionInput).should('have.text', '')
  })

  it('Saves and discards edit quiz state', () => {
    cy.createQuizDef(1);

    cy.visit('/administrator/quizzes/')

    cy.get('[data-cy="editQuizButton_quiz1"]').click()
    cy.get('[data-cy="quizName"]').should('have.value','This is quiz 1')
    cy.get('[data-cy="idInputValue"]').should('have.value', 'quiz1')
    cy.get(descriptionInput).should('have.text', 'What a cool quiz #1! Thank you for taking it!')
    cy.get('[data-cy="quizTypeSelector"]').contains('Quiz')
    cy.get('[data-cy="quizTypeSelector"]').should('have.class', 'p-disabled')
    cy.get('[data-cy="quizTypeSection"]').contains('Can only be modified for a new quiz/survey')

    cy.get('[data-cy="quizName"]').type(' with edits')
    appendEditorText(' with edits');
    cy.get(descriptionInput).should('have.text', 'What a cool quiz #1! Thank you for taking it! with edits')
    waitForDraft('editQuizDialogquiz1', {
      quizName: 'This is quiz 1 with edits', description: 'What a cool quiz #1! Thank you for taking it! with edits',
    });

    cy.visit('/administrator/quizzes/')
    cy.get('[data-cy="editQuizButton_quiz1"]').click()
    cy.get('[data-cy="quizName"]').should('have.value','This is quiz 1 with edits')
    cy.get(descriptionInput).should('have.text', 'What a cool quiz #1! Thank you for taking it! with edits')

    cy.get('[data-cy="closeDialogBtn"]').click()
    cy.get('[data-cy="editQuizButton_quiz1"]').click()

    cy.get('[data-cy="quizName"]').should('have.value','This is quiz 1')
    cy.get(descriptionInput).should('have.text', 'What a cool quiz #1! Thank you for taking it!')
  })

  it('Saves and discards new question state', () => {
    cy.createQuizDef(1);
    cy.visit('/administrator/quizzes/quiz1/')

    cy.get('[data-cy="btn_Questions"]').click()

    pasteDescription('My new quiz question', questionInput);
    cy.get('[data-cy="answer-0"]').type('Answer One')
    cy.get('[data-cy="answer-1"]').type('Answer Two')

    cy.get('[data-cy="addNewAnswer"]').last().click();
    cy.get('[data-cy="answer-2"]').type('Answer Three')
    cy.get('[data-cy="addNewAnswer"]').last().click();

    cy.get('[data-cy="answer-0"] [data-cy="selectCorrectAnswer"]').click();
    waitForDraft('questionEditModal', {
      question: 'My new quiz question',
      answers: [
        { answer: 'Answer One', isCorrect: true },
        { answer: 'Answer Two', isCorrect: false },
        { answer: 'Answer Three', isCorrect: false },
        { answer: '', isCorrect: false },
      ],
    });

    // Keep the quiz type unavailable until the page has rendered the Question button.
    let releaseQuestionsRequest;
    const questionsCanLoad = new Cypress.Promise((resolve) => { releaseQuestionsRequest = resolve; });
    cy.intercept({ method: 'GET', url: '/admin/quiz-definitions/quiz1/questions', times: 1 }, (req) => {
      return questionsCanLoad.then(() => req.continue());
    });
    cy.visit('/administrator/quizzes/quiz1/')

    cy.get('[data-cy="btn_Questions"]').should('be.disabled');
    cy.then(() => { releaseQuestionsRequest(); });
    cy.get('[data-cy="btn_Questions"]').should('be.enabled').click();

    cy.get('[data-cy="questionText"]').contains('My new quiz question')
    cy.get('[data-cy="answer-0"] [data-cy="answerText"]').should('have.value', 'Answer One')
    cy.get('[data-cy="answer-1"] [data-cy="answerText"]').should('have.value', 'Answer Two')
    cy.get('[data-cy="answer-2"] [data-cy="answerText"]').should('have.value', 'Answer Three')
    cy.get('[data-cy="answer-3"] [data-cy="answerText"]').should('have.value', '')
    cy.get('[data-cy="answer-0"] [data-cy="selectCorrectAnswer"] [data-cy="selected"]').should('exist');

    cy.get('[data-cy="closeDialogBtn"]').click()
    cy.get('[data-cy="btn_Questions"]').click()

    cy.get(questionInput).should('have.text', '')
    cy.get('[data-cy="answer-0"] [data-cy="answerText"]').should('have.value', '')
    cy.get('[data-cy="answer-1"] [data-cy="answerText"]').should('have.value', '')
    cy.get('[data-cy="answer-2"] [data-cy="answerText"]').should('not.exist')
    cy.get('[data-cy="answer-3"] [data-cy="answerText"]').should('not.exist')
    cy.get('[data-cy="answer-0"] [data-cy="selectCorrectAnswer"] [data-cy="selected"]').should('not.exist');

  })

  it('Saves and discards edit question state', () => {
    cy.createQuizDef(1);
    cy.createQuizQuestionDef(1, 1, {
      question: 'My new quiz question',
      answerHint: '',
      answers: [
        { answer: 'Answer One', isCorrect: true },
        { answer: 'Answer Two', isCorrect: false },
        { answer: 'Answer Three', isCorrect: false },
      ],
    });

    cy.visit('/administrator/quizzes/quiz1/')

    cy.get('[data-cy="editQuestionButton_1"]').click()

    appendEditorText(' with edit', questionInput);
    cy.get(questionInput).should('have.text', 'My new quiz question with edit');
    cy.get('[data-cy="answer-0"]').type(' with edit')
    cy.get('[data-cy="answer-2"]').type(' with edit')
    cy.get('[data-cy="addNewAnswer"]').last().click();
    cy.get('[data-cy="answer-2"] [data-cy="selectCorrectAnswer"]').click();
    cy.get('@createQuestion').its('body.id').then((questionId) => {
      waitForDraft(`questionEditModal${questionId}`, {
        question: 'My new quiz question with edit',
        answers: [
          { answer: 'Answer One with edit', isCorrect: false },
          { answer: 'Answer Two', isCorrect: false },
          { answer: 'Answer Three with edit', isCorrect: true },
          { answer: '', isCorrect: false },
        ],
      });
    });

    cy.visit('/administrator/quizzes/quiz1/')

    cy.get('[data-cy="editQuestionButton_1"]').click()
    cy.get('[data-cy="questionText"]').contains('My new quiz question with edit')
    cy.get('[data-cy="answer-0"] [data-cy="answerText"]').should('have.value', 'Answer One with edit')
    cy.get('[data-cy="answer-1"] [data-cy="answerText"]').should('have.value', 'Answer Two')
    cy.get('[data-cy="answer-2"] [data-cy="answerText"]').should('have.value', 'Answer Three with edit')
    cy.get('[data-cy="answer-3"] [data-cy="answerText"]').should('have.value', '')
    cy.get('[data-cy="answer-0"] [data-cy="selectCorrectAnswer"] [data-cy="selected"]').should('not.exist');
    cy.get('[data-cy="answer-2"] [data-cy="selectCorrectAnswer"] [data-cy="selected"]').should('exist');

    cy.get('[data-cy="closeDialogBtn"]').click()
    cy.get('[data-cy="editQuestionButton_1"]').click()

    cy.get('[data-cy="questionText"]').contains('My new quiz question')
    cy.get('[data-cy="answer-0"] [data-cy="answerText"]').should('have.value', 'Answer One')
    cy.get('[data-cy="answer-1"] [data-cy="answerText"]').should('have.value', 'Answer Two')
    cy.get('[data-cy="answer-2"] [data-cy="answerText"]').should('have.value', 'Answer Three')
    cy.get('[data-cy="answer-3"] [data-cy="answerText"]').should('not.exist')
    cy.get('[data-cy="answer-0"] [data-cy="selectCorrectAnswer"] [data-cy="selected"]').should('exist');
    cy.get('[data-cy="answer-2"] [data-cy="selectCorrectAnswer"] [data-cy="selected"]').should('not.exist');
  })
});
