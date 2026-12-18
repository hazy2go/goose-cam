import {defineTheme} from '@astryxdesign/core/theme';
import {neutralTheme} from '@astryxdesign/theme-neutral/built';

// PuppyCam's Coral: warm paper by day, a warm near-black at night, one coral accent. [light, dark]
export const coralTheme = defineTheme({
  extends: neutralTheme,
  name: 'coral',
  typography: {
    body: {family: 'General Sans', fallbacks: 'ui-sans-serif, system-ui, sans-serif'},
    heading: {family: 'General Sans', fallbacks: 'ui-sans-serif, system-ui, sans-serif'},
  },
  radius: {base: 8, multiplier: 1.4},
  tokens: {
    '--color-background-body': ['#f8f4f1', '#120d0b'],
    '--color-background-surface': ['#fdfbf8', '#1d1715'],
    '--color-background-card': ['#fdfbf8', '#1d1715'],
    '--color-background-popover': ['#fdfbf8', '#292220'],
    '--color-background-muted': ['#f1ece8', '#292220'],
    '--color-border': ['#d9d3cf', '#3b3330'],
    '--color-border-control': ['#c7bfba', '#544b47'],
    '--color-border-emphasized': ['#615955', '#aea6a1'],
    '--color-text-primary': ['#1d1614', '#f2eee9'],
    '--color-text-secondary': ['#615955', '#aea6a1'],
    '--color-text-accent': ['#bb3d31', '#ef8b7b'],
    '--color-accent': ['#ef8b7b', '#ef8b7b'],
    '--color-accent-muted': ['#f7d8d1', '#3d2522'],
    '--color-on-accent': ['#1d1614', '#1d1614'],
    '--color-icon-primary': ['#1d1614', '#f2eee9'],
    '--color-icon-secondary': ['#615955', '#aea6a1'],
    '--color-icon-accent': ['#bb3d31', '#ef8b7b'],
  },
});
