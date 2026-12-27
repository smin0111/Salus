import React, { useMemo, useRef, useState } from 'react';
import { ActivityIndicator, Platform, Pressable, ScrollView, Share, StyleSheet, Text, View } from 'react-native';
import { Ionicons } from '@expo/vector-icons';
import { getMyRecipe } from '../../api/myRecipes';
import { MAX_SHOPPING_RECIPES, buildShoppingList, shoppingListText } from '../../features/recipes/shoppingList';
import { readRecipe } from '../../features/recipes/editor';
import { getApiErrorMessage, isAuthError } from '../../utils/apiError';
import { Button, EmptyState, IconButton } from '../common';
import { colors } from '../../theme/colors';

const MAX_SERVINGS = 20;

// 눌러서 켜고 끄는 한 줄(레시피 고르기, 이미 있는 재료 표시)
function CheckRow({ checked, busy, disabled, label, detail, onPress, struck }) {
  return (
    <Pressable style={styles.check} disabled={disabled} onPress={onPress} accessibilityRole="checkbox"
      accessibilityState={{ checked, disabled: !!disabled }} aria-checked={checked} accessibilityLabel={[label, detail].filter(Boolean).join(', ')}>
      {busy ? <ActivityIndicator size="small" color={colors.action} />
        : <Ionicons name={checked ? 'checkbox' : 'square-outline'} size={22} color={checked ? colors.primary : colors.textTertiary} />}
      <View style={styles.checkBody}>
        <Text style={[styles.label, struck && checked && styles.struck]}>{label}</Text>
        {!!detail && <Text style={styles.detail}>{detail}</Text>}
      </View>
    </Pressable>
  );
}

/**
 * 내 레시피 여러 개를 골라 장보기 목록을 만듭니다. 화면에서만 쓰고 서버에 저장하지 않습니다.
 * recipes는 목록 화면이 이미 불러온 요약이고, 고른 것만 상세(재료)를 불러옵니다.
 */
