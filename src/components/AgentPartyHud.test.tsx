import { render } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import { AgentPartyHud } from './AgentPartyHud'
import type { PartyMemberItem } from '../chat/agentParty'

const noop = vi.fn()

describe('AgentPartyHud', () => {
  it('renders distinct role avatars and accurately separates running, paused, done, and failed states', () => {
    const members: PartyMemberItem[] = [
      { id: 'w1', title: '架构拆解', role: 'planner', status: 'running', step: '正在规划步骤', round: 2, elapsedSec: 5 },
      { id: 'w2', title: '资料查证', role: 'researcher', status: 'paused', attention: '已达本阶段额度上限', round: 4, elapsedSec: 18 },
      { id: 'w3', title: '代码生成', role: 'operator', status: 'completed', handoffKey: 'artifact/code', round: 3, elapsedSec: 12 },
      { id: 'w4', title: '边界校验', role: 'verifier', status: 'failed', step: '网络请求超时', round: 1, elapsedSec: 9 },
      { id: 'w5', title: '协作整理', role: 'general', status: 'queued' },
    ]

    const { container } = render(
      <AgentPartyHud members={members} onReply={noop} onStop={noop} onStopAll={noop} />,
    )

    expect(container.querySelector('.whale-role-avatar.is-role-planner.is-state-working')).toBeTruthy()
    expect(container.querySelector('.whale-role-avatar.is-role-researcher.is-state-alert')).toBeTruthy()
    expect(container.querySelector('.whale-role-avatar.is-role-operator.is-state-done')).toBeTruthy()
    expect(container.querySelector('.whale-role-avatar.is-role-verifier.is-state-failed')).toBeTruthy()
    expect(container.querySelector('.whale-role-avatar.is-role-general.is-state-queued')).toBeTruthy()

    // Member cards must not carry the pill capsule class that caused horizontal clipping in cute theme
    expect(container.querySelector('.whale-party-member.whale-worker-capsule')).toBeNull()
    // Failed and paused members must not be mislabeled as completed blackboard handoffs
    const doneBadges = container.querySelectorAll('.whale-party-status-text.is-done')
    expect(doneBadges.length).toBe(1)
  })
})
