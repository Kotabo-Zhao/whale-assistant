import { expect, test } from 'vitest'
import { studyRequest } from './studyRequest'

test('named study requests open the dedicated guide', () => {
  for (const text of ['用百词斩自动学单词', '帮我打开百词斩，自动学习', '在百词斩上帮我背单词', '百词斩自动学习', '请小鲸用百词斩复习单词！']) {
    expect(studyRequest(text), text).toBe(true)
  }
})

test('questions, other apps, scheduling and compound requests stay in chat', () => {
  for (const text of ['百词斩怎么自动学习', '百词斩学习失败', '不要用百词斩背词', '明天提醒我用百词斩背单词', '背单词', '打开百词斩学习然后打卡', '帮我填写百词斩学习计划', '帮我用百词斩学习100个单词']) {
    expect(studyRequest(text), text).toBe(false)
  }
})
