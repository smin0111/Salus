import React from 'react';
import { Platform, View } from 'react-native';
import { nextFocus } from '../../utils/focusRecovery';

/**
 * 웹에서 버튼을 눌러 그 버튼이 사라지는 영역(기록 추가 패널, 목록↔상세 전환 등)을 감쌉니다.
 * 안쪽 패널에는 dataSet={FOCUS_PANEL}을 붙입니다. 앱에서는 일반 View와 같습니다.
 * 사라지기 직전의 포커스를 알아야 하므로 getSnapshotBeforeUpdate가 있는 클래스로 만들었습니다.
 */
export const FOCUS_PANEL = { focusPanel: 'true' };

export default class FocusKeeper extends React.Component {
  root = React.createRef();
  waiting = null;

  getSnapshotBeforeUpdate() {
    if (Platform.OS !== 'web') return null;
    const active = document.activeElement;
    return this.root.current?.contains(active) ? active : null;
  }

  componentDidUpdate(previousProps, previousState, before) {
    if (Platform.OS !== 'web' || !this.root.current) return;
    const { focus, waiting } = nextFocus({
      root: this.root.current, before, waiting: this.waiting,
      active: document.activeElement, body: document.body, fallback: this.props.fallback,
    });
    this.waiting = waiting;
    if (!focus) return;
    if (focus.tabIndex < 0) {
      focus.tabIndex = -1;
      focus.style.outline = 'none';
    }
    focus.focus();
  }

  render() {
    const { fallback, ...props } = this.props;
    return <View ref={this.root} {...props} />;
  }
}
