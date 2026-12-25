import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const read = file => readFileSync(new URL(`../../apps/windows/Tasks.App/${file}`, import.meta.url), 'utf8');

test('the native toolbar replaces list navigation with adjacent bare icon actions', () => {
  const xaml = read('Shell.xaml');
  for (const retired of ['TodayNav', 'UpcomingNav', 'RoutinesNav', 'SidebarWidth']) {
    assert.doesNotMatch(xaml, new RegExp(`x:Name="${retired}"`));
  }
  assert.match(xaml, /x:Name="SearchToggle"[\s\S]*?x:Name="AllTasksToggle"[\s\S]*?x:Name="AddTask"/);
  assert.match(xaml, /x:Name="AllTasksToggle"[^>]*AutomationProperties.Name="All tasks" ToolTipService.ToolTip="All tasks"/);
  assert.match(xaml, /x:Name="AddTask"[^>]*AutomationProperties.Name="Add task" ToolTipService.ToolTip="Add task"/);
  assert.match(xaml, /x:Name="CatalogBack"[^>]*Content="Back to checklist"/);
  for (const state of ['PointerOver', 'Pressed', 'Disabled']) {
    assert.match(xaml, new RegExp(`x:Key="ButtonBackground${state}" Color="Transparent"`));
  }
});
