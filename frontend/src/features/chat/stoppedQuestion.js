// 답을 멈춘 마지막 질문을 고쳐 보낼 때 씁니다. 마지막 메시지가 아니거나 멈춘 질문이 아니면 null입니다.
// 화면 목록에서 빼야 고친 질문을 보낼 때 원래 질문이 함께 전송되지 않습니다.
export function takeStoppedQuestion(messages, id) {
  const last = messages[messages.length - 1];
  if (!last || last.id !== id || last.sender !== 'user' || !last.interrupted || last.sendFailure) return null;
  return { text: last.text, messages: messages.slice(0, -1) };
}
