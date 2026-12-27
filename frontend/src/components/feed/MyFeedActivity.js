import React, { useEffect, useRef, useState } from 'react';
import { ActivityIndicator, Pressable, StyleSheet, Text, View } from 'react-native';
import { useAuth } from '../../context/AuthContext';
import { getMyFeedActivity } from '../../api/feed';
import { getApiErrorMessage, isAuthError } from '../../utils/apiError';
import { reportStatusText, reportTitle } from '../../features/feed/activity';
import { Button, EmptyState, ErrorState } from '../common';
import { color, spacing, typography } from '../../theme/tokens';

const KINDS = [
  { key: 'posts', label: '내 공유', empty: '아직 공유한 레시피가 없어요' },
  { key: 'comments', label: '내 댓글', empty: '아직 쓴 댓글이 없어요' },
  { key: 'reports', label: '내 신고', empty: '신고한 내역이 없어요' },
];

const dateText = value => (typeof value === 'string' ? value.slice(0, 10) : '');

/** 피드의 "내 활동" 탭입니다. 글과 댓글을 누르면 공유 레시피 상세로 갑니다. 고른 종류(kind)는 상세에서 돌아와도 남도록 피드 화면이 갖고 있습니다. */
export default function MyFeedActivity({ kind, onKindChange, onOpenPost }) {
  const { token } = useAuth();
  const [state, setState] = useState({ items: [], nextCursor: null, loading: true, error: null });
  // 종류를 바꾸거나 화면을 떠나면 올라가, 늦게 온 이전 응답을 버립니다.
  const generation = useRef(0);

  const load = async (cursor = null) => {
    const current = ++generation.current;
    setState(prev => ({ ...(cursor ? prev : { items: [], nextCursor: null }), loading: true, error: null }));
    try {
      const { data } = await getMyFeedActivity(kind, token, cursor);
      if (current !== generation.current) return;
      if (!Array.isArray(data?.items)) throw new Error('목록 형식을 읽지 못했습니다.');
      setState(prev => ({
        items: cursor ? [...prev.items, ...data.items] : data.items,
        nextCursor: data.nextCursor || null,
        loading: false,
        error: null,
      }));
    } catch (error) {
      if (current !== generation.current) return;
      setState(prev => ({ ...prev, loading: false, error: isAuthError(error) ? null : error }));
    }
  };

  useEffect(() => {
    load();
    return () => { generation.current += 1; };
  }, [kind, token]);

  const { items, nextCursor, loading, error } = state;
  const line = item => {
    if (kind === 'reports') {
      return (
        <View key={item.id} style={styles.row}>
          <Text style={styles.title}>{reportTitle(item)}</Text>
          <Text style={styles.meta}>{dateText(item.createdAt)} 접수 · {reportStatusText(item.status)}{item.resolvedAt ? ` (${dateText(item.resolvedAt)})` : ''}</Text>
        </View>
      );
    }
    const comment = kind === 'comments';
    const postId = comment ? item.postId : item.id;
    const hidden = comment ? item.hidden : item.moderationHidden;
    const heading = comment ? item.content : item.title;
    const meta = comment
      ? `${postId ? item.postTitle : '지금은 볼 수 없는 글'} · ${dateText(item.createdAt)}`
      : `${dateText(item.createdAt)} · 좋아요 ${item.likeCount || 0} · 댓글 ${item.commentCount || 0}`;
    return (
      <Pressable key={item.id} disabled={!postId} onPress={() => onOpenPost(postId)} accessibilityRole={postId ? 'button' : 'text'}
        style={({ pressed, focused }) => [styles.row, pressed && styles.pressed, focused && styles.focused]}>
        <Text style={styles.title} numberOfLines={comment ? 3 : 2}>{heading}</Text>
        <Text style={styles.meta}>{meta}</Text>
        {hidden ? <Text style={styles.hidden}>운영 정책에 따라 숨겨졌어요(나만 보여요)</Text> : null}
      </Pressable>
    );
  };

  return (
    <View>
      <View style={styles.kinds}>
        {KINDS.map(item => (
          <Button key={item.key} size="sm" label={item.label} variant={kind === item.key ? 'primary' : 'secondary'}
            accessibilityState={{ selected: kind === item.key }} onPress={() => onKindChange(item.key)} />
        ))}
      </View>
      {items.map(line)}
      {loading ? <ActivityIndicator accessibilityLabel="내 활동 불러오는 중" color={color.brand} style={styles.loader} /> : null}
      {!loading && error ? (
        <ErrorState description={getApiErrorMessage(error, '내 활동을 불러오지 못했어요.')} onAction={() => load(items.length ? nextCursor : null)} />
      ) : null}
      {!loading && !error && items.length === 0 ? <EmptyState title={KINDS.find(item => item.key === kind).empty} /> : null}
      {!loading && !error && nextCursor ? <Button label="더 보기" variant="ghost" onPress={() => load(nextCursor)} /> : null}
    </View>
  );
}

const styles = StyleSheet.create({
  kinds: { flexDirection: 'row', flexWrap: 'wrap', gap: spacing.xs, marginBottom: spacing.sm },
  row: { minHeight: 44, paddingVertical: spacing.md, borderBottomWidth: 1, borderBottomColor: color.borderSubtle },
  title: { ...typography.body, color: color.text, fontWeight: '600' },
  meta: { ...typography.bodySmall, color: color.textSecondary, marginTop: spacing.xxs },
  hidden: { ...typography.bodySmall, color: color.warning, marginTop: spacing.xxs },
  loader: { marginVertical: spacing.lg },
  pressed: { opacity: 0.7 },
  focused: { backgroundColor: color.canvasMuted },
});
