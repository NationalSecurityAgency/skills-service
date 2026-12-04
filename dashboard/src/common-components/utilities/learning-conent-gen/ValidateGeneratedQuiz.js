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
import QuestionType from '@/skills-display/components/quiz/QuestionType.js'
import InputSanitizer from '@/components/utils/InputSanitizer.js'
import { decodeHtmlEntities } from '@/components/utils/HtmlEntityDecoder.js'

export const validateGeneratedQuiz = (questions, config) => {
  const requireValid = (condition, message) => {
    if (!condition) throw new Error(message)
  }
  const validateText = (text, max, label) => {
    requireValid(typeof text === 'string' && text.trim().length > 0, `${label} must contain text`)
    requireValid(text.length <= max, `${label} exceeds the maximum length of ${max}`)
  }
  requireValid(Array.isArray(questions) && questions.length > 0, 'Generated quiz must contain at least one question')
  requireValid(questions.length <= config.maxQuestionsPerQuiz, 'Generated quiz exceeds the maximum number of questions')
  questions.forEach((question, index) => {
    const label = `Question ${index + 1}`
    requireValid(question && typeof question === 'object', `${label} is invalid`)
    validateText(question.question, config.descriptionMaxLength, label)
    requireValid([QuestionType.SingleChoice, QuestionType.MultipleChoice, QuestionType.Matching,
      QuestionType.FillInTheBlank, QuestionType.TextInput, QuestionType.Rating].includes(question.questionType), `${label} has an unsupported type`)
    if (question.answerHint != null) {
      requireValid(typeof question.answerHint === 'string' && question.answerHint.length <= config.maxQuizAnswerHintLength,
        `${label} has an invalid answer hint`)
    }
    const answers = question.answers
    requireValid(Array.isArray(answers) && answers.every((answer) => answer && typeof answer === 'object' && !Array.isArray(answer)), `${label} has invalid answers`)
    requireValid(answers.length <= config.maxAnswersPerQuizQuestion, `${label} exceeds the maximum number of answers`)
    if ([QuestionType.TextInput, QuestionType.Rating].includes(question.questionType)) {
      requireValid(answers.length === 0, `${label} must not provide answers`)
      if (question.questionType === QuestionType.Rating) {
        const scale = question.questionScale ?? 5
        requireValid(Number.isInteger(scale) && scale > 0 && scale <= config.maxAnswersPerQuizQuestion, `${label} has an invalid rating scale`)
      }
      return
    }
    if (question.questionType === QuestionType.FillInTheBlank) {
      const blanks = (question.question.replace(/\\_/g, '_').match(/_{2,}/g) || []).length
      requireValid(blanks > 0 && answers.length === blanks, `${label} requires one answer for each blank`)
    } else {
      requireValid(answers.length >= 2, `${label} must have at least 2 answers`)
    }
    const terms = new Set()
    const values = new Set()
    answers.forEach((answer) => {
      if (question.questionType === QuestionType.Matching) {
        const term = answer.multiPartAnswer?.term
        const value = answer.multiPartAnswer?.value
        validateText(term, config.maxQuizTextAnswerLength, `${label} matching term`)
        validateText(value, config.maxQuizTextAnswerLength, `${label} matching value`)
        const normalize = (text) => decodeHtmlEntities(InputSanitizer.sanitize(text)).trim().toLowerCase()
        const termKey = normalize(term)
        const valueKey = normalize(value)
        requireValid(termKey && valueKey, `${label} matching pairs must contain text`)
        requireValid(!terms.has(termKey) && !values.has(valueKey), `${label} must not contain duplicate matching terms or values`)
        terms.add(termKey)
        values.add(valueKey)
      } else {
        validateText(answer.answer, config.maxQuizTextAnswerLength, `${label} answer`)
        if (question.questionType === QuestionType.FillInTheBlank) {
          requireValid(answer.answer.replace(/;\s*$/, '').split(';').every((option) => option.trim()), `${label} contains an empty answer option`)
        }
      }
    })
    const correctCount = answers.filter((answer) => answer.isCorrect === true).length
    if (question.questionType === QuestionType.SingleChoice) {
      requireValid(correctCount === 1, `${label} must have exactly 1 correct answer`)
    } else if (question.questionType === QuestionType.MultipleChoice) {
      requireValid(correctCount >= 2, `${label} must have at least 2 correct answers`)
    }
  })
}
