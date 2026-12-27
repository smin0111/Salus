import { test } from 'node:test';
import assert from 'node:assert/strict';
import { reportStatusText, reportTitle } from '../src/features/feed/activity.js';

test('my report status never guesses that a report was handled', () => {
  assert.equal(reportStatusText('OPEN'), '확인 중');
  assert.equal(reportStatusText('RESOLVED'), '확인 후 숨겼어요');
  assert.equal(reportStatusText('NEW_STATUS'), '상태 확인 불가');
  assert.equal(reportStatusText(undefined), '상태 확인 불가');
  assert.equal(reportTitle({ targetType: 'FEED_COMMENT', reason: 'SPAM' }), '댓글 신고 · 광고·도배');
  assert.equal(reportTitle({ targetType: 'FEED_POST', reason: 'X' }), '공유 레시피 신고 · 사유 확인 불가');
});
