import { Platform } from 'react-native';
import { Ionicons } from '@expo/vector-icons';

/*
 * 웹 아이콘은 글꼴의 특수 글자 한 개로 그려져, 그대로 두면 버튼 이름에 섞여 스크린 리더가 뜻 없는 글자까지 읽습니다.
 * 이 앱의 아이콘은 모두 글이나 accessibilityLabel과 함께 쓰는 장식이므로 웹에서 읽지 않게 합니다.
 */
export function installWebIconHiding() {
    if (Platform.OS !== 'web') return;
    Ionicons.defaultProps = { ...Ionicons.defaultProps, 'aria-hidden': true };
}
