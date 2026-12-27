import test from 'node:test';
import assert from 'node:assert/strict';
import { nextFocus } from '../src/utils/focusRecovery.js';

const el = (tag, extra = {}) => ({ tag, disabled: false, getAttribute: () => null, querySelectorAll: () => [], ...extra });
const body = el('body');
const area = ({ inside = [], panel = null, heading = null, buttons = [] }) => ({
  contains: node => inside.includes(node),
  querySelector: selector => (selector === '[data-focus-panel]' ? panel : heading),
  querySelectorAll: () => buttons,
});
const run = (root, options) => nextFocus({ root, before: null, waiting: null, active: body, body, ...options });

test('눌렀던 버튼이 사라지면 새로 열린 패널의 입력칸, 없으면 패널로 옮긴다', () => {
  const opened = el('button');
  const input = el('input');
  const panel = el('div');
  assert.equal(run(area({ panel }), { before: opened }).focus, panel);
  assert.equal(run(area({ panel: { ...panel, querySelectorAll: () => [el('input', { disabled: true }), input] } }), { before: opened }).focus, input);
});

test('패널이 닫히면 그 영역의 누를 수 있는 첫 버튼, 화면 전환이면 제목으로 돌아간다', () => {
  const add = el('button');
  const heading = el('h1');
  const closed = el('button');
  assert.equal(run(area({ buttons: [el('button', { getAttribute: () => 'true' }), add] }), { before: closed }).focus, add);
  assert.equal(run(area({ heading, buttons: [add] }), { before: closed, fallback: 'heading' }).focus, heading);
});

test('저장 중 잠긴 버튼은 기다렸다가 다시 눌릴 때 돌아가고, 사라졌으면 다음 자리로 간다', () => {
  const locked = el('button', { disabled: true });
  const first = run(area({ inside: [locked] }), { before: locked, active: locked });
  assert.deepEqual(first, { focus: null, waiting: locked });
  const unlocked = Object.assign(locked, { disabled: false });
  assert.equal(run(area({ inside: [unlocked] }), { waiting: unlocked }).focus, unlocked);
  const next = el('button');
  assert.equal(run(area({ buttons: [next] }), { waiting: locked }).focus, next);
});

test('포커스가 남아 있거나 사용자가 다른 곳으로 옮겼으면 건드리지 않는다', () => {
  const button = el('button');
  const elsewhere = el('input');
  const none = { focus: null, waiting: null };
  assert.deepEqual(run(area({ inside: [button] }), { before: button, active: button }), none);
  assert.deepEqual(run(area({ buttons: [button] }), { waiting: button, active: elsewhere }), none);
  assert.deepEqual(run(area({ buttons: [button] }), {}), none);
});
