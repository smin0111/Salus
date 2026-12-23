import React, { useRef, useState } from 'react';
import { Platform, ScrollView, StyleSheet, Text, View, useWindowDimensions } from 'react-native';
import { AppModal, Button, Input, Tabs } from '../common';
import { color } from '../../theme/tokens';
import { prepareMealEdit } from '../../features/meals/editModel';
import { editMeal } from '../../api/meals';
import { useAuth } from '../../context/AuthContext';

const slots = [{ id: 'breakfast', label: '아침' }, { id: 'lunch', label: '점심' }, { id: 'dinner', label: '저녁' }];
const label = slot => slots.find(item => item.id === slot)?.label;

export default function MealEditor({ initial, onClose, onSaved, onReload }) {
  const { token, requestGeneration, isCurrentSession } = useAuth();
  const { height } = useWindowDimensions();
  const [form, setForm] = useState(initial);
  const [confirm, setConfirm] = useState(false);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  const [stale, setStale] = useState(false);
  const sending = useRef(false);
  const preview = prepareMealEdit(form);
  const change = (field, value) => {
    if (sending.current) return;
    setForm(prev => ({ ...prev, [field]: value }));
    setError('');
    setConfirm(false);
  };
  const submit = async () => {
    if (sending.current || !isCurrentSession(requestGeneration)) return;
    if (preview.error) {
      setError(preview.error);
      setStale(Boolean(preview.stale));
      return;
    }
    if (!confirm) { setConfirm(true); return; }
    sending.current = true;
    setPending(true);
    setError('');
    const body = preview.body;
    try {
      const { data } = await editMeal(body, token, requestGeneration);
      if (!isCurrentSession(requestGeneration)) return;
      const saved = data?.destination;
      if (saved?.recordDate !== body.toDate || saved[body.toSlot] !== body.name ||
          !Number.isSafeInteger(saved.version) || !Number.isSafeInteger(saved.id) ||
          (saved[body.toSlot + 'Calories'] ?? null) !== body.calories ||
          (saved[body.toSlot + 'Servings'] ?? null) !== body.servings ||
          !Object.hasOwn(data, 'source') || (data.source != null && data.source.recordDate !== body.fromDate)) {
        throw new Error('Unconfirmed meal edit');
      }
      onSaved(body, data);
    } catch (failure) {
      if (!isCurrentSession(requestGeneration)) return;
      const status = failure.response?.status;
      setStale(status !== 400);
      setError(status === 409 ? '기록이 바뀌어 저장하지 않았어요. 최신 내용을 확인해 주세요.'
        : status === 400 ? '날짜와 입력값, 레시피 상세 길이를 확인해 주세요.'
          : '저장 결과를 확인하지 못했어요. 다시 불러와 원래 날짜와 이동한 날짜를 확인해 주세요.');
    } finally {
      sending.current = false;
      if (isCurrentSession(requestGeneration)) setPending(false);
    }
  };
  const original = initial.records[initial.fromDate][initial.fromSlot];
  return (
    <AppModal visible title={confirm ? '변경 내용 확인' : '식사 수정'} onClose={() => { if (!sending.current) onClose(); }}>
      <ScrollView style={{ maxHeight: Math.max(145, height * 0.84 - 140) }} keyboardShouldPersistTaps="handled"
        contentContainerStyle={s.body}>
        <Text style={s.note}>{initial.fromDate} · {label(initial.fromSlot)} · {original}</Text>
        {confirm ? (
          <>
            <Text style={s.title}>{form.toDate} · {label(form.toSlot)} · {preview.body.name}</Text>
            <Text style={s.copy}>{preview.body.servings == null ? '인분 미입력' : preview.body.servings + '인분'}　{preview.body.calories == null ? '열량 미상' : preview.body.calories + ' kcal'}</Text>
            {preview.moved && <Text style={s.note}>원래 끼니에서는 이 기록이 사라져요.</Text>}
            {preview.existing && <Text style={s.warning}>‘{preview.existing}’ 기록을 교체해요. 기존 레시피 연결이 있으면 함께 사라져요.</Text>}
            {preview.body.detachRecipe && <Text style={s.warning}>메뉴 이름을 바꾸면 이 기록에서 원래 레시피와 AI 추천 표시가 사라져요.</Text>}
          </>
        ) : (
          <>
            <Input label="메뉴" value={form.name} onChangeText={text => change('name', text)} maxLength={255} />
            <View style={s.row}>
              <Input style={s.field} label="섭취량 · 인분" keyboardType="decimal-pad" placeholder="선택"
                value={form.servings} onChangeText={text => change('servings', text)} />
              <Input style={s.field} label="총열량 · kcal" keyboardType="number-pad" placeholder="미상"
                value={form.calories} onChangeText={text => change('calories', text)} />
            </View>
            <Text style={s.note}>실제로 먹은 양의 총열량을 적어 주세요. 인분을 바꿔도 자동 계산하지 않아요.</Text>
            {Platform.OS === 'web' ? (
              <View style={{ gap: 6 }}>
                <Text style={s.copy}>식사 날짜</Text>
                <input type="date" aria-label="식사 날짜" value={form.toDate} onChange={e => change('toDate', e.target.value)}
                  style={{ width: '100%', boxSizing: 'border-box', padding: 12, borderRadius: 12, fontSize: 16,
                    color: color.text, backgroundColor: color.surface, border: '1px solid ' + color.border }} />
              </View>
            ) : <Input label="식사 날짜" value={form.toDate} placeholder="YYYY-MM-DD" onChangeText={text => change('toDate', text)} />}
            <Tabs items={slots} value={form.toSlot} onChange={slot => change('toSlot', slot)} />
          </>
        )}
        {!!error && <Text accessibilityRole="alert" style={s.warning}>{error}</Text>}
        {stale ? <Button label="닫고 최신 기록 보기" onPress={onReload} /> : (
          <Button label={!confirm ? '변경 내용 확인' : preview.existing ? '교체하고 이동' : preview.moved ? '이동 확정' : '수정 저장'}
            loading={pending} onPress={submit} />
        )}
        <Button variant="ghost" label={confirm && !stale ? '다시 수정' : '취소'} disabled={pending}
          onPress={() => confirm && !stale ? setConfirm(false) : onClose()} />
      </ScrollView>
    </AppModal>
  );
}

const s = StyleSheet.create({
  body: { gap: 14, paddingBottom: 8 },
  row: { flexDirection: 'row', gap: 12, flexWrap: 'wrap' },
  field: { flex: 1, minWidth: 108 },
  title: { fontSize: 18, color: color.text, fontWeight: '700' },
  copy: { fontSize: 15, color: color.text },
  note: { fontSize: 13, lineHeight: 20, color: color.textSecondary },
  warning: { fontSize: 14, lineHeight: 21, color: color.error },
});