export default function ShoppingList({ recipes, token, hasMore, loadingMore, onMore, onNotice }) {
  const [picked, setPicked] = useState([]); // [{ id, title, servings, wanted, ingredients }]
  const [busyId, setBusyId] = useState(null);
  const [have, setHave] = useState(new Set());
  const busyRef = useRef(false);
  const items = useMemo(() => buildShoppingList(picked), [picked]);
  const left = items.filter(item => !have.has(item.key)).length;

  const toggle = async recipe => {
    if (busyRef.current) return;
    if (picked.some(item => item.id === recipe.id)) { setPicked(picked.filter(item => item.id !== recipe.id)); return; }
    if (picked.length >= MAX_SHOPPING_RECIPES) { onNotice(`한 번에 ${MAX_SHOPPING_RECIPES}개까지 고를 수 있어요.`); return; }
    busyRef.current = true;
    setBusyId(recipe.id);
    try {
      const { current } = readRecipe((await getMyRecipe(recipe.id, token)).data, recipe.id);
      setPicked(list => [...list, { id: recipe.id, title: current.title, servings: current.servings,
        wanted: current.servings, ingredients: current.ingredients }]);
    } catch (e) {
      if (!isAuthError(e)) onNotice(getApiErrorMessage(e, '재료를 불러오지 못했어요.'));
    } finally {
      busyRef.current = false;
      setBusyId(null);
    }
  };

  const changeServings = (id, step) => setPicked(list => list.map(item => (item.id === id
    ? { ...item, wanted: Math.min(MAX_SERVINGS, Math.max(1, item.wanted + step)) } : item)));

  const toggleHave = key => setHave(current => {
    const next = new Set(current);
    if (!next.delete(key)) next.add(key);
    return next;
  });

  const send = async () => {
    const text = shoppingListText(items, have);
    try {
      if (Platform.OS === 'web') {
        await navigator.clipboard.writeText(text);
        onNotice('장보기 목록을 복사했어요.');
      } else {
        await Share.share({ message: text });
      }
    } catch {
      onNotice('복사하지 못했어요. 목록을 직접 선택해 복사해 주세요.');
    }
  };

  return (
    <ScrollView contentContainerStyle={styles.content}>
      <Text style={styles.title} accessibilityRole="header" aria-level={2}>만들 레시피</Text>
      {recipes.length === 0 && <EmptyState title="저장한 레시피가 없어요" description="레시피를 먼저 저장하면 재료를 모아 드려요." />}
      {recipes.map(recipe => {
        const chosen = picked.find(item => item.id === recipe.id);
        return (
          <View key={recipe.id} style={styles.row}>
            <CheckRow checked={!!chosen} busy={busyId === recipe.id} disabled={busyId !== null} label={recipe.title}
              detail={chosen && !chosen.servings ? '인분이 적혀 있지 않아 적힌 양 그대로 더해요' : ''} onPress={() => toggle(recipe)} />
            {chosen?.servings ? (
              <View style={styles.servings}>
                <IconButton icon="remove" label={`${recipe.title} 인분 줄이기`} disabled={chosen.wanted <= 1} onPress={() => changeServings(recipe.id, -1)} />
                <Text style={styles.count} accessibilityLiveRegion="polite">{chosen.wanted}인분</Text>
                <IconButton icon="add" label={`${recipe.title} 인분 늘리기`} disabled={chosen.wanted >= MAX_SERVINGS} onPress={() => changeServings(recipe.id, 1)} />
              </View>
            ) : null}
          </View>
        );
      })}
      {hasMore ? <Button label="레시피 더 보기" variant="ghost" loading={loadingMore} onPress={onMore} /> : null}

      {picked.length > 0 && (
        <>
          <Text style={styles.title} accessibilityRole="header" aria-level={2}>살 재료 {left}개</Text>
          <Text style={styles.detail}>집에 있는 재료를 누르면 복사할 목록에서 빠져요. 알레르기는 여기서 확인하지 않으니 레시피의 확인 결과와 포장 표시를 봐 주세요.</Text>
          {items.map(item => (
            <View key={item.key} style={styles.row}>
              <CheckRow struck checked={have.has(item.key)} label={[item.name, item.amounts.join(' + ')].filter(Boolean).join(' ')}
                detail={[item.from.length > 1 ? item.from.join(', ') : '', item.asWritten ? '일부 양은 인분에 맞춰 계산하지 못했어요' : ''].filter(Boolean).join(' · ')}
                onPress={() => toggleHave(item.key)} />
            </View>
          ))}
          <Button label={Platform.OS === 'web' ? '목록 복사' : '목록 공유'} icon="copy-outline" disabled={left === 0} onPress={send} style={styles.copy} />
        </>
      )}
    </ScrollView>
  );
}

const styles = StyleSheet.create({
  content: { padding: 16, paddingBottom: 48, width: '100%', maxWidth: 900, alignSelf: 'center' },
  title: { fontSize: 16, fontWeight: '600', color: colors.text, marginTop: 16, marginBottom: 8 },
  row: { flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center', borderBottomWidth: 1, borderBottomColor: colors.divider },
  check: { flexGrow: 1, flexShrink: 1, flexBasis: 180, flexDirection: 'row', alignItems: 'center', minHeight: 48, paddingVertical: 8 },
  checkBody: { flex: 1, minWidth: 0, marginLeft: 10 },
  label: { fontSize: 15, color: colors.text, lineHeight: 22 },
  struck: { textDecorationLine: 'line-through', color: colors.textSecondary },
  detail: { fontSize: 13, color: colors.textSecondary, lineHeight: 19 },
  servings: { flexDirection: 'row', alignItems: 'center' },
  count: { fontSize: 14, color: colors.text, minWidth: 48, textAlign: 'center' },
  copy: { marginTop: 16, alignSelf: 'flex-start' },
});
