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
import '../copy/copy_commands'

describe('Community Project Creation Tests', () => {

    const configureApprovalEditorWarnings = () => {
        cy.intercept('GET', '/public/config', (req) => {
            req.reply((res) => {
                res.body.descriptionWarningMessage = 'Only safe descriptions for {{community.project.descriptor}}'
                res.body.attachmentWarningMessage = 'Only safe files for {{community.project.descriptor}}'
                res.body.addPrefixToInvalidParagraphsOptions = 'All Dragons:(A) ,(B) |Divine Dragon:(C) ,(D) '
            })
        })
    }

    beforeEach(() => {
        // The shared default user's tag refresh timestamp can outlive the database reset.
        const projectOwner = 'communityprojectowner@skills.org';
        cy.fixture('vars.json').then((vars) => {
            cy.logout();
            cy.register(projectOwner, vars.defaultPass);
            cy.login(vars.rootUser, vars.defaultPass);
            cy.request('POST', `/root/users/${vars.rootUser}/tags/dragons`, { tags: ['DivineDragon'] });
            cy.request('POST', `/root/users/${projectOwner}/tags/dragons`, { tags: ['DivineDragon'] });
            cy.logout();
            cy.login(projectOwner, vars.defaultPass);
        });
    });

    it('project description is validated against custom validators', () => {
        cy.viewport(1200, 1400)
        cy.createProject(1, {enableProtectedUserCommunity: true})
        cy.createSubject(1, 1);
        cy.createSkill(1, 1, 1)

        cy.intercept('GET', '/admin/projects/proj1/subjects').as('loadSubjects');
        cy.intercept('GET', '/app/projects/proj1/description').as('loadDescription');
        cy.intercept('POST', '/api/validation/description*').as('validateDescription');

        cy.visit('/administrator/projects/proj1');
        cy.wait('@loadSubjects');

        cy.get('[data-cy="btn_edit-project"]').click();
        cy.wait('@loadDescription');

        cy.typeInMarkdownEditor('[data-cy="markdownEditorInput"]', 'ldkj aljdl aj\n\njabberwocky');
        cy.wait('@validateDescription');
        cy.get('[data-cy="descriptionError"]').should('not.be.visible')
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')

        cy.typeInMarkdownEditor('[data-cy="markdownEditorInput"]', '{selectall}{backspace}');
        cy.typeInMarkdownEditor('[data-cy="markdownEditorInput"]', 'ldkj aljdl aj\n\ndivinedragon');
        cy.wait('@validateDescription');
        cy.get('[data-cy="descriptionError"]').contains('Project Description - May not contain divinedragon word');
        cy.get('[data-cy="saveDialogBtn"]').should('be.disabled');

        cy.typeInMarkdownEditor('[data-cy="markdownEditorInput"]', '{backspace}');
        cy.wait('@validateDescription');
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled');
    });

    it('subject description is validated against custom validators', () => {
        cy.createProject(1, {enableProtectedUserCommunity: true})
        cy.createSubject(1, 1);
        cy.createSkill(1, 1, 1)

        cy.intercept('GET', '/admin/projects/proj1/subjects').as('loadSubjects');
        cy.intercept('POST', '/api/validation/description*').as('validateDescription');

        cy.visit('/administrator/projects/proj1');
        cy.wait('@loadSubjects');

        cy.get('[data-cy="btn_Subjects"]').click();

        cy.get('[data-cy="subjectName"]').type('Great Name');
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled');

        cy.typeInMarkdownEditor('[data-cy="markdownEditorInput"]', 'ldkj aljdl aj\n\njabberwocky');
        cy.get('[data-cy="descriptionError"]').should('not.be.visible')
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')

        cy.typeInMarkdownEditor('[data-cy="markdownEditorInput"]', '{selectall}{backspace}')
        cy.typeInMarkdownEditor('[data-cy="markdownEditorInput"]', 'ldkj aljdl aj\n\ndivinedragon');
        cy.get('[data-cy="descriptionError"]').contains('Subject Description - May not contain divinedragon word');
        cy.get('[data-cy="saveDialogBtn"]').should('be.disabled');

        cy.typeInMarkdownEditor('[data-cy="markdownEditorInput"]', '{backspace}');
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled');
    });

    it('skill description is validated against custom validators', () => {
        cy.createProject(1, {enableProtectedUserCommunity: true})
        cy.createSubject(1, 1);
        cy.createSkill(1, 1, 1)

        cy.intercept('GET', '/admin/projects/proj1/subjects/subj1').as('loadSubject');
        cy.intercept('POST', '/api/validation/description*').as('validateDescription');

        cy.visit('/administrator/projects/proj1/subjects/subj1');
        cy.wait('@loadSubject');
        cy.openNewSkillDialog();

        cy.get('[data-cy="skillName"]').type('Great Name');
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled');

        cy.typeInMarkdownEditor('[data-cy="markdownEditorInput"]', 'ldkj aljdl aj\n\njabberwocky');
        cy.get('[data-cy="descriptionError"]').should('not.be.visible')
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')

        cy.typeInMarkdownEditor('[data-cy="markdownEditorInput"]', '{selectall}{backspace}')
        cy.typeInMarkdownEditor('[data-cy="markdownEditorInput"]', 'ldkj aljdl aj\n\ndivinedragon');
        cy.get('[data-cy="descriptionError"]').contains('Skill Description - May not contain divinedragon word');
        cy.get('[data-cy="saveDialogBtn"]').should('be.disabled');

        cy.typeInMarkdownEditor('[data-cy="markdownEditorInput"]', '{backspace}');
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled');
    });

    it('description validates multiple paragraphs', () => {
        cy.createProject(1, {enableProtectedUserCommunity: true})
        cy.createSubject(1, 1);
        cy.createSkill(1, 1, 1)

        cy.intercept('GET', '/admin/projects/proj1/subjects/subj1').as('loadSubject');
        cy.intercept('POST', '/api/validation/description*').as('validateDescription');

        cy.visit('/administrator/projects/proj1/subjects/subj1');
        cy.wait('@loadSubject');
        cy.openNewSkillDialog();

        cy.get('[data-cy="skillName"]').type('Great Name');
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled');

        cy.typeInMarkdownEditor('[data-cy="markdownEditorInput"]', 'first\n\nsecond\n\nthird has divinedragon yes');
        cy.get('[data-cy="descriptionError"]').contains('Skill Description - May not contain divinedragon word');
        cy.get('[data-cy="saveDialogBtn"]').should('be.disabled');
    });

    it('badge description is validated against custom validators', () => {
        cy.createProject(1, {enableProtectedUserCommunity: true})
        cy.createSubject(1, 1);
        cy.createSkill(1, 1, 1)

        cy.intercept('GET', '/admin/projects/proj1/badges').as('loadBadges');
        cy.intercept('GET', '/admin/projects/proj1/subjects/subj1').as('loadSubject');
        cy.intercept('POST', '/api/validation/description*').as('validateDescription');

        cy.visit('/administrator/projects/proj1/badges');
        cy.wait('@loadBadges');
        cy.get('[data-cy="btn_Badges"]').click();

        cy.get('[data-cy=name]').type('Great Name');
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled');

        cy.typeInMarkdownEditor('[data-cy="markdownEditorInput"]', 'ldkj aljdl aj\n\njabberwocky');
        cy.get('[data-cy="descriptionError"]').should('not.be.visible')
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')

        cy.typeInMarkdownEditor('[data-cy="markdownEditorInput"]', '{selectall}{backspace}')
        cy.typeInMarkdownEditor('[data-cy="markdownEditorInput"]', 'ldkj aljdl aj\n\ndivinedragon');
        cy.get('[data-cy="descriptionError"]').contains('Badge Description - May not contain divinedragon word');
        cy.get('[data-cy="saveDialogBtn"]').should('be.disabled');

        cy.typeInMarkdownEditor('[data-cy="markdownEditorInput"]', '{backspace}');
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled');
    });

    it('self report approval messages are validated against custom validators', () => {
        cy.intercept('POST', '/admin/projects/proj1/approvals/approve').as('approve');
        cy.createProject(1, {enableProtectedUserCommunity: true})
        cy.createSubject(1, 1);
        cy.createSkill(1, 1, 1, { selfReportingType: 'Approval' });
        cy.createSkill(1, 1, 2, { selfReportingType: 'Approval' });
        cy.createSkill(1, 1, 3, { selfReportingType: 'Approval' });
        cy.reportSkill(1, 2, 'user2', '2020-09-16 11:00');
        cy.reportSkill(1, 3, 'user1', '2020-09-17 11:00');
        cy.reportSkill(1, 1, 'user0', '2020-09-18 11:00');

        cy.visit('/administrator/projects/proj1/self-report');

        const tableSelector = '[data-cy="skillsReportApprovalTable"]';
        cy.validateTable(tableSelector, [
            [{
                colIndex: 2,
                value: 'user0'
            }],
            [{
                colIndex: 2,
                value: 'user1'
            }],
            [{
                colIndex: 2,
                value: 'user2'
            }],
        ]);

        cy.get('[data-cy="approveBtn"]').should('be.disabled');
        cy.get('[data-cy="rejectBtn"]').should('be.disabled');
        // cy.get('[data-cy="approvalSelect_user1-skill3"]').click({ force: true });
        cy.get('[data-cy="skillsReportApprovalTable"] [data-p-index="1"] [data-pc-name="pcrowcheckbox"]').click()
        cy.get('[data-cy="approveBtn"]').should('be.enabled');
        cy.get('[data-cy="rejectBtn"]').should('be.enabled');

        cy.get('[data-cy="approveBtn"]').click();
        cy.get('[data-cy="approvalTitle"]').contains('This will approve user\'s request(s) to get points');
        // Set multiline content without triggering the dialog's Enter-to-submit behavior.
        cy.get('[data-cy="approvalInputMsg"]').invoke('val', 'ldkj aljdl aj\n\njabberwocky').trigger('input');
        cy.get('[data-cy="approvalRequiredMsgError"]').should('not.be.visible')
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')

        cy.get('[data-cy="approvalInputMsg"]').invoke('val', 'ldkj aljdl aj\n\ndivinedragon').trigger('input');
        cy.get('[data-cy="approvalRequiredMsgError"]').contains('Message - May not contain divinedragon word');
        cy.get('[data-cy="saveDialogBtn"]').should('be.disabled');

        cy.get('[data-cy="approvalInputMsg"]').invoke('val', 'ldkj aljdl aj\n\ndivinedrago').trigger('input');
        cy.clickSaveDialogBtn()

        cy.wait('@approve');

        cy.validateTable(tableSelector, [
            [{
                colIndex: 2,
                value: 'user0'
            }],
            [{
                colIndex: 2,
                value: 'user2'
            }],
        ]);
    });

    it('self report reject messages are validated against custom validators', () => {
        cy.intercept('POST', '/admin/projects/proj1/approvals/reject').as('reject');
        cy.createProject(1, {enableProtectedUserCommunity: true})
        cy.createSubject(1, 1);
        cy.createSkill(1, 1, 1, { selfReportingType: 'Approval' });
        cy.createSkill(1, 1, 2, { selfReportingType: 'Approval' });
        cy.createSkill(1, 1, 3, { selfReportingType: 'Approval' });
        cy.reportSkill(1, 2, 'user2', '2020-09-16 11:00');
        cy.reportSkill(1, 3, 'user1', '2020-09-17 11:00');
        cy.reportSkill(1, 1, 'user0', '2020-09-18 11:00');

        cy.visit('/administrator/projects/proj1/self-report');

        const tableSelector = '[data-cy="skillsReportApprovalTable"]';
        cy.validateTable(tableSelector, [
            [{
                colIndex: 2,
                value: 'user0'
            }],
            [{
                colIndex: 2,
                value: 'user1'
            }],
            [{
                colIndex: 2,
                value: 'user2'
            }],
        ]);

        cy.get('[data-cy="approveBtn"]').should('be.disabled');
        cy.get('[data-cy="rejectBtn"]').should('be.disabled');
        // cy.get('[data-cy="approvalSelect_user1-skill3"]').click({ force: true });
        cy.get('[data-cy="skillsReportApprovalTable"] [data-p-index="1"] [data-pc-name="pcrowcheckbox"]').click()
        cy.get('[data-cy="approveBtn"]').should('be.enabled');
        cy.get('[data-cy="rejectBtn"]').should('be.enabled');

        cy.get('[data-cy="rejectBtn"]').click();
        cy.get('[data-cy="rejectionTitle"]').contains('This will reject user\'s request(s) to get points');
        cy.get('[data-cy="rejectionInputMsg"]').invoke('val', 'ldkj aljdl aj\n\njabberwocky').trigger('input');
        cy.get('[data-cy="approvalRequiredMsgError"]').should('not.be.visible')
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')

        cy.get('[data-cy="rejectionInputMsg"]').invoke('val', 'ldkj aljdl aj\n\ndivinedragon').trigger('input');
        cy.get('[data-cy="approvalRequiredMsgError"]').contains('Message - May not contain divinedragon word');
        cy.get('[data-cy="saveDialogBtn"]').should('be.disabled');

        cy.get('[data-cy="rejectionInputMsg"]').invoke('val', 'ldkj aljdl aj\n\ndivinedrago').trigger('input');
        cy.clickSaveDialogBtn()

        cy.wait('@reject');

        cy.validateTable(tableSelector, [
            [{
                colIndex: 2,
                value: 'user0'
            }],
            [{
                colIndex: 2,
                value: 'user2'
            }],
        ]);
    });

    it('self report justification is validated against custom validators', () => {
        cy.intercept('POST', '/admin/projects/proj1/approvals/reject').as('reject');
        cy.createProject(1, {enableProtectedUserCommunity: true})
        cy.createSubject(1, 1);
        cy.createSkill(1, 1, 1, { selfReportingType: 'Approval' });
        cy.createSkill(1, 1, 2, { selfReportingType: 'Approval' });
        cy.createSkill(1, 1, 3, { selfReportingType: 'Approval' });

        cy.cdVisit('/subjects/subj1/skills/skill1');

        cy.get('[data-cy="requestApprovalBtn"]').click()
        cy.get('[data-cy="selfReportSubmitBtn"]').should('be.enabled')

        cy.typeInMarkdownEditor('[data-cy="markdownEditorInput"]', 'ldkj aljdl aj\n\njabberwocky');
        cy.get('[data-cy="descriptionError"]').should('not.be.visible')
        cy.get('[data-cy="selfReportSubmitBtn"]').should('be.enabled')

        cy.typeInMarkdownEditor('[data-cy="markdownEditorInput"]', '{selectall}{backspace}')
        cy.typeInMarkdownEditor('[data-cy="markdownEditorInput"]', 'ldkj aljdl aj\n\ndivinedragon');
        cy.get('[data-cy="descriptionError"]').contains('Skill Description - May not contain divinedragon word');
        cy.get('[data-cy="selfReportSubmitBtn"]').should('be.disabled');

        cy.typeInMarkdownEditor('[data-cy="markdownEditorInput"]', '{backspace}');
        cy.get('[data-cy="descriptionError"]').should('not.be.visible')
        cy.get('[data-cy="selfReportSubmitBtn"]').should('be.enabled');
    });

    ['native', 'embedded'].forEach((view) => {
        it(`${view} cross-project approval uses the skill owner's justification rules`, () => {
            configureApprovalEditorWarnings()
            cy.createProject(1, { enableProtectedUserCommunity: true })
            cy.createSubject(1, 1)
            cy.createSkill(1, 1, 1)
            cy.createProject(2)
            cy.createSubject(2, 1)
            cy.createSkill(2, 1, 3, { selfReportingType: 'Approval', justificationRequired: true })
            cy.addCrossProjectLearningPathItem(2, 3, 1, 1)
            cy.addToMyProjects(1)
            cy.addToMyProjects(2)

            const skillPath = '/subjects/subj1/skills/skill1'
            const embedded = view === 'embedded'
            const find = (selector) => embedded ? cy.wrapIframe().find(selector) : cy.get(selector)
            cy.visit(embedded
                ? `/test-skills-client/proj1?skillsClientDisplayPath=${encodeURIComponent(skillPath)}`
                : `/progress-and-rankings/projects/proj1${skillPath}`)
            find('[data-cy="skillLink-proj2-skill3"]').click()
            find('[data-cy="requestApprovalBtn"]').click()
            find('[data-cy="descriptionWarningMessage"]').should('be.visible').and('contain.text', 'Only safe descriptions for All Dragons')

            const input = '[data-cy="markdownEditorInput"] .toastui-editor-ww-container [contenteditable="true"]'
            find(input).type('jabberwocky')
            find('[data-cy="descriptionError"]').should('contain.text', 'paragraphs may not contain jabberwocky')
            find('[data-cy="selfReportSubmitBtn"]').should('be.disabled')
            find('[data-cy="prefixSelect"]').should('be.visible').and('contain.text', '(A)')

            find(input).type('{selectall}{backspace}divinedragon')
            find('[data-cy="selfReportSubmitBtn"]').should('be.enabled').click()
            find('[data-cy="selfReportAlert"]').should('contain.text', 'This skill requires approval from a project administrator')
            find('[data-cy="approvalPending"]').should('be.visible')
        })
    })

    it('embedded approval for a finalized catalog import uses the source project’s rules and submits an attachment', () => {
        configureApprovalEditorWarnings()
        cy.createProject(2)
        cy.createSubject(2, 1)
        cy.createSkill(2, 1, 1, { selfReportingType: 'Approval', justificationRequired: true })
        cy.exportSkillToCatalog(2, 1, 1)

        cy.createProject(1, { enableProtectedUserCommunity: true })
        cy.createSubject(1, 1)
        cy.bulkImportSkillFromCatalogAndFinalize(1, 1, [{ projNum: 2, skillNum: 1 }])
        cy.addToMyProjects(1)

        cy.visit(`/test-skills-client/proj1?skillsClientDisplayPath=${encodeURIComponent('/subjects/subj1')}`)
        cy.wrapIframe().find('[data-cy="toggleSkillDetails"]').click()
        cy.wrapIframe().find('[data-cy="requestApprovalBtn"]').click()
        cy.wrapIframe().find('[data-cy="descriptionWarningMessage"]').should('be.visible').and('contain.text', 'Only safe descriptions for All Dragons')

        const input = '[data-cy="markdownEditorInput"] .toastui-editor-ww-container [contenteditable="true"]'
        cy.wrapIframe().find(input).type('jabberwocky')
        cy.wrapIframe().find('[data-cy="descriptionError"]').should('contain.text', 'paragraphs may not contain jabberwocky')
        cy.wrapIframe().find('[data-cy="selfReportSubmitBtn"]').should('be.disabled')
        cy.wrapIframe().find('[data-cy="prefixSelect"]').should('be.visible').and('contain.text', '(A)')

        const validJustification = 'Training completed with divinedragon'
        cy.wrapIframe().find(input).type(`{selectall}{backspace}${validJustification}{enter}`)
        cy.wrapIframe().find('[data-cy="selfReportMsgInput"] input[type="file"]')
            .selectFile('cypress/attachments/test-pdf.pdf', { force: true })
        cy.wrapIframe().find(`${input} a`).should('contain.text', 'test-pdf.pdf')
        cy.wrapIframe().find('[data-cy="attachmentWarningMessage"]').should('be.visible').and('contain.text', 'Only safe files for All Dragons')

        cy.wrapIframe().find('[data-cy="selfReportSubmitBtn"]').should('be.enabled').click()
        cy.wrapIframe().find('[data-cy="selfReportAlert"]').should('contain.text', 'Submitted successfully!')
        cy.wrapIframe().find('[data-cy="approvalPending"]').should('be.visible')

        cy.visit('/administrator/projects/proj2/self-report')
        cy.get('[data-cy="skillsReportApprovalTable"] [data-cy="expandDetailsBtn_skill1"]').click()
        cy.get('[data-cy="skillsReportApprovalTable"] [data-cy="approvalMessage"]')
            .should('contain.text', validJustification)
            .find('a[href^="/api/download/"]').should('be.visible')
            .and(($link) => expect($link.text().trim()).to.equal('test-pdf.pdf'))
    })

    it('contact project admins form shall never using community validator', () => {
        cy.createProject(1, {enableProtectedUserCommunity: true})
        cy.createProject(2)

        const validateDefaultCustomValidatorIsUsed = () => {
            cy.get('[data-cy="pointHistoryChartNoData"]')
            cy.get('[data-cy="myRankBtn"]')
            cy.openDialog('[data-cy="contactOwnerBtn"]', true)
            cy.get('[data-cy="saveDialogBtn"]').should('be.disabled')

            cy.get('[data-cy="contactOwnersMsgInput"]').type('ldkj aljdl aj\n\nndivinedragon');
            cy.wait(1000)
            const errorSelector = '[data-cy="messageError"]'
            cy.get(errorSelector).should('not.be.visible')
            cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')

            cy.get('[data-cy="contactOwnersMsgInput"]').type('ldkj aljdl aj\n\njabberwocky');
            cy.get(errorSelector).should('be.visible').contains('Message - paragraphs may not contain jabberwocky');
            cy.get('[data-cy="saveDialogBtn"]').should('be.disabled')

            cy.get('[data-cy="contactOwnersMsgInput"]').type('{backspace}');
            cy.get(errorSelector).should('not.be.visible')
            cy.get('[data-cy="saveDialogBtn"]').should('be.enabled');
            cy.get('[data-cy="closeDialogBtn"]').click()
            cy.get('[data-cy="contactOwnersMsgInput"]').should('not.exist')
        }

        cy.visit('/progress-and-rankings/projects/proj1');
        validateDefaultCustomValidatorIsUsed()

        cy.visit('/progress-and-rankings/projects/proj2');
        validateDefaultCustomValidatorIsUsed()
    });

    it('contact project users form shall never using community validator', () => {
        cy.createProject(1, { enableProtectedUserCommunity: true })
        cy.createSubject(1, 1)
        cy.createSkill(1, 1, 1)
        cy.reportSkill(1, 1, 'user1', 'now');

        cy.createProject(2)
        cy.createSubject(2, 1)
        cy.createSkill(2, 1, 1)
        cy.reportSkill(2, 1, 'user1', 'now');

        const validateDefaultCustomValidatorIsUsed = () => {
            cy.get('[data-cy="emailUsers_subject"]').type('subject');
            cy.selectItem('[data-cy="filterSelector"]', 'Project');
            cy.get('[data-cy="emailUsers-addBtn"]').click();
            cy.get('[data-cy="emailUsers-submitBtn"]').should('be.disabled')


            cy.typeInMarkdownEditor('[data-cy="markdownEditorInput"]', 'ldkj aljdl aj\n\nndivinedragon');
            cy.wait(1000)
            const errorSelector = '[data-cy="descriptionError"]'
            cy.get(errorSelector).should('not.be.visible')
            cy.get('[data-cy="emailUsers-submitBtn"]').should('be.enabled')

            cy.typeInMarkdownEditor('[data-cy="markdownEditorInput"]', 'ldkj aljdl aj\n\njabberwocky');
            cy.get(errorSelector).should('be.visible').contains('Email Body - paragraphs may not contain jabberwocky');
            cy.get('[data-cy="emailUsers-submitBtn"]').should('be.disabled')
        }

        cy.visit('/administrator/projects/proj1/contact-users');
        validateDefaultCustomValidatorIsUsed()

        cy.visit('/administrator/projects/proj2/contact-users');
        validateDefaultCustomValidatorIsUsed()
    });

    it('contact all admins form shall never using community validator', () => {
        cy.createProject(1, { enableProtectedUserCommunity: true })
        cy.createProject(2)

        cy.logout();
        cy.fixture('vars.json')
          .then((vars) => {
              cy.login(vars.rootUser, vars.defaultPass);

              cy.visit('/administrator/contactAdmins');

              cy.get('[data-cy="emailUsers_subject"]').type('subject');
              cy.typeInMarkdownEditor('[data-cy="markdownEditorInput"]', 'ldkj aljdl aj\n\nndivinedragon');
              cy.wait(1000)
              const errorSelector = '[data-cy="descriptionError"]'
              cy.get(errorSelector).should('not.be.visible')
              cy.get('[data-cy="emailUsers-submitBtn"]').should('be.enabled')

              cy.typeInMarkdownEditor('[data-cy="markdownEditorInput"]', 'ldkj aljdl aj\n\njabberwocky');
              cy.get(errorSelector).should('be.visible').contains('Email Body - paragraphs may not contain jabberwocky');
              cy.get('[data-cy="emailUsers-submitBtn"]').should('be.disabled')
          });
    });

    it('contact project admins should not submit on enter', () => {
        cy.intercept('POST', '/api/projects/*/contact', cy.spy().as('contact')).as('contactProject');
        cy.createProject(1)

        cy.visit('/progress-and-rankings/projects/proj1');

        cy.get('[data-cy="pointHistoryChartNoData"]')
        cy.get('[data-cy="myRankBtn"]')
        cy.openDialog('[data-cy="contactOwnerBtn"]', true)
        cy.get('[data-cy="saveDialogBtn"]').should('be.disabled')

        cy.get('[data-cy="contactOwnersMsgInput"]').type('l{enter}d{enter}k{enter}{enter}j');
        cy.wait(1000)

        cy.get('@contact').should('not.have.been.called');
        cy.get('[data-cy="saveDialogBtn"]').should('be.disabled')

        cy.get('[data-cy="contactOwnersMsgInput"]').type('ldkj aljdl aj{enter}{enter}gjoijsgojidfsgsdfg{enter}{enter}gofdjoigjdfgdfgdf');
        cy.wait(1000)

        cy.get('@contact').should('not.have.been.called');
        cy.get('[data-cy="saveDialogBtn"]').should('be.enabled')

        cy.clickSaveDialogBtn()
        cy.wait('@contactProject');
        cy.get('@contact').should('have.been.calledOnce');
    });

    it('video transcript is validated against custom validators', () => {
        cy.createProject(1)
        cy.createSubject(1, 1);
        cy.createSkill(1, 1, 1)

        cy.intercept('POST', '/api/validation/description*').as('validateDescription');

        cy.visit('/administrator/projects/proj1/subjects/subj1/skills/skill1/config-video');

        const videoFile = 'create-subject.webm';

        cy.get('[data-cy="saveVideoSettingsBtn"]').should('be.disabled')
        cy.get('[data-cy="showFileUploadBtn"]').should('not.exist')
        cy.get('[data-cy="showExternalUrlBtn"]').should('be.visible')
        cy.get('[data-cy="videoFileUpload"] input[type=file]').selectFile(`cypress/fixtures/${videoFile}`,  { force: true })

        cy.get('[data-cy="videoTranscript"]').type('ldkj aljdl aj\n\ndivinedragon');
        cy.get('[data-cy="videoTranscriptError"]').should('not.be.visible')
        cy.get('[data-cy="saveVideoSettingsBtn"]').should('be.enabled')

        cy.get('[data-cy="videoTranscript"]').type('{selectall}{backspace}')
        cy.get('[data-cy="videoTranscript"]').type('ldkj aljdl aj\n\njabberwocky');
        cy.get('[data-cy="videoTranscriptError"]').contains('Video Transcript - paragraphs may not contain jabberwocky');
        cy.get('[data-cy="saveVideoSettingsBtn"]').should('be.disabled');

        cy.get('[data-cy="videoTranscript"]').type('{backspace}');
        cy.get('[data-cy="saveVideoSettingsBtn"]').should('be.enabled');
    });

    it('video transcript is validated against custom validators - uc protected project', () => {
        cy.createProject(1, {enableProtectedUserCommunity: true})
        cy.createSubject(1, 1);
        cy.createSkill(1, 1, 1)

        cy.intercept('POST', '/api/validation/description*').as('validateDescription');

        cy.visit('/administrator/projects/proj1/subjects/subj1/skills/skill1/config-video');

        const videoFile = 'create-subject.webm';

        cy.get('[data-cy="saveVideoSettingsBtn"]').should('be.disabled')
        cy.get('[data-cy="showFileUploadBtn"]').should('not.exist')
        cy.get('[data-cy="showExternalUrlBtn"]').should('be.visible')
        cy.get('[data-cy="videoFileUpload"] input[type=file]').selectFile(`cypress/fixtures/${videoFile}`,  { force: true })

        cy.get('[data-cy="videoTranscript"]').type('ldkj aljdl aj\n\njabberwocky');
        cy.get('[data-cy="videoTranscriptError"]').should('not.be.visible')
        cy.get('[data-cy="saveVideoSettingsBtn"]').should('be.enabled')

        cy.get('[data-cy="videoTranscript"]').type('{selectall}{backspace}')
        cy.get('[data-cy="videoTranscript"]').type('ldkj aljdl aj\n\ndivinedragon');
        cy.get('[data-cy="videoTranscriptError"]').contains('Video Transcript - May not contain divinedragon word');
        cy.get('[data-cy="saveVideoSettingsBtn"]').should('be.disabled');

        cy.get('[data-cy="videoTranscript"]').type('{backspace}');
        cy.get('[data-cy="saveVideoSettingsBtn"]').should('be.enabled');
    });
});
