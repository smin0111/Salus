import apiClient, { authHeaders } from './client';

// 피드 API(/api/feed). 모두 로그인이 필요합니다. 서버에서 피드가 꺼져 있으면 /status 외에는 404입니다.

// 피드가 켜져 있는지: { enabled }
export const getFeedStatus = (token) => apiClient.get('/feed/status', { headers: authHeaders(token) });
// 최신순 목록(커서로 다음 페이지). 항목마다 보는 사람 기준 알레르기 표시(allergen)가 있습니다.
export const getFeedPosts = (token, cursor) => apiClient.get('/feed/posts', {
  params: cursor ? { cursor } : {},
  headers: authHeaders(token),
});
// 요리 이름·재료·작성자 닉네임 검색(최신순). 서버는 비공개일 수 있는 조리 단계와 설명은 찾지 않습니다.
export const searchFeedPosts = (query, token, cursor) => apiClient.get('/feed/posts/search', {
  params: cursor ? { q: query, cursor } : { q: query },
  headers: authHeaders(token),
});
// 상세. 조리 단계를 공개하지 않는 레시피는 steps가 null입니다.
export const getFeedPost = (id, token) => apiClient.get(`/feed/posts/${id}`, { headers: authHeaders(token) });
// 내 레시피 공유. 서버가 요청한 recipeVersion으로 공유본을 만듭니다. 새로 만들면 201, 재전송이면 200, 버전이 달라졌으면 412입니다.
export const shareToFeed = (body, token) => apiClient.post('/feed/posts', body, { headers: authHeaders(token) });
export const deleteFeedPost = (id, token) => apiClient.delete(`/feed/posts/${id}`, { headers: authHeaders(token) });

// 인기순: 최근 7일간 받은 좋아요가 많은 공유본 최대 30개(배열, 페이지 없음)
export const getPopularFeed = (token) => apiClient.get('/feed/posts/popular', { headers: authHeaders(token) });
// 좋아요(PUT)·취소(DELETE). 같은 요청을 반복해도 결과가 같습니다: { liked, likeCount }
export const likeFeedPost = (id, token) => apiClient.put(`/feed/posts/${id}/like`, null, { headers: authHeaders(token) });
export const unlikeFeedPost = (id, token) => apiClient.delete(`/feed/posts/${id}/like`, { headers: authHeaders(token) });
// 댓글: 최상위 댓글 한 페이지와 각 댓글의 답글 첫 페이지 { items: [{ comment, replies, replyCount, repliesNextCursor }], nextCursor, commentCount }
export const getFeedComments = (postId, token, cursor) => apiClient.get(`/feed/posts/${postId}/comments`, {
  params: cursor ? { cursor } : {},
  headers: authHeaders(token),
});
export const getFeedReplies = (rootId, token, cursor) => apiClient.get(`/feed/comments/${rootId}/replies`, {
  params: cursor ? { cursor } : {},
  headers: authHeaders(token),
});
// 댓글 작성 { content, parentCommentId?, clientRequestId }. 새로 저장하면 201, 같은 요청의 재전송이면 200(지금 상태 그대로).
export const createFeedComment = (postId, body, token) => apiClient.post(`/feed/posts/${postId}/comments`, body, { headers: authHeaders(token) });
export const updateFeedComment = (id, body, token) => apiClient.patch(`/feed/comments/${id}`, body, { headers: authHeaders(token) });
export const deleteFeedComment = (id, token) => apiClient.delete(`/feed/comments/${id}`, { headers: authHeaders(token) });

// 내 활동: kind는 posts(내가 공유한 글)·comments(내 댓글)·reports(내 신고). 응답 { items, nextCursor }
export const getMyFeedActivity = (kind, token, cursor) => apiClient.get(`/feed/mine/${kind}`, {
  params: cursor ? { cursor } : {},
  headers: authHeaders(token),
});

// 신고. 같은 대상을 다시 신고하면 기존 신고를 돌려줍니다(created=false). 내 글·댓글은 400, 숨겼거나 지운 대상은 404입니다.
export const reportFeedTarget = (body, token) => apiClient.post('/feed/reports', body, { headers: authHeaders(token) });

// 차단. 상대의 사용자 ID 대신 그 사람이 쓴 대상 { targetType: FEED_POST|FEED_COMMENT, targetId }를 보냅니다.
// 새로 차단하면 201, 이미 차단한 사람이면 200(created=false), 500명을 넘으면 409입니다. 상대에게는 알리지 않습니다.
export const blockFeedAuthor = (body, token) => apiClient.post('/feed/blocks', body, { headers: authHeaders(token) });
// 내 차단 목록 [{ blockId, name, createdAt }]과 해제(반복해도 같은 결과)
export const getFeedBlocks = (token) => apiClient.get('/feed/blocks', { headers: authHeaders(token) });
export const unblockFeedUser = (blockId, token) => apiClient.delete(`/feed/blocks/${blockId}`, { headers: authHeaders(token) });
