import React from 'react';
import { Platform, StyleSheet, Text, View } from 'react-native';
import { colors } from '../theme/colors';
import { parseChatMarkdown } from '../utils/chatMarkdown';

export default function ChatMarkdown({ text, partial = false }) {
    return (
        <View style={styles.body}>
            {parseChatMarkdown(text, partial).map(({ index, kind, parts, marker, separated }) => (
                <View key={index} style={[
                    styles.line, separated && styles.paragraphGap, kind === 'quote' && styles.quote,
                ]}>
                    {marker && <Text style={[styles.text, styles.marker]} selectable>{marker}</Text>}
                    <Text accessibilityRole={kind === 'heading' ? 'header' : undefined}
                        style={[styles.text, kind === 'heading' && styles.heading]} selectable>
                        {parts.map((part, i) => part.kind
                            ? <Text key={i} style={styles[part.kind]}>{part.text}</Text>
                            : part.text)}
                    </Text>
                </View>
            ))}
        </View>
    );
}

const styles = StyleSheet.create({
    body: { gap: 3 },
    line: { flexDirection: 'row', alignItems: 'flex-start', gap: 8 },
    paragraphGap: { marginTop: 7 },
    text: { flexShrink: 1, minWidth: 0, fontSize: 15, lineHeight: 25, color: colors.text },
    heading: { fontSize: 16, fontWeight: '700' },
    strong: { fontWeight: '700' },
    code: { fontFamily: Platform.select({ ios: 'Menlo', android: 'monospace', default: 'monospace' }) },
    marker: { minWidth: 16, fontVariant: ['tabular-nums'], color: colors.textSecondary },
    quote: { borderLeftWidth: 2, borderLeftColor: colors.border, paddingLeft: 10 },
});
