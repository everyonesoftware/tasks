import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import os from 'node:os';
import crypto from 'node:crypto';
import * as packaging from '../../scripts/windows-package.mjs';

function fixture(t) {
  const root = fs.mkdtempSync(path.join(process.env.TMPDIR || os.tmpdir(), 'tasks-velopack-'));
  t.after(() => fs.rmSync(root, { recursive: true, force: true }));
  const source = path.join(root, 'vpk'); fs.mkdirSync(source);
  const packageName = 'TasksWindows-0.1.137-win-x64-full.nupkg';
  // Inventory fixtures are deliberately not native installation evidence.
  const bytes = Buffer.from('PK\u0003\u0004fixture-package');
  fs.writeFileSync(path.join(source, packageName), bytes);
  const pe = Buffer.alloc(256); pe.write('MZ'); pe.writeUInt32LE(128, 60); pe.write('PE\0\0', 128, 'binary'); pe.writeUInt16LE(0x8664, 132);
  fs.writeFileSync(path.join(source, 'TasksWindows-win-x64-Setup.exe'), pe);

  const asset = { PackageId: 'TasksWindows', Version: '0.1.137', Type: 'Full', FileName: packageName, Size: bytes.length,
    SHA1: crypto.createHash('sha1').update(bytes).digest('hex'), SHA256: crypto.createHash('sha256').update(bytes).digest('hex') };
  const save = () => fs.writeFileSync(path.join(source, 'releases.win-x64.json'), JSON.stringify({ Assets: [asset] })); save();
  return { root, source, asset, save, packageName };
}

test('Velopack staging publishes the original setup, package and feed bytes', t => {
  const f = fixture(t), output = path.join(f.root, 'release');
  assert.equal(typeof packaging.stageVelopack, 'function', 'Velopack inventory staging is missing');
  packaging.stageVelopack(f.source, output, '137');
  const names = fs.readdirSync(output).sort();
  const installer = 'TasksWindows-0.1.137-win-x64-Setup.exe';
  assert.deepEqual(names, [f.packageName, installer, installer + '.sha256', 'releases.win-x64.json'].sort());
  for (const name of [f.packageName, 'releases.win-x64.json']) assert.deepEqual(fs.readFileSync(path.join(output, name)), fs.readFileSync(path.join(f.source, name)));
  const setup = fs.readFileSync(path.join(f.source, 'TasksWindows-win-x64-Setup.exe'));
  assert.deepEqual(fs.readFileSync(path.join(output, installer)), setup);
  assert.equal(fs.readFileSync(path.join(output, installer + '.sha256'), 'utf8'), `${crypto.createHash('sha256').update(setup).digest('hex')}  ${installer}\n`);
  assert.throws(() => packaging.stageVelopack(f.source, output, '137'), /empty|overwrit/i);
  assert.deepEqual(fs.readFileSync(path.join(output, installer)), setup);
});

test('Velopack staging fails before output for mismatched, ambiguous, unsafe or corrupted inventories', t => {
  assert.equal(typeof packaging.stageVelopack, 'function');
  for (const [field, value] of [['PackageId', 'Other'], ['Version', '0.1.138'], ['Type', 'Delta'], ['FileName', '../bad.nupkg'], ['Size', 1], ['SHA256', '0'.repeat(64)], ['SHA1', '0'.repeat(40)]]) {
    const f = fixture(t); f.asset[field] = value; f.save(); const out = path.join(f.root, 'out');
    assert.throws(() => packaging.stageVelopack(f.source, out, '137'), /feed|package|inventory|digest/i, field);
    assert.equal(fs.existsSync(out), false);
  }
  for (const name of ['releases.win-x64.json', 'TasksWindows-win-x64-Setup.exe', 'TasksWindows-0.1.137-win-x64-full.nupkg']) {
    const f = fixture(t); fs.unlinkSync(path.join(f.source, name));
    assert.throws(() => packaging.stageVelopack(f.source, path.join(f.root, 'out'), '137'));
  }
  const f = fixture(t); fs.writeFileSync(path.join(f.source, 'releases.win-x64.json'), JSON.stringify({ Assets: [f.asset, f.asset] }));
  assert.throws(() => packaging.stageVelopack(f.source, path.join(f.root, 'out'), '137'), /feed|ambiguous/i);
});

test('Velopack staging rejects a non-executable setup before creating release files', t => {
  const f = fixture(t), output = path.join(f.root, 'out');
  fs.writeFileSync(path.join(f.source, 'TasksWindows-win-x64-Setup.exe'), 'not a PE');
  assert.throws(() => packaging.stageVelopack(f.source, output, '137'), /PE|executable/i);
  assert.equal(fs.existsSync(output), false);
});

test('Velopack staging refuses a redirected release directory', t => {
  const f = fixture(t), target = path.join(f.root, 'target'), output = path.join(f.root, 'out');
  fs.mkdirSync(target);
  fs.symlinkSync(target, output, process.platform === 'win32' ? 'junction' : 'dir');
  assert.throws(() => packaging.stageVelopack(f.source, output, '137'), /output|directory/i);
  assert.deepEqual(fs.readdirSync(target), []);
});
