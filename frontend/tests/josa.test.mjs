import { test } from 'node:test';
import assert from 'node:assert/strict';
import { eun, ro } from '../src/utils/josa.js';

test('particles follow the final consonant', () => {
  assert.deepEqual(['채팅', '내 레시피', '달', '라이트', '시스템 설정'].map(ro), ['으로', '로', '로', '로', '으로']);
  assert.deepEqual(['알레르기', '식단 제한', '복용약'].map(eun), ['는', '은', '은']);
  assert.deepEqual([ro('PLUS'), eun(''), ro(undefined)], ['(으)로', '은(는)', '(으)로']);
});
