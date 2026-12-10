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
import { afterEach, describe, expect, it, vi } from 'vitest'
import { isAllowedInlineMarkdownImage } from '@/common-components/utilities/markdown/MarkdownImagePolicy.js'
import { useImgHandler } from './UseImgHandler.js'

vi.mock('@/common-components/utilities/markdown/MarkdownImagePolicy.js', async (importOriginal) => {
  const policy = await importOriginal()
  return {
    ...policy,
    isAllowedInlineMarkdownImage: vi.fn(policy.isAllowedInlineMarkdownImage),
  }
})

const inlineImage = 'data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7'
const diagram = `![Diagram](${inlineImage})`

describe('Extracting inline images', () => {
  const { extractImages, instructionsToKeepPlaceholders } = useImgHandler()

  it('leaves text, regular links, and non-inline images unchanged', () => {
    const markdown = `See [the diagram](${inlineImage}) or ![Thumbnail](/images/thumbnail.gif).`

    expect(extractImages(markdown)).toEqual({
      processedText: markdown,
      extractedImages: [],
      numImagesExtracted: 0,
      hasImages: false,
    })
  })

  it('assigns placeholders in source order, including for repeated images', () => {
    const thumbnail = `![Thumbnail](${inlineImage})`
    const markdown = `Before ${diagram}\n\n${thumbnail} and ${diagram} after.`

    expect(extractImages(markdown)).toEqual({
      processedText: 'Before ---IMG-0\n\n---IMG-1 and ---IMG-2 after.',
      extractedImages: [
        { placeholder: '---IMG-0', markdown: diagram, alt: 'Diagram', url: inlineImage },
        { placeholder: '---IMG-1', markdown: thumbnail, alt: 'Thumbnail', url: inlineImage },
        { placeholder: '---IMG-2', markdown: diagram, alt: 'Diagram', url: inlineImage },
      ],
      numImagesExtracted: 3,
      hasImages: true,
    })
    expect(extractImages(diagram).processedText).toBe('---IMG-0')
  })

  it.each([
    ['double quotes', String.raw`"A \"quoted\" title"`],
    ['single quotes', String.raw`'A \'quoted\' title'`],
    ['parentheses', String.raw`(A \(parenthesized\) title)`],
  ])('preserves titles delimited by %s without including them in the URL', (_, title) => {
    const markdown = `![Diagram](${inlineImage} ${title} )`

    expect(extractImages(markdown).extractedImages).toEqual([
      { placeholder: '---IMG-0', markdown, alt: 'Diagram', url: inlineImage },
    ])
  })

  it('tells the generator to preserve the placeholder format used by extraction', () => {
    expect(instructionsToKeepPlaceholders()).toContain('---IMG-<number>')
    expect(instructionsToKeepPlaceholders()).toContain('same spot')
  })
})

