import React, { useState } from 'react';
import { Platform, Pressable, StyleSheet, Text, View } from 'react-native';
import { Ionicons } from '@expo/vector-icons';
import { Button } from './common';
import { color, spacing, typography } from '../theme/tokens';

/**
 * 레시피 답변 아래에 내 건강 정보 반영 내역을 접어서 보여 줍니다.
 * 건강 정보가 남에게 옮겨지지 않도록 답변 복사·공유·음성 읽기에는 넣지 않습니다.
 */
export default function RecipeBasis({ basis, showSetup, onNavigate }) {
  const [open, setOpen] = useState(false);
  if (showSetup) {
    return (
      <View style={styles.box}>
        <Text style={styles.line}>등록한 건강 정보가 없어 일반 레시피로 답했어요. 알레르기가 있다면 먼저 등록해 주세요.</Text>
        <Button size="sm" variant="secondary" label="피할 재료 등록" onPress={() => onNavigate?.('health')} style={styles.action} />
      </View>
    );
  }
  if (!basis?.groups.length) return null;
  return (
    <View style={styles.box}>
      <Pressable accessibilityRole="button" accessibilityState={{ expanded: open }} aria-expanded={open}
        onPress={() => setOpen(value => !value)} style={({ focused }) => [styles.toggle, focused && styles.focused]}>
        <Text style={styles.toggleText}>내 건강 정보 반영 내역</Text>
        <Ionicons name={open ? 'chevron-up' : 'chevron-down'} size={16} color={color.textSecondary} />
      </Pressable>
      {open && (
        <>
          {basis.groups.map(group => (
            <View key={group.use} style={styles.group}>
              <Text style={styles.title}>{group.title}</Text>
              {group.lines.map(line => <Text key={line} style={styles.line}>{line}</Text>)}
              {!!group.note && <Text style={styles.note}>{group.note}</Text>}
            </View>
          ))}
          <View style={styles.actions}>
            <Button size="sm" variant="secondary" label="건강 정보 수정" onPress={() => onNavigate?.('health')} />
            {basis.checkupUsed && <Button size="sm" variant="ghost" label="검진 기록 수정" onPress={() => onNavigate?.('health-checkup')} />}
          </View>
        </>
      )}
    </View>
  );
}

const styles = StyleSheet.create({
  box: { marginTop: spacing.sm, borderTopWidth: 1, borderTopColor: color.borderSubtle, paddingTop: spacing.xs },
  toggle: { minHeight: 44, flexDirection: 'row', alignItems: 'center', gap: spacing.xs, alignSelf: 'flex-start' },
  toggleText: { ...typography.bodySmall, color: color.textSecondary, fontWeight: '600' },
  group: { marginTop: spacing.xs, marginBottom: spacing.xs },
  title: { ...typography.bodySmall, color: color.text, fontWeight: '600' },
  line: { ...typography.bodySmall, color: color.textSecondary, marginTop: 2 },
  note: { ...typography.caption, color: color.textMuted, marginTop: 2 },
  action: { alignSelf: 'flex-start', marginTop: spacing.xs },
  actions: { flexDirection: 'row', flexWrap: 'wrap', gap: spacing.xs, marginTop: spacing.xs },
  focused: Platform.select({ web: { outlineStyle: 'solid', outlineWidth: 3, outlineColor: color.focus, outlineOffset: 2 }, default: {} }),
});
