import React, { useState } from 'react';
import { View, Text, StyleSheet, Pressable } from 'react-native';
import { Button, Card, MedicalNotice, SectionHeader } from '../common';
import { color } from '../../theme/tokens';
import { CHECKUP_FIELDS } from '../../features/health/checkupModel';
import { RULERS, position, weightTicks } from '../../features/health/checkupHistory';

const display = (value, unit) => value == null ? '미입력' : String(value) + (unit ? ' ' + unit : '');
const metrics = CHECKUP_FIELDS.filter(f => f.type !== 'date');
export const dateLabel = (records, item) => {
  const same = records.filter(r => r.checkupDate === item.checkupDate);
  return item.checkupDate + (same.length > 1 ? ' · ' + (same.length - same.indexOf(item)) + '번째' : '');
};

export function Ruler({ field, value, comparison, comparisonLabel = '비교', pointLabel = '선택값' }) {
  const [ticks, names] = RULERS[field.key] || [weightTicks(value, comparison), []];
  const point = position(value, ticks);
  const bar = position(comparison, ticks);
  const band = ticks.slice(1, -1).filter(tick => value >= tick).length;
  const label = point ? names[band] : null;
  const previous = comparison !== undefined
    ? comparisonLabel + ' ' + display(comparison, field.unit) + (comparison != null && !bar ? ' · 눈금 밖' : '') : '';
  return (
    <View style={s.ruler} accessible accessibilityLabel={[field.label, pointLabel, display(value, field.unit), label, previous].filter(Boolean).join(' ')}>
      <View style={s.line}>
        <Text style={s.name}>{field.label} <Text style={s.small}>{field.unit}</Text></Text>
        {!!previous && <Text style={s.small}>{previous}{value != null && value === comparison ? ' · 동일' : ''}</Text>}
      </View>
      {point == null ? (
        <Text style={s.name}>{value == null ? '미입력' : display(value, field.unit) + ' · 표시 눈금 밖'}</Text>
      ) : (
        <View style={s.axis}>
          <View style={s.labels}>
            {names.map((name, i) => (
              <View key={name} style={{ flex: ticks[i+1] - ticks[i] }}>
                <Text style={[s.small, s.center, i === band && s.active]}>{name}</Text>
              </View>
            ))}
          </View>
          <View style={s.track}>
            {names.length > 0 && <View style={[s.zone, { left: position(ticks[band], ticks), right: (100 - parseFloat(position(ticks[band+1], ticks))) + '%' }]} />}
            {ticks.map(tick => (
              <View key={tick} style={[s.tick, { left: position(tick, ticks) }]}>
                <Text style={[s.small, s.number]}>{tick}</Text>
              </View>
            ))}
            {bar != null && <View style={[s.bar, { width: bar }]} />}
            <View style={[s.dot, { left: point }]} />
            <View style={[s.value, { left: point, marginLeft: parseFloat(point) < 8 ? -16 : parseFloat(point) > 92 ? -44 : -30 }]}>
              <Text style={s.badge}>{Number(value.toFixed(2))}</Text>
            </View>
          </View>
        </View>
      )}
    </View>
  );
}

export function HistoryList({ records, onPick, onNew }) {
  return (
    <Card>
      <SectionHeader title={'검진 이력 ' + records.length + '건'} action={<Button label="새 검진" icon="add" size="sm" onPress={onNew} />} />
      {records.map((item, index) => (
        <Pressable key={item.id} accessibilityRole="button" onPress={() => onPick(item)} style={s.item}>
          <View style={s.line}>
            <Text style={s.name}>{dateLabel(records, item)}</Text>
            {!index && <Text style={s.active}>AI 추천 기준</Text>}
            <Text style={s.small}>결과 보기 ›</Text>
          </View>
          <Text style={s.small}>체중 {display(item.weight, 'kg')}　공복혈당 {display(item.fastingGlucose, 'mg/dL')}</Text>
        </Pressable>
      ))}
      {!records.length && <Text style={s.small}>등록한 검진 기록이 없어요.</Text>}
    </Card>
  );
}

