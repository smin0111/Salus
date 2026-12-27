import React, { useEffect, useState } from 'react';
import { Platform, Pressable, StyleSheet, Text, TextInput, View } from 'react-native';
import { Ionicons } from '@expo/vector-icons';
import { Button, FOCUS_PANEL, FocusKeeper, IconButton } from '../common';
import { color, radius, size, spacing, typography } from '../../theme/tokens';
import { MAX_PROFILE_ITEMS, groupSuggestions, hasLooseJamo, searchSuggestions } from '../../features/health/profileModel';

// 섹션 톤별 글자색과 배경색(알레르기는 경고색 등)
const TONES = {
  critical: { foreground: color.error, background: color.safety.reviewBg },
  caution: { foreground: color.warning, background: color.safety.cautionBg },
  positive: { foreground: color.success, background: color.safety.clearBg },
  info: { foreground: color.info, background: color.safety.partialBg },
  accent: { foreground: color.accent, background: color.accentSoft },
};

/**
 * 건강 프로필 섹션 하나(예: 알레르기)를 보여 주는 카드입니다.
 * editing=true면 항목 삭제 버튼과 새 항목 입력창을 표시합니다.
 * onAdd(candidate)가 true를 반환하면(추가 성공) 입력창을 비웁니다.
 */
export default function HealthProfileCard({
  section, items, editing, disabled, saving, error, notice, onReviewLatest, onEdit, onCancel, onSave, onAdd, onRemove,
  originalItems, unsaved, onInputChange, onRestore,
}) {
  const [value, setValue] = useState('');
  const [showAll, setShowAll] = useState(false);
  const [pendingNotice, setPendingNotice] = useState('');
  const tone = TONES[section.tone] || TONES.positive;

  // 입력창에 남은 글자도 "저장하지 않은 변경"이므로 화면에 알립니다.
  useEffect(() => {
    onInputChange?.(value);
  }, [value]);

  // 편집 중에는 원래 있던 항목과 새로 추가한 항목, 저장하면 지워질 항목을 구분해 보여 줍니다.
  const original = editing && Array.isArray(originalItems) ? originalItems : null;
  const isNewItem = item => Boolean(original) && !original.includes(item);
  const removedItems = original ? original.filter(item => !items.includes(item)) : [];

  useEffect(() => {
    if (!editing) { setValue(''); setShowAll(false); setPendingNotice(''); }
  }, [editing]);

  const query = value.trim();
  // 빈 칸이면 대표 후보, "전체 후보"를 누르면 아직 고르지 않은 후보 전부, 입력하면 초성·다른 표기까지 찾습니다.
  const remaining = editing ? (section.suggestions || []).filter(item =>
    !items.some(existing => existing.toLocaleLowerCase('ko-KR') === item.toLocaleLowerCase('ko-KR'))) : [];
  const allRemaining = remaining.length;
  const matches = !editing ? []
    : query ? searchSuggestions(section, query, items).slice(0, 12)
      : showAll ? remaining
        : searchSuggestions(section, '', items);
  // 낱자 검색어는 알레르기 칸에서만 저장이 막히므로, "저장되지 않아요" 안내도 알레르기 칸에만 보여 줍니다.
  const jamoQuery = section.key === 'allergies' && hasLooseJamo(query);

  const addValue = candidate => {
    if (saving) return;
    if (onAdd(candidate)) { setValue(''); setPendingNotice(''); }
  };

  const submit = () => addValue(value);

  // 알레르기 칸의 키보드 완료는 검색 중인 글자를 항목으로 넣지 않습니다. 직접 추가는 + 버튼으로만 합니다.
  const submitFromKeyboard = () => {
    if (section.key === 'allergies') {
      if (query) setPendingNotice('후보를 누르거나, 목록에 없으면 + 버튼으로 추가해 주세요.');
      return;
    }
    submit();
  };

  // 알레르기는 검색하다 남은 글자("땅", "계란")가 저장 버튼에 딸려 저장되면 안 됩니다.
  // 후보를 고르거나 + 버튼으로 직접 추가한 항목만 저장하고, 입력창에 글자가 남아 있으면 안내만 합니다.
  const save = () => {
    if (section.key === 'allergies') {
      if (query) {
        setPendingNotice(`입력창의 글자(‘${query}’)는 아직 추가되지 않았어요. 후보를 고르거나 + 버튼으로 추가한 뒤 저장해 주세요.`);
        return;
      }
      setPendingNotice('');
      onSave('');
      return;
    }
    onSave(value);
  };

  return (
    <FocusKeeper style={styles.section}>
      <View style={styles.heading}>
        <Text style={styles.title} accessibilityRole="header" aria-level={3}>{section.title}</Text>
        {!editing && (
          <Button variant="secondary" size="sm" label={items.length ? '수정' : '추가'}
            accessibilityLabel={`${section.title} ${items.length ? '수정' : '추가'}`}
            onPress={onEdit} disabled={disabled || saving} />
        )}
      </View>
      <Text style={styles.description}>{section.description}</Text>
      <View style={styles.items}>
        {items.length ? items.map(item => (
          <View key={item} style={[styles.tag, section.tone === 'critical' && { backgroundColor: tone.background }]}>
            <Text style={[styles.tagText, section.tone === 'critical' && { color: tone.foreground }]}>{item}</Text>
            {isNewItem(item) ? <Text style={styles.newBadge} accessibilityLabel="새로 추가함">새 항목</Text> : null}
            {editing ? (
              <IconButton
                icon="close"
                label={`${item} 삭제`}
                onPress={() => onRemove(item)}
                disabled={saving}
                iconColor={tone.foreground}
                style={styles.remove}
              />
            ) : null}
          </View>
        )) : (
          <View style={styles.emptyRow}>
            <Text style={styles.emptyText}>등록한 항목 없음</Text>
          </View>
        )}
      </View>

      {editing ? (
        <View dataSet={FOCUS_PANEL} style={styles.editor}>
          <TextInput
            value={value}
            editable={!saving}
            onChangeText={text => { setValue(text); setPendingNotice(''); }}
            onSubmitEditing={submitFromKeyboard}
            returnKeyType="done"
            placeholder={`${section.title} 추가`}
            placeholderTextColor={color.textSubtle}
            accessibilityLabel={`${section.title} 추가 입력`}
            style={styles.input}
          />
          <Pressable
            accessibilityRole="button"
            accessibilityLabel={`${section.title} 항목 추가`}
            onPress={submit}
            disabled={saving || !value.trim()}
            style={({ pressed, focused }) => [
              styles.add,
              { backgroundColor: color.brand },
              (saving || !value.trim()) && styles.disabled,
              pressed && styles.pressed,
              focused && styles.focused,
            ]}
          >
            <Ionicons name="add" size={20} color={color.inverse} />
          </Pressable>
        </View>
      ) : null}

      {editing && (
        <>
          {removedItems.length > 0 && (
            <View style={styles.removedBox}>
              <Text style={styles.helper}>저장하면 삭제돼요</Text>
              <View style={styles.suggestions}>
                {removedItems.map(item => (
                  <Button key={item} label={`${item} 되돌리기`} size="sm" variant="ghost" icon="arrow-undo-outline"
                    disabled={saving} onPress={() => onRestore?.(item)} />
                ))}
              </View>
            </View>
          )}
          {unsaved ? <Text style={styles.unsaved} accessibilityLiveRegion="polite">저장하지 않은 변경사항</Text> : null}
          <Text style={styles.helper} accessibilityLiveRegion="polite">
            {`선택한 항목 ${items.length}개 / 최대 ${MAX_PROFILE_ITEMS}개`}
          </Text>
          {!query && matches.length > 0 && (
            <Text style={styles.helper}>{showAll ? '전체 후보' : '자주 등록하는 항목'}</Text>
          )}
          {(showAll && !query ? groupSuggestions(section, matches) : [{ label: '', items: matches }]).map(group => (
            group.items.length > 0 && (
              <View key={group.label}>
                {group.label ? <Text style={styles.groupLabel}>{group.label}</Text> : null}
                <View style={styles.suggestions}>
                  {group.items.map(item => (
                    <Button key={item} label={item} size="sm" variant="secondary"
                      accessibilityLabel={`${item} 빠른 추가`} disabled={saving} onPress={() => addValue(item)} />
                  ))}
                </View>
              </View>
            )
          ))}
          {!query && allRemaining > matches.length && (
            <Button variant="ghost" size="sm" label={`전체 후보 보기 (${allRemaining}개)`} onPress={() => setShowAll(true)} disabled={saving} />
          )}
          {!!query && matches.length === 0 && (
            <Text style={styles.helper}>
              {jamoQuery
                ? '맞는 후보가 없어요. 초성이나 덜 완성된 글자는 등록되지 않으니 이름을 끝까지 입력해 주세요.'
                : `후보에 없는 항목이에요. 입력한 그대로 등록하려면 + 버튼을 누르세요.${section.key === 'allergies' ? ' (검색 결과가 없다는 뜻이지, 알레르기가 없다는 뜻이 아니에요.)' : ''}`}
            </Text>
          )}
          <Text style={styles.helper}>{section.helper}</Text>
          {!!notice && <Text style={styles.helper} accessibilityLiveRegion="polite">{notice}</Text>}
          {!!pendingNotice && <Text style={styles.error} accessibilityRole="alert">{pendingNotice}</Text>}
          {!!error && <Text style={styles.error} accessibilityRole="alert">{error}</Text>}
          <View style={styles.actions}>
            <Button variant="ghost" size="sm" label="취소" accessibilityLabel={`${section.title} 수정 취소`}
              onPress={onCancel} disabled={saving} />
            {onReviewLatest ? (
              <Button size="sm" label="최신 목록 확인" onPress={onReviewLatest} loading={saving} />
            ) : (
              <Button size="sm" label="저장" accessibilityLabel={`${section.title} 저장`}
                onPress={save} loading={saving} />
            )}
          </View>
        </>
      )}
    </FocusKeeper>
  );
}

