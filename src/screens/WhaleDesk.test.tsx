import { render, screen, fireEvent, waitFor } from '@testing-library/react'
import { it, expect, vi } from 'vitest'
import type { RuntimeBridge } from '../platform/types'
import { WhaleDesk } from './WhaleDesk'

it('opens a clean home without fetching or displaying library text when there is no active work', async () => {
  const companionDashboard = vi.fn(({ operation }: { operation: string }) => Promise.resolve({
    items: operation === 'knowledgeList' ? [{ id: 'only-note', text: '仅供私人阅读' }] : [],
  }))
  render(<WhaleDesk bridge={{ companionDashboard } as unknown as RuntimeBridge}
    sessionIds='["s"]' resume={vi.fn()} draft={vi.fn()}>start</WhaleDesk>)
  await waitFor(() => expect(companionDashboard).toHaveBeenCalledWith({ operation: 'entrustDesk', sessions: ['s'] }))
  expect(companionDashboard).toHaveBeenCalledOnce()
  expect(screen.getByText('start')).toBeVisible()
  expect(screen.queryByText('仅供私人阅读')).toBeNull()
})

it('keeps shared text local until selected and opens the owning conversation', async () => {
  const resume = vi.fn()
  const draft = vi.fn()
  const companionDashboard = vi.fn(async ({operation}) => {
    await Promise.resolve()
    if (operation === 'knowledgeList') return {items:[{id:'capture', text:'交通安排'}]}
    if (operation === 'entrustExport') return {fileName:'report.txt'}
    return {items:[{id:'key', session:'s', state:'open', title:'活动', due:0, updates:['改地点'], method:'核定人数'}]}
  })
  render(<WhaleDesk bridge={{companionDashboard} as unknown as RuntimeBridge}
    sessionIds='["s"]' resume={resume} draft={draft}>start</WhaleDesk>)
  const entry = await screen.findByText('活动')
  expect(companionDashboard).not.toHaveBeenCalledWith({ operation: 'knowledgeList' })
  fireEvent.click(entry)
  expect(draft).not.toHaveBeenCalled()
  fireEvent.click(await screen.findByText('放入草稿'))
  expect(draft).toHaveBeenCalledWith(expect.stringContaining('交通安排'))
  fireEvent.click(screen.getByText('复用到草稿'))
  expect(draft).toHaveBeenCalledWith(expect.stringContaining('核定人数'))
  fireEvent.change(screen.getByRole('searchbox'), {target:{value:'改地点'}})
  fireEvent.click(screen.getByText('保存材料到下载目录'))
  expect(await screen.findByRole('status')).toHaveTextContent('report.txt')
  expect(companionDashboard).toHaveBeenCalledWith({operation:'entrustExport', session:'s', id:'key', version:1})
  fireEvent.click(screen.getByText('回到原对话'))
  expect(resume).toHaveBeenCalledWith('s')
})

it('delivers new work from another conversation without dismissing the open draft', async () => {
  const companionDashboard = vi.fn(async ({operation}) => {
    await Promise.resolve()
    if (operation === 'entrustAck') return {ok: true}
    return {items:[{id:'b', session:'other', state:'open', title:'复盘', due:0,
      work:{state:'ready',token:'v2',unread:true,text:'更新后的会议议程'}}]}
  })
  render(<WhaleDesk bridge={{companionDashboard} as unknown as RuntimeBridge}
    sessionIds='["s","other"]' active="s" resume={vi.fn()} draft={vi.fn()} />)
  fireEvent.click(await screen.findByText('复盘'))
  fireEvent.click(screen.getByText(/新稿 ·/))
  await vi.waitFor(() => expect(companionDashboard).toHaveBeenCalledWith({operation:'entrustAck',id:'b',token:'v2'}))
  expect(screen.getByText('更新后的会议议程')).toBeVisible()
})