export default function CheckupReport({ records, selected, goal, onEdit, onDelete, onGoal, locked, children }) {
  const [comparisonId, setComparisonId] = useState(records[records.indexOf(selected) + 1]?.id);
  const [choose, setChoose] = useState(false);
  const [all, setAll] = useState(false);
  const [showAnalysis, setShowAnalysis] = useState(false);
  const other = records.find(item => item.id === comparisonId && item !== selected);
  const latest = selected === records[0];
  const plotted = Object.keys(RULERS).filter(key => selected[key] != null);
  const tableRows = all ? metrics : metrics.filter(field => !RULERS[field.key] && selected[field.key] != null);
  const weight = metrics.find(field => field.key === 'weight');
  return (
    <View style={s.group}>
      <Card>
        <View style={s.line}>
          <Text style={s.title}>{dateLabel(records, selected)}</Text>
          <Text style={s.active}>{latest ? 'AI 추천 기준' : 'AI 기준 ' + dateLabel(records, records[0])}</Text>
        </View>
        <View style={s.actions}>
          {records.length > 1 && <Button variant="soft" size="sm" style={s.compact} label={other ? dateLabel(records, other) + ' 비교' : '비교할 검진 선택'} onPress={() => setChoose(!choose)} />}
          <Button size="sm" variant="ghost" style={s.compact} label="정정" disabled={locked} onPress={onEdit} />
          <Button size="sm" variant="ghost" style={s.compact} textStyle={s.danger} label="삭제" disabled={locked} onPress={onDelete} />
        </View>
        {choose && (
          <View style={s.actions}>
            {records.filter(x => x !== selected).map(x => (
              <Button key={x.id} label={dateLabel(records, x)} variant="secondary" size="sm"
                onPress={() => { setComparisonId(x.id); setChoose(false); }} />
            ))}
            <Button variant="ghost" label="비교 안 함" onPress={() => { setComparisonId(null); setChoose(false); }} />
          </View>
        )}
        {plotted.length > 0 && <View style={s.actions}>
          <Text style={s.active}>● 선택 검진</Text>
          {other && <Text style={s.small}>━ 비교 검진</Text>}
          <Text style={s.small}>한국 성인 참고 구간</Text>
        </View>}
        {plotted.map(key => (
          <Ruler key={key} field={metrics.find(f => f.key === key)} value={selected[key]} comparison={other?.[key]} />
        ))}
        {tableRows.length > 0 && (
          <View>
            <View style={s.table}>
              <Text style={s.colName}>항목</Text>
              {other && <Text style={s.cell}>비교</Text>}
              <Text style={s.cell}>선택</Text>
              {other && <Text style={s.cell}>차이</Text>}
            </View>
            {tableRows.map(({ key, label, unit }) => {
              const value = selected[key], was = other?.[key];
              const delta = value == null || was == null ? null : Number((value - was).toFixed(2));
              return (
                <View key={key} style={s.table}>
                  <Text style={s.colName}>{label} · {unit}</Text>
                  {other && <Text style={s.cell}>{was ?? '미입력'}</Text>}
                  <Text style={[s.cell, s.active]}>{value ?? '미입력'}</Text>
                  {other && <Text style={s.cell}>{delta == null ? '—' : (delta > 0 ? '+' : '') + delta}</Text>}
                </View>
              );
            })}
          </View>
        )}
        <Button variant="ghost" label={all ? '수치 표 접기' : '전체 12개 수치 보기'} onPress={() => setAll(!all)} />
        {plotted.length > 0 && <Text style={s.small}>미성년자와 임신 중에는 이 구간을 적용하지 마세요. 검진기관의 결과지와 개인별 기준을 확인하세요.</Text>}
        <MedicalNotice kind="health" />
      </Card>
      <Card>
        <SectionHeader title="내 체중 목표" action={<Button variant="secondary" size="sm" disabled={locked} label={goal == null ? '설정' : '변경'} onPress={onGoal} />} />
        {goal != null && <Ruler field={weight} value={goal} pointLabel="목표" comparison={selected.weight} comparisonLabel="검진" />}
        <Text style={s.small}>{goal != null ? '● 목표　━ 검진 체중　' : ''}개인 비교용으로만 저장해요. AI 추천에 사용하지 않아요.</Text>
      </Card>
      {latest && children && <Button variant="secondary" label={showAnalysis ? '식단 분석 접기' : '식단 분석과 AI 추천 보기'} onPress={() => setShowAnalysis(!showAnalysis)} />}
      {latest && showAnalysis && children}
    </View>
  );
}

const s = StyleSheet.create({
  group: { gap: 16 },
  line: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 8, flexWrap: 'wrap' },
  item: { paddingVertical: 16, gap: 6, borderBottomWidth: 1, borderColor: color.borderSubtle },
  title: { fontSize: 20, fontWeight: '700', color: color.text },
  name: { fontSize: 15, fontWeight: '600', color: color.text },
  active: { fontSize: 13, color: color.brandText, fontWeight: '700' },
  small: { fontSize: 12, color: color.textSecondary, lineHeight: 18 },
  actions: { flexDirection: 'row', alignItems: 'center', gap: 8, flexWrap: 'wrap', marginVertical: 8 },
  compact: { paddingHorizontal: 8, minWidth: 44 },
  danger: { color: color.error },
  ruler: { paddingVertical: 13, gap: 8, borderTopWidth: 1, borderColor: color.borderSubtle },
  axis: { marginHorizontal: 14 },
  labels: { flexDirection: 'row', alignItems: 'flex-end' },
  center: { textAlign: 'center', fontSize: 11 },
  track: { marginTop: 32, height: 16, marginBottom: 22, backgroundColor: color.borderSubtle },
  zone: { position: 'absolute', height: 16, backgroundColor: color.brandSoft },
  tick: { position: 'absolute', height: 20, top: -2, width: 1, backgroundColor: color.textSubtle },
  number: { position: 'absolute', top: 22, width: 36, left: -18, textAlign: 'center', fontSize: 11 },
  bar: { position: 'absolute', top: 4, height: 8, backgroundColor: color.textMuted, borderRadius: 2 },
  dot: { position: 'absolute', top: 0, width: 16, height: 16, marginLeft: -8, backgroundColor: color.brand, borderRadius: 8, borderWidth: 2, borderColor: color.surface },
  value: { position: 'absolute', width: 60, alignItems: 'center', top: -28 },
  badge: { color: color.inverse, backgroundColor: color.brand, paddingHorizontal: 6, borderRadius: 6, fontSize: 14, fontWeight: '700', lineHeight: 21 },
  table: { flexDirection: 'row', alignItems: 'center', paddingVertical: 9, borderBottomWidth: 1, borderColor: color.borderSubtle },
  colName: { flex: 2, color: color.text, fontSize: 13 },
  cell: { flex: 1, textAlign: 'right', color: color.textSecondary, fontSize: 13 },
});
