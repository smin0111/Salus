import React, { useEffect, useState } from 'react';
import { Platform, Pressable, StyleSheet, Text, TextInput, View } from 'react-native';
import { Ionicons } from '@expo/vector-icons';
import { Button, IconButton } from '../common';
import { color, radius, size, spacing, typography } from '../../theme/tokens';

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
}) {
  const [value, setValue] = useState('');
  const tone = TONES[section.tone] || TONES.positive;

  useEffect(() => {
    if (!editing) setValue('');
  }, [editing]);

  const query = value.trim().toLowerCase();
  const matches = editing && query ? section.suggestions.filter(item =>
    item.toLowerCase().includes(query) && !items.some(existing => existing.toLowerCase() === item.toLowerCase())
  ).slice(0, 6) : [];

  const addValue = candidate => {
    if (saving) return;
    if (onAdd(candidate)) setValue('');
  };

  const submit = () => addValue(value);

  return (
    <View style={styles.section}>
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
        <View style={styles.editor}>
          <TextInput
            value={value}
            editable={!saving}
            onChangeText={setValue}
            onSubmitEditing={submit}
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
          {matches.length > 0 && (
            <View style={styles.suggestions}>
              {matches.map(item => (
                <Button key={item} label={item} size="sm" variant="secondary"
                  accessibilityLabel={`${item} 빠른 추가`} disabled={saving} onPress={() => addValue(item)} />
              ))}
            </View>
          )}
          <Text style={styles.helper}>{section.helper}</Text>
          {!!notice && <Text style={styles.helper} accessibilityLiveRegion="polite">{notice}</Text>}
          {!!error && <Text style={styles.error} accessibilityRole="alert">{error}</Text>}
          <View style={styles.actions}>
            <Button variant="ghost" size="sm" label="취소" accessibilityLabel={`${section.title} 수정 취소`}
              onPress={onCancel} disabled={saving} />
            {onReviewLatest ? (
              <Button size="sm" label="최신 목록 확인" onPress={onReviewLatest} loading={saving} />
            ) : (
              <Button size="sm" label="저장" accessibilityLabel={`${section.title} 저장`}
                onPress={() => onSave(value)} loading={saving} />
            )}
          </View>
        </>
      )}
    </View>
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
  helper: { ...typography.bodySmall, color: color.textSecondary, marginTop: spacing.xs },
  actions: { flexDirection: 'row', justifyContent: 'flex-end', flexWrap: 'wrap', gap: spacing.xs, marginTop: spacing.sm },
  error: { ...typography.bodySmall, color: color.error, marginTop: spacing.xs },
  disabled: { opacity: 0.5 },
  pressed: { opacity: 0.72 },
  focused: Platform.select({ web: { outlineStyle: 'solid', outlineWidth: 3, outlineColor: color.focus, outlineOffset: 2 }, default: {} }),
});
