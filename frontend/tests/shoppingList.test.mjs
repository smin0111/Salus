import { test } from 'node:test';
import assert from 'node:assert/strict';
import { buildShoppingList, readIngredient, shoppingListText } from '../src/features/recipes/shoppingList.js';

test('reads amounts and keeps unreadable lines as written', () => {
  assert.deepEqual(readIngredient('돼지고기 앞다리  200 g'), { name: '돼지고기 앞다리', amount: 200, unit: 'g', text: '' });
  assert.deepEqual(readIngredient('두부1/2모'), { name: '두부', amount: 0.5, unit: '모', text: '' });
  assert.equal(readIngredient('간장 1 1/2큰술').amount, 1.5);
  assert.deepEqual(readIngredient('물 1,500ml'), { name: '물', amount: 1500, unit: 'ml', text: '' });
  assert.deepEqual(readIngredient('두부(부침용) 1모'), { name: '두부(부침용)', amount: 1, unit: '모', text: '' });
  assert.deepEqual(readIngredient('소금 약간'), { name: '소금', amount: null, unit: '', text: '약간' });
  for (const line of ['고추 1~2개', '물 2-3컵', '대파', '두부(부침용)', '두부 1/0모',
    '고추 1–2개', '고추 1 ~ 2개', '고추 1에서 2개', '고추 1개나 2개', '햄 200g x 2개', '달걀 1+1개', '두부 1.5.2모',
    '간장 1큰술에서 2큰술', '라면 1봉지 또는 2봉지', '마늘 한 쪽에서 2쪽', '양파 반 개 또는 1개']) assert.deepEqual(readIngredient(line), { name: line, amount: null, unit: '', text: '' });
});

test('adds the same ingredient only when the unit matches and scales by servings', () => {
  const list = buildShoppingList([
    { title: '김치찌개', servings: 2, wanted: 4, ingredients: ['두부 1/2모', '신김치 200g', '소금 약간', '고추 1~2개'] },
    { title: '두부조림', servings: 2, wanted: 2, ingredients: ['두부 1모', '두부 100g', '김치 50g', '소금 약간'] },
  ]);
  const get = name => list.find(item => item.name === name);
  assert.deepEqual(get('두부').amounts, ['2모', '100g']);
  assert.deepEqual(get('두부').from, ['김치찌개', '두부조림']);
  assert.deepEqual(get('신김치').amounts, ['400g']);
  assert.deepEqual(get('김치').amounts, ['50g']);
  assert.deepEqual(get('소금').amounts, ['약간']);
  assert.equal(get('소금').asWritten, true);
  assert.equal(get('고추 1~2개').asWritten, true);
});

test('unknown servings never change the written amount', () => {
  const [item] = buildShoppingList([{ title: 'a', servings: null, wanted: null, ingredients: ['밥 1공기'] }]);
  assert.deepEqual([item.amounts, item.asWritten], [['1공기'], false]);
});

test('copied text leaves out what is already at home', () => {
  const list = buildShoppingList([{ title: 'a', servings: 1, wanted: 1, ingredients: ['밥 1공기', '대파', '두부 1모'] }]);
  assert.equal(shoppingListText(list, new Set(['두부'])), '- 밥 1공기\n- 대파');
});

test('changing servings never rewrites a range or a separated number', () => {
  const list = buildShoppingList([{ title: 'a', servings: 1, wanted: 2, ingredients: ['고추 1–2개', '물 1,500ml', '간장 1큰술에서 2큰술', '소시지(100g) 2개'] }]);
  assert.deepEqual(list.map(item => [item.name, item.amounts, item.asWritten]), [['고추 1–2개', [], true], ['물', ['3000ml'], false],
    ['간장 1큰술에서 2큰술', [], true], ['소시지(100g)', ['4개'], false]]);
});

test('lines that cannot be added are counted, never dropped', () => {
  const list = buildShoppingList([
    { title: 'a', servings: 1, wanted: 1, ingredients: ['고추 1~2개', '대파 50g'] },
    { title: 'b', servings: 1, wanted: 1, ingredients: ['고추 1~2개', '대파'] },
  ]);
  assert.equal(shoppingListText(list), '- 고추 1~2개 (2번)\n- 대파 50g + 양 안 적힘 1번');
});

test('a tiny amount is never shown as zero', () => {
  const [item] = buildShoppingList([{ title: 'a', servings: 20, wanted: 1, ingredients: ['소금 0.05g'] }]);
  assert.deepEqual(item.amounts, ['0.0025g']);
});
