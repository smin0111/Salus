import { test } from 'node:test';
import assert from 'node:assert/strict';
import { getApiErrorMessage } from '../src/utils/apiError.js';

test('only server failures carry the reference number', () => {
  const error = (status, requestId) => ({ response: { status, data: { message: '안내', requestId } } });
  assert.equal(getApiErrorMessage(error(500, 'abc-1')), '안내\n오류 번호 abc-1');
  assert.equal(getApiErrorMessage(error(500)), '안내');
  assert.equal(getApiErrorMessage(error(400, 'abc-1')), '안내');
  assert.equal(getApiErrorMessage(error(429, 'abc-1')), '안내');
});
