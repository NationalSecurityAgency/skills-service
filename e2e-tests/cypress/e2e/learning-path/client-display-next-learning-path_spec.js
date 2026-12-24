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

describe('Up Next learning path navigation', () => {
  const completeSkill = (skillNum, projectNum = 1) => cy.reportSkill(projectNum, skillNum, Cypress.expose('proxyUser'), 'now')
  const enableBadge = (badgeNum, skillNum, description) => {
    cy.createBadge(1, badgeNum, description ? { description } : {})
    cy.assignSkillToBadge(1, badgeNum, skillNum)
    cy.enableBadge(1, badgeNum, description ? { description } : {})
  }
  const longDescription = Array.from({ length: 20 }, (_, i) =>
    `### Practice section ${i + 1}\n\n${'Review the concepts and work through the examples before moving to the next activity. '.repeat(4)}`
  ).join('\n\n')
  const expectContrast = ($element, minimum = 4.5) => {
    const element = $element[0]
    const win = element.ownerDocument.defaultView
    const context = element.ownerDocument.createElement('canvas').getContext('2d')
    const rgba = (color) => {
      context.clearRect(0, 0, 1, 1)
      context.fillStyle = color
      context.fillRect(0, 0, 1, 1)
      return Array.from(context.getImageData(0, 0, 1, 1).data)
    }
    let backgroundElement = element
    while (backgroundElement && rgba(win.getComputedStyle(backgroundElement).backgroundColor)[3] === 0) {
      backgroundElement = backgroundElement.parentElement
    }
    const luminance = (color) => rgba(color).slice(0, 3).map((value) => {
      const channel = value / 255
      return channel <= 0.04045 ? channel / 12.92 : ((channel + 0.055) / 1.055) ** 2.4
    }).reduce((sum, channel, index) => sum + channel * [0.2126, 0.7152, 0.0722][index], 0)
    const foreground = luminance(win.getComputedStyle(element).color)
    const background = luminance(win.getComputedStyle(backgroundElement).backgroundColor)
    expect((Math.max(foreground, background) + 0.05) / (Math.min(foreground, background) + 0.05), 'Up Next contrast').to.be.at.least(minimum)
  }

  beforeEach(() => {
    Cypress.expose('disabledUILoginProp', true)
    cy.createProject(1)
    cy.createSubject(1, 1)
    ;[1, 2, 3, 4].forEach((skill) => cy.createSkill(1, 1, skill, { numPerformToCompletion: 1, selfReportingType: 'HonorSystem' }))
  })

  it('appears after claiming the current skill without reloading the page', () => {
    cy.addLearningPathItem(1, 1, 2)
    cy.cdVisit('/subjects/subj1/skills/skill1')
    cy.get('[data-cy="skillProgressTitle"]').should('contain.text', 'Very Great Skill 1')
    cy.get('[data-cy="nextLearningPathHint"]').should('not.exist')
    cy.get('[data-cy="claimPointsBtn"]').should('be.enabled').click()
    cy.get('[data-cy="achievementDate"]').should('be.visible')
    cy.get('[data-cy="nextLearningPathHint"]').should('be.visible').and('contain.text', 'Up Next')
    cy.get('[data-cy="nextLearningPathHintItem_skill2"]')
      .should('have.attr', 'href', '/test-skills-display/proj1/subjects/subj1/skills/skill2')
      .contains('Up Next').click()
    cy.get('[data-cy="skillProgressTitle"]').should('contain.text', 'Very Great Skill 2')
    cy.get('[data-cy="nextLearningPathHint"]').should('not.exist')
  })

  it('shows only the first unfinished successor and never lists achieved successors', () => {
    cy.addLearningPathItem(1, 1, 2)
    cy.addLearningPathItem(1, 1, 3)
    completeSkill(1)
    completeSkill(2)
    cy.cdVisit('/subjects/subj1/skills/skill1')
    cy.get('[data-cy="nextLearningPathHint"] a').should('have.length', 1)
    cy.get('[data-cy="nextLearningPathHintItem_skill2"]').should('not.exist')
    cy.get('[data-cy="nextLearningPathHintItem_skill3"]').should('be.visible')
    cy.get('[data-cy="nextLearningPathChoices"]').should('not.exist')
    completeSkill(3)
    cy.reload()
    cy.get('[data-cy="skillProgressTitle"]').should('contain.text', 'Very Great Skill 1')
    cy.get('[data-cy="nextLearningPathHint"]').should('not.exist')
  })

  it('walks a locked successor back to the next available prerequisite without changing the label', () => {
    cy.addLearningPathItem(1, 1, 2)
    cy.addLearningPathItem(1, 3, 2)
    cy.addLearningPathItem(1, 4, 3)
    completeSkill(1)
    cy.cdVisit('/subjects/subj1/skills/skill1')
    cy.get('[data-cy="nextLearningPathHint"]').should('contain.text', 'Up Next').and('not.contain.text', 'Required before')
    cy.get('[data-cy="nextLearningPathHintItem_skill2"]').should('not.exist')
    cy.get('[data-cy="nextLearningPathHintItem_skill4"]').should('be.visible').click()
    cy.get('[data-cy="skillProgressTitle"]').should('contain.text', 'Very Great Skill 4')
    cy.get('[data-cy="claimPointsBtn"]').should('be.enabled').click()
    cy.get('[data-cy="nextLearningPathHintItem_skill3"]').should('be.visible').click()
    cy.get('[data-cy="skillProgressTitle"]').should('contain.text', 'Very Great Skill 3')
    cy.get('[data-cy="claimPointsBtn"]').should('be.enabled').click()
    cy.get('[data-cy="nextLearningPathHintItem_skill2"]').should('be.visible').click()
    cy.get('[data-cy="skillProgressTitle"]').should('contain.text', 'Very Great Skill 2')
  })

  it('preserves group routes when the recommended destination is a prerequisite in a group', () => {
    cy.createSkillsGroup(1, 1, 10)
    cy.addSkillToGroup(1, 1, 10, 5, { numPerformToCompletion: 1, selfReportingType: 'HonorSystem' })
    cy.addLearningPathItem(1, 1, 2)
    cy.addLearningPathItem(1, 5, 2)
    completeSkill(1)
    cy.cdVisit('/subjects/subj1/skills/skill1')
    cy.get('[data-cy="nextLearningPathHintItem_skill5"]')
      .should('have.attr', 'href', '/test-skills-display/proj1/subjects/subj1/groups/group10/skills/skill5').click()
    cy.get('[data-cy="skillProgressTitle"]').should('contain.text', 'Very Great Skill 5')
  })

  it('hides the hint on achieved terminal skills and skills outside a learning path', () => {
    cy.addLearningPathItem(1, 1, 2)
    completeSkill(1)
    completeSkill(2)
    completeSkill(4)
    cy.cdVisit('/subjects/subj1/skills/skill2')
    cy.get('[data-cy="achievementDate"]').should('be.visible')
    cy.get('[data-cy="nextLearningPathHint"]').should('not.exist')
    cy.cdVisit('/subjects/subj1/skills/skill4')
    cy.get('[data-cy="achievementDate"]').should('be.visible')
    cy.get('[data-cy="nextLearningPathHint"]').should('not.exist')
  })

  it('supports keyboard activation of the single next-step link', () => {
    cy.addLearningPathItem(1, 1, 2)
    completeSkill(1)
    cy.cdVisit('/subjects/subj1/skills/skill1')
    cy.get('[data-cy="nextLearningPathHintItem_skill2"]').focus().should('have.focus')
    cy.realPress('Enter')
    cy.get('[data-cy="skillProgressTitle"]').should('contain.text', 'Very Great Skill 2')
  })

  it('supports local successor navigation in the embedded Skills Client', () => {
    cy.addLearningPathItem(1, 1, 2)
    completeSkill(1)
    cy.visit('/test-skills-client/proj1?skillsClientDisplayPath=%2Fsubjects%2Fsubj1%2Fskills%2Fskill1')
    cy.wrapIframe().find('[data-cy="nextLearningPathHintItem_skill2"]')
      .should('have.attr', 'href', `${Cypress.config('baseUrl')}/test-skills-client/proj1?skillsClientDisplayPath=%2Fsubjects%2Fsubj1%2Fskills%2Fskill2`).click()
    cy.wrapIframe().find('[data-cy="skillProgressTitle"]').should('contain.text', 'Very Great Skill 2')
    cy.wrapIframe().find('[data-cy="crossProjAlert"]').should('not.exist')
  })

  it('unlocks a local successor after claiming a directly shared prerequisite in the embedded Skills Client', () => {
    cy.createProject(2)
    cy.createSubject(2, 1)
    cy.createSkill(2, 1, 1, { numPerformToCompletion: 1, selfReportingType: 'HonorSystem' })
    cy.addCrossProjectLearningPathItem(2, 1, 1, 2)

    const skillPath = '/subjects/subj1/skills/skill2'
    cy.visit(`/test-skills-client/proj1?skillsClientDisplayPath=${encodeURIComponent(skillPath)}`)
    cy.wrapIframe().find('[data-cy="skillLink-proj2-skill1"]').click()
    cy.wrapIframe().find('[data-cy="claimPointsBtn"]').should('be.enabled').click()
    cy.wrapIframe().find('[data-cy="achievementDate"]').should('be.visible')
    cy.wrapIframe().find('[data-cy="nextLearningPathHintItem_skill2"]').should('be.visible').click()
    cy.wrapIframe().find('[data-cy="skillProgressTitle"]').should('contain.text', 'Very Great Skill 2')
    cy.wrapIframe().find('[data-cy="claimPointsBtn"]').should('be.enabled')
  })

  it('unlocks the next skill in the embedded display after passing an invite-only prerequisite quiz', () => {
    cy.createQuizDef(1)
    cy.createQuizQuestionDef(1, 1)
    cy.createProject(2)
    cy.createSubject(2, 1)
    cy.createSkill(2, 1, 1, { numPerformToCompletion: 1, selfReportingType: 'Quiz', quizId: 'quiz1' })
    cy.addCrossProjectLearningPathItem(2, 1, 1, 2)
    cy.setProjToInviteOnly(2)

    const learner = 'invite-only-quiz-learner@skills.org'
    cy.inviteUser(2, learner)
    cy.getLinkFromEmail().then((inviteLink) => {
      cy.register(learner, 'password', false)
      cy.logout()
      cy.login(learner)
      cy.visit(inviteLink)
    })
    cy.get('[data-cy="joinProject"]').click()
    cy.get('[data-cy="joinProjectContainer"]').should('contain.text', 'Congratulations! You\'re now a member')

    const skillPath = '/subjects/subj1/skills/skill2'
    cy.visit(`/test-skills-client/proj1?skillsClientDisplayPath=${encodeURIComponent(skillPath)}`)
    cy.wrapIframe().find('[data-cy="progressBarWithLock"]').should('be.visible')
    cy.wrapIframe().find('[data-cy="claimPointsBtn"]').should('not.exist')
    cy.wrapIframe().find('[data-cy="skillLink-proj2-skill1"]').click()
    cy.wrapIframe().find('[data-cy="takeQuizBtn"]').should('be.enabled').click()
    cy.wrapIframe().find('[data-cy="startQuizAttempt"]').should('be.enabled').click()
    cy.wrapIframe().find('[data-cy="question_1"] [data-cy="answer_1"]').click()
    cy.wrapIframe().find('[data-cy="completeQuizBtn"]').should('be.enabled').click()
    cy.wrapIframe().find('[data-cy="quizPassed"]').should('be.visible')
    cy.wrapIframe().find('[data-cy="quizCompletion"] [data-cy="closeQuizBtn"]').click()

    cy.wrapIframe().find('[data-cy="nextLearningPathHintItem_skill2"]').should('be.visible').click()
    cy.wrapIframe().find('[data-cy="skillProgressTitle"]').should('contain.text', 'Very Great Skill 2')
    cy.wrapIframe().find('[data-cy="claimPointsBtn"]').should('be.enabled')
  })

  ;['/test-skills-display/proj1', '/progress-and-rankings/projects/proj1'].forEach((projectPath) => {
    it(`returns from an achieved shared prerequisite to a local successor in ${projectPath}`, () => {
      cy.createProject(2)
      cy.createSubject(2, 1)
      cy.createSkill(2, 1, 1, { numPerformToCompletion: 1 })
      cy.addCrossProjectLearningPathItem(2, 1, 1, 2)
      completeSkill(1, 2)
      cy.visit(`${projectPath}/learning-path`)
      cy.get('[data-cy="fromNodeLink_skill1"]').click()
      cy.get('[data-cy="nextLearningPathHintItem_skill2"]').should('have.attr', 'href', `${projectPath}/subjects/subj1/skills/skill2`).click()
      cy.get('[data-cy="skillProgressTitle"]').should('contain.text', 'Very Great Skill 2')
      cy.get('[data-cy="crossProjAlert"]').should('not.exist')
    })

    it(`gates project badge navigation on badge achievement in ${projectPath}`, () => {
      enableBadge(1, 1)
      enableBadge(2, 2)
      cy.addLearningPathItem(1, 1, 2, true, true)
      cy.visit(`${projectPath}/badges/badge1`)
      cy.get('[data-cy="badge_badge1"] [data-cy="badgeTitle"]').should('contain.text', 'Badge 1')
      cy.get('[data-cy="nextLearningPathHint"]').should('not.exist')
      completeSkill(1)
      cy.reload()
      cy.get('[data-cy="badge_badge1"] [data-cy="badgePercentCompleted"]').should('contain.text', '100%')
      cy.get('[data-cy="achievementAndNextStep"] [data-cy="achievementDate"]').should('be.visible')
      cy.get('[data-cy="nextLearningPathHintItem_badge2"]').should('have.attr', 'href', `${projectPath}/badges/badge2`).click()
      cy.get('[data-cy="badge_badge2"] [data-cy="badgeTitle"]').should('contain.text', 'Badge 2')
      cy.get('[data-cy="nextLearningPathHint"]').should('not.exist')
    })
  })

  it('refreshes a project badge recommendation after its last skill is claimed on the badge page', () => {
    enableBadge(1, 1)
    cy.addLearningPathItem(1, 1, 4, true, false)
    cy.cdVisit('/badges/badge1')
    cy.get('[data-cy="nextLearningPathHint"]').should('not.exist')
    cy.get('[data-cy="toggleSkillDetails"]').click()
    cy.get('[data-cy="skillProgress_index-0"] [data-cy="claimPointsBtn"]').should('be.enabled').click()
    cy.get('[data-cy="badge_badge1"] [data-cy="badgePercentCompleted"]').should('contain.text', '100%')
    cy.get('[data-cy="nextLearningPathHintItem_skill4"]').should('be.visible').click()
    cy.get('[data-cy="skillProgressTitle"]').should('contain.text', 'Very Great Skill 4')
  })

  it('resolves a locked successor from an achieved project badge to its unfinished prerequisite', () => {
    enableBadge(1, 1)
    cy.addLearningPathItem(1, 1, 2, true, false)
    cy.addLearningPathItem(1, 3, 2)
    completeSkill(1)
    cy.cdVisit('/badges/badge1')
    cy.get('[data-cy="nextLearningPathHintItem_skill2"]').should('not.exist')
    cy.get('[data-cy="nextLearningPathHintItem_skill3"]').should('be.visible').click()
    cy.get('[data-cy="skillProgressTitle"]').should('contain.text', 'Very Great Skill 3')
  })

  it('navigates to an unfinished badge from an achieved skill', () => {
    enableBadge(1, 2)
    cy.addLearningPathItem(1, 1, 1, false, true)
    completeSkill(1)
    cy.cdVisit('/subjects/subj1/skills/skill1')
    cy.get('[data-cy="nextLearningPathHintItem_badge1"]').should('be.visible').click()
    cy.get('[data-cy="badge_badge1"] [data-cy="badgeTitle"]').should('contain.text', 'Badge 1')
  })

  it('navigates to a member skill from Up Next and from the prerequisites table', () => {
    cy.createSkillsGroup(1, 1, 1)
    cy.addSkillToGroup(1, 1, 1, 5, { numPerformToCompletion: 1 })
    cy.createSkillsGroup(1, 1, 1, { enabled: true })
    cy.addLearningPathItem(1, 1, 5)
    completeSkill(1)

    cy.cdVisit('/subjects/subj1/skills/skill1')
    cy.get('[data-cy="nextLearningPathHintItem_skill5"]')
      .should('have.attr', 'href', '/test-skills-display/proj1/subjects/subj1/groups/group1/skills/skill5').click()
    cy.get('[data-cy="skillProgressTitle"]').should('contain.text', 'Very Great Skill 5')

    cy.addLearningPathItem(1, 5, 2)
    cy.cdVisit('/subjects/subj1/skills/skill2')
    cy.get('[data-cy="prereqTable"] [data-cy="skillLink-proj1-skill5"]').click()
    cy.location('pathname').should('eq', '/test-skills-display/proj1/subjects/subj1/groups/group1/skills/skill5')
    cy.get('[data-cy="skillProgressTitle"]').should('contain.text', 'Very Great Skill 5')
  })

  it('opens an inherited badge in its owning project and omits the recommendation in the embedded client', () => {
    enableBadge(2, 4)
    cy.createProject(2)
    cy.createSubject(2, 1)
    cy.createSkill(2, 1, 1, { numPerformToCompletion: 1 })
    cy.createSkill(2, 1, 2, { numPerformToCompletion: 1 })
    cy.createBadge(2, 1)
    cy.assignSkillToBadge(2, 1, 1)
    cy.enableBadge(2, 1)
    cy.createBadge(2, 2, { name: 'Source project badge' })
    cy.assignSkillToBadge(2, 2, 2)
    cy.enableBadge(2, 2, { name: 'Source project badge' })
    cy.addLearningPathItem(2, 2, 1, true, true)
    cy.addCrossProjectLearningPathItem(2, 1, 1, 2)
    cy.addLearningPathItem(1, 1, 2)
    completeSkill(1)

    const skillPath = '/subjects/subj1/skills/skill1'
    ;['/progress-and-rankings/projects', '/test-skills-display'].forEach((root) => {
      cy.visit(`${root}/proj1${skillPath}`)
      cy.get('[data-cy="nextLearningPathHintItem_badge2"]')
        .should('have.attr', 'href', `${root}/proj2/badges/badge2`).click()
      cy.get('[data-cy="badge_badge2"] [data-cy="badgeTitle"]').should('contain.text', 'Source project badge')
    })

    cy.cdVisit('/subjects/subj1/skills/skill2')
    cy.get('[data-cy="prereqTable"] [data-cy="skillLink-proj2-badge2"]').click()
    cy.location('pathname').should('eq', '/test-skills-display/proj2/badges/badge2')
    cy.get('[data-cy="badge_badge2"] [data-cy="badgeTitle"]').should('contain.text', 'Source project badge')

    cy.intercept({ method: 'GET', pathname: '/api/projects/proj1/skills/skill1/learningPath' }).as('embeddedLearningPath')
    cy.visit(`/test-skills-client/proj1?skillsClientDisplayPath=${encodeURIComponent(skillPath)}`)
    cy.wait('@embeddedLearningPath').its('response').should(({ statusCode, body }) => {
      expect(statusCode).to.eq(200)
      expect(body.nextAvailableItem).not.to.exist
    })
    cy.wrapIframe().find('[data-cy="achievementDate"]').should('be.visible')
    cy.wrapIframe().find('[data-cy="nextLearningPathHint"]').should('not.exist')

    const lockedSkillPath = '/subjects/subj1/skills/skill2'
    cy.visit(`/test-skills-client/proj1?skillsClientDisplayPath=${encodeURIComponent(lockedSkillPath)}`)
    cy.wrapIframe().find('[data-cy="prereqTable"]').should('contain.text', 'Source project badge')
    cy.wrapIframe().find('[data-cy="skillLink-proj2-badge2"]').should('not.exist')
  })

  it('does not show Up Next on global badge pages', () => {
    cy.createGlobalBadge(1)
    cy.assignSkillToGlobalBadge(1, 1, 1)
    cy.enableGlobalBadge(1)
    cy.addLearningPathItem(1, 1, 2)
    completeSkill(1)
    cy.cdVisit('/badges/global/globalBadge1')
    cy.get('[data-cy="badge_globalBadge1"] [data-cy="badgeTitle"]').should('contain.text', 'Global Badge 1')
    cy.get('[data-cy="nextLearningPathHint"]').should('not.exist')
  })

  ;['skill', 'badge'].forEach((type) => {
    ;[{ label: 'desktop', width: 1280, height: 800 }, { label: 'mobile', width: 390, height: 844 }].forEach(({ label, width, height }) => {
      it(`places the achieved ${type}'s hint above long content and wraps correctly on ${label}`, () => {
        cy.createSkill(1, 1, 2, { name: 'Very Great Skill 2 - Practice the concepts with a detailed learning activity title', numPerformToCompletion: 1 })
        if (type === 'skill') {
          cy.createSkill(1, 1, 1, { description: longDescription, numPerformToCompletion: 1 })
          cy.addLearningPathItem(1, 1, 2)
        } else {
          enableBadge(1, 1, longDescription)
          cy.addLearningPathItem(1, 1, 2, true, false)
        }
        completeSkill(1)
        cy.viewport(width, height)
        cy.cdVisit(type === 'skill' ? '/subjects/subj1/skills/skill1' : '/badges/badge1')
        cy.get('[data-cy="nextLearningPathHint"]').should('be.visible').and(($hint) => {
          const hint = $hint[0]
          const doc = hint.ownerDocument
          const row = hint.closest('[data-cy="achievementAndNextStep"]')
          const date = row.querySelector('[data-cy="achievementDate"]').getBoundingClientRect()
          const action = hint.parentElement.getBoundingClientRect()
          const rowBounds = row.getBoundingClientRect()
          const description = doc.querySelector(type === 'skill' ? '[data-cy="skillDescription-skill1"]' : '[data-cy="badgeDescription"]')
          expect(hint.getBoundingClientRect().bottom, 'hint precedes the description').to.be.at.most(description.getBoundingClientRect().top)
          expect(doc.documentElement.scrollWidth, 'no horizontal overflow').to.be.at.most(doc.defaultView.innerWidth)
          if (label === 'mobile') {
            expect(action.top, 'next step wraps below achievement date').to.be.at.least(date.bottom)
            expect(action.width, 'wrapped action fills the row').to.be.closeTo(rowBounds.width, 1)
          } else {
            expect(action.left, 'next step is on the right of the date').to.be.at.least(date.right)
            expect(Math.abs((date.top + date.height / 2) - (action.top + action.height / 2)), 'same-row vertical alignment').to.be.lessThan(1)
          }
        })
        cy.get('[data-cy="nextLearningPathItems"]').should('not.exist')
      })
    })
  })

  ;['light', 'dark', 'custom theme'].forEach((mode) => {
    it(`keeps the hint and route icon readable with ${mode} styling`, () => {
      cy.addLearningPathItem(1, 1, 2)
      completeSkill(1)
      cy.configureDarkMode(mode === 'dark')
      cy.cdVisit(`/subjects/subj1/skills/skill1${mode === 'custom theme' ? '?enableTheme=true' : ''}`)
      if (mode === 'dark') cy.get('html').should('have.class', 'st-dark-theme')
      cy.get('[data-cy="nextLearningPathHintItem_skill2"]').should('be.visible').and(($link) => expectContrast($link))
      cy.get('[data-cy="nextLearningPathHint"] .fa-route').should('be.visible').and(($icon) => expectContrast($icon, 3))
      if (mode === 'custom theme') {
        cy.get('[data-cy="nextLearningPathHint"] .p-avatar').should(($routeAvatar) => {
          const routeAvatar = $routeAvatar[0]
          const doc = routeAvatar.ownerDocument
          const medalAvatar = doc.querySelector('[data-cy="achievementDate"] .p-avatar')
          const routeStyle = doc.defaultView.getComputedStyle(routeAvatar)
          const medalStyle = doc.defaultView.getComputedStyle(medalAvatar)
          expect(routeStyle.backgroundColor).to.equal(medalStyle.backgroundColor)
          expect(routeStyle.border).to.equal(medalStyle.border)
          expect(routeStyle.borderStyle).to.equal('solid')
        })
      }
      cy.injectAxe()
      if (mode === 'custom theme') {
        cy.get('[data-cy="skillAchievementCelebrationMsg"]').should('be.visible')
        cy.get('[data-cy="skillPoints"]').should('have.text', '100')
        cy.get('[data-cy="skillTreePoweredBy"]').then(($brand) =>
          Promise.allSettled($brand[0].getAnimations({ subtree: true }).map(animation => animation.finished)))
        cy.customA11yWithContext(undefined, {})
      } else {
        cy.customA11yWithContext('[data-cy="nextLearningPathHint"]', {})
      }
    })
  })

  it('opens an explicitly shared bookmark without requiring a learning-path association', () => {
    cy.createProject(2)
    cy.createSubject(2, 1)
    cy.createSkill(2, 1, 7, { numPerformToCompletion: 1 })
    cy.request('PUT', '/admin/projects/proj2/skills/skill7/shared/projects/proj1')
    cy.cdVisit('/subjects/subj1/skills/skill1/crossProject/proj2/skill7')
    cy.get('[data-cy="skillProgressTitle"]').should('contain.text', 'Very Great Skill 7')
    cy.location('pathname').should('include', '/crossProject/proj2/skill7')
    cy.get('[data-cy="nextLearningPathHint"]').should('not.exist')
  })

  it('plays the inherited hosted video and loads captions in a bearer-token embed', () => {
    cy.createProject(2)
    cy.createSubject(2, 1)
    cy.createSkill(2, 1, 1, { numPerformToCompletion: 1 })
    cy.createBadge(2, 1)
    cy.assignSkillToBadge(2, 1, 1)
    cy.enableBadge(2, 1)
    cy.createProject(3)
    cy.createSubject(3, 1)
    cy.createSkill(3, 1, 3, { numPerformToCompletion: 1 })
    const captionText = 'Source project caption'
    cy.saveVideoAttrs(3, 3, {
      file: 'create-quiz.mp4',
      transcript: 'Source project training transcript',
      captions: `WEBVTT\n\n00:00:00.100 --> 00:00:02.000\n${captionText}`,
    })
    cy.createSkill(3, 1, 3, { numPerformToCompletion: 1, selfReportingType: 'Video' })
    cy.saveVideoAttrs(1, 3, { file: 'create-quiz.mp4', transcript: 'Unrelated viewing project transcript' })
    cy.request('PUT', '/admin/projects/proj3/skills/skill3/shared/projects/proj2')
    cy.request('POST', '/admin/projects/proj2/badge1/prerequisite/proj3/skill3')
    cy.addCrossProjectLearningPathItem(2, 1, 1, 2)
    cy.cdVisit('/subjects/subj1/skills/skill2')
    cy.get('[data-cy="skillLink-proj3-skill3"]').should('be.visible').click()
    cy.get('[data-cy="crossProjAlert"]').should('contain.text', 'read-only here')
    cy.get('[data-cy="viewTranscriptBtn"]').should('be.visible').click()
    cy.get('[data-cy="videoTranscript"]').should('contain.text', 'Source project training transcript')
      .and('not.contain.text', 'Unrelated viewing project transcript')
    cy.get('[data-cy="claimPtsByReadingTranscriptBtn"]').should('not.exist')

    cy.intercept('GET', '/api/projects/proj1/projects/proj3/skills/skill3/videoCaptions', (request) => {
      // Keep the dashboard session for token issuance, but make captions depend on the iframe token.
      delete request.headers.cookie
    }).as('embeddedCaptions')
    cy.intercept('GET', '/api/download/*', (request) => {
      // The hosted video must load with the iframe token alone, too.
      delete request.headers.cookie
    })
    const sharedSkillPath = '/subjects/subj1/skills/skill2/crossProject/proj3/skill3'
    cy.visit(`/test-skills-client/proj1?skillsClientDisplayPath=${encodeURIComponent(sharedSkillPath)}`)
    cy.wait('@embeddedCaptions').should(({ request, response }) => {
      expect(request.headers.authorization).to.match(/^Bearer .+/)
      expect(request.headers).not.to.have.property('cookie')
      expect(response.statusCode).to.equal(200)
      expect(response.body).to.include(captionText)
    })
    const video = '[data-cy="skillVideo-skill3"]'
    cy.wrapIframe().find(`${video} video`).should(($video) => {
      expect($video[0].duration).to.be.greaterThan(0)
    })
    cy.wrapIframe().find(`${video} .vjs-subs-caps-button > button`).should('be.visible').click()
    cy.wrapIframe().find(`${video} .vjs-subs-caps-button .vjs-menu-item`).contains('English').click()
    cy.wrapIframe().find(`${video} .video-js`).should(($player) => {
      const captions = Array.from($player[0].player.textTracks()).find((track) => track.kind === 'captions')
      expect(captions.mode).to.equal('showing')
      expect(Array.from(captions.cues ?? [], (cue) => cue.text)).to.include(captionText)
    })
    cy.wrapIframe().find(`${video} [data-cy="videoPlayer"] [title="Play Video"]`).click()
    cy.wrapIframe().find(`${video} video`).should(($video) => {
      expect($video[0].currentTime, 'video playback advances').to.be.greaterThan(0.25)
    })
  })

  it('keeps indirectly shared prerequisite navigation read-only until the source project is opened', () => {
    cy.createProject(2)
    cy.createSubject(2, 1)
    cy.createSkill(2, 1, 1, { numPerformToCompletion: 1 })
    cy.createBadge(2, 1)
    cy.assignSkillToBadge(2, 1, 1)
    cy.enableBadge(2, 1)
    cy.createProject(3)
    cy.createSubject(3, 1)
    cy.createSkill(3, 1, 3, { numPerformToCompletion: 1 })
    cy.createSkill(3, 1, 4, { selfReportingType: 'HonorSystem', numPerformToCompletion: 1 })
    cy.createBadge(3, 1)
    cy.assignSkillToBadge(3, 1, 3)
    cy.enableBadge(3, 1)
    cy.addLearningPathItem(3, 4, 1, false, true)
    cy.request('PUT', '/admin/projects/proj3/skills/skill3/shared/projects/proj2')
    cy.request('POST', '/admin/projects/proj2/badge1/prerequisite/proj3/skill3')
    cy.addCrossProjectLearningPathItem(2, 1, 1, 2)
    cy.cdVisit('/subjects/subj1/skills/skill2')
    cy.get('[data-cy="skillLink-proj3-skill4"]').should('be.visible').click()
    cy.get('[data-cy="crossProjAlert"]').should('contain.text', 'read-only here')
    cy.get('[data-cy="claimPointsBtn"]').should('not.exist')
    cy.get('[data-cy="readOnlySkillSourceLink"]').click()
    cy.location('pathname').should('eq', '/progress-and-rankings/projects/proj3/subjects/subj1/skills/skill4')
    cy.get('[data-cy="claimPointsBtn"]').should('be.enabled').click()
    cy.get('[data-cy="selfReportAlert"]').should('contain.text', 'Congrats! You just earned')
  })
})
