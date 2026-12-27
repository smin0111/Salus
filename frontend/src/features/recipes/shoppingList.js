// 내 레시피 여러 개의 재료를 장보기 목록으로 합칩니다. 단위가 다르거나 이름이 다른 재료는 합치지 않습니다.

export const MAX_SHOPPING_RECIPES = 7;

const UNITS = ['kg', 'g', 'ml', 'L', 'l', 'cc', '개', '장', '대', '모', '컵', '큰술', '작은술', '공기', '쪽', '줌', '단', '봉지', '봉', '캔', '마리', '줄기', '줄', '알', '톨', '포기', '팩', '병', '스푼', 'T', 't'];
const NUMBER = '(?:\\d+\\s+\\d+/\\d+|\\d+/\\d+|\\d{1,3}(?:,\\d{3})+|\\d+(?:\\.\\d+)?)';
// "두부 1/2모", "돼지고기 앞다리 200 g", "물 1,500ml". 이름은 글자나 닫는 괄호로 끝나야 합니다.
const MEASURED = new RegExp(`^(.*[\\p{L})\\]])\\s*(${NUMBER})\\s*(${UNITS.join('|')})$`, 'u');
// "1~2개", "1큰술에서 2큰술", "1봉지 또는 2봉지", "200g x 2개"처럼 앞에 다른 숫자가 있거나 범위로 적은 줄은
// 뒤쪽 숫자만으로 양을 알 수 없어 계산하지 않습니다. 괄호 안의 숫자("소시지(100g) 2개")는 설명으로 봅니다.
const PARTIAL = /\d|\s(?:또는|혹은|내지|or|to)$|(?:에서|부터)$/i;
const VAGUE = /^(.*\S)\s+(약간|조금|적당량|적당히|소량|한 꼬집|취향껏)$/;

const toNumber = text => text.replace(/,/g, '').trim().split(/\s+/).reduce((sum, part) => {
  const [top, bottom] = part.split('/').map(Number);
  return sum + (bottom === undefined ? top : bottom ? top / bottom : NaN);
}, 0);

// 소수 둘째 자리까지 보여 주되, 아주 적은 양이 0이 되지 않게 합니다.
const format = value => String(Math.round(value * 100) / 100 || Number(value.toPrecision(2)));

/** 재료 한 줄을 이름·양·단위로 나눕니다. 읽을 수 없으면 양은 null이고 적힌 글을 그대로 둡니다. */
export const readIngredient = line => {
  const text = (line || '').replace(/\s+/g, ' ').trim();
  const found = text.match(MEASURED);
  const measured = found && !PARTIAL.test(found[1].replace(/\([^()]*\)|\[[^[\]]*\]/g, '')) ? found : null;
  const amount = measured ? toNumber(measured[2]) : NaN;
  if (measured && Number.isFinite(amount)) return { name: measured[1].trim(), amount, unit: measured[3] === 'l' ? 'L' : measured[3], text: '' };
  const vague = text.match(VAGUE);
  return vague ? { name: vague[1], amount: null, unit: '', text: vague[2] } : { name: text, amount: null, unit: '', text: '' };
};

// 양을 읽지 못한 줄은 더할 수 없으므로 몇 번 나왔는지 남깁니다. "고추 1~2개 (2번)", "대파 50g + 양 안 적힘 1번"
const amountsOf = ({ sums, texts, unread }) => {
  const known = [...[...sums].map(([unit, sum]) => format(sum) + unit), ...texts];
  if (!known.length) return unread > 1 ? [`(${unread}번)`] : [];
  return unread ? [...known, `양 안 적힘 ${unread}번`] : known;
};

/**
 * recipes: [{ title, ingredients, servings, wanted }]. wanted(만들 인분)와 servings(레시피 인분)가 모두 있으면 양을 비율로 바꿉니다.
 * 결과: [{ key, name, amounts: ['300g', '1모'], from: ['김치찌개'], asWritten }]. asWritten이면 인분을 바꿨지만 계산하지 못한 양이 있습니다.
 */
export const buildShoppingList = recipes => {
  const items = new Map();
  for (const recipe of recipes) {
    const ratio = recipe.servings > 0 && recipe.wanted > 0 ? recipe.wanted / recipe.servings : 1;
    for (const line of recipe.ingredients || []) {
      const read = readIngredient(line);
      if (!read.name) continue;
      const key = read.name.replace(/\s+/g, '').toLocaleLowerCase('ko-KR');
      if (!items.has(key)) items.set(key, { key, name: read.name, sums: new Map(), texts: new Set(), unread: 0, from: new Set(), asWritten: false });
      const item = items.get(key);
      item.from.add(recipe.title);
      if (read.amount !== null) item.sums.set(read.unit, (item.sums.get(read.unit) || 0) + read.amount * ratio);
      else {
        if (read.text) item.texts.add(read.text);
        else item.unread += 1;
        if (ratio !== 1) item.asWritten = true;
      }
    }
  }
  return [...items.values()].map(item => ({
    key: item.key,
    name: item.name,
    amounts: amountsOf(item),
    from: [...item.from],
    asWritten: item.asWritten,
  }));
};

/** 메모장이나 메신저에 붙여 넣을 글입니다. 이미 있는 재료(checked)는 뺍니다. */
export const shoppingListText = (items, checked = new Set()) => items
  .filter(item => !checked.has(item.key))
  .map(item => `- ${[item.name, item.amounts.join(' + ')].filter(Boolean).join(' ')}`)
  .join('\n');
