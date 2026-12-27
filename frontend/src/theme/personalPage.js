import { StyleSheet } from 'react-native';
import { color, radius, spacing, typography } from './tokens';

export const personalPage = StyleSheet.create({
  content: {
    width: '100%',
    maxWidth: 880,
    alignSelf: 'center',
    paddingHorizontal: spacing.lg,
    paddingTop: spacing.xl,
    paddingBottom: spacing.canvas,
  },
  title: { ...typography.h1, color: color.text },
  description: { ...typography.body, color: color.textSecondary, marginTop: spacing.xs },
  section: {
    padding: spacing.lg,
    borderWidth: 1,
    borderColor: color.border,
    borderRadius: radius.md,
    backgroundColor: color.surface,
  },
  sectionTitle: { ...typography.h3, color: color.text },
});
