import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
const read = name => readFileSync(new URL(`../../apps/windows/Tasks.App/${name}`, import.meta.url), 'utf8');

test('Burndown uses the native workspace and initially has no private controls showing', () => {
  const shell = read('Shell.xaml');
  assert.match(shell, /<ScrollViewer x:Name="PageScroll"[\s\S]*?<StackPanel x:Name="BurndownPanel"[^>]*Visibility="Collapsed"/);
  const page = shell.match(/<StackPanel x:Name="BurndownPanel"[\s\S]*?(?=<StackPanel x:Name="TaskDetailsPanel")/)?.[0] ?? '';
  for (const name of ['BurndownBack', 'BurndownDay', 'BurndownWeek', 'BurndownEarlier', 'BurndownLater', 'BurndownRetry']) {
    assert.match(page, new RegExp(`<Button x:Name="${name}"`));
  }
  assert.match(page, /<Canvas x:Name="BurndownPlot"/);
  assert.match(page, /AutomationProperties.LiveSetting="Polite"/);
  assert.doesNotMatch(page, /WebView|water the plants/i);
  const renderer = read('BurndownPage.cs');
  for (const [, type, name] of renderer.matchAll(/Find<([^>]+)>\("([^"]+)"\)/g))
    assert.match(shell, new RegExp(`<${type}\\b[^>]*x:Name="${name}"`), `Invalid typed lookup ${type} ${name}`);
});