describe('Restoring inline images', () => {
  const { extractImages, reinsertImages } = useImgHandler()
  const placementError = 'Generated content placed an image placeholder in an unsafe context.'
  const lengthError = (limit) => `Generated content exceeds the maximum length of ${limit} characters after restoring images.`

  it.each([
    ['omitted', undefined],
    ['empty', []],
  ])('returns the response unchanged when the extracted image list is %s', (_, images) => {
    const text = 'Keep this text and ---IMG-0.'

    expect(reinsertImages(text, images, text.length)).toEqual({ text, unusedImages: [] })
  })

  it('restores repeated and Markdown-escaped placeholders in response order', () => {
    const thumbnail = `![Thumbnail](${inlineImage} "Small diagram")`
    const { extractedImages } = extractImages(`${diagram}\n\n${thumbnail}`)
    const response = String.raw`---IMG-1 then \-\-\-IMG\-0 and again \---IMG-1.`

    expect(reinsertImages(response, extractedImages)).toEqual({
      text: `${thumbnail} then ${diagram} and again ${thumbnail}.`,
      unusedImages: [],
    })
  })

  it('keeps unknown placeholders unchanged and reports unused images in source order', () => {
    const { extractedImages } = extractImages(`${diagram} ${diagram} ${diagram}`)

    expect(reinsertImages('---IMG-1 ---IMG-10 ---IMG-99', extractedImages)).toEqual({
      text: `${diagram} ---IMG-10 ---IMG-99`,
      unusedImages: [extractedImages[0], extractedImages[2]],
    })
  })

  it('preserves literal replacement tokens, placeholders, and URLs in the original alt text', () => {
    const markdown = `![Price $& ---IMG-1 ${inlineImage}](${inlineImage})`
    const { extractedImages } = extractImages(`${markdown} ${diagram}`)

    expect(reinsertImages('---IMG-0', extractedImages)).toEqual({
      text: markdown,
      unusedImages: [extractedImages[1]],
    })
  })

  it('enforces the response length limit even with no images to restore', () => {
    expect(() => reinsertImages('Too long', [], 7)).toThrow(lengthError(7))
  })

  it('counts every restored occurrence toward the final length limit', () => {
    const { extractedImages } = extractImages(diagram)
    const response = String.raw`---IMG-0 and \-\-\-IMG\-0`
    const text = `${diagram} and ${diagram}`

    expect(reinsertImages(response, extractedImages, text.length)).toEqual({ text, unusedImages: [] })
    expect(() => reinsertImages(response, extractedImages, text.length - 1))
      .toThrow(lengthError(text.length - 1))
  })

  it('rejects a destination that does not contain valid base64 characters', () => {
    const { processedText, extractedImages } = extractImages('![Diagram](data:image/gif;base64,invalid!)')

    expect(() => reinsertImages(processedText, extractedImages)).toThrow(placementError)
  })

  it.each([
    ['inline code', '`---IMG-0`'],
    ['a fenced code block', '```text\n---IMG-0\n```'],
    ['an HTML attribute', '<div title="---IMG-0">Caption</div>'],
    ['a complete HTML comment', '<!-- ---IMG-0 -->'],
  ])('rejects a placeholder inside %s', (_, response) => {
    const { extractedImages } = extractImages(diagram)

    expect(() => reinsertImages(response, extractedImages)).toThrow(placementError)
  })
})

describe('Generated Markdown image validation', () => {
  const { validateGeneratedImages } = useImgHandler()
  const recoveredMarkdown = `<!-- Unfinished note\n\n${diagram}`
  const unsupportedImage = 'data:image/tiff;base64,AAAA'
  const validationError = 'Generated content contains external or unsupported images.'
  const imagePolicy = vi.mocked(isAllowedInlineMarkdownImage)

  afterEach(() => {
    imagePolicy.mockReset()
  })

  it('rejects non-string generated content', () => {
    expect(() => validateGeneratedImages(null)).toThrow('Expected generated Markdown to be a string.')
  })

  it.each([
    ['text with no images', 'A **formatted** question.'],
    ['a supported Markdown image', diagram],
    ['a supported HTML image', `<img src="${inlineImage}" alt="Diagram">`],
    ['image syntax shown as code', `\`![Diagram](${unsupportedImage})\``],
    ['image syntax inside a complete comment', `<!-- ![Diagram](${unsupportedImage}) -->`],
  ])('accepts %s', (_, markdown) => {
    expect(() => validateGeneratedImages(markdown)).not.toThrow()
  })

  it.each([
    ['an unsupported Markdown image type', `![Diagram](${unsupportedImage})`],
    ['an unsupported HTML image type', `<img src="${unsupportedImage}" alt="Diagram">`],
    ['an HTML image with a srcset attribute', `<img src="${inlineImage}" srcset="${inlineImage} 2x" alt="Diagram">`],
  ])('rejects %s', (_, markdown) => {
    expect(() => validateGeneratedImages(markdown)).toThrow(validationError)
  })

  it('rejects a recovered Markdown image when the image policy denies its destination', () => {
    // Exercise the rejection with an inline fixture that cannot make an external request.
    imagePolicy.mockReturnValue(false)

    expect(() => validateGeneratedImages(recoveredMarkdown)).toThrow(validationError)
    expect(imagePolicy).toHaveBeenCalledWith(inlineImage)
  })

  it('accepts a recovered Markdown image that the image policy allows', () => {
    expect(() => validateGeneratedImages(recoveredMarkdown)).not.toThrow()
    expect(imagePolicy).toHaveBeenCalledWith(inlineImage)
  })
})