it('offers a draft for an opening and a separate read-only recheck in the original session', async () => {
  const draft = vi.fn()
  const recheck = vi.fn()
  const companionDashboard = vi.fn(() => Promise.resolve({items:[{
    id:'abcd1234-full',session:'s',state:'open',title:'比价',due:Date.now()+3600000,
    conflict:true,opening:Date.now()+7200000,watch:{question:'查报价',plan:{surface:'main'}},
  }]}))
  render(<WhaleDesk bridge={{companionDashboard} as unknown as RuntimeBridge} sessionIds='["s"]'
    active="s" resume={vi.fn()} draft={draft} recheck={recheck} />)
  fireEvent.click(await screen.findByText('比价'))
  fireEvent.click(screen.getByText(/时间冲突 ·/))
  fireEvent.click(screen.getByText(/按已有托付可改到/))
  expect(draft).toHaveBeenCalledWith(expect.stringContaining('比价'))
  expect(recheck).not.toHaveBeenCalled()
  fireEvent.click(screen.getByText('按原条件再查一次'))
  fireEvent.click(screen.getByText('在主屏复查并更新材料'))
  expect(recheck).toHaveBeenCalledWith('abcd1234')
})

it('keeps the paused goal on the original thread and only resumes on request', async () => {
  const proceed = vi.fn()
  const companionDashboard = vi.fn(() => Promise.resolve({items:[{
    id:'abc12345-full',session:'s',state:'open',title:'整理本周工作',due:0,
    execution:{state:'paused',result:'已核对资料',steps:[{tool:'read',label:'核对资料',ok:true}]},
  }]}))
  render(<WhaleDesk bridge={{companionDashboard} as unknown as RuntimeBridge} sessionIds='["s"]'
    active="s" resume={vi.fn()} draft={vi.fn()} proceed={proceed} />)
  fireEvent.click(await screen.findByText('整理本周工作'))
  expect(proceed).not.toHaveBeenCalled()
  fireEvent.click(screen.getByText('继续办理'))
  expect(proceed).toHaveBeenCalledWith('abc12345')
})

it('pauses the exact active research job and resumes the same task revision', async () => {
  const row = {id:'goal',session:'s',state:'open',research:'web',title:'资料对照',due:0,
    work:{state:'pending',token:'t1',hits:3}}
  const companionDashboard = vi.fn(({operation}) => {
    if (operation === 'entrustPause') row.work.state = 'paused'
    if (operation === 'entrustPrepare') row.work.state = 'pending'
    return Promise.resolve(operation === 'entrustDesk' ? {items:[{...row, work:{...row.work}}]} : {...row.work})
  })
  render(<WhaleDesk bridge={{companionDashboard} as unknown as RuntimeBridge} sessionIds='["s"]'
    active="s" resume={vi.fn()} draft={vi.fn()} />)
  fireEvent.click(await screen.findByText('资料对照'))
  fireEvent.click(screen.getByText('暂停'))
  fireEvent.click(await screen.findByText('继续查阅'))
  expect(companionDashboard).toHaveBeenCalledWith({operation:'entrustPause',id:'goal',token:'t1'})
  expect(companionDashboard).toHaveBeenCalledWith({operation:'entrustPrepare',session:'s',id:'goal',version:0})
})

it('only surfaces a decision from another conversation and acknowledges its revision', async () => {
  const link = {token:'revision',unread:true,change:'场地发生变化',quote:'改在北厅',draft:'新路线',question:'要调整出发时间吗？',ref:{kind:'note',id:'n'}}
  const companionDashboard = vi.fn(({operation}) => Promise.resolve(operation === 'entrustLinkAck' ? {ok:true} :
    {items:[{session:'other',id:'one',title:'出行',state:'open',link},
      {session:'other',id:'two',title:'无需拍板',state:'open',link:{...link,unread:false,question:''}}]}))
  render(<WhaleDesk bridge={{companionDashboard} as unknown as RuntimeBridge} sessionIds='["s","other"]'
    active="s" resume={vi.fn()} draft={vi.fn()} />)
  const prompt = await screen.findByText('要调整出发时间吗？', {selector:'strong'})
  expect(screen.queryByText(/无需拍板/)).toBeNull()
  fireEvent.click(prompt)
  fireEvent.click(screen.getByText(/出行/))
  await vi.waitFor(() => expect(companionDashboard).toHaveBeenCalledWith({operation:'entrustLinkAck',id:'one',token:'revision'}))
  fireEvent.click(screen.getByText('更新稿与依据'))
  expect(screen.getByText('新路线')).toBeVisible()
})

