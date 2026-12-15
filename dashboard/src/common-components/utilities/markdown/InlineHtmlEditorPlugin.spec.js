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

import { afterEach, describe, expect, it } from 'vitest'
import Editor from '@toast-ui/editor'
import fontSize from 'tui-editor-plugin-font-size'
import { inlineHtmlEditorPlugin } from './InlineHtmlEditorPlugin.js'

describe('Description editor inline HTML compatibility', () => {
  let host
  let editor

  function createEditor(initialValue, initialEditType = 'wysiwyg') {
    host = document.createElement('div')
    document.body.appendChild(host)
    editor = new Editor({
      el: host,
      initialValue,
      initialEditType,
      plugins: [fontSize, inlineHtmlEditorPlugin],
      usageStatistics: false,
      autofocus: false,
    })
  }

  function renderedContent() {
    const template = document.createElement('template')
    template.innerHTML = editor.getHTML()
    return template.content
  }

  afterEach(() => {
    editor?.destroy()
    host?.remove()
    editor = undefined
    host = undefined
  })

  it.each([
    ['inline pre', 'Before <pre>example</pre> after.', 'Before example after.'],
    ['uppercase pre with attributes', 'Before <PRE class="example">example</PRE> after.', 'Before example after.'],
    ['inline comment', 'Before <!-- editor note -->after.', 'Before after.'],
  ])('preserves editable text when switching to WYSIWYG with %s', (_, markdown, expectedText) => {
    createEditor('Initial content', 'markdown')
    editor.setMarkdown(markdown, false)
    expect(editor.getMarkdown()).toBe(markdown)

    editor.changeMode('wysiwyg', true)

    expect(renderedContent().querySelector('p')?.textContent).toBe(expectedText)
  })

  it('opens a saved description containing inline pre tags directly in WYSIWYG', () => {
    createEditor('Before <pre>example</pre> after.')

    expect(renderedContent().querySelector('p')?.textContent).toBe('Before example after.')
  })

  describe.each(['wysiwyg', 'markdown'])('recovering drafts opened in %s mode', (initialEditType) => {
    it.each([
      ['an unfinished comment', ' <!-- draft note\n\nKeep this text &amp; its spelling',
        ['<!-- draft note', '', 'Keep this text &amp; its spelling']],
      ['an unfinished tag', ' <div title="unfinished\n\n**After**',
        ['<div title="unfinished', 'After']],
    ])('keeps %s and the remaining draft editable', (_, draft, expectedParagraphs) => {
      const markdown = `**Before**\n\n${draft}`
      createEditor(markdown, initialEditType)
      if (initialEditType === 'markdown') {
        expect(editor.getMarkdown()).toBe(markdown)
        editor.changeMode('wysiwyg', true)
      }

      const editable = host.querySelector('.toastui-editor-ww-container [contenteditable="true"]')
      expect(editable.querySelector('strong')?.textContent).toBe('Before')
      expect(Array.from(editable.querySelectorAll('p'), (paragraph) => paragraph.textContent)).toEqual([
        'Before',
        ...expectedParagraphs,
      ])
    })
  })

  it.each([
    ['a standalone HTML pre block', '<pre>first\nsecond</pre>', 'pre code', 'first\nsecond'],
    ['inline code', 'Example: `<pre>example</pre>`.', 'p code', '<pre>example</pre>'],
    ['a fenced code block', '```html\n<pre>example</pre>\n```', 'pre code', '<pre>example</pre>'],
  ])('preserves %s', (_, markdown, selector, expectedText) => {
    createEditor(markdown)

    expect(renderedContent().querySelector(selector)?.textContent).toBe(expectedText)
  })

  it('preserves supported raw HTML formatting alongside inline pre tags', () => {
    createEditor('Before <pre>example</pre> and <strong>bold</strong> and <span style="font-size: 24px;">large</span>.')

    const content = renderedContent()
    expect(content.querySelector('strong')?.textContent).toBe('bold')
    const styledText = content.querySelector('span[style]')
    expect(styledText?.textContent).toBe('large')
    expect(styledText?.style.fontSize).toBe('24px')
  })

  it('round-trips ordinary Markdown', () => {
    const markdown = 'Some **bold** and *italic* text.'
    createEditor(markdown, 'markdown')

    editor.changeMode('wysiwyg', true)
    editor.changeMode('markdown', true)

    expect(editor.getMarkdown()).toBe(markdown)
  })
})