const styles = StyleSheet.create({
  section: { paddingVertical: spacing.md, borderBottomWidth: 1, borderBottomColor: color.borderSubtle },
  heading: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: spacing.sm },
  title: { ...typography.h3, color: color.text, flex: 1 },
  description: { ...typography.body, color: color.textSecondary, marginTop: spacing.xxs },
  items: { flexDirection: 'row', flexWrap: 'wrap', gap: spacing.xs, marginTop: spacing.xs },
  tag: { minHeight: 36, maxWidth: '100%', borderRadius: 6, backgroundColor: color.canvasMuted, flexDirection: 'row', alignItems: 'center', paddingHorizontal: spacing.sm },
  tagText: { ...typography.body, flexShrink: 1, color: color.text },
  remove: { width: 44, height: 44 },
  emptyRow: { minHeight: 23, justifyContent: 'center' },
  emptyText: { ...typography.body, color: color.textSecondary },
  editor: { flexDirection: 'row', alignItems: 'center', gap: spacing.xs, marginTop: spacing.md },
  input: { flex: 1, minWidth: 0, minHeight: size.touch, borderRadius: radius.md, borderWidth: 1, borderColor: color.border, backgroundColor: color.canvas, paddingHorizontal: spacing.md, color: color.text, ...typography.body },
  add: { width: size.touch, height: size.touch, borderRadius: radius.md, alignItems: 'center', justifyContent: 'center' },
  suggestions: { flexDirection: 'row', flexWrap: 'wrap', gap: spacing.xs, marginTop: spacing.xs },
  groupLabel: { ...typography.bodySmall, color: color.text, fontWeight: '600', marginTop: spacing.sm },
  helper: { ...typography.bodySmall, color: color.textSecondary, marginTop: spacing.xs },
  actions: { flexDirection: 'row', justifyContent: 'flex-end', flexWrap: 'wrap', gap: spacing.xs, marginTop: spacing.sm },
  error: { ...typography.bodySmall, color: color.error, marginTop: spacing.xs },
  newBadge: { ...typography.caption, color: color.brandText, marginLeft: spacing.xs },
  removedBox: { marginTop: spacing.sm },
  unsaved: { ...typography.bodySmall, color: color.warning, marginTop: spacing.xs, fontWeight: '600' },
  disabled: { opacity: 0.5 },
  pressed: { opacity: 0.72 },
  focused: Platform.select({ web: { outlineStyle: 'solid', outlineWidth: 3, outlineColor: color.focus, outlineOffset: 2 }, default: {} }),
});