it('shows the updated plan as current and restores the original on dismissal', async () => {
  const link = {token:'v2',phase:'ready',change:'确认到场人数',quote:'共三人',draft:'备稿',question:'',ref:{kind:'note',id:'n'},
    revision:{checklist:'三份材料',missing:'',brief:'按三人准备',total:'75 元'}}
  const companionDashboard = vi.fn(({operation}) => Promise.resolve(operation === 'entrustDismiss' ? {ok:true} :
    {items:[{session:'s',id:'one',title:'培训',state:'open',link,brief:'按两人准备',checklist:'两份材料'}]}))
  render(<WhaleDesk bridge={{companionDashboard} as unknown as RuntimeBridge} sessionIds='["s"]'
    active="s" resume={vi.fn()} draft={vi.fn()} />)
  fireEvent.click(await screen.findByText('培训',{selector:'strong'}))
  fireEvent.click(screen.getByText(/培训/,{selector:'summary'}))
  expect(screen.getByText('按三人准备')).toBeVisible()
  expect(screen.getByText('按两人准备')).not.toBeVisible()
  fireEvent.click(screen.getByText('调整依据与原稿'))
  fireEvent.click(screen.getByText('恢复原稿'))
  await vi.waitFor(() => expect(screen.getByText('按两人准备')).toBeVisible())
  expect(companionDashboard).toHaveBeenCalledWith({operation:'entrustDismiss',id:'one',token:'v2'})
})

it('resumes an interrupted run only once in the active conversation', async () => {
  const recover = vi.fn()
  const companionDashboard = vi.fn(() => Promise.resolve({items:['a','b'].map(session => ({
    id:'abc12345-full',session,state:'open',title:'整理资料',due:0,execution:{state:'paused',recover:session}
  }))}))
  render(<WhaleDesk bridge={{companionDashboard} as unknown as RuntimeBridge} sessionIds='["a","b"]'
    active="b" resume={vi.fn()} draft={vi.fn()} recover={recover} />)
  await waitFor(() => expect(recover).toHaveBeenCalledWith('abc12345','b'))
  fireEvent.focus(window)
  await waitFor(() => expect(companionDashboard.mock.calls.length).toBeGreaterThan(1))
  expect(recover).toHaveBeenCalledTimes(1)
})

it('resumes the highest ranked eligible task without competing for the phone', async () => {
  const recover = vi.fn()
  const companionDashboard = vi.fn(() => Promise.resolve({items:[2,0,1].map(rank => ({
    id:'task000' + rank, session:'a', state:'open', title:'准备材料', due:0, rank,
    waitingFor:rank === 0 ? '充电后继续' : undefined, execution:{state:'paused',recover:'checkpoint' + rank}
  }))}))
  render(<WhaleDesk bridge={{companionDashboard} as unknown as RuntimeBridge} sessionIds='["a"]'
    active="a" resume={vi.fn()} draft={vi.fn()} recover={recover} />)
  await waitFor(() => expect(recover).toHaveBeenCalledWith('task0001','checkpoint1'))
  expect(recover).toHaveBeenCalledTimes(1)
})

it('shows a queued save once and sends the bound decision through the existing gate', async () => {
  const companionDashboard = vi.fn(({operation}) => Promise.resolve(operation === 'resolveToolApproval' ? {ok:true} : {items:[{
    id:'form',state:'open',title:'场地登记',due:0,session:'other',operations:[{}],
    work:{state:'approval',approvalId:'ap-test',summary:'在登记表点击保存'}
  }]}))
  render(<WhaleDesk bridge={{companionDashboard} as unknown as RuntimeBridge}
    sessionIds='["s","other"]' active="s" resume={vi.fn()} draft={vi.fn()} />)
  expect(await screen.findByText('在登记表点击保存')).toBeInTheDocument()
  expect(screen.queryByText('继续办理')).toBeNull()
  fireEvent.click(screen.getByText('确认并继续'))
  await waitFor(() => expect(companionDashboard).toHaveBeenCalledWith({operation:'resolveToolApproval',id:'ap-test',accept:true}))
})
